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
import app.frame.Clip
import app.frame.Project
import app.frame.R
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

sealed class Job(val clip: String) {
    @Volatile var progress = 0f
    @Volatile var cancelled = false
}
class Prepare(clip: String) : Job(clip)
class Export(clip: String, val height: Int) : Job(clip)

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

    fun forClip(id: String) = (listOfNotNull(current) + queue).filter { it.clip == id }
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
            val clip = project[j.clip] ?: continue
            Jobs.current = j
            var shown = -1
            val progress = { p: Float ->
                j.progress = p
                if ((p * 100).toInt() != shown) {
                    shown = (p * 100).toInt()
                    notes.notify(1, note((if (j is Export) "Exporting " else "Preparing ") + clip.name, p))
                    Jobs.onChange()
                }
                if (j.cancelled) throw CancellationException()
            }
            lock.acquire(6 * 60 * 60 * 1000L)
            try {
                when (j) {
                    is Prepare -> prepare(this, project, clip, progress)
                    is Export -> Jobs.message = export(this, project, clip, j.height, progress)
                }
            } catch (e: CancellationException) {
                if (j is Export) Jobs.message = "Export cancelled."
            } catch (e: Throwable) {
                android.util.Log.e("Frame", "job failed", e)
                val why = if (e is OutOfMemoryError) "The phone ran out of memory." else e.message ?: e.javaClass.simpleName
                if (j is Prepare) project.update(clip.id) { it.copy(error = why) } else Jobs.message = "Export failed: $why"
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
private fun <T> reading(c: Context, clip: Clip, f: (Int) -> T): T = open(c, clip.uri).use { f(it.fd) }

fun cameraYuv(i: VideoInfo) = YuvToCode(i.fullRange, i.bt2020, i.depth, expand = false)
val PROXY_YUV = YuvToCode(fullRange = false, bt2020 = false, depth = 10, expand = true)

private fun even(v: Double) = Math.round(v / 2).toInt() * 2

/** Runs every frame of the original through [draw] into an encoder. */
private fun render(
    c: Context, clip: Clip, out: java.io.FileDescriptor, height: Int, bitrate: Int, keySeconds: Float, audio: Aac?,
    progress: (Float) -> Unit, draw: (Renderer) -> Unit, first: (Renderer) -> Unit = {},
): Boolean = reading(c, clip) { fd ->
    FfmpegSource("", fd).use { src ->
        val i = src.info
        val h = minOf(height, i.height)
        val w = even(i.width.toDouble() * h / i.height)
        VideoWriter(out, w, h, i.fps, bitrate, keySeconds, clip.info?.rotation ?: i.rotation, audio).use { v ->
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
                    draw(r)
                    v.check()
                    gl.present(t)
                    progress(if (i.durationUs > 0) (t.toFloat() / i.durationUs).coerceIn(0f, 1f) else 0f)
                }
                if (n == 0) throw IOException("No frames could be read from this clip.")
                v.finish()
            }
            v.tenBit
        }
    }
}

private fun thumbnail(r: Renderer, clip: Clip, to: File) {
    val turned = (clip.info?.rotation ?: 0) % 180 != 0
    val w = if (turned) 90 else 240
    val h = if (turned) 160 else 135
    val t = Target(w, h, GLES30.GL_RGBA8)
    t.bind()
    r.grade(clip.grade.copy(look = Look.REC709), null, 0f, toSurface = false, rotation = clip.info?.rotation ?: 0)
    val b = ByteBuffer.allocateDirect(w * h * 4)
    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
    GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
    t.release()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) }
    to.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
}

private fun prepare(c: Context, project: Project, start: Clip, progress: (Float) -> Unit) {
    var clip = start
    val info = reading(c, clip) { fd -> FfmpegSource("", fd).use { it.info } }
    project.update(clip.id) { it.copy(info = info, error = null) }
    clip = clip.copy(info = info)
    val direct = open(c, clip.uri).use { Player.canPlayDirectly(it.fileDescriptor, info) }
    if (direct) {
        reading(c, clip) { fd ->
            FfmpegSource("", fd).use { s ->
                GlContext(null, false).use {
                    val r = Renderer()
                    r.load(s.next() ?: throw IOException("No frames could be read from this clip."), cameraYuv(info))
                    thumbnail(r, clip, project.thumbFile(clip.id))
                }
            }
        }
    } else {
        val part = File(project.proxyFile(clip.id).path + ".part")
        try {
            java.io.RandomAccessFile(part, "rw").use { f ->
                f.setLength(0)
                // Short gaps between keyframes keep scrubbing quick.
                render(c, clip, f.fd, 1080, 30_000_000, .25f, null, progress, { it.copy() }) { thumbnail(it, clip, project.thumbFile(clip.id)) }
            }
            if (!part.renameTo(project.proxyFile(clip.id))) throw IOException("Could not save the proxy.")
        } finally {
            part.delete()
        }
    }
    if (project[clip.id] == null) project.proxyFile(clip.id).delete() // removed meanwhile
    project.update(clip.id) { it.copy(proxy = !direct, ready = true) }
}

private fun export(c: Context, project: Project, clip: Clip, height: Int, progress: (Float) -> Unit): String {
    val g = clip.grade
    val cube = if (g.look == Look.LUT) project.cube(g.lut) ?: throw IOException("The LUT \"${g.lut}\" is missing.") else null
    val name = clip.name.substringBeforeLast('.') + "_graded_" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date()) + ".mp4"
    val store = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val uri = c.contentResolver.insert(store, ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, name)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Frame")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }) ?: throw IOException("Android refused to create the file.")
    try {
        progress(0f)
        val audio = if (clip.info?.hasAudio == true) reading(c, clip) { AacEncoder.encode("", it) } else null
        val h = minOf(height, clip.info?.height ?: height)
        val fps = (clip.info?.fps ?: 25.0).coerceAtLeast(24.0)
        val bitrate = ((if (h > 1080) 100e6 else 40e6) * (fps / 30).coerceAtLeast(1.0)).toInt()
        val ten = c.contentResolver.openFileDescriptor(uri, "rw")!!.use { out ->
            render(c, clip, out.fileDescriptor, height, bitrate, 1f, audio, progress, { it.grade(g, cube, 1f / 1023) })
        }
        c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return "Saved to Movies/Frame as $name" + if (ten) "" else " (8-bit: this phone's encoder refused 10-bit)"
    } catch (e: Throwable) {
        c.contentResolver.delete(uri, null, null)
        throw e
    }
}

/** What this phone can do, measured. Settles questions that spec sheets leave open. */
fun phoneCheck(c: Context): String {
    val s = StringBuilder("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.SOC_MODEL}\n")
    for (mime in listOf("video/hevc", "video/avc")) for (i in android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos) {
        if (!i.isHardwareAccelerated || i.isAlias || mime !in i.supportedTypes) continue
        val profiles = i.getCapabilitiesForType(mime).profileLevels.map { it.profile }.distinct().sorted().joinToString { "0x" + it.toString(16) }
        s.append("\n${if (i.isEncoder) "Encodes" else "Decodes"} ${if (mime == "video/hevc") "H.265" else "H.264"}: ${i.name}\n  profiles $profiles\n")
        if (mime == "video/avc" && !i.isEncoder) s.append("  10-bit 4:2:2 listed: ${if (0x20 in i.getCapabilitiesForType(mime).profileLevels.map { it.profile }) "yes" else "no"}\n")
    }
    s.append("\nColor round trip\n")
    val f = File(c.cacheDir, "check.mp4")
    try {
        // Encode flat patches the way proxies are made, decode them again, and compare the S-Log3 codes.
        val patches = listOf(intArrayOf(420, 420, 420), intArrayOf(95, 95, 95), intArrayOf(800, 300, 300), intArrayOf(300, 700, 300), intArrayOf(300, 300, 700), intArrayOf(598, 598, 598))
        java.io.RandomAccessFile(f, "rw").use { raf ->
            raf.setLength(0)
            VideoWriter(raf.fd, 1920, 1080, 25.0, 30_000_000, .25f, 0, null).use { v ->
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
    return s.toString()
}
