package app.frame

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import app.frame.color.Cube
import app.frame.media.FfmpegAudio
import app.frame.media.Playable
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** The one open project. Every change is saved at once, on its own thread. */
class Project private constructor(private val dir: File) {
    private val file = AtomicFile(File(dir, "project.json"))
    private val backup = File(dir, "project-backup.json")
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()
    private val history = History(Document())
    @Volatile private var doc = history.now
    @Volatile private var saved: Document? = null
    /** Something to tell the person once, such as a repaired project. */
    var notice: String? = null

    val media get() = doc.media
    val segments get() = doc.segments
    val document get() = doc
    val canUndo get() = synchronized(this) { history.canUndo }
    val canRedo get() = synchronized(this) { history.canRedo }

    init {
        load()?.let { d ->
            // Nothing can bring back clips that were removed, because undo starts afresh here.
            val used = d.media.mapTo(HashSet()) { it.id }
            dir.listFiles { f -> f.name.endsWith(".mp4") || f.name.endsWith(".jpg") || f.name.endsWith(".part") }?.forEach { if (it.name.substringBefore('.') !in used) it.delete() }
            // A proxy that is gone, for example after going back to a backup, is made again.
            history.now = d.copy(media = d.media.map { if (it.proxy && !proxyFile(it.id).exists()) it.copy(proxy = false, ready = false) else it }).settled()
            doc = history.now
        }
    }

    private fun load(): Document? {
        val f = file.baseFile
        if (!f.exists()) return null
        fun read(b: ByteArray) = JSONObject(String(b)).let { it to Document.fromJson(it) }
        return try {
            val bytes = file.readFully()
            val (j, d) = read(bytes)
            // The last file that opened well is the way back if this one is ever damaged. Older formats are kept for good.
            (if (j.optInt("version") == Document.VERSION) backup else File(dir, "project-format-${j.optInt("version")}.json")).writeBytes(bytes)
            d
        } catch (e: Exception) {
            f.renameTo(File(dir, "project-unreadable-${System.currentTimeMillis()}.json"))
            val d = runCatching { read(backup.readBytes()).second }.getOrNull()
            notice = "The project could not be opened. ${e.message ?: ""}\n\n" +
                (if (d != null) "Frame went back to how it was when you last opened the app." else "Frame started a new one.") + " The old file was kept."
            d
        }
    }

    operator fun get(id: String?) = doc[id]
    fun of(s: Segment?) = s?.let { get(it.media) }

    /** An edit by the person, which undo takes back. */
    fun change(f: (Document) -> Document) = move { change(f) }
    /** News about a file, which undo leaves alone. */
    fun amend(f: (Document) -> Document) { move { amend(f); true } }
    fun amendMedia(id: String, f: (Media) -> Media) = amend { it.withMedia(id, f) }
    fun undo() = move { undo() }
    fun redo() = move { redo() }

    @Synchronized private fun move(f: History.() -> Boolean): Boolean {
        if (!history.f()) return false
        doc = history.now
        writer.execute(::save)
        main.post { listeners.toList().forEach { it() } }
        return true
    }

    private fun save() {
        val d = doc
        if (d === saved) return // a later change was already written
        val out = try { file.startWrite() } catch (e: java.io.IOException) { return failed(e) }
        try { out.write(d.toJson().toString().toByteArray()); file.finishWrite(out); saved = d } catch (e: java.io.IOException) { file.failWrite(out); failed(e) }
    }

    private fun failed(e: java.io.IOException) = main.post { notice = "The project could not be saved. ${e.message ?: ""}"; listeners.toList().forEach { it() } }.let { }

    /** Returns once everything is on disk. */
    fun flush() { writer.submit(::save).get() }

    /** The timeline for playback. Pieces whose file is not ready yet are left out. */
    fun playables(c: Context, segments: List<Segment> = this.segments): List<Playable> {
        val app = c.applicationContext
        var t = 0L
        return segments.mapNotNull { s ->
            val m = of(s)
            val i = m?.info
            if (m == null || i == null || !m.ready || s.lengthUs == 0L) return@mapNotNull null
            val original = { app.contentResolver.openFileDescriptor(Uri.parse(m.uri), "r") ?: throw java.io.IOException("The original clip cannot be opened.") }
            val link = m.sound?.let { l -> get(l.media)?.let { it to l } }
            val recorder = link?.let { (r, _) -> { app.contentResolver.openFileDescriptor(Uri.parse(r.uri), "r") ?: throw java.io.IOException("The sound recording cannot be opened.") } }
            Playable(s.id, t, s.inUs, s.outUs, i.fps, s.volume, "${m.id} ${if (m.proxy) m.proxySide else -1}",
                if (m.proxy) ({ ParcelFileDescriptor.open(proxyFile(m.id), ParcelFileDescriptor.MODE_READ_ONLY) }) else original,
                if (recorder != null) ({ sound(recorder) }) else if (i.hasAudio) ({ sound(original) }) else null, link?.second?.offsetUs ?: 0).also { t = it.endUs }
        }
    }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }

    fun proxyFile(id: String) = File(dir, "$id.mp4")
    fun thumbFile(id: String) = File(dir, "$id.jpg")
    /** Small frames from all through the clip, side by side. */
    fun stripFile(id: String) = File(dir, "$id.strip.jpg")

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
