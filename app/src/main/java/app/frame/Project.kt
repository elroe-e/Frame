package app.frame

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import app.frame.color.Cube
import app.frame.color.Grade
import app.frame.media.VideoInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A clip on the strip. The camera file stays where it is; only the proxy and thumbnail are ours. */
data class Clip(
    val id: String, val uri: String, val name: String, val info: VideoInfo? = null,
    val proxy: Boolean = false, val ready: Boolean = false, val error: String? = null, val grade: Grade = Grade(),
)

/** The one open project, saved to disk after every change. Use from the main thread, or through [edit]. */
class Project private constructor(private val dir: File) {
    private val file = AtomicFile(File(dir, "project.json"))
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile var clips: List<Clip> = emptyList()
        private set

    init {
        if (file.baseFile.exists()) runCatching {
            val a = JSONObject(String(file.readFully())).getJSONArray("clips")
            clips = List(a.length()) { i ->
                val j = a.getJSONObject(i)
                Clip(j.getString("id"), j.getString("uri"), j.getString("name"), j.optJSONObject("info")?.let(VideoInfo::fromJson),
                    j.optBoolean("proxy"), j.optBoolean("ready"), j.optString("error").ifEmpty { null }, Grade.fromJson(j.getJSONObject("grade")))
            }
        }.onFailure { file.baseFile.renameTo(File(dir, "project-unreadable.json")) }
    }

    operator fun get(id: String?) = clips.firstOrNull { it.id == id }

    @Synchronized fun edit(change: (List<Clip>) -> List<Clip>) {
        clips = change(clips)
        val j = JSONObject().put("clips", JSONArray(clips.map { c ->
            JSONObject().put("id", c.id).put("uri", c.uri).put("name", c.name).put("info", c.info?.toJson())
                .put("proxy", c.proxy).put("ready", c.ready).put("error", c.error).put("grade", c.grade.toJson())
        }))
        val out = file.startWrite()
        try { out.write(j.toString().toByteArray()); file.finishWrite(out) } catch (e: java.io.IOException) { file.failWrite(out) }
        main.post { listeners.toList().forEach { it() } }
    }

    fun update(id: String, f: (Clip) -> Clip) = edit { l -> l.map { if (it.id == id) f(it) else it } }

    fun remove(id: String) {
        edit { l -> l.filter { it.id != id } }
        proxyFile(id).delete()
        thumbFile(id).delete()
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
    }
}
