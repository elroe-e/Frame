package app.frame

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import app.frame.color.Cube
import app.frame.color.Footage
import app.frame.color.Grade
import app.frame.color.Levels
import app.frame.color.Log
import app.frame.media.FfmpegAudio
import app.frame.media.Playable
import app.frame.media.VideoInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** An imported file. The camera file stays where it is; only the proxy and thumbnail are ours. */
data class Media(
    val id: String, val uri: String, val name: String, val info: VideoInfo? = null,
    val proxy: Boolean = false, val ready: Boolean = false, val error: String? = null,
    val log: Log = Log.SLOG3_CINE, val levels: Levels = Levels.AUTO,
) {
    val footage get() = Footage(log, levels, info?.fullRange == false)
}

/** A piece of a file on the timeline. [outUs] is -1 until the file has been read. */
data class Segment(val id: String, val media: String, val inUs: Long = 0, val outUs: Long = -1, val grade: Grade = Grade(), val volume: Float = 1f) {
    val lengthUs get() = maxOf(0L, outUs - inUs)
}

fun newId() = UUID.randomUUID().toString()

/** Where each piece starts. */
fun List<Segment>.starts(): List<Long> = runningFold(0L) { t, s -> t + s.lengthUs }.dropLast(1)

/** The piece under a time, or the last one. */
fun List<Segment>.at(us: Long): Int { val s = starts(); return indices.lastOrNull { us >= s[it] && this[it].lengthUs > 0 } ?: indices.firstOrNull() ?: -1 }

fun List<Segment>.replace(id: String, f: (Segment) -> List<Segment>) = flatMap { if (it.id == id) f(it) else listOf(it) }

/** Cuts the piece under [us] in two, on a frame. Both halves keep the grade. */
fun List<Segment>.split(us: Long, fps: Double): List<Segment> {
    val i = at(us)
    if (i < 0) return this
    val s = this[i]
    val cut = snap(s.inUs + us - starts()[i], fps)
    val frame = (1_000_000 / fps).toLong()
    return if (cut < s.inUs + frame || cut > s.outUs - frame) this else replace(s.id) { listOf(it.copy(outUs = cut), it.copy(id = newId(), inUs = cut)) }
}

fun snap(us: Long, fps: Double) = Math.round(Math.round(us * fps / 1e6) * 1e6 / fps)

/** The one open project, saved to disk after every change. */
class Project private constructor(private val dir: File) {
    private val file = AtomicFile(File(dir, "project.json"))
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile var media: List<Media> = emptyList()
        private set
    @Volatile var segments: List<Segment> = emptyList()
        private set

    init {
        if (file.baseFile.exists()) runCatching { read(JSONObject(String(file.readFully()))) }
            .onFailure { file.baseFile.renameTo(File(dir, "project-unreadable.json")) }
    }

    private fun read(j: JSONObject) {
        fun mediaOf(o: JSONObject, log: Log, levels: Levels) = Media(o.getString("id"), o.getString("uri"), o.getString("name"),
            o.optJSONObject("info")?.let(VideoInfo::fromJson), o.optBoolean("proxy"), o.optBoolean("ready"), o.optString("error").ifEmpty { null }, log, levels)
        val old = j.optJSONArray("clips")
        if (old != null) { // version 0.1 kept one grade per file and had no timeline
            val l = List(old.length()) { old.getJSONObject(it) }
            media = l.map { val g = it.getJSONObject("grade")
                mediaOf(it, if (g.optString("gamut") == "S_GAMUT3") Log.SLOG3 else Log.SLOG3_CINE, if (g.optBoolean("expandLevels")) Levels.EXPAND else Levels.AUTO) }
            // LUTs were always fed S-Log3 / S-Gamut3.Cine then.
            segments = l.zip(media) { o, m -> Segment(m.id, m.id, 0, m.info?.durationUs ?: -1, Grade.fromJson(o.getJSONObject("grade")).copy(lutSLog3 = true)) }
            return
        }
        media = j.getJSONArray("media").let { a -> List(a.length()) { i -> a.getJSONObject(i).let { mediaOf(it, Log.valueOf(it.getString("log")), Levels.valueOf(it.getString("levels"))) } } }
        segments = j.getJSONArray("segments").let { a -> List(a.length()) { i -> a.getJSONObject(i).let {
            Segment(it.getString("id"), it.getString("media"), it.getLong("in"), it.getLong("out"), Grade.fromJson(it.getJSONObject("grade")), it.optDouble("volume", 1.0).toFloat()) } } }
    }

    operator fun get(id: String?) = media.firstOrNull { it.id == id }
    fun of(s: Segment?) = s?.let { get(it.media) }

    @Synchronized fun edit(change: (List<Media>, List<Segment>) -> Pair<List<Media>, List<Segment>>) {
        val (m, s) = change(media, segments)
        media = m
        // Pieces added before their file was read get their length once it is known.
        segments = s.map { if (it.outUs < 0) it.copy(outUs = get(it.media)?.info?.durationUs ?: -1) else it }.filter { get(it.media) != null }
        val j = JSONObject().put("media", JSONArray(media.map { c ->
            JSONObject().put("id", c.id).put("uri", c.uri).put("name", c.name).put("info", c.info?.toJson())
                .put("proxy", c.proxy).put("ready", c.ready).put("error", c.error).put("log", c.log.name).put("levels", c.levels.name)
        })).put("segments", JSONArray(segments.map {
            JSONObject().put("id", it.id).put("media", it.media).put("in", it.inUs).put("out", it.outUs).put("grade", it.grade.toJson()).put("volume", it.volume.toDouble())
        }))
        val out = file.startWrite()
        try { out.write(j.toString().toByteArray()); file.finishWrite(out) } catch (e: java.io.IOException) { file.failWrite(out) }
        main.post { listeners.toList().forEach { it() } }
    }

    fun editSegments(f: (List<Segment>) -> List<Segment>) = edit { m, s -> m to f(s) }
    fun updateMedia(id: String, f: (Media) -> Media) = edit { l, s -> l.map { if (it.id == id) f(it) else it } to s }

    /** Forgets files that are on the timeline no more. Only safe when undo cannot bring them back. */
    fun sweep() {
        val used = segments.map { it.media }.toSet()
        val gone = media.filter { it.id !in used }
        if (gone.isEmpty()) return
        edit { m, s -> m.filter { it.id in used } to s }
        gone.forEach { proxyFile(it.id).delete(); thumbFile(it.id).delete() }
    }

    /** The timeline for playback. Pieces whose file is not ready yet are left out. */
    fun playables(c: Context, segments: List<Segment> = this.segments): List<Playable> {
        val app = c.applicationContext
        var t = 0L
        return segments.mapNotNull { s ->
            val m = of(s)
            val i = m?.info
            if (m == null || i == null || !m.ready || s.lengthUs == 0L) return@mapNotNull null
            val original = { app.contentResolver.openFileDescriptor(Uri.parse(m.uri), "r") ?: throw java.io.IOException("The original clip cannot be opened.") }
            Playable(s.id, t, s.inUs, s.outUs, i.fps, s.volume, m.id,
                if (m.proxy) ({ ParcelFileDescriptor.open(proxyFile(m.id), ParcelFileDescriptor.MODE_READ_ONLY) }) else original,
                if (i.hasAudio) ({ sound(original) }) else null).also { t = it.endUs }
        }
    }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }

    fun proxyFile(id: String) = File(dir, "$id.mp4")
    fun thumbFile(id: String) = File(dir, "$id.jpg")

    private val lutDir = File(dir, "luts").apply { mkdirs() }
    private val cubes = HashMap<String, Cube>()
    fun luts() = lutDir.list()?.sorted() ?: emptyList()
    @Synchronized fun cube(name: String): Cube? =
        if (name.isEmpty()) null else cubes[name] ?: runCatching { File(lutDir, name).inputStream().use(Cube::parse) }.getOrNull()?.also { cubes[name] = it }

    /** Checks the LUT before keeping it, and returns its name. */
    @Synchronized fun addLut(context: Context, uri: Uri, name: String): String {
        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val safe = name.replace('/', '_').removeSuffix(".cube").take(80)
        cubes[safe] = Cube.parse(bytes.inputStream())
        File(lutDir, safe).writeBytes(bytes)
        return safe
    }

    companion object {
        private var one: Project? = null
        @Synchronized fun get(c: Context) = one ?: Project(File(c.applicationContext.filesDir, "project").apply { mkdirs() }).also { one = it }

        fun sound(open: () -> ParcelFileDescriptor): FfmpegAudio {
            val fd = try { open() } catch (e: SecurityException) { throw java.io.IOException(e) }
            return try { FfmpegAudio("", fd.fd) { fd.close() } } catch (e: java.io.IOException) { fd.close(); throw e }
        }
    }
}
