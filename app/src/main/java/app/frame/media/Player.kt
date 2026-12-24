package app.frame.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.view.Surface
import java.io.FileDescriptor
import kotlin.math.abs

/** Plays the timeline's sound and tells everyone else what time it is. */
class SoundClock {
    private class Run(val fromUs: Long, val track: AudioTrack) { @Volatile var stop = false }
    @Volatile private var run: Run? = null
    @Volatile private var last = 0L
    private val stamp = AudioTimestamp()

    fun start(items: List<Playable>, fromUs: Long) {
        stop()
        val f = AudioFormat.Builder().setSampleRate(FfmpegAudio.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val t = AudioTrack.Builder().setAudioFormat(f).setBufferSizeInBytes(FfmpegAudio.RATE * 4 / 4)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()).build()
        val r = Run(fromUs, t)
        last = fromUs
        run = r
        t.play()
        Thread({
            try {
                timelineSound(items, fromUs) { b -> !r.stop && t.write(b, 0, b.size) == b.size }
                // Keep the clock moving until the picture has finished too.
                val tail = ByteArray(4096)
                while (!r.stop) if (t.write(tail, 0, tail.size) < 0) break
            } finally {
                t.release()
            }
        }, "sound").start()
    }

    fun stop() {
        run?.let { it.stop = true; runCatching { it.track.pause(); it.track.flush() } }
        run = null
    }

    /** Timeline position being heard right now. Never runs backwards. */
    @Synchronized fun now(): Long {
        val r = run ?: return last
        val frames = runCatching {
            if (r.track.getTimestamp(stamp) && stamp.framePosition > 0) stamp.framePosition + (System.nanoTime() - stamp.nanoTime) * FfmpegAudio.RATE / 1_000_000_000
            else (r.track.playbackHeadPosition.toLong() and 0xffffffffL)
        }.getOrDefault(0)
        last = maxOf(last, r.fromUs + frames * 1_000_000 / FfmpegAudio.RATE)
        return last
    }
}

/** One decoder feeding one surface. Shows single frames when paused and keeps to the clock when playing. */
private class Deck(private val out: Surface, private val clock: SoundClock, private val showing: (Playable, Long) -> Unit, private val onError: (String) -> Unit) {
    private val thread = HandlerThread("deck").apply { start() }
    private val handler = Handler(thread.looper)
    private val info = MediaCodec.BufferInfo()
    private var ex: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var fd: ParcelFileDescriptor? = null
    private var file: String? = null
    private var fed = false
    private var gotFormat = false
    private var inputDone = false
    private var held = -1
    private var seekingTo = -1L
    private var shownUs = -1L
    private var item: Playable? = null

    @Volatile private var next: Pair<Playable, Long>? = null
    @Volatile var playing = false
        set(v) { field = v; kick() }
    /** The timeline item whose picture is on the surface. */
    @Volatile var shown: String? = null
        private set

    /** Show the frame of [p] at [mediaUs], and carry on from there when playing. */
    fun cue(p: Playable, mediaUs: Long) { next = p to mediaUs; kick() }

    fun release() {
        handler.post { shut() }
        thread.quitSafely()
        thread.join()
    }

    private val pumper = Runnable { pump() }
    private fun kick() { handler.removeCallbacks(pumper); handler.post(pumper) }

    private fun shut() {
        handler.removeCallbacks(pumper)
        runCatching { codec?.stop() }
        codec?.release(); ex?.release(); fd?.close()
        codec = null; ex = null; fd = null; file = null
        held = -1; seekingTo = -1; shownUs = -1
    }

    private fun open(p: Playable) {
        shut()
        fd = p.picture()
        val e = MediaExtractor().also { ex = it }
        e.setDataSource(fd!!.fileDescriptor)
        val t = Player.videoTrack(e) ?: throw IllegalStateException("no picture")
        e.selectTrack(t)
        val f = e.getTrackFormat(t)
        f.setInteger(MediaFormat.KEY_ROTATION, 0) // the renderer turns the picture itself
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f)
        val c = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
        codec = c
        c.configure(f, out, null, 0)
        c.start()
        fed = false; gotFormat = false; inputDone = false
        file = p.file
    }

    private fun show(i: Int, p: Playable, t: Long) {
        showing(p, t)
        codec!!.releaseOutputBuffer(i, true)
        shownUs = t
        shown = p.id
    }

    private fun pump() {
        try {
            // A new cue waits for the seek in progress to show its frame, so the picture follows a dragging finger.
            // Flushing before the first output can lose the codec's set-up data, so that waits too.
            next?.let { (p, at) ->
                if (codec != null && p.file == file && (seekingTo >= 0 || (fed && !gotFormat))) return@let
                next = null
                val half = (500_000 / p.fps).toLong()
                val same = codec != null && p.file == file
                item = p
                if (!same) { shown = null; open(p) }
                if (same && shownUs >= 0 && abs(shownUs - at) < half) { showing(p, shownUs); shown = p.id } else {
                    seekingTo = at
                    held = -1
                    if (fed) codec!!.flush()
                    fed = false; inputDone = false
                    ex!!.seekTo(at, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                }
            }
            val c = codec ?: return
            val e = ex ?: return
            val p = item ?: return
            val half = (500_000 / p.fps).toLong()
            while (!inputDone) {
                val i = c.dequeueInputBuffer(0)
                if (i < 0) break
                val n = e.readSampleData(c.getInputBuffer(i)!!, 0)
                fed = true
                if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                else { c.queueInputBuffer(i, 0, n, e.sampleTime, 0); e.advance() }
            }
            if (held < 0) {
                val i = c.dequeueOutputBuffer(info, 5_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) gotFormat = true
                if (i >= 0) { gotFormat = true; held = i }
            }
            var pause = 0L
            if (held >= 0) {
                val t = info.presentationTimeUs
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (seekingTo >= 0) {
                    val i = held
                    held = -1
                    if (info.size > 0 && t >= seekingTo - half) { seekingTo = -1; show(i, p, t) }
                    else {
                        c.releaseOutputBuffer(i, false)
                        // Asked for a time past the last frame: step back and try again.
                        if (end) { val back = seekingTo - 4 * half; seekingTo = -1; if (next == null && back > 0) next = p to back }
                    }
                } else if (!playing) return
                else if (info.size == 0 || t >= p.outUs - half) return // the item is over; keep its last frame
                else {
                    val early = p.startUs + t - p.inUs - clock.now()
                    if (early > 2_000) pause = (early / 1000).coerceIn(1, 10)
                    else {
                        val i = held
                        held = -1
                        if (early < -3 * half) c.releaseOutputBuffer(i, false) else show(i, p, t)
                    }
                }
            }
            if (playing || seekingTo >= 0 || next != null) { if (pause > 0) handler.postDelayed(pumper, pause) else handler.post(pumper) }
        } catch (x: Exception) {
            shut()
            onError("This clip could not be played: ${x.message}")
        }
    }
}

/**
 * Plays a timeline without gaps. Two decks take turns, so the next clip is already waiting on its first frame when a
 * cut arrives. Call from the main thread.
 */
class Player(
    surfaces: List<Surface>, private val onSlot: (Int, String) -> Unit, private val onActive: (Int) -> Unit,
    private val onTime: (Long) -> Unit, private val onStop: () -> Unit, onError: (String) -> Unit,
) {
    private val clock = SoundClock()
    private val main = Handler(android.os.Looper.getMainLooper())
    private val decks = surfaces.mapIndexed { i, s -> Deck(s, clock, { p, _ -> onSlot(i, p.id) }, { m -> main.post { onError(m) } }) }
    private var items: List<Playable> = emptyList()
    private var at = -1
    private var active = -1
    private var posUs = 0L
    var playing = false
        private set
    val totalUs get() = items.lastOrNull()?.endUs ?: 0L

    private fun indexAt(us: Long) = items.indexOfFirst { us < it.endUs }.let { if (it < 0) items.size - 1 else it }

    fun load(list: List<Playable>, atUs: Long) {
        val again = playing
        if (again) pause()
        items = list
        at = -1
        seek(atUs)
        if (again) play()
    }

    fun seek(us: Long) {
        val again = playing
        if (again) pause()
        posUs = us.coerceIn(0, totalUs)
        if (items.isEmpty()) return
        at = indexAt(posUs)
        val p = items[at]
        decks[at and 1].cue(p, (p.inUs + posUs - p.startUs).coerceIn(p.inUs, maxOf(p.inUs, p.outUs - (1_000_000 / p.fps).toLong())))
        main.removeCallbacks(tick)
        main.post(tick)
        if (again) play()
    }

    fun play() {
        if (items.isEmpty() || playing) return
        if (posUs >= totalUs - 50_000) seek(0)
        playing = true
        cueNext()
        clock.start(items, posUs)
        decks[at and 1].playing = true
        main.removeCallbacks(tick)
        main.post(tick)
    }

    fun pause() {
        if (!playing) return
        playing = false
        posUs = clock.now().coerceAtMost(totalUs)
        clock.stop()
        decks.forEach { it.playing = false }
    }

    private fun cueNext() { items.getOrNull(at + 1)?.let { decks[(at + 1) and 1].cue(it, it.inUs) } }

    private val tick = object : Runnable {
        override fun run() {
            if (playing) {
                posUs = clock.now()
                if (posUs >= totalUs) {
                    pause(); posUs = totalUs
                    onTime(posUs); onStop()
                    return
                }
                val i = indexAt(posUs)
                if (i != at) {
                    decks[at and 1].playing = false
                    // Normally the next deck is already cued; a very short clip may have been skipped over.
                    if (i != at + 1) decks[i and 1].cue(items[i], items[i].inUs + posUs - items[i].startUs)
                    at = i
                    decks[i and 1].playing = true
                    cueNext()
                }
                onTime(posUs)
            }
            // Switch pictures only once the new one is really there.
            val d = at and 1
            val there = at in items.indices && decks[d].shown == items[at].id
            if (there && active != d) { active = d; onActive(d) }
            if (playing) main.postDelayed(this, 8) else if (!there) main.postDelayed(this, 15)
        }
    }

    fun release() {
        playing = false
        main.removeCallbacks(tick)
        clock.stop()
        decks.forEach { it.release() }
    }

    companion object {
        fun videoTrack(e: MediaExtractor) =
            (0 until e.trackCount).firstOrNull { e.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }

        /** Whether the phone can play this file directly. 4:2:2 always goes through a proxy: no hardware decoder is known to take it. */
        fun canPlayDirectly(fd: FileDescriptor, v: VideoInfo): Boolean {
            if (v.chroma != "4:2:0") return false
            val e = MediaExtractor()
            try {
                e.setDataSource(fd)
                val f = e.getTrackFormat(videoTrack(e) ?: return false)
                val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f) ?: return false
                return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.first { it.name == name }.isHardwareAccelerated
            } catch (x: Exception) {
                return false
            } finally {
                e.release()
            }
        }
    }
}
