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
import java.util.concurrent.LinkedBlockingQueue

/** [media] is empty for work on the whole timeline. */
sealed class Job(val media: String) {
    @Volatile var progress = 0f
    @Volatile var cancelled = false
}
class Prepare(media: String) : Job(media)
/** [side] is the shorter side of the finished video. */
class Export(val side: Int) : Job("")

/** Slow work, one job at a time, that carries on when the app is in the background. */
object Jobs {
    internal val queue = LinkedBlockingQueue<Job>()
    @Volatile var current: Job? = null
        internal set
    /** Called on a background thread whenever progress moves. */
    @Volatile var onChange: () -> Unit = {}
    /** The last export's result, shown once. */
    @Volatile var message: String? = null

    fun add(c: Context, j: Job) {
        queue.add(j)
        c.startForegroundService(Intent(c, JobService::class.java))
        onChange()
    }

    fun cancel(match: (Job) -> Boolean) {
        queue.removeIf(match)
        current?.let { if (match(it)) it.cancelled = true }
        onChange()
    }

    fun of(media: String) = (listOfNotNull(current) + queue).filter { it.media == media }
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
            val j = synchronized(this) {
                Jobs.queue.poll().also { if (it == null) { worker = null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(lastStart) } }
            } ?: break
            val clip = project[j.media]
            if (j is Prepare && clip == null) continue
            Jobs.current = j
            var shown = -1
            val progress = { p: Float ->
                j.progress = p
                if ((p * 100).toInt() != shown) {
                    shown = (p * 100).toInt()
                    notes.notify(1, note(if (j is Export) "Exporting" else "Preparing ${clip?.name}", p))
                    Jobs.onChange()
                }
                if (j.cancelled) throw CancellationException()
            }
            lock.acquire(6 * 60 * 60 * 1000L)
            try {
                when (j) {
                    is Prepare -> prepare(this, project, clip!!, progress)
                    is Export -> Jobs.message = export(this, project, j.side, progress)
                }
            } catch (e: CancellationException) {
                if (j is Export) Jobs.message = "Export cancelled."
            } catch (e: Throwable) {
                android.util.Log.e("Frame", "job failed", e)
                val why = if (e is OutOfMemoryError) "The phone ran out of memory." else e.message ?: e.javaClass.simpleName
                if (j is Prepare) project.amendMedia(clip!!.id) { it.copy(error = why) } else Jobs.message = "Export failed: $why"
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
private fun makeProxy(src: FfmpegSource, out: java.io.FileDescriptor, progress: (Float) -> Unit, first: (Renderer) -> Unit) {
    val i = src.info
    val h = minOf(1080, i.height)
    val w = even(i.width.toDouble() * h / i.height)
    // Short gaps between keyframes keep scrubbing quick.
    VideoWriter(out, w, h, i.fps, 30_000_000, .25f, null).use { v ->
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
                if (n++ == 0) first(r)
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

private fun thumbnail(r: Renderer, m: Media, to: File) {
    val i = m.info!!
    val turned = i.rotation % 180 != 0
    val k = 200.0 / maxOf(i.width, i.height)
    val w = even((if (turned) i.height else i.width) * k)
    val h = even((if (turned) i.width else i.height) * k)
    val t = Target(w, h, GLES30.GL_RGBA8)
    t.bind()
    r.grade(Grade(), m.footage, null, 0f, toSurface = false, rotation = i.rotation)
    val b = ByteBuffer.allocateDirect(w * h * 4)
    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
    GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
    t.release()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) }
    to.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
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

private fun prepare(c: Context, project: Project, start: Media, progress: (Float) -> Unit) {
    val notes = runCatching { cameraNotes(c, start.uri) }.getOrDefault("")
    var m = start
    reading(c, m) { s ->
        // A clip that was already described keeps whatever recording type the person chose.
        val log = if (m.info == null) s.guessLog(notes) else m.log
        m = m.copy(info = s.info, log = log)
        project.amendMedia(m.id) { it.copy(info = s.info, log = log, error = null) }
        val direct = open(c, m.uri).use { Player.canPlayDirectly(it.fileDescriptor, s.info) }
        if (direct) GlContext(null, false).use {
            val r = Renderer()
            r.load(s.next() ?: throw IOException("No frames could be read from this clip."), cameraYuv(s.info))
            thumbnail(r, m, project.thumbFile(m.id))
        } else {
            val part = File(project.proxyFile(m.id).path + ".part")
            try {
                java.io.RandomAccessFile(part, "rw").use { f ->
                    f.setLength(0)
                    makeProxy(s, f.fd, progress) { thumbnail(it, m, project.thumbFile(m.id)) }
                }
                if (!part.renameTo(project.proxyFile(m.id))) throw IOException("Could not save the proxy.")
            } finally {
                part.delete()
            }
        }
        project.amendMedia(m.id) { it.copy(proxy = !direct, ready = true) }
    }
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
