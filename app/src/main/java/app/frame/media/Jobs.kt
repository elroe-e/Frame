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
import app.frame.nameOf
import app.frame.Prop
import app.frame.posed
import app.frame.value
import app.frame.SoundLink
import app.frame.newId
import app.frame.R
import app.frame.Segment
import app.frame.color.Hdr
import app.frame.color.Master
import app.frame.color.Recipe
import app.frame.color.YuvToCode
import app.frame.gl.Compositor
import app.frame.Sheet
import app.frame.adjusts
import app.frame.line
import app.frame.made
import app.frame.seen
import app.frame.sheets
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
class Prepare(media: String, val side: Int = 1080, /** Someone asked for this one. */ val asked: Boolean = false) : Job(media)
/** Collects small frames from all through a clip, to scrub over its thumbnail. */
class Strip(media: String) : Job(media)
/** Finds out how loud a clip's sound is all the way through, to draw it on the timeline. */
class Wave(media: String) : Job(media)
/** Finds the recording in the pool that belongs to each clip. */
class Sync(val clips: List<String>) : Job("")
/** Follows a subject through a part of a clip, for the masks that use it. */
class Follow(media: String, val subject: Int, val fromUs: Long, val toUs: Long) : Job(media)
/** Follows a window from the frame at [us] through a piece, or only [ahead] or [back] from there. [layer] is the window as it is in that frame, and the movement [old] stays for the frames that are not looked at. */
class Trace(media: String, val piece: String, val node: String, val mask: Int, val layer: app.frame.color.Layer, val us: Long, val fromUs: Long, val toUs: Long, val ahead: Boolean, val back: Boolean, val old: Int = 0) : Job(media)
/** Finds out how the camera moved during a piece, to steady it. */
class Survey(media: String, val piece: String, val fromUs: Long, val toUs: Long) : Job(media)
/** Downloads the mask model. */
class Fetch : Job("")
class AddFolder(val tree: String) : Job("")
class CopyCard(val from: String, val to: String) : Job("")
/** [side] is the shorter side of the finished video. */
class Export(val side: Int, val kind: app.frame.color.Master = app.frame.color.Master.SDR, /** Whether subtitles go into the picture, and into a file of their own. */ val burn: Boolean = true, val asFile: Boolean = false) : Job("")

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

    /** New files are looked at first, because everything else waits for that. Proxies take longest, so they come last. */
    internal fun next(): Job? = synchronized(waiting) {
        val j = waiting.firstOrNull { it is Read } ?: waiting.firstOrNull { it is Strip && it.media == urgent } ?: waiting.firstOrNull { it is Wave } ?: waiting.firstOrNull { it !is Strip && it !is Prepare } ?: waiting.firstOrNull { it is Strip } ?: waiting.firstOrNull()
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
    /** The clip someone is trying to scrub over right now. */
    @Volatile var urgent: String? = null
    internal fun stripDone(id: String) { stripped += id }
    /** Clips whose sound was looked through or cannot be. */
    private val waved = java.util.Collections.synchronizedSet(HashSet<String>())
    internal fun waveDone(id: String) { waved += id }

    /** Known clips whose proxy could not be made, so that it is not tried over and over. */
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())
    internal fun failed(id: String) { failed += id }
    /** Its file was found again. */
    fun retry(id: String) { failed -= id; stripped -= id; waved -= id }

    private fun settings(c: Context) = c.applicationContext.getSharedPreferences("jobs", Context.MODE_PRIVATE)
    /** Whether proxies are made for every clip that needs one, without being asked. */
    fun automatic(c: Context) = settings(c).getBoolean("automatic", false)
    /** Someone pressed Stop. Until they ask for proxies again, nothing starts by itself but reading new files. */
    private fun quiet(c: Context) = settings(c).getBoolean("quiet", false)
    fun setAutomatic(c: Context, p: Project, on: Boolean) {
        settings(c).edit().putBoolean("automatic", on).also { if (on) it.putBoolean("quiet", false) }.apply()
        if (on) tidy(c, p) else cancel { it is Prepare && !it.asked }
    }

    /** Makes proxies because someone asked for them. */
    fun make(c: Context, clips: List<Media>, side: Int) {
        settings(c).edit().putBoolean("quiet", false).apply()
        val l = clips.filter { m -> m.info != null && !m.soundOnly && of(m.id).none { it is Prepare && !it.cancelled } }
        l.forEach { failed -= it.id }
        add(c, *l.map { Prepare(it.id, side, true) }.toTypedArray())
    }

    /** Ends all proxy work, now and after Frame is opened again. */
    fun stop(c: Context) {
        settings(c).edit().putBoolean("automatic", false).putBoolean("quiet", true).apply()
        urgent = null
        cancel { it is Prepare || it is Strip }
    }

    /** Frame was swiped away, so nothing new starts until it is opened again. */
    @Volatile var gone = false
    /** Finishes what someone waits for, an export or a card copy, and drops the rest. */
    fun leave() { gone = true; cancel { it is Prepare || it is Strip || it is Read || it is Wave || it is Sync || it is Fetch } }

    /** The clips whose thumbnails are on the screen. Only those get scrubbing frames. */
    @Volatile private var seen: Set<String> = emptySet()
    fun look(ids: Set<String>) { if (ids == seen) return; seen = ids; cancel { it is Strip && it.media !in ids } }

    /** Starts whatever the project's clips still need. */
    @Synchronized fun tidy(c: Context, p: Project) {
        if (gone) return
        val d = p.document
        val automatic = automatic(c); val quiet = quiet(c)
        val busy = all().groupBy { it.media }
        fun has(id: String, f: (Job) -> Boolean) = busy[id]?.any(f) == true
        val l = ArrayList<Job>()
        // The clips on the open timeline that can be heard, and the recordings that belong to them.
        val heard = d.timeline.audio.flatMap { it.items }.mapNotNullTo(HashSet()) { s -> d[s.media]?.takeIf { it.hasSound && !it.made }?.let { it.sound?.media ?: it.id } }
        for (m in d.media) {
            if (m.error != null) continue
            if (m.info == null || (m.notes == null && m.id !in failed)) { if (!has(m.id) { it is Read }) l += Read(m.id); continue }
            if (m.id in heard && m.id !in waved && !has(m.id) { it is Wave }) if (p.waveFile(m.id).exists()) waved += m.id else l += Wave(m.id)
            if (automatic && m.bare && m.id !in failed && !has(m.id) { it is Prepare }) l += Prepare(m.id, m.proxySide)
            if (!m.soundOnly && m.id in seen && (!quiet || m.id == urgent) && m.id !in stripped && !has(m.id) { it is Strip }) if (p.stripFile(m.id).exists()) stripped += m.id else l += Strip(m.id)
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
        if (i?.action == STOP) {
            Jobs.stop(this)
            synchronized(this) { lastStart = id; if (worker == null) stopSelf(id) }
            return START_NOT_STICKY
        }
        synchronized(this) {
            lastStart = id
            startForeground(1, note("Working…", 0f), if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            if (worker == null) worker = Thread(::work, "jobs").also { it.start() }
        }
        return START_NOT_STICKY
    }

    /** Frame was swiped away from the recent apps. */
    override fun onTaskRemoved(i: Intent?) = Jobs.leave()

    /** Android allows this kind of work for a limited time per day, then calls this. */
    override fun onTimeout(startId: Int, type: Int) {
        Jobs.gone = true
        Jobs.cancel { true }
        Jobs.message = "Android stopped the background work after its daily limit. Keep Frame open and try again."
        stopSelf()
    }

    private fun note(text: String, p: Float): Notification = Notification.Builder(this, "work").setSmallIcon(R.drawable.ic_mark)
        .setContentTitle(text).setProgress(100, (p * 100).toInt(), p == 0f).setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
        .apply { if (Jobs.all().any { it is Prepare || it is Strip }) addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Stop proxies", PendingIntent.getService(this@JobService, 1, Intent(this@JobService, JobService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build()) }
        .build()

    private companion object { const val STOP = "stop" }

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
                        is Follow -> "Following the subject in ${clip?.name}"
                        is Trace -> "Tracking a window in ${clip?.name}"
                        is Survey -> "Finding the camera's movement in ${clip?.name}"
                        is Fetch -> "Downloading the mask model"
                        is Prepare -> "Making a proxy of ${clip?.name}"
                        is Strip -> "Small pictures of ${clip?.name}"
                        is Wave -> "Looking at the sound of ${clip?.name}"
                        else -> "Reading ${clip?.name}"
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
                    is Wave -> try { Waves.make(clip!!.info!!.durationUs, project.waveFile(clip.id), progress) { Project.sound { open(this, clip.uri) } } } finally { if (!j.cancelled) Jobs.waveDone(j.media) }
                    is Sync -> Jobs.message = sync(this, project, j.clips, progress)
                    is Follow -> app.frame.ai.Subjects.follow(this, project, clip!!, j.subject, j.fromUs, j.toUs, progress)
                    is Trace -> app.frame.motion.Watch.trace(project, clip!!, j, progress)?.let { Jobs.message = it }
                    is Survey -> app.frame.motion.Watch.survey(project, clip!!, j, progress)
                    is Fetch -> app.frame.ai.Subjects.model?.let { m -> m.fetch(this) { n -> progress(n.toFloat() / m.bytes); true } }
                    is AddFolder -> Jobs.message = addFolder(this, project, Uri.parse(j.tree))
                    is CopyCard -> Jobs.message = copy(this, Uri.parse(j.from), Uri.parse(j.to), progress)
                    is Export -> Jobs.message = export(this, project, j, progress)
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
                    is Follow -> Jobs.message = "The subject could not be followed: $why"
                    is Trace -> Jobs.message = "The window could not be tracked: $why"
                    is Survey -> Jobs.message = "The camera's movement could not be found: $why"
                    is Fetch -> Jobs.message = "The mask model did not load: $why"
                    is CopyCard -> Jobs.message = "Copying the card failed: $why\n\nDo not erase the card."
                    is Strip, is Wave -> {}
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
    r.grade(Recipe(footage = m.footage), 0f, toSurface = false, rotation = i.rotation)
    val b = ByteBuffer.allocateDirect(w * h * 4)
    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
    GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
    t.release()
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) }
}

private fun Bitmap.save(to: File) {
    val part = File(to.path + ".part") // so that nobody reads half a file
    part.outputStream().use { compress(Bitmap.CompressFormat.JPEG, 85, it) }
    part.renameTo(to)
}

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

/** What a clip's file says about how it was recorded. */
internal fun recordedAs(c: Context, m: Media): app.frame.color.Log = runCatching { cameraNotes(c, m.uri) }.getOrDefault("").let { xml -> open(c, m.uri).use { fd -> FfmpegSource("", fd.fd).use { it.findLog(xml) } } }

private fun look(c: Context, project: Project, m: Media) {
    if (m.soundOnly) {
        val (length, format) = open(c, m.uri).use { fd -> FfmpegAudio("", fd.fd).use { it.durationUs to it.format } }
        project.amendMedia(m.id) { it.copy(info = VideoInfo(0, 0, 25.0, length, format, 0, "", false, false, 0, true), notes = emptyMap(), ready = true, error = null) }
        return
    }
    val xml = runCatching { cameraNotes(c, m.uri) }.getOrDefault("")
    reading(c, m) { s ->
        val fresh = m.info == null
        val log = if (fresh) s.findLog(xml) else m.log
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

/** Frames for scrubbing over a thumbnail, and how many stand in a row. */
const val STRIP = 40
const val STRIP_ROW = 8

private fun strip(c: Context, project: Project, m: Media, progress: (Float) -> Unit) {
    // A proxy is far quicker to read than the camera file.
    val fd = if (m.proxy) ParcelFileDescriptor.open(project.proxyFile(m.id), ParcelFileDescriptor.MODE_READ_ONLY) else open(c, m.uri)
    fd.use { FfmpegSource("", fd.fd).use { s ->
        val yuv = if (m.proxy) PROXY_YUV else cameraYuv(s.info)
        GlContext(null, false).use {
            val r = Renderer()
            var all: Bitmap? = null
            s.spread(STRIP) { k, f ->
                progress(k / STRIP.toFloat())
                r.load(f, yuv)
                val b = small(r, m, 240)
                val into = all ?: Bitmap.createBitmap(b.width * STRIP_ROW, b.height * (STRIP / STRIP_ROW), Bitmap.Config.ARGB_8888).also { all = it }
                // Each frame also fills the places after it, in case those cannot be read.
                android.graphics.Canvas(into).run { for (n in k until STRIP) drawBitmap(b, (n % STRIP_ROW) * b.width.toFloat(), (n / STRIP_ROW) * b.height.toFloat(), null) }
            }
            all?.save(project.stripFile(m.id))
        }
    } }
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

/** One piece being exported: its file, open at the right place, and the color engine that holds its current frame. */
private class Reel(c: Context, p: Project, val s: Segment, val m: Media, val r: Renderer) : java.io.Closeable {
    private val fd = open(c, m.uri)
    private val src = try { FfmpegSource("", fd.fd) } catch (e: Throwable) { fd.close(); throw e }
    private val yuv = cameraYuv(src.info)
    private val half = (500_000 / src.info.fps).toLong()
    private var next: Planes? = null
    init { r.mattes = { id -> p.matte(m, id, shown) }; r.spots = { id -> p.motions.spot(id, shown, m.info?.fps ?: 25.0) } }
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
    override fun close() { run?.close(); src.close(); fd.close() }
}

/** Draws the whole edit, reading every frame from the original files. Returns false if the result is only 8-bit. */
private fun renderTimeline(c: Context, project: Project, d: app.frame.Document, w: Int, h: Int, kind: Master, out: java.io.FileDescriptor, bitrate: Int, audio: Aac?, progress: (Float) -> Unit): Boolean {
    val line = d.timeline
    val total = line.endUs.coerceAtLeast(1)
    VideoWriter(out, w, h, line.rate.fps, bitrate, 1f, audio, kind, line.color.peak).use { v ->
        GlContext(v.surface, v.tenBit).use { gl ->
            val first = Renderer().also { it.keep = 0 }; val mixer = Compositor()
            // Engines are used again by later pieces, because each one holds a lot of graphics memory.
            val spare = arrayListOf(first)
            val reels = LinkedHashMap<String, Reel>()
            val sheets = d.sheets(); val made = HashMap<Sheet, Renderer>(); val texts = HashMap<Sheet, app.frame.text.Letters>()
            val steady = HashMap<String, java.util.Optional<app.frame.motion.Steadied>>()
            try {
                var n = 0L
                while (line.rate.us(n) < total) {
                    val t = line.rate.us(n)
                    reels.values.filter { it.s.endUs <= t }.forEach { it.close(); spare += it.r; reels.remove(it.s.id) }
                    made.keys.filter { it.s.endUs <= t }.forEach { spare += made.remove(it)!!; texts.remove(it) }
                    fun engine() = spare.removeLastOrNull() ?: Renderer(first).also { it.keep = 0 }
                    fun picture(x: Sheet): app.frame.gl.Picture {
                        val s = x.s; val m = x.m; val (wide, high) = x.shape
                        val cube = { name: String -> project.cube(name) ?: throw IOException("The LUT \"$name\" is missing.") }
                        if (s.made) {
                            val r = made.getOrPut(x, ::engine)
                            s.paint?.let { r.load(it, wide, high) }
                            return app.frame.gl.Picture(r, x.recipe(t, project.motions::get, s.mediaTime(t), kind, cube), 0, wide, high, s.fill, s.value(Prop.OPACITY, t), s.blend, pose = s.posed(t), adjusts = s.adjusts, inside = if (s.line == null) null else x.inside.seen(t).map(::picture), letters = x.title?.let { w -> texts.getOrPut(x) { app.frame.text.Letters(x.canvas, w, x.ownFrom, x.ownTo) } }, us = t, turning = x.turning(t))
                        }
                        // At full size every picture between passes takes a lot of memory, and none is needed for the next frame.
                        val reel = reels.getOrPut(s.id) { Reel(c, project, s, m, engine()) }
                        reel.show(t)
                        return app.frame.gl.Picture(reel.r, x.recipe(t, project.motions::get, reel.shown, kind, cube), m.info!!.rotation, wide, high, s.fill, s.value(Prop.OPACITY, t), s.blend, warp = steady.getOrPut(s.id) { java.util.Optional.ofNullable(project.steadied(s, m, wait = true)) }.orElse(null)?.at(reel.shown), pose = s.posed(t), us = t, turning = x.turning(t))
                    }
                    val pictures = sheets.seen(t).map(::picture)
                    gl.bind(w, h)
                    mixer.draw(pictures, line.width to line.height, app.frame.gl.Box(0f, 0f, w.toFloat(), h.toFloat()), 1f / 1023, toSurface = true)
                    v.check()
                    gl.present(t)
                    progress((t.toFloat() / total).coerceIn(0f, 1f))
                    n++
                }
            } finally {
                reels.values.forEach { it.close() }
            }
            v.finish()
        }
        return v.tenBit
    }
}

private fun export(c: Context, project: Project, j: Export, progress: (Float) -> Unit): String {
    val side = j.side; val kind = j.kind
    val d = project.document.let { d -> if (j.burn) d else d.withTimeline(d.timeline.copy(lanes = d.timeline.lanes.filter { it.caps == null })) }
    val line = d.timeline
    if (line.endUs == 0L) throw IOException("The timeline is empty.")
    if (line.width == 0) throw IOException("There is no picture on the timeline.")
    val k = minOf(1.0, side.toDouble() / minOf(line.width, line.height))
    val w = even(line.width * k); val h = even(line.height * k)
    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
    val name = line.name.replace(Regex("[\\\\/:*?\"<>|]"), "_") + (if (kind.hdr) "_${kind.short}" else "") + "_$stamp.mp4"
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
        val (_, sounds, channels) = project.playables(c, line)
        var loud: app.frame.sound.Loudness? = null
        val audio = if (sounds.any { it.volume > 0 }) AacEncoder.encode { push -> loud = timelineSound(sounds, 0, line.endUs, true, channels) { push(it); progress(0f); true } } else null
        val bitrate = ((if (minOf(w, h) > 1080) 100e6 else 40e6) * (line.rate.fps / 30).coerceAtLeast(1.0)).toInt()
        val ten = c.contentResolver.openFileDescriptor(uri, "rw")!!.use { renderTimeline(c, project, d, w, h, kind, it.fileDescriptor, bitrate, audio, progress) }
        c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        val took = (android.os.SystemClock.elapsedRealtime() - began) / 1000
        val beside = if (!j.asFile) "" else project.document.timeline.let { t -> t.lanes.filter { it.caps != null && it.on && it.items.isNotEmpty() }.let { l -> l.joinToString("") { x -> "\nSubtitles: Download/Frame/" + app.frame.text.Subtitles.save(c, name.removeSuffix(".mp4") + (if (l.size > 1) " " + t.nameOf(x) else "") + ".srt", app.frame.text.Subtitles.srt(app.frame.text.Subtitles.of(t, x))) } } }
        return "Saved to Movies/Frame as $name in ${took / 60}:${"%02d".format(took % 60)}" + (if (ten) "" else " (8-bit: this phone's encoder refused 10-bit)") + (loud?.let { "\nLoudness: ${it.says}" } ?: "") + beside
    } catch (e: Throwable) {
        c.contentResolver.delete(uri, null, null)
        throw e
    }
}

/** What this phone can do, measured. Settles questions that spec sheets leave open. */
fun phoneCheck(c: Context): String {
    val s = StringBuilder("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.SOC_MODEL}\n")
    runCatching { c.display }.getOrNull()?.let { d -> s.append("\nScreen\n  HDR: ${if (!d.isHdr) "no" else d.mode.supportedHdrTypes.joinToString { t -> when (t) { 1 -> "Dolby Vision"; 2 -> "HDR10"; 3 -> "HLG"; 4 -> "HDR10+"; else -> "$t" } }}\n") }
    val f = File(c.cacheDir, "check.mp4")
    for (kind in Master.entries) {
        s.append("\nColor round trip, ${kind.short}\n")
        try {
            // Encode flat patches the way proxies and exports are made, decode them again, and compare the codes.
            val patches = listOf(intArrayOf(420, 420, 420), intArrayOf(95, 95, 95), intArrayOf(800, 300, 300), intArrayOf(300, 700, 300), intArrayOf(300, 300, 700), intArrayOf(598, 598, 598))
            java.io.RandomAccessFile(f, "rw").use { raf ->
                raf.setLength(0)
                VideoWriter(raf.fd, 1920, 1080, 25.0, 30_000_000, .25f, null, kind).use { v ->
                    GlContext(v.surface, v.tenBit).use { gl ->
                        s.append("  encoder: ${if (v.tenBit) "10-bit" else "8-bit only"}\n")
                        if (!kind.hdr) s.append("  raw YUV reading: ${GLES30.glGetString(GLES30.GL_EXTENSIONS)?.contains("GL_EXT_YUV_target") == true}\n")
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
                if (kind.hdr) s.append("  the file says: ${src.tags}\n")
                for (p in patches) {
                    val q = src.next() ?: break
                    val at = { i: Int -> q.data[i].order(java.nio.ByteOrder.LITTLE_ENDIAN); val y = 540 / (if (i == 0) 1 else q.subY); val x = 960 / (if (i == 0) 1 else q.subX)
                        if (q.depth > 8) q.data[i].getShort(y * q.strides[i] + x * 2).toDouble() / 1023 else (q.data[i].get(y * q.strides[i] + x).toInt() and 255) / 255.0 }
                    val m = YuvToCode(src.info.fullRange, kind.hdr, q.depth, !src.info.fullRange)
                    val rgb = m.matrix * DoubleArray(3) { at(it) - m.offset[it] }
                    s.append("  ${p.joinToString("/")} came back ${rgb.joinToString("/") { Math.round((it + m.add) * 1023).toString() }}\n")
                }
            }
        } catch (e: Exception) {
            s.append("  failed: ${e.message}\n")
        } finally {
            f.delete()
        }
    }
    for (mime in listOf("video/hevc", "video/avc")) for (i in android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos) {
        if (!i.isHardwareAccelerated || i.isAlias || "low_latency" in i.name || i.name.endsWith(".cq") || i.name.endsWith(".hdr") || mime !in i.supportedTypes) continue
        val profiles = i.getCapabilitiesForType(mime).profileLevels.map { it.profile }.distinct().sorted().joinToString { "0x" + it.toString(16) }
        s.append("\n${if (i.isEncoder) "Encodes" else "Decodes"} ${if (mime == "video/hevc") "H.265" else "H.264"}: ${i.name}\n  profiles $profiles\n")
        if (mime == "video/avc" && !i.isEncoder) s.append("  10-bit 4:2:2 listed: ${if (0x20 in i.getCapabilitiesForType(mime).profileLevels.map { it.profile }) "yes" else "no"}\n")
    }
    return s.toString()
}
