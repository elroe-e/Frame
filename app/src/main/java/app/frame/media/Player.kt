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
import app.frame.sound.Channel
import app.frame.sound.Reading
import java.io.FileDescriptor
import kotlin.math.abs

/** Plays the timeline's sound and tells everyone else what time it is. */
class SoundClock {
    private class Run(val fromUs: Long, val track: AudioTrack) { @Volatile var stop = false; @Volatile var mix: Mixdown? = null; val seen = java.util.concurrent.ConcurrentLinkedDeque<Reading>() }
    @Volatile private var run: Run? = null
    @Volatile private var last = 0L
    private val stamp = AudioTimestamp()
    /** Set by a recording that wants to hear only itself or nothing. */
    @Volatile var volume = 1f
        set(v) { field = v; run?.track?.setVolume(v) }

    fun start(items: List<Playable>, fromUs: Long, endUs: Long, channels: Collection<Channel> = emptyList(), tuning: Mixdown.Tuning? = null) {
        stop()
        val f = AudioFormat.Builder().setSampleRate(FfmpegAudio.RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val t = AudioTrack.Builder().setAudioFormat(f).setBufferSizeInBytes(FfmpegAudio.RATE * 8 / 5)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()).build()
        val r = Run(fromUs, t)
        last = fromUs
        run = r
        t.setVolume(volume)
        t.play()
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            try {
                Mixdown(items, fromUs, endUs, true, channels).use { m ->
                    r.mix = m; tuning?.let(m::tune)
                    while (!r.stop && m.next { b, n -> if (t.write(b, 0, n * 2, AudioTrack.WRITE_BLOCKING) != n * 2) r.stop = true }) { r.seen += m.reading(); while (r.seen.size > 64) r.seen.pollFirst() }
                }
                // Keep the clock moving until the picture has finished too.
                val tail = FloatArray(2048)
                while (!r.stop) if (t.write(tail, 0, tail.size, AudioTrack.WRITE_BLOCKING) < 0) break
            } finally {
                t.release()
            }
        }, "sound").start()
    }

    /** Settings of the mixer that changed. They are heard a moment later, without a gap. */
    fun tune(t: Mixdown.Tuning) { run?.mix?.tune(t) }
    /** How loud it is right now, or null while nothing plays. */
    fun reading(): Reading? { val r = run ?: return null; val t = now(); return r.seen.lastOrNull { it.atUs <= t } }

    fun stop() {
        run?.let { it.stop = true; runCatching { it.track.pause(); it.track.flush() } }
        run = null
    }

    /** Timeline position being heard right now. Never runs backwards. */
    @Synchronized fun now(): Long {
        val r = run ?: return last
        last = maxOf(last, at(r, System.nanoTime()) ?: (r.fromUs + (runCatching { r.track.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(0)) * 1_000_000 / FfmpegAudio.RATE))
        return last
    }
    private fun at(r: Run, nano: Long): Long? = runCatching { if (r.track.getTimestamp(stamp) && stamp.framePosition > 0) r.fromUs + (stamp.framePosition + (nano - stamp.nanoTime) * FfmpegAudio.RATE / 1_000_000_000) * 1_000_000 / FfmpegAudio.RATE else null }.getOrNull()
    /** Which place of the timeline was heard at a time of the phone's clock. Null until the phone knows. */
    @Synchronized fun heardAt(nano: Long): Long? = run?.let { at(it, nano) }
}

/** Whether a frame lies after the end of a piece that runs forwards. */
private fun over(p: Playable, t: Long, half: Long) = if (p.speed == null) t >= p.outUs - half else p.comes(t) >= p.endUs - Playable.ROUNDING

/** Shows one piece's pictures at a time. */
private interface Deck {
    var playing: Boolean
    /** The timeline item whose picture can be seen. */
    val shown: String?
    /** Whether a decoder is taken up. */
    val busy: Boolean
    /** The file at hand, which can move to another piece without opening it again. */
    val at: String?
    /** Show the frame of [p] at [mediaUs], and carry on from there when playing. */
    fun cue(p: Playable, mediaUs: Long)
    /** Gives the decoder back to the phone. */
    fun rest()
    fun release()
}

/** One of the phone's decoders feeding one surface. Shows single frames when paused and keeps to the clock when playing. */
private class HardDeck(private val out: Surface, private val clock: SoundClock, private val showing: (Playable, Long) -> Unit, private val onError: (String) -> Unit) : Deck {
    private val thread = HandlerThread("deck").apply { start() }
    private val handler = Handler(thread.looper)
    private val info = MediaCodec.BufferInfo()
    private var ex: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var fd: ParcelFileDescriptor? = null
    @Volatile private var file: String? = null
    private var fed = false
    private var gotFormat = false
    private var inputDone = false
    private var held = -1
    private var seekingTo = -1L
    private var shownUs = -1L
    private var item: Playable? = null
    /** When the last picture of a piece that runs fast came on. */
    private var cameUs = Long.MIN_VALUE

    @Volatile private var next: Pair<Playable, Long>? = null
    @Volatile override var playing = false
        set(v) { field = v; kick() }
    @Volatile override var shown: String? = null
        private set

    override fun cue(p: Playable, mediaUs: Long) { busy = true; next = p to mediaUs; kick() }

    override fun release() {
        handler.post { shut() }
        thread.quitSafely()
        thread.join()
    }

    @Volatile override var busy = false
        private set
    override val at get() = file
    override fun rest() { busy = false; next = null; shown = null; handler.post { if (next == null) shut() } }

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
                next = null; cameUs = Long.MIN_VALUE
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
            if (p.backwards && seekingTo < 0) {
                // Files only run forwards, so each picture is looked up by itself, as many as the phone can find in time.
                val now = clock.now()
                if (!playing || next != null || now >= p.endUs) return
                p.aim(now).let { if (now >= p.startUs && abs(it - shownUs) > half) next = p to it }
                if (next != null) handler.post(pumper) else handler.postDelayed(pumper, 5)
                return
            }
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
                else if (info.size == 0 || over(p, t, half)) return // the item is over; keep its last frame
                else {
                    val comes = p.comes(t); val early = comes - clock.now()
                    if (early > 2_000) pause = (early / 1000).coerceIn(1, 10)
                    // Too far behind to catch up by decoding everything in between.
                    else if (p.speed != null && early < -400_000 && next == null && clock.now() + 500_000 < p.endUs) next = p to p.aim(clock.now() + 150_000)
                    // More pictures than a screen can show.
                    else if (p.speed != null && comes - cameUs in 0..<11_000) { c.releaseOutputBuffer(held, false); held = -1 }
                    else {
                        val i = held
                        held = -1
                        if (early < -3 * half) c.releaseOutputBuffer(i, false) else { cameUs = comes; show(i, p, t) }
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
 * Plays camera files that the phone has no decoder for, such as 4:2:2 without a proxy. FFmpeg decodes them on the
 * processor, which can be slower than real time. The clock goes on then, and pictures are left out to keep up with it.
 */
private class SoftDeck(private val clock: SoundClock, private val showing: (Playable, Planes) -> Boolean, private val onError: (String) -> Unit) : Deck {
    private val thread = HandlerThread("soft deck").apply { start() }
    private val handler = Handler(thread.looper)
    private var fd: ParcelFileDescriptor? = null
    private var src: FfmpegSource? = null
    private var item: Playable? = null
    private var shownUs = -1L
    private var shownAt = 0L
    /** A decoded picture whose time has not come. */
    private var ahead: Planes? = null
    @Volatile private var file: String? = null
    @Volatile private var next: Pair<Playable, Long>? = null
    @Volatile override var playing = false
        set(v) { field = v; kick() }
    @Volatile override var shown: String? = null
        private set
    @Volatile override var busy = false
        private set
    override val at get() = file

    override fun cue(p: Playable, mediaUs: Long) { busy = true; next = p to mediaUs; kick() }
    override fun rest() { busy = false; next = null; shown = null; handler.post { if (next == null) shut() } }
    override fun release() { next = null; playing = false; handler.post { shut() }; thread.quitSafely(); thread.join() }

    private val pumper = Runnable { pump() }
    private fun kick() { handler.removeCallbacks(pumper); handler.post(pumper) }

    private fun shut() {
        handler.removeCallbacks(pumper)
        src?.close(); fd?.close()
        src = null; fd = null; file = null; ahead = null; shownUs = -1; item = null
    }

    private fun show(p: Playable, f: Planes) {
        if (!showing(p, f)) return
        shownUs = f.timeUs; shownAt = android.os.SystemClock.uptimeMillis(); shown = p.id
    }

    private fun pump() {
        try {
            next?.let { (p, at) ->
                next = null
                val half = (500_000 / p.fps).toLong()
                if (src == null || p.file != file) {
                    shut(); shown = null
                    val d = p.picture().also { fd = it }
                    src = FfmpegSource("", d.fd); file = p.file
                }
                val s = src!!
                val here = shownUs
                item = p; ahead = null
                if (here < 0 || shown == null || abs(here - at) > 1_000_000) {
                    // Camera files can take a while to reach an exact frame, so the nearest quick one comes first.
                    s.keyframe(at)?.let { if (next == null) show(p, it) }
                    if (next != null) return kick()
                }
                s.seek(at)
                var f = s.next()
                var back = at
                while (f == null && back > 0) { back = maxOf(0, back - 4 * half); s.seek(back); f = s.next() } // asked for a time past the last frame
                f?.let { show(p, it) }
            }
            if (next != null) return kick()
            val s = src ?: return
            val p = item ?: return
            if (!playing) return
            val half = (500_000 / p.fps).toLong()
            if (p.backwards) {
                val now = clock.now()
                if (now >= p.endUs) return
                p.aim(now).let { if (now >= p.startUs && abs(it - shownUs) > half) { s.seek(it); s.next()?.let { f -> show(p, f) } } }
                handler.postDelayed(pumper, 5)
                return
            }
            val f = ahead ?: s.next() ?: return
            ahead = null
            if (over(p, f.timeUs, half)) { ahead = f; return } // the item is over; keep its last frame
            val early = p.comes(f.timeUs) - clock.now()
            if (early > 2_000) { ahead = f; handler.postDelayed(pumper, (early / 1000).coerceIn(1, 10)); return }
            // Left out when late, but never so many that the picture seems to stand still.
            if (early > -3 * half || android.os.SystemClock.uptimeMillis() - shownAt > 300) show(p, f)
            if (early < -1_500_000) s.seek(if (p.speed != null) p.aim(clock.now() + 200_000) else (f.timeUs - early + 200_000).coerceAtMost(maxOf(p.inUs, p.outUs - 4 * half)))
            handler.post(pumper)
        } catch (x: Exception) {
            shut()
            onError("This clip could not be played: ${x.message}")
        }
    }
}

/**
 * Plays a timeline without gaps. Each surface has a deck, and every picture in view plays on one. The pictures that come
 * next are already waiting on their first frame on other decks when their time arrives. Call from the main thread.
 */
class Player(
    surfaces: List<Surface>, private val onSlot: (Int, String) -> Unit,
    /** The decks whose pictures to show, from the lowest up, with the piece on each. */
    private val onShow: (List<Pair<Int, String>>) -> Unit,
    /** Puts a picture that Frame decoded itself on a deck's place and returns once it was copied. Called on any thread. */
    private val onFrame: (Int, Playable, Planes) -> Boolean,
    private val onTime: (Long) -> Unit, private val onStop: () -> Unit, onError: (String) -> Unit,
) {
    /** What a deck was given to do: a piece, and the timeline time it was cued for. [live] while it is in view. */
    private class Seat(val hard: Deck, val soft: Deck) { var deck = hard; var piece: String? = null; var cuedUs = 0L; var live = false }
    val clock = SoundClock()
    private val main = Handler(android.os.Looper.getMainLooper())
    private val seats = surfaces.mapIndexed { i, s -> Seat(HardDeck(s, clock, { p, _ -> onSlot(i, p.id) }, { m -> main.post { onError(m) } }), SoftDeck(clock, { p, f -> onFrame(i, p, f) }, { m -> main.post { onError(m) } })) }
    private var pictures: List<Playable> = emptyList()
    private var sounds: List<Playable> = emptyList()
    private var shown: List<Pair<Int, String>>? = null
    private var lateSince = 0L
    private var lookedAhead = 0L
    private var posUs = 0L
    var playing = false
        private set
    var totalUs = 0L
        private set

    private var channels: Collection<Channel> = emptyList()
    private var tuning: Mixdown.Tuning? = null
    /** Changes the mixer while it plays. */
    fun tune(t: Mixdown.Tuning) { tuning = t; clock.tune(t) }

    fun load(pictures: List<Playable>, sounds: List<Playable>, endUs: Long, atUs: Long, channels: Collection<Channel> = emptyList()) {
        this.channels = channels; tuning = null
        val again = playing
        if (again) pause()
        this.pictures = pictures; this.sounds = sounds; totalUs = endUs
        for (s in seats) { s.piece = null; s.live = false }
        seek(atUs)
        if (again) play()
    }

    fun seek(us: Long) {
        val again = playing
        if (again) pause()
        posUs = us.coerceIn(0, totalUs)
        val now = inView(pictures, posUs, totalUs)
        for (s in seats) s.live = false
        val used = ArrayList<Seat>()
        for (p in now) (seats.firstOrNull { it.piece == p.id } ?: free(used, p) ?: continue).let { used += it; cue(it, p, posUs); it.live = true }
        spare(used)
        main.removeCallbacks(tick)
        main.post(tick)
        if (again) play()
    }

    private fun cue(s: Seat, p: Playable, us: Long) {
        s.piece = p.id; s.cuedUs = us
        val deck = if (p.soft == null) s.hard else s.soft
        if (deck !== s.deck) { s.deck.playing = false; s.deck.rest(); s.deck = deck }
        s.deck.cue(p, p.aim(us))
    }

    /** A deck that is not [used]: best one that has the file open, then any that has a decoder already. */
    private fun free(used: List<Seat>, p: Playable): Seat? {
        val l = seats.filter { it !in used }
        return l.firstOrNull { it.deck.busy && it.deck.at == p.file } ?: l.firstOrNull { it.deck.busy } ?: l.firstOrNull()
    }

    /** Lets go of decoders beyond the [used] ones and one more, because phones only have so many. */
    private fun spare(used: List<Seat>) {
        seats.filter { it !in used && it.deck.busy }.drop(1).forEach { it.piece = null; it.deck.rest() }
    }

    fun play() {
        if (totalUs == 0L || playing) return
        if (posUs >= totalUs - 50_000) seek(0)
        playing = true
        lookedAhead = 0
        clock.start(sounds, posUs, totalUs, channels, tuning)
        for (s in seats) s.deck.playing = s.live
        main.removeCallbacks(tick)
        main.post(tick)
    }

    fun pause() {
        if (!playing) return
        playing = false
        posUs = clock.now().coerceAtMost(totalUs)
        clock.stop()
        seats.forEach { it.deck.playing = false }
    }

    /** Sees to it that everything in view plays, and that whatever comes into view soon is waiting. */
    private fun plan() {
        val now = inView(pictures, posUs, totalUs)
        val used = ArrayList<Seat>()
        for (p in now) {
            var s = seats.firstOrNull { it.piece == p.id && it !in used }
            // One that was hidden for a while, or that nobody prepared, starts from where it should be by now.
            if (s == null || (!s.live && abs(s.cuedUs - posUs) > 120_000)) { s = s ?: free(used, p) ?: continue; cue(s, p, posUs) }
            s.live = true; used += s
        }
        for (s in seats) { if (s !in used) s.live = false; if (s.deck.playing != s.live) s.deck.playing = s.live }
        val real = android.os.SystemClock.uptimeMillis()
        if (real - lookedAhead < 60) return
        lookedAhead = real
        for (t in turns(pictures, posUs, posUs + AHEAD)) for (p in inView(pictures, t, totalUs)) {
            if (used.any { it.piece == p.id }) continue
            val s = seats.firstOrNull { it.piece == p.id && it.cuedUs == t } ?: (free(used, p) ?: break).also { cue(it, p, t) }
            used += s
        }
        spare(used)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (playing) {
                posUs = clock.now()
                if (posUs >= totalUs) {
                    pause()
                    // A slow decoder may be behind the sound. The last picture is shown all the same.
                    seek(totalUs)
                    onTime(posUs); onStop()
                    return
                }
                plan()
                onTime(posUs)
            }
            // Switch pictures only once the new ones are really there. After a moment, go on with what there is.
            val want = inView(pictures, posUs, totalUs).mapNotNull { p -> seats.indexOfFirst { it.live && it.piece == p.id }.takeIf { it >= 0 }?.let { it to p.id } }
            val there = want.filter { (i, id) -> seats[i].deck.shown == id }
            val real = android.os.SystemClock.uptimeMillis()
            if (there.size == want.size) lateSince = 0 else if (lateSince == 0L) lateSince = real
            if (want != shown && (there.size == want.size || real - lateSince > 500)) { shown = want.takeIf { there.size == want.size }; onShow(there) }
            if (playing) main.postDelayed(this, 8) else if (there.size < want.size) main.postDelayed(this, 15)
        }
    }

    fun release() {
        playing = false
        main.removeCallbacks(tick)
        clock.stop()
        seats.forEach { it.hard.release(); it.soft.release() }
    }

    companion object {
        /** Decks to make surfaces for: four tracks, and what comes next on two of them. */
        const val DECKS = 6
        private const val AHEAD = 1_500_000L

        /** Pieces that can be seen at a time, from the lowest up. At the very end that is the last frame. */
        fun inView(l: List<Playable>, us: Long, endUs: Long): List<Playable> {
            val at = us.coerceIn(0, maxOf(0, endUs - 1))
            val now = l.filter { at >= it.startUs && at < it.endUs }.sortedBy { it.lane }
            return now.drop(maxOf(0, now.indexOfLast { it.covers(at) }))
        }

        /** Times at which something may come into view. */
        fun turns(l: List<Playable>, from: Long, to: Long) = l.flatMap { p -> listOf(p.startUs, p.endUs) + p.bare.flatMap { listOf(it.first, it.second) } }.filter { it in (from + 1)..to }.distinct().sorted()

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
