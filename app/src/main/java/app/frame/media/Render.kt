package app.frame.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import android.opengl.GLES30
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import app.frame.Document
import app.frame.Lane
import app.frame.Media
import app.frame.Prop
import app.frame.Project
import app.frame.Rate
import app.frame.Segment
import app.frame.Sheet
import app.frame.Title
import app.frame.Words
import app.frame.Style
import app.frame.Backing
import app.frame.Made
import app.frame.color.Cube
import app.frame.color.Master
import app.frame.color.Node
import app.frame.comp.Composer
import app.frame.comp.Scene
import app.frame.gl.Box
import app.frame.gl.Compositor
import app.frame.gl.GlContext
import app.frame.gl.Picture
import app.frame.gl.Renderer
import app.frame.gl.Target
import app.frame.line
import app.frame.made
import app.frame.motion.Motion
import app.frame.nameOf
import app.frame.motion.Steadied
import app.frame.posed
import app.frame.seen
import app.frame.sheets
import app.frame.text.Letters
import app.frame.text.Subtitles
import app.frame.value
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_YUV420P10LE
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_YUV422P10LE
import org.bytedeco.javacpp.BytePointer
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/** Where the pictures of a project come from when it is made into a file. */
interface Sources {
    fun open(m: Media): FfmpegSource
    fun cube(name: String): Cube?
    fun motion(id: Int): Motion?
    fun steadied(s: Segment, m: Media): Steadied?
    /** Gives an engine the masks of a clip, for the frame at the time that [shown] tells. */
    fun masks(r: Renderer, m: Media, shown: () -> Long)
}

private class Pool(private val c: Context, private val p: Project) : Sources {
    override fun open(m: Media): FfmpegSource { val fd = open(c, m.uri); return try { FfmpegSource("", fd.fd) { fd.close() } } catch (e: Throwable) { fd.close(); throw e } }
    override fun cube(name: String) = p.cube(name)
    override fun motion(id: Int) = p.motions[id]
    override fun steadied(s: Segment, m: Media) = p.steadied(s, m, wait = true)
    override fun masks(r: Renderer, m: Media, shown: () -> Long) { r.mattes = { id -> p.matte(m, id, shown()) }; r.spots = { id -> p.motions.spot(id, shown(), m.info?.fps ?: 25.0) } }
}

/** One piece being exported: its file, open at the right place, and the color engine that holds its current frame. */
private class Run(shelf: Sources, val s: Segment, val m: Media, val r: Renderer) : Closeable {
    private val src = shelf.open(m)
    private val yuv = cameraYuv(src.info)
    private val half = (500_000 / src.info.fps).toLong()
    private var next: Planes? = null
    init { shelf.masks(r, m) { shown } }
    private var at = Long.MIN_VALUE
    /** The time in the file of the frame that is loaded. */
    var shown = 0L
        private set
    private fun load(f: Planes) { r.load(f, yuv); shown = f.timeUs }
    /** Loads the frame nearest to a timeline time: the same one again if the clip runs slower than the timeline. */
    fun show(us: Long) {
        run?.let { return it.show(us) }
        val t = s.mediaTime(us)
        // Hidden for a while: jump instead of decoding everything in between.
        if (at == Long.MIN_VALUE || t - at > 2_000_000) {
            src.seek(t.coerceIn(0, maxOf(0, src.info.durationUs - 4 * half)))
            load(src.next() ?: throw IOException("${m.name} could not be read at the cut."))
            next = src.next()
        }
        at = t
        while (true) { val f = next?.takeIf { it.timeUs <= t + half } ?: break; load(f); next = src.next() }
    }
    private val run = s.speed?.let { Turned(src, s, it, ::load) { f, part -> r.mix(f, yuv, part) } }
    override fun close() { run?.close(); src.close() }
}

/** Draws moments of the open timeline of [d], one after the other, reading every frame from the original files. OpenGL has to be ready on this thread. */
class Drawing(private val shelf: Sources, d: Document, private val order: Order, private val w: Int, private val h: Int) : Closeable {
    private val line = d.timeline
    private val kind = order.kind(line)
    private val stamped = order.time || order.clip || order.note.isNotBlank()
    private val sheets = (if (!stamped) d else d.withTimeline(line.copy(lanes = line.lanes + Lane("stamp", items = listOf(Segment(STAMP, Made.TITLE, Made.FROM, Made.FROM + line.endUs, nodes = listOf(Node("1"))).copy(title = Title(emptyList()))))))).sheets()
    private val first = Renderer().also { it.keep = 0 }
    private val mixer = Compositor()
    // Engines are used again by later pieces, because each one holds a lot of graphics memory.
    private val spare = arrayListOf(first)
    private val reels = LinkedHashMap<String, Run>()
    private val composers = HashMap<Sheet, Composer>()
    private val made = HashMap<Sheet, Renderer>(); private val texts = HashMap<Sheet, Letters>()
    private val steady = HashMap<String, java.util.Optional<Steadied>>()
    private var written = ""
    private fun engine() = spare.removeLastOrNull() ?: Renderer(first).also { it.keep = 0 }

    /** What is written over the picture at a time. */
    private fun stamp(t: Long, l: List<Sheet>): String = listOfNotNull(order.note.trim().ifEmpty { null },
        if (order.clip) l.flatMap { it.leaves(t) }.lastOrNull()?.m?.name else null, if (order.time) frameTime(t, line.rate) else null).joinToString("   ").replace('<', ' ').replace('>', ' ')
    private fun Sheet.leaves(t: Long): List<Sheet> = if (s.line != null) inside.seen(t).flatMap { it.leaves(t) } else if (s.made) emptyList() else listOf(this)

    /** The composite of a piece at a time. [shown] is the time in the file of the frame that is there. */
    private fun scene(x: Sheet, t: Long): Scene? { val c = x.s.comp?.takeIf { it.on } ?: return null
        return Scene(c, composers.getOrPut(x) { Composer(first).also { it.keep = 2 } }, x.s.mediaTime(t), (1e6 / x.t.rate.fps).toLong(), t, x.ownFrom, x.ownTo, x.shape, shelf::motion) }

    private fun picture(x: Sheet, t: Long): Picture {
        val s = x.s; val m = x.m; val (wide, high) = x.shape
        val cube = { name: String -> shelf.cube(name) ?: throw IOException("The LUT \"$name\" is missing.") }
        if (s.made) {
            val r = made.getOrPut(x, ::engine)
            s.paint?.let { r.load(it, wide, high) }
            return Picture(r, x.recipe(t, shelf::motion, s.mediaTime(t), kind, cube), 0, wide, high, s.fill, s.value(Prop.OPACITY, t), s.blend, pose = s.posed(t), adjusts = s.adjusted, inside = if (s.line == null) null else x.inside.seen(t).map { picture(it, t) },
                letters = x.title?.let { w -> texts.getOrPut(x) { Letters(x.canvas, w, x.ownFrom, x.ownTo) } }, us = t, turning = x.turning(t), scene = scene(x, t), row = x.row)
        }
        // At full size every picture between passes takes a lot of memory, and none is needed for the next frame.
        val reel = reels.getOrPut(s.id) { Run(shelf, s, m, engine()) }
        reel.show(t)
        return Picture(reel.r, x.recipe(t, shelf::motion, reel.shown, kind, cube), m.info!!.rotation, wide, high, s.fill, s.value(Prop.OPACITY, t), s.blend, warp = steady.getOrPut(s.id) { java.util.Optional.ofNullable(shelf.steadied(s, m)) }.orElse(null)?.at(reel.shown), pose = s.posed(t), us = t, turning = x.turning(t), scene = scene(x, t), row = x.row, of = m.id to reel.shown)
    }
    private val Segment.adjusted get() = media == Made.ADJUST

    /** Draws the moment at [t] once [bind] has set where to. Times only go forwards. */
    fun draw(t: Long, dither: Float, toSurface: Boolean, bind: () -> Unit) {
        reels.values.filter { it.s.endUs <= t }.forEach { it.close(); spare += it.r; reels.remove(it.s.id) }
        composers.keys.filter { it.s.endUs <= t }.forEach { composers.remove(it)!!.release() }
        made.keys.filter { it.s.endUs <= t }.forEach { spare += made.remove(it)!!; texts.remove(it) }
        val l = sheets.seen(t)
        if (stamped) l.lastOrNull { it.s.id == STAMP }?.let { x ->
            val now = stamp(t, l)
            if (now != written || x !in texts) { written = now; texts[x] = Letters(x.canvas, Title(listOf(Words("1", now, Style(size = .032f, backing = Backing.BLOCK, backShow = .55f), y = if (order.top) .05f else .95f))), x.ownFrom, x.ownTo) }
        }
        val pictures = l.map { picture(it, t) }
        bind()
        mixer.draw(pictures, line.width to line.height, frame(), dither, toSurface)
    }
    /** Where the timeline's frame lies in the file's. In another shape it sticks out, or leaves bars. */
    private fun frame(): Box {
        val a = w / line.width.toFloat(); val b = h / line.height.toFloat(); if (kotlin.math.abs(a / b - 1) < .003f) return Box(0f, 0f, w.toFloat(), h.toFloat())
        val k = if (order.fill) maxOf(a, b) else minOf(a, b); return Box((w - line.width * k) / 2, (h - line.height * k) / 2, line.width * k, line.height * k)
    }

    override fun close() { reels.values.forEach { it.close() }; reels.clear() }
    private companion object { const val STAMP = "*stamp" }
}

/** Hours, minutes, seconds and frames. */
fun frameTime(us: Long, r: Rate): String { val n = r.frame(us); val whole = Math.round(r.fps); val s = n / whole; return "%02d:%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60, n % whole) }

// ---- Files ----

/** Takes finished pictures and makes them into a file. */
private interface Maker : Closeable {
    /** Anything to tell about what this phone could not do. */
    val less: String get() = ""
    fun frame(n: Long, us: Long, draw: (Boolean, () -> Unit) -> Unit)
    fun finish()
}

private class ChipMaker(fd: java.io.FileDescriptor, private val w: Int, private val h: Int, rate: Rate, bits: Long, audio: Aac?, kind: Master, peak: Int, format: Format, deep: Boolean) : Maker {
    private val v = VideoWriter(fd, w, h, rate.fps, bits.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), 1f, audio, kind, peak, format, deep)
    private val gl = try { GlContext(v.surface, v.tenBit) } catch (e: Throwable) { v.close(); throw e }
    override val less = if (deep && !v.tenBit) " (8-bit: this phone's encoder refused 10-bit)" else ""
    override fun frame(n: Long, us: Long, draw: (Boolean, () -> Unit) -> Unit) { draw(true) { gl.bind(w, h) }; v.check(); gl.present(us) }
    override fun finish() = v.finish()
    override fun close() { gl.close(); v.close() }
}

/** Draws into memory and lets the processor encode. The sound goes along with the pictures. */
private class DeskMaker(private val w: Int, private val h: Int, private val rate: Rate, private val out: FfmpegOut, private val sound: Mixdown?) : Maker {
    private val gl = GlContext(null, false)
    private val target = Target(w, h, GLES30.GL_RGB10_A2)
    private val pixels = BytePointer(w * h * 4L)
    private val buffer: ByteBuffer = pixels.asByteBuffer()
    private var heard = 0L
    private fun listen(untilUs: Long) { while (sound != null && heard * 1_000_000 / FfmpegAudio.RATE < untilUs) if (!sound.next { b, n -> out.sound(b, n); heard += n }) break }
    override fun frame(n: Long, us: Long, draw: (Boolean, () -> Unit) -> Unit) {
        draw(false) { target.bind() }; target.bind()
        buffer.rewind(); GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_INT_2_10_10_10_REV, buffer)
        listen(us + 500_000); out.picture(pixels)
    }
    override fun finish() { listen(Long.MAX_VALUE); out.finish() }
    override fun close() { gl.close(); pixels.deallocate(); sound?.close(); out.close() }
}

/** Every frame as a picture of its own, made on several cores. */
private class SeriesMaker(private val w: Int, private val h: Int, format: Format, kind: Master, peak: Int, private val save: (Long, ByteArray) -> Unit) : Maker {
    private val gl = GlContext(null, false)
    private val target = Target(w, h, GLES30.GL_RGBA16F)
    private class Desk(val p: Pictures, val b: BytePointer)
    private val desks = java.util.concurrent.ArrayBlockingQueue<Desk>(3).also { q -> repeat(3) { q += Desk(Pictures(format, w, h, kind, peak), BytePointer(w * h * 8L)) } }
    private val hands = java.util.concurrent.Executors.newFixedThreadPool(3)
    @Volatile private var failure: Throwable? = null
    private val half = FloatArray(65536) { android.util.Half.toFloat(it.toShort()) }
    override fun frame(n: Long, us: Long, draw: (Boolean, () -> Unit) -> Unit) {
        failure?.let { throw IOException("Saving the pictures failed: ${it.message}", it) }
        draw(false) { target.bind() }; target.bind()
        val d = desks.take(); GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, d.b.asByteBuffer())
        hands.execute {
            try {
                val s = d.b.asByteBuffer().order(ByteOrder.nativeOrder()).asShortBuffer(); val r = ShortArray(w * 4)
                save(n, d.p.make { y, row -> s.position(y * w * 4); s.get(r); for (i in r.indices) row[i] = half[r[i].toInt() and 0xffff] })
            } catch (e: Throwable) { failure = e } finally { desks += d }
        }
    }
    override fun finish() { hands.shutdown(); hands.awaitTermination(10, java.util.concurrent.TimeUnit.MINUTES); failure?.let { throw IOException("Saving the pictures failed: ${it.message}", it) } }
    override fun close() { hands.shutdownNow(); hands.awaitTermination(1, java.util.concurrent.TimeUnit.MINUTES); gl.close(); desks.forEach { it.p.close(); it.b.deallocate() } }
}

/** Slows down before the phone does it by itself, and waits when it gets too hot. */
private class Cool(c: Context) {
    private val power = c.getSystemService(PowerManager::class.java); private var next = 0L; private var pause = 0L
    @Volatile var slow = false
        private set
    fun rest(check: () -> Unit) {
        val now = android.os.SystemClock.elapsedRealtime()
        // Asked more than about once in ten seconds, Android gives no answer.
        if (now >= next) { next = now + 11_000; val heat = power.getThermalHeadroom(20); pause = when { heat.isNaN() || heat < .95f -> 0; heat < 1f -> 20; heat < 1.05f -> 80; else -> 250 }; slow = pause > 0 }
        if (pause > 0) Thread.sleep(pause)
        while (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) { slow = true; check(); Thread.sleep(1000) }
    }
}

/** Whether a chip of this phone encodes AV1 in a size. */
fun chipMakesAv1(w: Int, h: Int, deep: Boolean) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { i ->
    i.isEncoder && i.isHardwareAccelerated && i.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AV1, true) } && i.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AV1).let { k ->
        k.videoCapabilities?.isSizeSupported(w, h) == true && (!deep || k.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 }) } }

/** Where finished files go, by what they are. */
private fun Format.store(): Triple<Uri, String, String> = when {
    series -> Triple(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_DOWNLOADS + "/Frame", if (this == Format.PNG) "image/png" else if (this == Format.TIFF) "image/tiff" else "application/octet-stream")
    video -> Triple(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_MOVIES + "/Frame", if (this == Format.PRORES) "video/quicktime" else "video/mp4")
    else -> Triple(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_MUSIC + "/Frame", if (this == Format.WAV) "audio/x-wav" else if (this == Format.FLAC) "audio/flac" else "audio/mp4")
}

/** Makes everything that one order asks for. What went wrong or right stands in the task afterwards. */
internal fun deliver(c: Context, project: Project, k: Task, progress: (Float) -> Unit) {
    val began = android.os.SystemClock.elapsedRealtime(); val done = ArrayList<String>()
    k.state = Task.State.RUNNING; k.says = ""; project.orders.changed()
    try {
        val o = k.order
        val whole = k.doc ?: project.document.let { d -> if (d.timelines.none { it.id == k.timeline }) throw IOException("The timeline is gone.") else d.copy(open = k.timeline) }
        val d = if (o.burn) whole else whole.withTimeline(whole.timeline.copy(lanes = whole.timeline.lanes.filter { it.caps == null }))
        val t = d.timeline
        if (t.endUs == 0L) throw IOException("The timeline is empty.")
        if (o.format.picture && t.width == 0) throw IOException("There is no picture on the timeline.")
        val parts = o.parts(d); if (parts.isEmpty()) throw IOException("There are no clips on the lowest picture track.")
        val all = parts.sumOf { it.third - it.second }.toFloat(); var before = 0L
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        val cool = Cool(c); var tell = ""
        for ((n, a, b) in parts) {
            val r = one(c, project, d, o, n.replace(Regex("[\\\\/:*?\"<>|]"), "_"), stamp, a, b, done, cool) { p -> progress(((before + (b - a) * p) / all).coerceIn(0f, 1f)); k.cooling = cool.slow }
            if (r.isNotEmpty() && r !in tell) tell += r
            before += b - a
        }
        val took = (android.os.SystemClock.elapsedRealtime() - began) / 1000
        val beside = if (!o.asFile || !o.format.video) "" else whole.timeline.let { x -> x.lanes.filter { it.caps != null && it.on && it.items.isNotEmpty() }.joinToString("") { l ->
            val name = "${x.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")}_$stamp" + (if (x.lanes.count { it.caps != null } > 1) " " + x.nameOf(l) else "") + ".srt"; val (a, b) = o.span(x)
            "\nSubtitles: Download/Frame/" + Subtitles.save(c, name, Subtitles.srt(Subtitles.of(x, l).filter { it.cue.toMs * 1000 > a && it.cue.fromMs * 1000 < b }.map { it.copy(cue = app.frame.Cue(maxOf(0, it.cue.fromMs - a / 1000), it.cue.toMs - a / 1000)) })) } }
        k.files = done.toList(); k.state = Task.State.DONE
        k.says = (if (parts.size > 1) "${parts.size} files in " else "Saved to ") + "${o.format.store().second} in ${took / 60}:${"%02d".format(took % 60)}" + tell + beside
        Jobs.message = "${k.name} is finished.\n\n${k.says}"; Jobs.finished = k
    } catch (e: CancellationException) { k.state = Task.State.STOPPED; k.files = done.toList(); throw e }
    catch (e: Throwable) {
        k.state = Task.State.FAILED; k.files = done.toList(); k.says = if (e is OutOfMemoryError) "The phone ran out of memory." else e.message ?: e.javaClass.simpleName
        Jobs.message = "${k.name} could not be made: ${k.says}"; throw e
    } finally { project.orders.changed() }
}

/** One file, or the folder with the pictures of one. Adds where they are to [done] and returns what else there is to say. */
private fun one(c: Context, project: Project, d: Document, o: Order, name: String, stamp: String, from: Long, to: Long, done: MutableList<String>, cool: Cool, progress: (Float) -> Unit): String {
    val t = d.timeline; val f = o.format; val kind = o.kind(t); val (w, h) = if (f.picture) o.size(t) else 0 to 0; val rate = o.rate(t)
    val base = name + (if (kind.hdr) "_${kind.short}" else "") + "_$stamp"
    val (store, folder, mime) = f.store(); val r = c.contentResolver; val made = ArrayList<Uri>()
    fun file(n: String, dir: String): Uri = r.insert(store, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, n); put(MediaStore.MediaColumns.MIME_TYPE, mime); put(MediaStore.MediaColumns.RELATIVE_PATH, dir); put(MediaStore.MediaColumns.IS_PENDING, 1) })
        ?.also { synchronized(made) { made += it } } ?: throw IOException("Android refused to create the file.")
    fun ready(u: Uri) { r.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) }
    var loud: app.frame.sound.Loudness? = null; var less = ""
    try {
        progress(0f)
        val (_, sounds, channels) = project.playables(c, d, t)
        val heard = f.sound && sounds.any { it.volume > 0 && it.endUs > from && it.startUs < to }
        fun mix() = Mixdown(sounds, from, to, true, channels)
        if (!f.picture) {
            val u = file("$base.${f.ext}", folder)
            r.openFileDescriptor(u, "rw")!!.use { fd ->
                mix().use { m ->
                    var at = 0L; fun all(put: (FloatArray, Int) -> Unit) { while (m.next { b, n -> put(b, n); at += n }) progress((at * 1e6f / FfmpegAudio.RATE / (to - from)).coerceAtMost(1f)) }
                    if (f == Format.WAV) Wav(fd.fileDescriptor, 2, 24).use { x -> all(x::write) }
                    else FfmpegOut(fd.fd, if (f == Format.FLAC) "flac" else "ipod", null, Sounding(f.codec, if (f == Format.AAC) (if (o.mbps > 0) o.mbps * 1000L else 320_000L) else 0)).use { x -> all(x::sound); x.finish() }
                    loud = m.loudness
                }
            }
            ready(u); done += u.toString()
        } else {
            val chip = f == Format.H265 || f == Format.H264 || f == Format.AV1 && chipMakesAv1(w, h, o.deep)
            fun make(maker: Maker) = maker.use { m ->
                Drawing(Pool(c, project), d, o, w, h).use { x ->
                    var n = 0L; val same = rate == t.rate; val first = t.rate.frame(from)
                    while (true) {
                        val at = if (same) t.rate.us(first + n) else from + rate.us(n); if (at >= to) break
                        cool.rest { progress(((at - from).toFloat() / (to - from))) }
                        m.frame(n, rate.us(n)) { surface, bind -> x.draw(at, if (f.series) 0f else 1f / 1023, surface, bind) }
                        progress((at - from).toFloat() / (to - from)); n++
                    }
                }
                m.finish(); less = m.less
            }
            if (f.series) {
                val dir = "$folder/$base"
                make(SeriesMaker(w, h, f, kind, t.color.peak) { n, b -> val u = file("${name}_%06d.${f.ext}".format(n), dir); r.openOutputStream(u, "w")!!.use { it.write(b) }; ready(u); if (n == 0L) synchronized(done) { done += u.toString() } })
                less += " as ${base}"
            } else {
                val u = file("$base.${f.ext}", folder)
                val audio = if (heard && chip) AacEncoder.encode { push -> loud = timelineSound(sounds, from, to, true, channels) { push(it); progress(0f); true } } else null
                r.openFileDescriptor(u, "rw")!!.use { fd ->
                    if (chip) make(ChipMaker(fd.fileDescriptor, w, h, rate, o.bits(w, h, rate.fps), audio, kind, t.color.peak, f, o.deep || kind.hdr))
                    else {
                        val moving = if (f == Format.PRORES) Moving(f.codec, w, h, rate, AV_PIX_FMT_YUV422P10LE, kind, profile = o.prores, options = mapOf("vendor" to "fram"))
                            else Moving(f.codec, w, h, rate, AV_PIX_FMT_YUV420P10LE, kind, o.bits(w, h, rate.fps), options = av1(w, h, android.app.ActivityManager.MemoryInfo().also { c.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.availMem))
                        val m = if (heard) mix() else null
                        make(DeskMaker(w, h, rate, FfmpegOut(fd.fd, if (f == Format.PRORES) "mov" else "mp4", moving, if (heard) Sounding(if (f == Format.PRORES) "pcm_s24le" else "aac", if (f == Format.PRORES) 0 else 320_000) else null), m))
                        loud = m?.loudness
                    }
                }
                ready(u); done += u.toString()
            }
        }
    } catch (e: Throwable) { synchronized(made) { made.forEach { runCatching { r.delete(it, null, null) } }; done.removeAll(made.map { it.toString() }.toSet()) }; throw e }
    return less + (loud?.let { "\nLoudness: ${it.says}" } ?: "")
}
