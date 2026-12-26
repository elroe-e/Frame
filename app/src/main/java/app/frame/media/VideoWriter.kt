package app.frame.media

import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import app.frame.color.Hdr
import app.frame.color.Master
import java.io.Closeable
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Sound already compressed for MP4. A ten minute clip is about 25 MB, so it is simply held in memory. */
class Aac(val format: MediaFormat, val samples: List<Pair<ByteArray, Long>>)

object AacEncoder {
    /** [pcm] pushes 48 kHz stereo 16-bit sound into the function it is given. */
    fun encode(pcm: ((ByteArray) -> Unit) -> Unit): Aac {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, FfmpegAudio.RATE, 2).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 320_000)
            setInteger(MediaFormat.KEY_AAC_PROFILE, CodecProfileLevel.AACObjectLC)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val out = ArrayList<Pair<ByteArray, Long>>()
            var format: MediaFormat? = null
            var frames = 0L
            fun drain(waitUs: Long): Boolean {
                while (true) {
                    val i = codec.dequeueOutputBuffer(info, waitUs)
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { format = codec.outputFormat; continue }
                    if (i < 0) return false
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val b = ByteArray(info.size)
                        codec.getOutputBuffer(i)!!.apply { position(info.offset); get(b) }
                        out += b to info.presentationTimeUs
                    }
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }
            fun feed(b: ByteArray, end: Boolean) {
                var at = 0
                while (at < b.size || end) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = minOf(buf.remaining() / 4 * 4, b.size - at)
                        buf.put(b, at, n)
                        codec.queueInputBuffer(i, 0, n, frames * 1_000_000 / FfmpegAudio.RATE, if (end) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        at += n; frames += n / 4
                        if (end) return
                    }
                    drain(0)
                }
            }
            pcm { feed(it, false) }
            feed(ByteArray(0), true)
            while (!drain(10_000)) Unit
            return Aac(format!!, out)
        } finally {
            codec.release()
        }
    }
}

/** Writes an H.265, H.264 or AV1 MP4 from pictures drawn on [surface]. 10-bit when the phone's encoder allows it, which HDR needs. [peak] is the brightness that HDR10 names. */
class VideoWriter(
    out: FileDescriptor, width: Int, height: Int, fps: Double, bitrate: Int, keyframeSeconds: Float,
    private val audio: Aac?, kind: Master = Master.SDR, peak: Int = 1000, format: Format = Format.H265, deep: Boolean = true,
) : Closeable {
    private val thread = HandlerThread("encoder").apply { start() }
    private val muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val codec: MediaCodec
    private val done = CountDownLatch(1)
    private var videoTrack = -1
    private var audioTrack = -1
    private var nextAudio = 0
    private var started = false
    @Volatile private var failure: Throwable? = null
    val surface: Surface
    var tenBit = true
        private set

    init {
        var c: MediaCodec? = null
        val mime = when (format) { Format.H264 -> MediaFormat.MIMETYPE_VIDEO_AVC; Format.AV1 -> MediaFormat.MIMETYPE_VIDEO_AV1; else -> MediaFormat.MIMETYPE_VIDEO_HEVC }
        val flat = when (format) { Format.H264 -> CodecProfileLevel.AVCProfileHigh; Format.AV1 -> CodecProfileLevel.AV1ProfileMain8; else -> CodecProfileLevel.HEVCProfileMain }
        val ways = if (format == Format.H264) listOf(flat) else if (format == Format.AV1) (if (kind == Master.HDR10) listOf(CodecProfileLevel.AV1ProfileMain10HDR10) else emptyList()) + (if (deep) listOf(CodecProfileLevel.AV1ProfileMain10) else emptyList()) + (if (kind.hdr) emptyList() else listOf(flat))
            else if (!deep) listOf(flat) else when (kind) { Master.SDR -> listOf(CodecProfileLevel.HEVCProfileMain10, CodecProfileLevel.HEVCProfileMain); Master.HLG -> listOf(CodecProfileLevel.HEVCProfileMain10)
            // Some encoders only take the plain name for 10 bits. The file says what it is either way.
            Master.HDR10 -> listOf(CodecProfileLevel.HEVCProfileMain10HDR10, CodecProfileLevel.HEVCProfileMain10) }
        for (way in ways) try {
            c = MediaCodec.createEncoderByType(mime)
            c.setCallback(Callback(), Handler(thread.looper))
            c.configure(MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_PROFILE, way)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setFloat(MediaFormat.KEY_FRAME_RATE, fps.toFloat())
                setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, keyframeSeconds)
                setInteger(MediaFormat.KEY_PRIORITY, 1)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, if (kind.hdr) MediaFormat.COLOR_STANDARD_BT2020 else MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, when (kind) { Master.SDR -> MediaFormat.COLOR_TRANSFER_SDR_VIDEO; Master.HDR10 -> MediaFormat.COLOR_TRANSFER_ST2084; Master.HLG -> MediaFormat.COLOR_TRANSFER_HLG })
                if (kind == Master.HDR10) setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, ByteBuffer.wrap(Hdr.about(peak)))
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            tenBit = way != flat
            break
        } catch (e: Exception) {
            c?.release()
            c = null
            if (way == ways.last()) { muxer.release(); thread.quit(); throw java.io.IOException("This phone's ${format.label} encoder refused ${width}×$height${if (kind.hdr) " in ${kind.short}" else ""}.", e) }
        }
        codec = c!!
        surface = codec.createInputSurface()
        codec.start()
    }

    private inner class Callback : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, i: Int) = Unit
        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { fail(e) }

        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) = guard {
            if (started) return@guard
            // Android's MP4 writer makes the darkest level 10,000 times too bright, 50 nits for 0.005. Zero stays zero.
            f.getByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO)?.let { b ->
                val about = ByteArray(b.remaining()).also { b.duplicate().get(it) }
                if (about.size == 25) { about[19] = 0; about[20] = 0; f.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, ByteBuffer.wrap(about)) }
            }
            videoTrack = muxer.addTrack(f)
            audio?.let { audioTrack = muxer.addTrack(it.format) }
            muxer.start()
            started = true
        }

        override fun onOutputBufferAvailable(c: MediaCodec, i: Int, info: MediaCodec.BufferInfo) = guard {
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                writeAudio(info.presentationTimeUs)
                muxer.writeSampleData(videoTrack, c.getOutputBuffer(i)!!, info)
            }
            c.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                writeAudio(Long.MAX_VALUE)
                done.countDown()
            }
        }
    }

    private fun writeAudio(untilUs: Long) {
        val s = audio?.samples ?: return
        val info = MediaCodec.BufferInfo()
        while (nextAudio < s.size && s[nextAudio].second <= untilUs) {
            val (b, t) = s[nextAudio++]
            info.set(0, b.size, t, MediaCodec.BUFFER_FLAG_KEY_FRAME)
            muxer.writeSampleData(audioTrack, ByteBuffer.wrap(b), info)
        }
    }

    private fun fail(e: Throwable) { if (failure == null) failure = e; done.countDown() }
    private inline fun guard(f: () -> Unit) { if (failure == null) try { f() } catch (e: Exception) { fail(e) } }

    fun check() { failure?.let { throw java.io.IOException("Saving the video failed: ${it.message}", it) } }

    /** Call after the last picture has been presented. */
    fun finish() {
        codec.signalEndOfInputStream()
        if (!done.await(60, TimeUnit.SECONDS)) throw java.io.IOException("The video encoder did not finish.")
        check()
        muxer.stop()
        started = false
    }

    override fun close() {
        // Stop the codec first so that no callback can still be writing to the muxer.
        runCatching { codec.stop() }
        thread.quitSafely()
        thread.join()
        codec.release()
        surface.release()
        runCatching { muxer.release() }
    }
}
