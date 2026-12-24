package app.frame.media

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.FileDescriptor
import kotlin.math.abs

/** Plays a clip's picture on a loop and seeks to exact frames, even while a finger drags the timeline. */
class Player(private val out: Surface, private val onTime: (Long) -> Unit, private val onError: (String) -> Unit) {
    private val thread = HandlerThread("player").apply { start() }
    private val handler = Handler(thread.looper)
    private val info = MediaCodec.BufferInfo()
    private var ex: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var fed = false
    private var gotFormat = false
    private var inputDone = false
    private var halfFrameUs = 20_000L
    private var playing = false
    private var seekingTo = -1L
    private var clockUs = 0L
    private var clockNs = 0L
    @Volatile private var wanted = -1L

    fun open(fd: FileDescriptor, atUs: Long, play: Boolean, done: () -> Unit) = handler.post {
        shut()
        try {
            val e = MediaExtractor().also { ex = it }
            e.setDataSource(fd)
            val t = videoTrack(e) ?: throw IllegalStateException("no video track")
            e.selectTrack(t)
            val f = e.getTrackFormat(t)
            halfFrameUs = 500_000L / f.getInteger(MediaFormat.KEY_FRAME_RATE, 25).coerceAtLeast(1)
            f.setInteger(MediaFormat.KEY_ROTATION, 0) // the renderer turns the picture itself
            val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f)
            val c = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(f, out, null, 0)
            c.start()
            fed = false; gotFormat = false; inputDone = false
            playing = play
            wanted = atUs
            pump()
        } catch (e: Exception) {
            shut()
            onError("Could not play this clip: ${e.message}")
        } finally {
            done()
        }
    }

    fun play(on: Boolean) = handler.post {
        playing = on
        clockNs = 0
        kick()
    }

    fun seek(us: Long) {
        wanted = us
        handler.post(::kick)
    }

    fun release() {
        handler.post { shut() }
        thread.quitSafely()
        thread.join()
    }

    private fun shut() {
        handler.removeCallbacks(pumper)
        runCatching { codec?.stop() }
        codec?.release()
        ex?.release()
        codec = null; ex = null
        seekingTo = -1; wanted = -1
    }

    private val pumper = Runnable { pump() }
    private fun kick() { handler.removeCallbacks(pumper); handler.post(pumper) }

    private fun pump() {
        val c = codec ?: return
        val e = ex ?: return
        try {
            // Start a seek only when the last one has shown its frame, so the picture follows a dragging finger.
            // Flushing before the first output can lose the codec's set-up data, so that waits too.
            if (wanted >= 0 && seekingTo < 0 && (!fed || gotFormat)) {
                seekingTo = wanted
                wanted = -1
                if (fed) c.flush()
                fed = false; inputDone = false
                e.seekTo(seekingTo, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            while (!inputDone) {
                val i = c.dequeueInputBuffer(0)
                if (i < 0) break
                val n = e.readSampleData(c.getInputBuffer(i)!!, 0)
                fed = true
                if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                else { c.queueInputBuffer(i, 0, n, e.sampleTime, 0); e.advance() }
            }
            val i = c.dequeueOutputBuffer(info, 5_000)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) gotFormat = true
            if (i >= 0) {
                gotFormat = true
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val t = info.presentationTimeUs
                if (seekingTo >= 0) {
                    val hit = info.size > 0 && t >= seekingTo - halfFrameUs
                    c.releaseOutputBuffer(i, hit)
                    if (hit) { seekingTo = -1; clockUs = t; clockNs = System.nanoTime(); onTime(t) }
                    else if (end) { // asked for a time past the last frame: step back and try again
                        wanted = if (wanted >= 0) wanted else (seekingTo - 4 * halfFrameUs).coerceAtLeast(0)
                        seekingTo = -1
                    }
                } else if (info.size > 0) {
                    val now = System.nanoTime()
                    var due = clockNs + (t - clockUs) * 1000
                    if (clockNs == 0L || abs(due - now) > 200_000_000L) { clockUs = t; clockNs = now; due = now }
                    if (due > now) Thread.sleep((due - now) / 1_000_000)
                    c.releaseOutputBuffer(i, true)
                    onTime(t)
                } else c.releaseOutputBuffer(i, false)
                if (end && seekingTo < 0 && wanted < 0 && playing) wanted = 0
            }
        } catch (x: IllegalStateException) {
            shut()
            onError("Playback stopped: ${x.message}")
            return
        }
        if (playing || seekingTo >= 0 || wanted >= 0) handler.post(pumper)
    }

    companion object {
        fun videoTrack(e: MediaExtractor) =
            (0 until e.trackCount).firstOrNull { e.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }

        /** Whether the phone can play this file directly. 4:2:2 always goes through a proxy: decoders rarely admit whether they support it. */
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
