package app.frame.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.opengl.GLES30
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import app.frame.Media
import app.frame.Project
import app.frame.SoundLink
import app.frame.newId
import app.frame.R
import app.frame.Segment
import app.frame.starts
import app.frame.color.Grade
import app.frame.color.Look
import app.frame.color.YuvToCode
import app.frame.gl.GlContext
import app.frame.gl.Renderer
import app.frame.gl.Target
import app.frame.ui.MainActivity
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

/** [media] is empty for work on the whole timeline. */
sealed class Job(val media: String) {
    @Volatile var progress = 0f
    @Volatile var cancelled = false
}
/** Finds out what a new file is: format, camera, first picture. */
class Read(media: String) : Job(media)
/** Makes a proxy whose shorter side is [side], or the clip's own size when it is 0. */
class Prepare(media: String, val side: Int = 1080) : Job(media)
/** Collects small frames from all through a clip, to scrub over its thumbnail. */
class Strip(media: String) : Job(media)
/** Finds the recording in the pool that belongs to each clip. */
class Sync(val clips: List<String>) : Job("")
class AddFolder(val tree: String) : Job("")
class CopyCard(val from: String, val to: String) : Job("")
/** [side] is the shorter side of the finished video. */
class Export(val side: Int) : Job("")

/** Slow work, one job at a time, that carries on when the app is in the background. */
object Jobs {
    private val waiting = ArrayList<Job>()
    @Volatile var current: Job? = null
        internal set
    /** Called on a background thread whenever progress moves. */
    @Volatile var onChange: () -> Unit = {}
    /** The last export's result, shown once. */
    @Volatile var message: String? = null

    /** The service is at work or about to be, so new jobs only have to join the queue. */
    private var running = false

    fun add(c: Context, vararg j: Job) {
        if (j.isEmpty()) return
        synchronized(waiting) { waiting += j }
        start(c)
        onChange()
    }

    /** Android does not let an app start work from the background. Then the queue waits until Frame is open again. */
    fun start(c: Context) {
        if (synchronized(waiting) { (waiting.isEmpty() || running).also { if (!it) running = true } }) return
        try { c.startForegroundService(Intent(c, JobService::class.java)) } catch (e: IllegalStateException) { synchronized(waiting) { running = false } }
    }

    /** New files are looked at first, because everything else waits for that, and scrubbing frames come last. */
    internal fun next(): Job? = synchronized(waiting) {
        val j = waiting.firstOrNull { it is Read } ?: waiting.firstOrNull { it !is Strip } ?: waiting.firstOrNull()
        if (j == null) running = false else waiting -= j
        j.also { current = it }
    }

    fun cancel(match: (Job) -> Boolean) {
        synchronized(waiting) { waiting.removeAll(match) }
        current?.let { if (match(it)) it.cancelled = true }
        onChange()
    }

    fun all() = synchronized(waiting) { listOfNotNull(current) + waiting }
    fun of(media: String) = all().filter { it.media == media }

    /** Clips whose scrubbing frames exist or cannot be made. */
    private val stripped = java.util.Collections.synchronizedSet(HashSet<String>())
    internal fun stripDone(id: String) { stripped += id }

    /** Known clips whose proxy could not be made, so that it is not tried over and over. */
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())
    internal fun failed(id: String) { failed += id }
    /** Its file was found again. */
    fun retry(id: String) { failed -= id; stripped -= id }

    /** Starts whatever the project's clips still need. Proxies are made on their own only for clips on the timeline. */
    @Synchronized fun tidy(c: Context, p: Project) {
        val d = p.document
        val used = d.used()
        val busy = all().groupBy { it.media }
        fun has(id: String, f: (Job) -> Boolean) = busy[id]?.any(f) == true
        val l = ArrayList<Job>()
        for (m in d.media) {
            if (m.error != null) continue
            if (m.info == null || (m.notes == null && m.id !in failed)) { if (!has(m.id) { it is Read }) l += Read(m.id); continue }
            if (!m.ready && m.id in used && m.id !in failed && !has(m.id) { it is Prepare }) l += Prepare(m.id, m.proxySide)
            if (!m.soundOnly && m.id !in stripped && !has(m.id) { it is Strip }) if (p.stripFile(m.id).exists()) stripped += m.id else l += Strip(m.id)
        }
        add(c, *l.toTypedArray())
    }
}

class JobService : Service() {
    private var worker: Thread? = null
    private var lastStart = 0
    private val notes by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        notes.createNotificationChannel(NotificationChannel("work", "Proxies and exports", NotificationManager.IMPORTANCE_LOW))
        synchronized(this) {
            lastStart = id
            startForeground(1, note("Working…", 0f), if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            if (worker == null) worker = Thread(::work, "jobs").also { it.start() }
        }
        return START_NOT_STICKY
    }

    /** Android allows this kind of work for a limited time per day, then calls this. */
    override fun onTimeout(startId: Int, type: Int) {
        Jobs.cancel { true }
        Jobs.message = "Android stopped the background work after its daily limit. Keep Frame open and try again."
        stopSelf()
    }

    private fun note(text: String, p: Float): Notification = Notification.Builder(this, "work").setSmallIcon(R.drawable.ic_mark)
        .setContentTitle(text).setProgress(100, (p * 100).toInt(), p == 0f).setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
        .build()

    private fun work() {
        val project = Project.get(this)
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "frame:jobs")
        while (true) {
            Jobs.tidy(this, project)
            val j = synchronized(this) {
                Jobs.next().also { if (it == null) { worker = null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(lastStart) } }
            } ?: break
            val clip = project[j.media]
            if (j.media.isNotEmpty() && clip == null) { Jobs.current = null; continue } // removed meanwhile
            var shown = -1
            val progress = { p: Float ->
                j.progress = p
                if ((p * 100).toInt() != shown) {
                    shown = (p * 100).toInt()
                    notes.notify(1, note(when (j) {
                        is Export -> "Exporting"
                        is CopyCard -> "Copying the card"
                        is AddFolder -> "Looking through the folder"
                        is Sync -> "Matching sound"
                        else -> "Preparing ${clip?.name}"
                    }, p))
                    Jobs.onChange()
                }
                if (j.cancelled) throw CancellationException()
            }
            lock.acquire(6 * 60 * 60 * 1000L)
            try {
                when (j) {
                    is Read -> look(this, project, clip!!)
                    is Prepare -> prepare(this, project, clip!!, j.side, progress)
                    is Strip -> try { strip(this, project, clip!!, progress) } catch (e: IOException) { } finally { if (!j.cancelled) Jobs.stripDone(j.media) }
                    is Sync -> Jobs.message = sync(this, project, j.clips, progress)
                    is AddFolder -> Jobs.message = addFolder(this, project, Uri.parse(j.tree))
                    is CopyCard -> Jobs.message = copy(this, Uri.parse(j.from), Uri.parse(j.to), progress)
                    is Export -> Jobs.message = export(this, project, j.side, progress)
                }
            } catch (e: CancellationException) {
                if (j is Export) Jobs.message = "Export cancelled."
                if (j is CopyCard) Jobs.message = "Copying stopped. The copy is not complete, so do not erase the card."
            } catch (e: Throwable) {
                android.util.Log.e("Frame", "job failed", e)
                val why = if (e is OutOfMemoryError) "The phone ran out of memory." else e.message ?: e.javaClass.simpleName
                when (j) {
                    // A new file that cannot be read goes again. A clip that was fine before stays: its card may just be out.
                    is Read -> { project.amendMedia(clip!!.id) { if (it.info == null) it.copy(error = why) else it }; Jobs.failed(j.media) }
                    is Prepare -> { Jobs.failed(j.media); Jobs.message = listOfNotNull(Jobs.message, "${clip!!.name}: $why").joinToString("\n\n") }
                    is Export -> Jobs.message = "Export failed: $why"
                    is CopyCard -> Jobs.message = "Copying the card failed: $why\n\nDo not erase the card."
                    is Strip -> {}
                    else -> Jobs.message = why
                }
            } finally {
                lock.release()
                Jobs.current = null
                Jobs.onChange()
            }
        }
    }
}

private fun open(c: Context, uri: String): ParcelFileDescriptor = try {
    c.contentResolver.openFileDescriptor(Uri.parse(uri), "r") ?: throw IOException("empty")
} catch (e: Exception) {
    throw IOException("The original clip cannot be opened. It may have been moved or deleted.", e)
}

/** FFmpeg moves the shared read position, so every reader gets its own descriptor. */
private fun <T> reading(c: Context, m: Media, f: (FfmpegSource) -> T): T = open(c, m.uri).use { fd -> FfmpegSource("", fd.fd).use(f) }

fun cameraYuv(i: VideoInfo) = YuvToCode(i.fullRange, i.bt2020, i.depth, expand = false)
val PROXY_YUV = YuvToCode(fullRange = false, bt2020 = false, depth = 10, expand = true)

private fun even(v: Double) = Math.round(v / 2).toInt() * 2

/** A light copy that keeps the camera's code values, at the original frame times. */
private fun makeProxy(src: FfmpegSource, side: Int, out: java.io.FileDescriptor, progress: (Float) -> Unit) {
    val i = src.info
    val k = if (side == 0) 1.0 else minOf(1.0, side.toDouble() / minOf(i.width, i.height))
    val h = even(i.height * k)
    val w = even(i.width * k)
    // Short gaps between keyframes keep scrubbing quick.
    VideoWriter(out, w, h, i.fps, if (minOf(w, h) > 1080) 100_000_000 else 30_000_000, .25f, null).use { v ->
        GlContext(v.surface, v.tenBit).use { gl ->
            val r = Renderer()
            val yuv = cameraYuv(i)
            var n = 0
            var last = -1L
            while (true) {
                val f = src.next() ?: break
                // The encoder needs strictly rising times.
                val t = maxOf(f.timeUs, last + 1).also { last = it }
                r.load(f, yuv)
                n++
                gl.bind(w, h)
                r.copy()
                v.check()
                gl.present(t)
                progress(if (i.durationUs > 0) (t.toFloat() / i.durationUs).coerceIn(0f, 1f) else 0f)
            }
            if (n == 0) throw IOException("No frames could be read from this clip.")
            v.finish()
        }
    }
}

/** The loaded frame as a small picture with the normal look. */
private fun small(r: Renderer, m: Media, side: Int): Bitmap {
    val i = m.info!!
    val turned = i.rotation % 180 != 0
    val k = side.toDouble() / maxOf(i.width, i.height)
    val w = even((if (turned) i.height else i.width) * k)
    val h = even((if (turned) i.width else i.height) * k)
    val t = Target(w, h, GLES30.GL_RGBA8)
    t.bind()
    r.grade(Grade(), m.footage, null, 0f, toSurface = false, rotation = i.rotation)
    val b = ByteBuffer.allocateDirect(w * h * 4)
    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
    GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
    t.release()
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) }
}

private fun Bitmap.save(to: File) = to.outputStream().use { compress(Bitmap.CompressFormat.JPEG, 85, it) }

/** The camera's own notes, which Sony stores as XML near the end of the file. */
private fun cameraNotes(c: Context, uri: String): String = open(c, uri).use { fd ->
    java.io.FileInputStream(fd.fileDescriptor).channel.let { ch ->
        val n = minOf(ch.size(), 4L shl 20)
        val b = ByteBuffer.allocate(n.toInt())
        ch.position(ch.size() - n)
        while (b.hasRemaining() && ch.read(b) > 0) Unit
        String(b.array(), Charsets.ISO_8859_1)
    }
}

private fun look(c: Context, project: Project, m: Media) {
    if (m.soundOnly) {
        val (length, format) = open(c, m.uri).use { fd -> FfmpegAudio("", fd.fd).use { it.durationUs to it.format } }
        project.amendMedia(m.id) { it.copy(info = VideoInfo(0, 0, 25.0, length, format, 0, "", false, false, 0, true), notes = emptyMap(), ready = true, error = null) }
        return
    }
    val xml = runCatching { cameraNotes(c, m.uri) }.getOrDefault("")
    reading(c, m) { s ->
        val fresh = m.info == null
        val log = if (fresh) s.guessLog(xml) else m.log
        val direct = open(c, m.uri).use { Player.canPlayDirectly(it.fileDescriptor, s.info) }
        val notes = s.notes(xml)
        if (fresh || !project.thumbFile(m.id).exists()) GlContext(null, false).use {
            val r = Renderer()
            r.load(s.next() ?: throw IOException("No frames could be read from this clip."), cameraYuv(s.info))
            small(r, m.copy(info = s.info, log = log), 320).save(project.thumbFile(m.id))
        }
        // A clip that was already described keeps whatever recording type the person chose.
        project.amendMedia(m.id) { if (fresh) it.copy(info = s.info, log = log, notes = notes, ready = direct, error = null) else it.copy(notes = notes) }
    }
}

private fun prepare(c: Context, project: Project, m: Media, side: Int, progress: (Float) -> Unit) = reading(c, m) { s ->
    val part = File(project.proxyFile(m.id).path + ".part")
    try {
        java.io.RandomAccessFile(part, "rw").use { f ->
            f.setLength(0)
            makeProxy(s, side, f.fd, progress)
        }
        if (!part.renameTo(project.proxyFile(m.id))) throw IOException("Could not save the proxy.")
    } finally {
        part.delete()
    }
    project.amendMedia(m.id) { it.copy(proxy = true, proxySide = side, ready = true) }
}

const val STRIP = 10

private fun strip(c: Context, project: Project, m: Media, progress: (Float) -> Unit) = reading(c, m) { s ->
    GlContext(null, false).use {
        val r = Renderer()
        var all: Bitmap? = null
        for (k in 0 until STRIP) {
            progress(k / STRIP.toFloat())
            r.load(s.keyframe(s.info.durationUs * k / STRIP) ?: continue, cameraYuv(s.info))
            val b = small(r, m, 240)
            val into = all ?: Bitmap.createBitmap(b.width * STRIP, b.height, Bitmap.Config.ARGB_8888).also { all = it }
            // Later frames stand in for any that cannot be read.
            android.graphics.Canvas(into).run { for (n in k until STRIP) drawBitmap(b, n * b.width.toFloat(), 0f, null) }
        }
        all?.save(project.stripFile(m.id))
        Unit
    }
}

private fun sync(c: Context, project: Project, clips: List<String>, progress: (Float) -> Unit): String {
    val recordings = project.media.filter { it.soundOnly && it.info != null }
    if (recordings.isEmpty()) return "Import the sound recording first."
    fun envelope(m: Media) = open(c, m.uri).use { fd -> FfmpegAudio("", fd.fd).use { SoundSync.envelope(it) { progress(Jobs.current?.progress ?: 0f) } } }
    val heard = recordings.mapIndexed { i, m -> progress(i * .5f / recordings.size); m to envelope(m) }
    val done = ArrayList<String>(); val not = ArrayList<String>()
    clips.mapNotNull { project[it] }.filter { !it.soundOnly }.forEachIndexed { i, m ->
        progress(.5f + i * .5f / clips.size)
        val best = if (m.info?.hasAudio != true) null else {
            val e = envelope(m)
            heard.mapNotNull { (r, h) -> SoundSync.match(e, h)?.let { r to it } }.filter { it.second.sure }.maxByOrNull { it.second.likeness }
        }
        if (best == null) not += m.name else {
            project.change { d -> d.withMedia(m.id) { it.copy(sound = SoundLink(best.first.id, best.second.offsetUs)) } }
            done += "${m.name} with ${best.first.name}"
        }
    }
    return listOfNotNull(
        if (done.isEmpty()) null else "Matched ${done.joinToString("\n")}\n\nThe clip now plays and exports with the recording's sound.",
        if (not.isEmpty()) null else "No clear match for ${not.joinToString(", ")}. The clip needs its own sound of the same moment, even if it is poor.",
    ).joinToString("\n\n")
}

private fun addFolder(c: Context, project: Project, tree: Uri): String? {
    val files = walk(c, tree)
    val found = footage(files)
    if (found.isEmpty()) return "There are no clips in this folder."
    val root = android.provider.DocumentsContract.getTreeDocumentId(tree)
    val known = project.media.map { it.uri }.toSet()
    val fresh = found.filter { it.first.uri !in known }
    val name = root.substringAfterLast('/').substringAfterLast(':').ifEmpty { "Card" }
    // Missing clips that turn up here again are pointed to their new place instead of being added twice.
    val lost = project.media.filter { m -> runCatching { open(c, m.uri).close() }.isFailure }
    val back = lost.mapNotNull { m -> fresh.firstOrNull { it.first.name == m.name && it.second == m.soundOnly }?.let { m.id to it.first } }.toMap()
    val taken = back.values.map { it.uri }.toSet()
    val add = fresh.filter { it.first.uri !in taken }
    back.keys.forEach(Jobs::retry)
    if (fresh.isEmpty()) return "Everything in this folder is in the project already."
    project.change { d ->
        val bin = d.bins.firstOrNull { it.filter == null && it.name == name } ?: app.frame.Bin(newId(), name)
        d.copy(bins = if (add.isEmpty() || bin in d.bins) d.bins else d.bins + bin,
            media = d.media.map { m -> back[m.id]?.let { m.copy(uri = it.uri) } ?: m } + add.map { (f, sound) -> Media(newId(), f.uri, f.name, soundOnly = sound, bin = bin.id) })
    }
    return if (back.isEmpty()) null else "Found ${back.size} missing ${if (back.size == 1) "clip" else "clips"} again" + if (add.isEmpty()) "." else " and added ${add.size} new."
}

private fun copy(c: Context, from: Uri, to: Uri, progress: (Float) -> Unit): String {
    val files = walk(c, from)
    if (files.isEmpty()) return "This folder is empty, so nothing was copied."
    val name = "Card " + java.text.SimpleDateFormat("yyyy-MM-dd HHmm", java.util.Locale.ROOT).format(java.util.Date())
    val r = copyCard(files, TreeShelf(c, to, name), progress)
    return if (r.safe) "Copied ${r.files} files (${"%.1f".format(r.bytes / 1e9)} GB) to \"$name\". Every copy was read back and matches the card."
    else "Do not erase the card. ${r.wrong.size} of ${r.files} files did not copy correctly:\n\n${r.wrong.take(12).joinToString("\n")}"
}

/** The picture size of the finished video before scaling: that of the first clip, as it is meant to be seen. */
fun canvas(i: VideoInfo) = if (i.rotation % 180 != 0) i.height to i.width else i.width to i.height

/** Draws the whole edit, reading every frame from the original files. Returns false if the result is only 8-bit. */
private fun renderTimeline(c: Context, project: Project, segments: List<Segment>, w: Int, h: Int, fps: Double, out: java.io.FileDescriptor, bitrate: Int, audio: Aac?, progress: (Float) -> Unit): Boolean {
    val total = segments.sumOf { it.lengthUs }.coerceAtLeast(1)
    val starts = segments.starts()
    fun time(n: Long) = Math.round(n * 1e6 / fps)
    VideoWriter(out, w, h, fps, bitrate, 1f, audio).use { v ->
        GlContext(v.surface, v.tenBit).use { gl ->
            val r = Renderer()
            var n = 0L
            segments.forEachIndexed { k, s ->
                val m = project.of(s) ?: throw IOException("A clip is missing from the project.")
                val nodes = s.nodes.map { it.grade }
                val g = nodes.last()
                val cube = if (g.look == Look.LUT) project.cube(g.lut) ?: throw IOException("The LUT \"${g.lut}\" is missing.") else null
                val end = starts[k] + s.lengthUs
                if (time(n) < end) reading(c, m) { src ->
                    val i = src.info
                    val yuv = cameraYuv(i)
                    val half = (500_000 / i.fps).toLong()
                    val (iw, ih) = canvas(m.info ?: i)
                    val z = minOf(w.toDouble() / iw, h.toDouble() / ih)
                    val pw = Math.round(iw * z).toInt(); val ph = Math.round(ih * z).toInt()
                    src.seek(s.inUs)
                    var f = src.next() ?: throw IOException("${m.name} could not be read at the cut.")
                    r.load(f, yuv)
                    var more: Planes? = src.next()
                    // Whichever source frame is nearest to each output time; the same frame again if the clip runs slower.
                    while (time(n) < end) {
                        val t = s.inUs + time(n) - starts[k]
                        while (more != null && more.timeUs <= t + half) { f = more; r.load(f, yuv); more = src.next() }
                        gl.bind(w, h)
                        if (pw != w || ph != h) {
                            GLES30.glClearColor(0f, 0f, 0f, 1f)
                            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                            GLES30.glViewport((w - pw) / 2, (h - ph) / 2, pw, ph)
                        }
                        r.grade(nodes, m.footage, cube, 1f / 1023, rotation = m.info?.rotation ?: i.rotation)
                        v.check()
                        gl.present(time(n))
                        progress((time(n).toFloat() / total).coerceIn(0f, 1f))
                        n++
                    }
                }
            }
            v.finish()
        }
        return v.tenBit
    }
}

private fun export(c: Context, project: Project, side: Int, progress: (Float) -> Unit): String {
    val segments = project.segments.filter { it.lengthUs > 0 }
    val firstMedia = project.of(segments.firstOrNull()) ?: throw IOException("The timeline is empty.")
    val info = firstMedia.info!!
    val (cw, ch) = canvas(info)
    val k = minOf(1.0, side.toDouble() / minOf(cw, ch))
    val w = even(cw * k); val h = even(ch * k)
    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
    val name = firstMedia.name.substringBeforeLast('.') + "_graded_$stamp.mp4"
    val store = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val uri = c.contentResolver.insert(store, ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, name)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Frame")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }) ?: throw IOException("Android refused to create the file.")
    try {
        val began = android.os.SystemClock.elapsedRealtime()
        progress(0f)
        val items = project.playables(c)
        if (items.size != segments.size) throw IOException("Some clips are still being prepared.")
        val audio = if (items.any { it.sound != null && it.volume > 0 }) AacEncoder.encode { push -> timelineSound(items, 0) { push(it); progress(0f); true } } else null
        val bitrate = ((if (minOf(w, h) > 1080) 100e6 else 40e6) * (info.fps / 30).coerceAtLeast(1.0)).toInt()
        val ten = c.contentResolver.openFileDescriptor(uri, "rw")!!.use { renderTimeline(c, project, segments, w, h, info.fps, it.fileDescriptor, bitrate, audio, progress) }
        c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        val took = (android.os.SystemClock.elapsedRealtime() - began) / 1000
        return "Saved to Movies/Frame as $name in ${took / 60}:${"%02d".format(took % 60)}" + if (ten) "" else " (8-bit: this phone's encoder refused 10-bit)"
    } catch (e: Throwable) {
        c.contentResolver.delete(uri, null, null)
        throw e
    }
}

/** What this phone can do, measured. Settles questions that spec sheets leave open. */
fun phoneCheck(c: Context): String {
    val s = StringBuilder("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.SOC_MODEL}\n")
    s.append("\nColor round trip\n")
    val f = File(c.cacheDir, "check.mp4")
    try {
        // Encode flat patches the way proxies are made, decode them again, and compare the S-Log3 codes.
        val patches = listOf(intArrayOf(420, 420, 420), intArrayOf(95, 95, 95), intArrayOf(800, 300, 300), intArrayOf(300, 700, 300), intArrayOf(300, 300, 700), intArrayOf(598, 598, 598))
        java.io.RandomAccessFile(f, "rw").use { raf ->
            raf.setLength(0)
            VideoWriter(raf.fd, 1920, 1080, 25.0, 30_000_000, .25f, null).use { v ->
                GlContext(v.surface, v.tenBit).use { gl ->
                    s.append("  encoder: ${if (v.tenBit) "10-bit" else "8-bit only"}\n  raw YUV reading: ${GLES30.glGetString(GLES30.GL_EXTENSIONS)?.contains("GL_EXT_YUV_target") == true}\n")
                    for ((n, p) in patches.withIndex()) {
                        gl.bind(1920, 1080)
                        GLES30.glClearColor(p[0] / 1023f, p[1] / 1023f, p[2] / 1023f, 1f)
                        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                        gl.present(n * 40_000L)
                    }
                    v.finish()
                }
            }
        }
        FfmpegSource(f.path).use { src ->
            for (p in patches) {
                val q = src.next() ?: break
                val at = { i: Int -> q.data[i].order(java.nio.ByteOrder.LITTLE_ENDIAN); val y = 540 / (if (i == 0) 1 else q.subY); val x = 960 / (if (i == 0) 1 else q.subX)
                    if (q.depth > 8) q.data[i].getShort(y * q.strides[i] + x * 2).toDouble() / 1023 else (q.data[i].get(y * q.strides[i] + x).toInt() and 255) / 255.0 }
                val m = YuvToCode(src.info.fullRange, false, q.depth, !src.info.fullRange)
                val rgb = m.matrix * DoubleArray(3) { at(it) - m.offset[it] }
                s.append("  ${p.joinToString("/")} came back ${rgb.joinToString("/") { Math.round((it + m.add) * 1023).toString() }}\n")
            }
        }
    } catch (e: Exception) {
        s.append("  failed: ${e.message}\n")
    } finally {
        f.delete()
    }
    for (mime in listOf("video/hevc", "video/avc")) for (i in android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos) {
        if (!i.isHardwareAccelerated || i.isAlias || "low_latency" in i.name || i.name.endsWith(".cq") || i.name.endsWith(".hdr") || mime !in i.supportedTypes) continue
        val profiles = i.getCapabilitiesForType(mime).profileLevels.map { it.profile }.distinct().sorted().joinToString { "0x" + it.toString(16) }
        s.append("\n${if (i.isEncoder) "Encodes" else "Decodes"} ${if (mime == "video/hevc") "H.265" else "H.264"}: ${i.name}\n  profiles $profiles\n")
        if (mime == "video/avc" && !i.isEncoder) s.append("  10-bit 4:2:2 listed: ${if (0x20 in i.getCapabilitiesForType(mime).profileLevels.map { it.profile }) "yes" else "no"}\n")
    }
    return s.toString()
}
