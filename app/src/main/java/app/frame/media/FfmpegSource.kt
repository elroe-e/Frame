package app.frame.media

import app.frame.color.Log
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVStream
import org.bytedeco.ffmpeg.avutil.AVChannelLayout
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.avutil.AVRational
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avformat.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.ffmpeg.global.swresample.*
import org.bytedeco.ffmpeg.global.swscale.*
import org.bytedeco.ffmpeg.swresample.SwrContext
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.PointerPointer
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer

private fun Int.check(what: String): Int {
    if (this >= 0) return this
    val b = ByteArray(256)
    av_strerror(this, b, b.size.toLong())
    throw IOException("$what: ${String(b).trimEnd('\u0000')}")
}

private val US = AVRational().num(1).den(1_000_000)

/** Opens a stream with FFmpeg. [fd] is an open file descriptor, or -1 to read [path]. The caller keeps the descriptor open. */
private class Demux(path: String, fd: Int, type: Int) : Closeable {
    val fmt = AVFormatContext(null)
    val stream: AVStream
    val codec: AVCodecContext
    val packet: AVPacket = av_packet_alloc()
    val frame: AVFrame = av_frame_alloc()
    private var draining = false

    init {
        val opts = AVDictionary(null)
        if (fd >= 0) av_dict_set(opts, "fd", fd.toString(), 0)
        avformat_open_input(fmt, if (fd >= 0) "fd:" else path, null, opts).check("Could not open the clip")
        av_dict_free(opts)
        avformat_find_stream_info(fmt, null as PointerPointer<*>?).check("Could not read the clip")
        val i = av_find_best_stream(fmt, type, -1, -1, null as PointerPointer<*>?, 0)
        if (i < 0) { avformat_close_input(fmt); throw IOException(if (type == AVMEDIA_TYPE_VIDEO) "This file has no video." else "This file has no audio.") }
        stream = fmt.streams(i)
        for (k in 0 until fmt.nb_streams()) if (k != i) fmt.streams(k).discard(AVDISCARD_ALL)
        val dec = avcodec_find_decoder(stream.codecpar().codec_id()) ?: throw IOException("Frame cannot decode this clip's format.")
        codec = avcodec_alloc_context3(dec)
        avcodec_parameters_to_context(codec, stream.codecpar())
        codec.pkt_timebase(stream.time_base())
        codec.thread_count(if (type == AVMEDIA_TYPE_VIDEO) Runtime.getRuntime().availableProcessors() else 1)
        avcodec_open2(codec, dec, null as PointerPointer<*>?).check("Could not start the decoder")
    }

    /** Decodes the next frame into [frame]. False at the end. */
    fun next(): Boolean {
        while (true) {
            val r = avcodec_receive_frame(codec, frame)
            if (r == 0) return true
            if (r == AVERROR_EOF) return false
            if (r != AVERROR_EAGAIN()) r.check("Decoding failed")
            if (draining) return false
            val p = av_read_frame(fmt, packet)
            if (p < 0) {
                if (p != AVERROR_EOF) p.check("Reading the clip failed")
                draining = true
                avcodec_send_packet(codec, null)
            } else {
                if (packet.stream_index() == stream.index()) {
                    val s = avcodec_send_packet(codec, packet)
                    av_packet_unref(packet)
                    s.check("Decoding failed")
                } else av_packet_unref(packet)
            }
        }
    }

    fun seek(us: Long) {
        av_seek_frame(fmt, stream.index(), av_rescale_q(us.coerceAtLeast(0), US, stream.time_base()) + start, AVSEEK_FLAG_BACKWARD).check("Could not move in the clip")
        avcodec_flush_buffers(codec)
        draining = false
    }

    val start get() = stream.start_time().let { if (it == AV_NOPTS_VALUE) 0 else it }
    fun timeUs() = av_rescale_q(frame.best_effort_timestamp() - start, stream.time_base(), US)

    override fun close() {
        av_frame_free(frame)
        av_packet_free(packet)
        avcodec_free_context(codec)
        avformat_close_input(fmt)
    }
}

/** Decodes any camera file, including the 4:2:2 formats phones often have no hardware decoder for. */
class FfmpegSource(path: String, fd: Int = -1, private val onClose: () -> Unit = {}) : Closeable {
    private val d = Demux(path, fd, AVMEDIA_TYPE_VIDEO)
    private var sws: SwsContext? = null
    private var converted: AVFrame? = null
    val info: VideoInfo

    init {
        val c = d.codec
        val par = d.stream.codecpar()
        val pix = av_pix_fmt_desc_get(c.pix_fmt()) ?: throw IOException("This clip has an unknown pixel format.")
        val rate = av_guess_frame_rate(d.fmt, d.stream, null)
        val hasAudio = av_find_best_stream(d.fmt, AVMEDIA_TYPE_AUDIO, -1, -1, null as PointerPointer<*>?, 0) >= 0
        info = VideoInfo(
            c.width(), c.height(), if (rate.num() > 0) rate.num().toDouble() / rate.den() else 25.0,
            if (d.fmt.duration() > 0) d.fmt.duration() else 0,
            avcodec_get_name(par.codec_id()).string.let { if (it == "hevc") "H.265" else if (it == "h264") "H.264" else it },
            pix.comp(0).depth(),
            when (pix.log2_chroma_w().toInt() to pix.log2_chroma_h().toInt()) { (1 to 1) -> "4:2:0"; (1 to 0) -> "4:2:2"; else -> "4:4:4" },
            c.color_range() == AVCOL_RANGE_JPEG, c.colorspace() == AVCOL_SPC_BT2020_NCL, rotation(), hasAudio,
        )
    }

    private fun rotation(): Int {
        val par = d.stream.codecpar()
        val sd = av_packet_side_data_get(par.coded_side_data(), par.nb_coded_side_data(), AV_PKT_DATA_DISPLAYMATRIX) ?: return 0
        val deg = -av_display_rotation_get(org.bytedeco.javacpp.IntPointer(sd.data()))
        return if (deg.isNaN()) 0 else ((Math.round(deg / 90) * 90).toInt() % 360 + 360) % 360
    }

    /** Go to just before [us]; the next frame returned is the first one at or after it. */
    fun seek(us: Long) {
        d.codec.skip_frame(AVDISCARD_DEFAULT)
        d.seek(us)
        from = us
    }
    private var from = Long.MIN_VALUE

    /** The nearest frame at or before [us] that stands alone, which is quick to reach in any clip. */
    fun keyframe(us: Long): Planes? {
        d.codec.skip_frame(AVDISCARD_NONKEY)
        d.seek(us)
        from = Long.MIN_VALUE
        return next()
    }

    /**
     * [count] frames spread evenly over the clip. Short clips are decoded whole, so every step shows a new picture. In long
     * ones only the frames that stand alone are read, which takes about the same time for any length.
     */
    fun spread(count: Int, each: (Int, Planes) -> Unit) {
        val step = info.durationUs / count
        if (info.durationUs > 8_000_000) { for (k in 0 until count) keyframe(step * k)?.let { each(k, it) }; return }
        val half = (500_000 / info.fps).toLong()
        seek(0)
        var k = 0
        while (k < count) {
            val f = next() ?: return
            if (f.timeUs + half < step * k) continue
            each(k, f)
            while (k < count && step * k <= f.timeUs + half) k++
        }
    }

    /** Camera, lens, date and timecode, as far as the file says. [xml] is Sony's own description. */
    fun notes(xml: String): Map<String, String> {
        val tags = HashMap<String, String>()
        for (m in listOf(d.fmt.metadata()) + List(d.fmt.nb_streams()) { d.fmt.streams(it).metadata() }) {
            var e = av_dict_get(m, "", null, AV_DICT_IGNORE_SUFFIX)
            while (e != null && !e.isNull) { tags.putIfAbsent(e.key().string.lowercase(), e.value().string); e = av_dict_get(m, "", e, AV_DICT_IGNORE_SUFFIX) }
        }
        fun xml(tag: String, attribute: String) = Regex("<$tag\\b[^>]*\\b$attribute=\"([^\"]+)").find(xml)?.groupValues?.get(1)
        fun tag(vararg k: String) = k.firstNotNullOfOrNull { tags[it]?.trim()?.ifEmpty { null } }
        val make = xml("Device", "manufacturer") ?: tag("com.apple.quicktime.make", "com.android.manufacturer", "make")
        val model = xml("Device", "modelName") ?: tag("com.apple.quicktime.model", "com.android.model", "model")
        return listOf(
            "Camera" to listOfNotNull(make, model).joinToString(" ").ifEmpty { null },
            "Lens" to (xml("Lens", "modelName") ?: tag("com.apple.quicktime.camera.lens_model", "lens")),
            "Shot" to (xml("CreationDate", "value") ?: tag("com.apple.quicktime.creationdate", "creation_time"))?.take(19)?.replace('T', ' '),
            "Timecode" to tag("timecode"),
        ).mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    }

    /** What the file says about its colors, in the words of the standards. Cameras often leave some of it out. */
    val tags: String get() {
        val c = d.codec
        fun name(p: BytePointer?) = p?.string?.takeIf { it != "unknown" && it != "reserved" } ?: "not given"
        return "range ${if (info.fullRange) "full" else if (c.color_range() == AVCOL_RANGE_MPEG) "video" else "not given"}, matrix ${name(av_color_space_name(c.colorspace()))}, primaries ${name(av_color_primaries_name(c.color_primaries()))}, transfer ${name(av_color_transfer_name(c.color_trc()))}"
    }

    /**
     * How the clip was recorded, from what the camera wrote into the file: [xml], Sony's own description, then the color tags,
     * then the maker's habits. Being 10-bit says nothing, because finished and HDR videos are too. What nothing speaks for is ordinary video.
     */
    fun findLog(xml: String): Log {
        fun tag(k: String) = av_dict_get(d.fmt.metadata(), k, null, 0)?.value()?.string
        fun sony(k: String) = Regex("$k\"\\s+value=\"([^\"]+)").find(xml)?.groupValues?.get(1)?.lowercase() ?: ""
        val par = d.stream.codecpar()
        val transfer = d.codec.color_trc().let { if (it == AVCOL_TRC_UNSPECIFIED) par.color_trc() else it }
        val wide = info.depth > 8 && (info.bt2020 || par.color_primaries() == AVCOL_PRI_BT2020 || d.codec.color_primaries() == AVCOL_PRI_BT2020)
        val gamma = sony("CaptureGammaEquation")
        return when {
            "log3" in gamma -> if ("cine" in gamma || "cine" in sony("CaptureColorPrimaries")) Log.SLOG3_CINE else Log.SLOG3
            "log2" in gamma -> Log.SLOG2
            transfer == AVCOL_TRC_ARIB_STD_B67 || "hlg" in gamma -> Log.HLG
            transfer == AVCOL_TRC_SMPTE2084 || "pq" in gamma || "2084" in gamma -> Log.PQ
            gamma.isNotEmpty() -> Log.REC709
            // Phones mark their logs with wide colors and no HDR transfer.
            wide && tag("com.apple.quicktime.make") != null -> Log.APPLE
            wide && tag("com.android.version") != null -> Log.SAMSUNG
            // Sony leaves the tags out in S-Log, and other programs do not write this brand.
            transfer == AVCOL_TRC_UNSPECIFIED && tag("major_brand")?.startsWith("XAVC") == true -> Log.SLOG3_CINE
            else -> Log.REC709
        }
    }

    fun next(): Planes? {
        val half = (500_000 / info.fps).toLong()
        if (!d.next()) return null
        if (from != Long.MIN_VALUE) {
            // Files are searched by the time at which frames are decoded. One that stands alone is decoded a little before
            // its time, so a search for a time just ahead of it can find it and miss the frames in between.
            var back = from
            while (d.timeUs() > from + half && back > 0) { back = maxOf(0, back - 1_000_000); d.seek(back); if (!d.next()) return null }
            while (d.timeUs() < from - half) if (!d.next()) return null
            from = Long.MIN_VALUE
        }
        val time = d.timeUs()
        var f = d.frame
        when (f.format()) {
            AV_PIX_FMT_YUV420P, AV_PIX_FMT_YUV422P, AV_PIX_FMT_YUVJ420P, AV_PIX_FMT_YUVJ422P, AV_PIX_FMT_YUV420P10LE, AV_PIX_FMT_YUV422P10LE -> {}
            else -> f = convert(f)
        }
        val desc = av_pix_fmt_desc_get(f.format())
        val sx = 1 shl desc.log2_chroma_w().toInt()
        val sy = 1 shl desc.log2_chroma_h().toInt()
        return Planes(f.width(), f.height(), desc.comp(0).depth(), sx, sy, Array(3) { i ->
            val rows = if (i == 0) f.height() else (f.height() + sy - 1) / sy
            BytePointer(f.data(i)).capacity(f.linesize(i).toLong() * rows).asByteBuffer() as ByteBuffer
        }, IntArray(3) { f.linesize(it) }, time)
    }

    private fun convert(f: AVFrame): AVFrame {
        val out = converted ?: av_frame_alloc().also {
            it.format(AV_PIX_FMT_YUV422P10LE).width(f.width()).height(f.height())
            av_frame_get_buffer(it, 0).check("Out of memory")
            sws = sws_getContext(f.width(), f.height(), f.format(), f.width(), f.height(), AV_PIX_FMT_YUV422P10LE,
                SWS_BICUBIC or SWS_ACCURATE_RND, null, null, null as DoublePointer?)
            // Keep the code values as they are: same matrix and range on both sides.
            val coef = sws_getCoefficients(if (info.bt2020) SWS_CS_BT2020 else SWS_CS_ITU709)
            val r = if (info.fullRange) 1 else 0
            sws_setColorspaceDetails(sws, coef, r, coef, r, 0, 1 shl 16, 1 shl 16)
            converted = it
        }
        sws_scale(sws, f.data(), f.linesize(), 0, f.height(), out.data(), out.linesize())
        return out
    }

    override fun close() {
        sws?.let { sws_freeContext(it) }
        converted?.let { av_frame_free(it) }
        d.close()
        onClose()
    }
}

/** Reads a clip's sound as 48 kHz stereo 16-bit PCM, whatever the camera recorded. */
class FfmpegAudio(path: String, fd: Int = -1, private val onClose: () -> Unit = {}) : Closeable {
    private val d = Demux(path, fd, AVMEDIA_TYPE_AUDIO)
    private val swr = SwrContext(null)
    val durationUs = maxOf(0L, d.fmt.duration())
    val format: String = "${avcodec_get_name(d.stream.codecpar().codec_id()).string} ${d.codec.sample_rate() / 1000.0} kHz"
    private var out = BytePointer(1L)
    private var ended = false

    init {
        val stereo = AVChannelLayout()
        av_channel_layout_default(stereo, 2)
        swr_alloc_set_opts2(swr, stereo, AV_SAMPLE_FMT_FLT, RATE, d.codec.ch_layout(), d.codec.sample_fmt(), d.codec.sample_rate(), 0, null)
            .check("Could not read the sound")
        swr_init(swr).check("Could not read the sound")
    }

    /** The next piece, left and right by turns with 1.0 as full scale, and the time it starts, or null at the end. */
    fun next(): Pair<FloatArray, Long>? {
        while (!ended) {
            val more = d.next()
            if (!more) ended = true
            val n = if (more) d.frame.nb_samples() else 0
            val room = swr_get_out_samples(swr, n)
            if (room <= 0) continue
            if (out.capacity() < room * 8L) { out.deallocate(); out = BytePointer(room * 8L) }
            val got = swr_convert(swr, PointerPointer<BytePointer>(1L).put(0, out), room, if (more) d.frame.extended_data() else null, n).check("Could not read the sound")
            if (got > 0) return FloatArray(got * 2).also { org.bytedeco.javacpp.FloatPointer(out.position(0)).get(it) } to if (more) d.timeUs() else -1L
        }
        return null
    }

    fun seek(us: Long) { d.seek(us); ended = false }

    override fun close() { swr_free(swr); out.deallocate(); d.close(); onClose() }

    companion object { const val RATE = 48_000 }
}
