package app.frame.media

import app.frame.Rate
import app.frame.color.Master
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOContext
import org.bytedeco.ffmpeg.avformat.AVStream
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.avutil.AVRational
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avformat.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.ffmpeg.global.swscale.*
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.FloatPointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.PointerPointer
import org.bytedeco.javacpp.ShortPointer
import java.io.Closeable
import java.io.IOException

private fun Int.check(what: String): Int {
    if (this >= 0) return this
    val b = ByteArray(256); av_strerror(this, b, b.size.toLong())
    throw IOException("$what: ${String(b).substringBefore('\u0000')}")
}

/** What a file written by FFmpeg holds. [codec] and [options] are FFmpeg's own names. */
class Moving(val codec: String, val width: Int, val height: Int, val rate: Rate, val format: Int, val kind: Master, val bitrate: Long = 0, val profile: Int = -1, val options: Map<String, String> = emptyMap())
class Sounding(val codec: String, val bitrate: Long = 0)

/**
 * How AV1 is made on the processor, with [free] bytes of memory left. As it comes, the encoder keeps so many pictures
 * that 4K takes 3.7 GB. Without looking ahead and with shorter groups it takes 2.4 GB, or 1.5 GB with fewer pictures
 * at once, and files of the same quality are no larger.
 */
fun av1(w: Int, h: Int, free: Long) = mapOf("preset" to "10", "svtav1-params" to "lp=${if (w.toLong() * h > 1920 * 1200 && free < 5_000_000_000) 2 else 4}:lookahead=0:hierarchical-levels=3")

/** Writes a file with FFmpeg's encoders into the open descriptor [fd]: ProRes, AV1 on the processor, and files that hold only sound. */
class FfmpegOut(fd: Int, container: String, private val moving: Moving?, sounding: Sounding?) : Closeable {
    private inner class Line(name: String, set: (AVCodecContext) -> Unit, options: Map<String, String>) {
        private val enc = avcodec_find_encoder_by_name(name) ?: throw IOException("Frame has no encoder for $name.")
        val codec: AVCodecContext = avcodec_alloc_context3(enc)
        val stream: AVStream
        private val packet: AVPacket = av_packet_alloc()
        init {
            set(codec)
            if (fmt.oformat().flags() and AVFMT_GLOBALHEADER != 0) codec.flags(codec.flags() or AV_CODEC_FLAG_GLOBAL_HEADER)
            val o = AVDictionary(null); for ((k, v) in options) av_dict_set(o, k, v, 0)
            avcodec_open2(codec, enc, o).check("The encoder did not start"); av_dict_free(o)
            stream = avformat_new_stream(fmt, null); stream.time_base(codec.time_base())
            avcodec_parameters_from_context(stream.codecpar(), codec)
        }
        fun send(f: AVFrame?) {
            avcodec_send_frame(codec, f).check("Encoding failed")
            while (true) {
                val r = avcodec_receive_packet(codec, packet); if (r == AVERROR_EAGAIN() || r == AVERROR_EOF) return
                r.check("Encoding failed"); av_packet_rescale_ts(packet, codec.time_base(), stream.time_base()); packet.stream_index(stream.index())
                if (packet.duration() == 0L && codec.codec_type() == AVMEDIA_TYPE_VIDEO) packet.duration(av_rescale_q(1, codec.time_base(), stream.time_base()))
                av_interleaved_write_frame(fmt, packet).check("Writing the file failed")
            }
        }
        fun free() { av_packet_free(packet); avcodec_free_context(codec) }
    }

    private val fmt = AVFormatContext(null)
    private val io = AVIOContext(null)
    private var video: Line? = null; private var audio: Line? = null
    private var picture: AVFrame? = null; private var sws: SwsContext? = null
    private var wave: AVFrame? = null; private var size = 0; private var filled = 0; private var at = 0L; private var pictures = 0L
    private var open = false

    init {
        try {
            avformat_alloc_output_context2(fmt, null, container, null as String?).check("Could not make the file")
            val o = AVDictionary(null); av_dict_set(o, "fd", fd.toString(), 0)
            avio_open2(io, "fd:", AVIO_FLAG_READ_WRITE, null, o).check("Could not write the file"); av_dict_free(o); fmt.pb(io)
            if (moving != null) video = Line(moving.codec, { c ->
                c.width(moving.width).height(moving.height).pix_fmt(moving.format).time_base(AVRational().num(moving.rate.den).den(moving.rate.num)).framerate(AVRational().num(moving.rate.num).den(moving.rate.den))
                if (moving.bitrate > 0) c.bit_rate(moving.bitrate); if (moving.profile >= 0) c.profile(moving.profile)
                c.thread_count(Runtime.getRuntime().availableProcessors()); c.color_range(AVCOL_RANGE_MPEG); colors(moving.kind) { p, t, m -> c.color_primaries(p).color_trc(t).colorspace(m) }
                c.gop_size(maxOf(1, Math.round(moving.rate.fps * 2).toInt()))
            }, moving.options).also { l ->
                l.stream.avg_frame_rate(l.codec.framerate())
                picture = av_frame_alloc().format(moving.format).width(moving.width).height(moving.height).also { f -> av_frame_get_buffer(f, 0).check("Not enough memory"); colors(moving.kind) { p, t, m -> f.color_primaries(p).color_trc(t).colorspace(m) }; f.color_range(AVCOL_RANGE_MPEG) }
                sws = sws_getContext(moving.width, moving.height, AV_PIX_FMT_X2BGR10LE, moving.width, moving.height, moving.format, SWS_BICUBIC or SWS_ACCURATE_RND or SWS_FULL_CHR_H_INP, null, null, null as DoublePointer?).also { s ->
                    val table = sws_getCoefficients(if (moving.kind.hdr) SWS_CS_BT2020 else SWS_CS_ITU709); sws_setColorspaceDetails(s, table, 1, table, 0, 0, 1 shl 16, 1 shl 16) }
            }
            if (sounding != null) audio = Line(sounding.codec, { c ->
                c.sample_rate(FfmpegAudio.RATE).time_base(AVRational().num(1).den(FfmpegAudio.RATE)); av_channel_layout_default(c.ch_layout(), 2)
                c.sample_fmt(when (sounding.codec) { "aac" -> AV_SAMPLE_FMT_FLTP; else -> AV_SAMPLE_FMT_S32 }); if (sounding.codec != "aac") c.bits_per_raw_sample(24); if (sounding.bitrate > 0) c.bit_rate(sounding.bitrate)
            }, emptyMap()).also { l ->
                size = l.codec.frame_size().let { if (it > 0) it else 1024 }
                wave = av_frame_alloc().also { f -> f.format(l.codec.sample_fmt()).nb_samples(size).sample_rate(FfmpegAudio.RATE); av_channel_layout_default(f.ch_layout(), 2); av_frame_get_buffer(f, 0).check("Not enough memory") }
            }
            avformat_write_header(fmt, null as AVDictionary?).check("Could not begin the file"); open = true
        } catch (e: Throwable) { close(); throw e }
    }

    /** Adds the next picture, whose pixels hold red, green and blue in ten bits each. */
    fun picture(pixels: BytePointer) {
        val f = picture!!; av_frame_make_writable(f).check("Not enough memory")
        sws_scale(sws, PointerPointer<BytePointer>(1L).put(0, pixels), IntPointer(moving!!.width * 4), 0, moving.height, f.data(), f.linesize()).check("Encoding failed")
        f.pts(pictures++); video!!.send(f)
    }

    /** Adds [n] moments of stereo sound. */
    fun sound(b: FloatArray, n: Int) {
        val l = audio ?: return; var i = 0
        while (i < n) {
            val f = wave!!; if (filled == 0) av_frame_make_writable(f).check("Not enough memory"); val k = minOf(n - i, size - filled)
            if (f.format() == AV_SAMPLE_FMT_FLTP) for (s in 0..1) { val p = FloatPointer(f.data(s)); val x = FloatArray(k) { b[(i + it) * 2 + s] }; p.position(filled.toLong()).put(x, 0, k) }
            else IntPointer(f.data(0)).position(filled * 2L).put(IntArray(k * 2) { Math.round(b[i * 2 + it] * 8388608.0).coerceIn(-8388608, 8388607).toInt() shl 8 }, 0, k * 2)
            filled += k; i += k; if (filled == size) flush()
        }
    }
    private fun flush() { val f = wave!!; f.nb_samples(filled); f.pts(at); at += filled; filled = 0; audio!!.send(f); f.nb_samples(size) }

    /** Call after the last picture and sound. */
    fun finish() {
        if (audio != null) { if (filled > 0) flush(); audio!!.send(null) }
        video?.send(null)
        av_write_trailer(fmt).check("Could not finish the file"); open = false
    }

    override fun close() {
        video?.free(); audio?.free(); video = null; audio = null
        picture?.let { av_frame_free(it) }; picture = null; wave?.let { av_frame_free(it) }; wave = null; sws?.let { sws_freeContext(it) }; sws = null
        if (!io.isNull) avio_closep(io); if (!fmt.isNull) avformat_free_context(fmt)
    }

    companion object {
        internal fun colors(k: Master, f: (Int, Int, Int) -> Unit) = if (k.hdr) f(AVCOL_PRI_BT2020, if (k == Master.HLG) AVCOL_TRC_ARIB_STD_B67 else AVCOL_TRC_SMPTE2084, AVCOL_SPC_BT2020_NCL) else f(AVCOL_PRI_BT709, AVCOL_TRC_BT709, AVCOL_SPC_BT709)
        fun can(codec: String) = avcodec_find_encoder_by_name(codec) != null
    }
}

/** Makes a single picture file: PNG and TIFF with 16 bits, EXR with half precision numbers of linear light. One at a time. */
class Pictures(private val kind: Format, private val width: Int, private val height: Int, private val master: Master, private val peak: Int) : Closeable {
    private val enc = avcodec_find_encoder_by_name(kind.codec) ?: throw IOException("Frame cannot write ${kind.label} files.")
    private val pix = when (kind) { Format.PNG -> AV_PIX_FMT_RGB48BE; Format.TIFF -> AV_PIX_FMT_RGB48LE; else -> AV_PIX_FMT_GBRPF32LE }
    private val frame = av_frame_alloc().format(pix).width(width).height(height).also { av_frame_get_buffer(it, 0).check("Not enough memory") }
    private val light by lazy { FloatArray(65536) { linear(it / 65535f, master, peak) } }

    /** [rows] gives a row of the finished picture, four numbers from 0 to 1 for each pixel. */
    fun make(rows: (Int, FloatArray) -> Unit): ByteArray {
        val row = FloatArray(width * 4); av_frame_make_writable(frame).check("Not enough memory")
        val s = ShortArray(width * 3); val p = List(3) { FloatArray(width) }
        fun code(v: Float) = Math.round(v.coerceIn(0f, 1f) * 65535f)
        for (y in 0 until height) {
            rows(y, row)
            if (kind == Format.EXR) {
                // Planes in the order green, blue, red.
                for (x in 0 until width) { p[2][x] = light[code(row[x * 4])]; p[0][x] = light[code(row[x * 4 + 1])]; p[1][x] = light[code(row[x * 4 + 2])] }
                for (c in 0..2) FloatPointer(frame.data(c).getPointer(y.toLong() * frame.linesize(c))).put(p[c], 0, width)
            } else {
                for (x in 0 until width) for (c in 0..2) { val v = code(row[x * 4 + c]); s[x * 3 + c] = (if (kind == Format.PNG) (v and 255 shl 8) or (v shr 8) else v).toShort() }
                ShortPointer(frame.data(0).getPointer(y.toLong() * frame.linesize(0))).put(s, 0, s.size)
            }
        }
        val c = avcodec_alloc_context3(enc); val packet = av_packet_alloc(); val o = AVDictionary(null)
        try {
            c.width(width).height(height).pix_fmt(pix).time_base(AVRational().num(1).den(25)); FfmpegOut.colors(master) { a, b, _ -> c.color_primaries(a).color_trc(if (kind == Format.EXR) AVCOL_TRC_LINEAR else b) }
            if (kind == Format.EXR) { av_dict_set(o, "compression", "zip16", 0); av_dict_set(o, "format", "half", 0) } else if (kind == Format.PNG) c.compression_level(3) else av_dict_set(o, "compression_algo", "deflate", 0)
            avcodec_open2(c, enc, o).check("The encoder did not start"); frame.pts(0)
            avcodec_send_frame(c, frame).check("Encoding failed"); avcodec_send_frame(c, null); avcodec_receive_packet(c, packet).check("Encoding failed")
            return ByteArray(packet.size()).also { packet.data().get(it) }
        } finally { av_dict_free(o); av_packet_free(packet); avcodec_free_context(c) }
    }
    override fun close() { av_frame_free(frame) }

    companion object {
        /** The light on the screen for a code. 1 is the white of normal video, and 203 nits in HDR. */
        fun linear(v: Float, k: Master, peak: Int): Float = when (k) {
            Master.SDR -> Math.pow(v.toDouble(), 2.4).toFloat()
            Master.HDR10 -> { val p = Math.pow(v.toDouble(), 1 / 78.84375); (10000 / 203.0 * Math.pow(maxOf(0.0, p - .8359375) / (18.8515625 - 18.6875 * p), 1 / .1593017578125)).toFloat() }
            // Scene light, as the standard has it, with the white of normal video at 1.
            Master.HLG -> (scene(v.toDouble()) / scene(.75)).toFloat()
        }
        private fun scene(x: Double) = if (x <= .5) x * x / 3 else (Math.exp((x - .55991073) / .17883277) + .28466892) / 12
    }
}
