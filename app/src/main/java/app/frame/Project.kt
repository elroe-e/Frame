package app.frame

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import app.frame.ai.Mattes
import app.frame.comp.Comp
import app.frame.color.Effects
import app.frame.color.Cube
import app.frame.color.Shape
import app.frame.media.Mixdown
import app.frame.sound.Channel
import app.frame.sound.Desk
import app.frame.sound.Strip
import app.frame.media.cameraYuv
import app.frame.motion.Motions
import app.frame.motion.Steadied
import app.frame.text.Fonts
import app.frame.media.FfmpegAudio
import app.frame.media.Orders
import app.frame.media.Playable
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** The one open project. Every change is saved at once, on its own thread. */
class Project private constructor(private val dir: File, private val app: Context) {
    val mattes = Mattes(File(dir, "mattes"))
    /** How windows and cameras move. */
    val motions = Motions(File(dir, "motions"))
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
        Effects.open(File(dir.parentFile, "effects"))
        load()?.let { d ->
            // Nothing can bring back clips that were removed, because undo starts afresh here.
            val used = d.media.mapTo(HashSet()) { it.id }
            dir.listFiles { f -> f.name.endsWith(".mp4") || f.name.endsWith(".jpg") || f.name.endsWith(".part") }?.forEach { if (it.name.substringBefore('.') !in used || it.name.endsWith(".strip.jpg")) it.delete() } // .strip.jpg is from 0.4
            File(dir, "stills").listFiles { f -> d.stills.none { it.id == f.name.substringBefore('.') } }?.forEach { it.delete() }
            mattes.tidy(d.media)
            motions.tidy(d.tracks())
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

    /** The pictures and the sounds of a timeline, for playing and exporting. Pieces whose file was not read yet are left out. */
    fun playables(c: Context, t: Timeline): Triple<List<Playable>, List<Playable>, List<Channel>> = playables(c, doc, t)
    fun playables(c: Context, d: Document, t: Timeline): Triple<List<Playable>, List<Playable>, List<Channel>> {
        val app = c.applicationContext
        fun ready(s: Segment) = d[s.media]?.takeIf { s.on && it.info != null && s.lengthUs > 0 }
        fun original(m: Media) = { app.contentResolver.openFileDescriptor(Uri.parse(m.uri), "r") ?: throw java.io.IOException("The original clip cannot be opened.") }
        val pictures = d.sheets(t).flatMap { it.files() }.mapIndexedNotNull { i, (x, covers, bare) ->
            val s = x.s; val m = ready(s) ?: return@mapIndexedNotNull null
            Playable(s.id, s.startUs, s.inUs, s.outUs, m.info!!.fps, 0f, "${m.id} ${if (m.proxy) m.proxySide else if (m.ready) -1 else -2}",
                { shown(m, app) }, null, 0, i, covers, if (m.ready) null else cameraYuv(m.info), s.speed, bare, m.info.durationUs)
        }
        val desk = Desk(t)
        val sounds = d.heard(t, desk).mapNotNull { h ->
            val s = h.s
            val m = d[s.media]?.takeIf { s.on && it.info != null && it.hasSound && s.lengthUs > 0 } ?: return@mapNotNull null
            // A clip that was matched with a separate recording is heard through that.
            val link = m.sound?.let { l -> d[l.media]?.let { it to l } }
            Playable(s.id, s.startUs, s.inUs, s.outUs, m.info!!.fps, s.volume, m.id, original(m), { sound(original(link?.first ?: m)) }, link?.second?.offsetUs ?: 0, speed = s.speed, ramps = h.ramps, strip = s.sound, to = h.to)
        }
        return Triple(pictures, sounds, desk.all)
    }
    /** How loud everything is and what its effects are set to, for a mix that is running. */
    fun tuning(t: Timeline): Mixdown.Tuning {
        val desk = Desk(t); val l = doc.heard(t, desk)
        val all = LinkedHashMap<String, Strip>()
        for (c in desk.all + l.flatMap { h -> generateSequence(h.to) { it.to } }) all[c.key] = c.strip
        return Mixdown.Tuning(all, l.associate { it.s.id to (it.s.volume to it.s.sound) })
    }

    /** The file whose pictures are shown: the proxy, or the camera file. */
    private fun shown(m: Media, app: Context) = if (m.proxy) ParcelFileDescriptor.open(proxyFile(m.id), ParcelFileDescriptor.MODE_READ_ONLY) else app.contentResolver.openFileDescriptor(Uri.parse(m.uri), "r") ?: throw java.io.IOException("The original clip cannot be opened.")
    internal fun picture(m: Media) = shown(m, app)

    /** Where the clip's subjects are in the frame at [us] of its file. */
    fun matte(m: Media, subject: Int, us: Long): Mattes.Three? { val s = m.subjects.firstOrNull { it.id == subject } ?: return null; return mattes.three(s, us, m.info?.fps ?: return null) }

    private val calm = object : LinkedHashMap<Any, Steadied>(16, .75f, true) { override fun removeEldestEntry(e: Map.Entry<Any, Steadied>) = size > 24 }
    private val working = HashSet<Any>()
    private val latest = HashMap<String, Steadied>()
    private val helper = Executors.newSingleThreadExecutor()

    /**
     * How the picture of a piece is steadied, or null if it is not. That takes a moment to work out for a long piece: with [wait]
     * this returns once it is done, and otherwise it gives what was there before and tells the listeners later.
     */
    fun steadied(s: Segment, m: Media, wait: Boolean = false): Steadied? {
        val x = s.steady?.takeIf { it.on && it.track != 0 } ?: return null
        val key = listOf(x, s.fromUs, s.toUs, m.shape)
        synchronized(calm) { calm[key]?.let { latest[s.id] = it; return it } }
        fun make(): Steadied? = motions[x.track]?.takeIf { it.media == m.id && it.move.isNotEmpty() }?.let { motion -> Steadied.of(motion, x, s.fromUs, s.toUs, m.shape.let { (w, h) -> w / h.toDouble() }).also { r -> synchronized(calm) { calm[key] = r; latest[s.id] = r; working.remove(key) } } }
        if (wait) return make()
        synchronized(calm) {
            if (working.add(key)) helper.execute { runCatching { make() }; main.post { listeners.toList().forEach { it() } } }
            return latest[s.id]
        }
    }

    /** What masks on a timeline follow but nobody followed yet, or only in part: the piece and the subject. */
    fun unfollowed(t: Timeline): List<Pair<Segment, Subject>> = doc.sheets(t).flatMap { it.files() }.flatMap { (x) ->
        // Where a transition looks beyond the ends of the file there is nothing to follow.
        val m = x.m; val s = x.s; val from = maxOf(0, s.fromUs); val to = minOf(s.toUs, m.info!!.durationUs)
        val used = x.recipe(s.startUs, { null }, s.fromUs) { null }.nodes.filter { it.on }.flatMap { n -> n.grade.layers.filter { it.shape == Shape.SUBJECT }.map { it.subject } }.toSet()
        m.subjects.filter { it.id in used && mattes.missing(it, from, to, m.info.fps).isNotEmpty() }.map { s to it }
    }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }

    fun proxyFile(id: String) = File(dir, "$id.mp4")
    private val stillDir = File(dir, "stills").apply { mkdirs() }
    fun stillFile(id: String) = File(stillDir, "$id.jpg")
    fun thumbFile(id: String) = File(dir, "$id.jpg")
    /** Small frames from all through the clip, in rows. */
    fun stripFile(id: String) = File(dir, "$id.frames.jpg")
    /** How loud the clip's sound is, a hundred times a second: see [app.frame.media.Waves]. */
    /** What is to be made into files, and what was. */
    val orders by lazy { Orders(File(dir, "queue.json")) }
    fun waveFile(id: String) = File(dir, "$id.wave")

    init { Fonts.dir = File(dir, "fonts") }
    private val titleFile = File(dir, "titles.json")
    /** The person's own templates, the newest first. They are there in every timeline. */
    var titles: List<Pair<String, Title>> = runCatching { org.json.JSONArray(titleFile.readText()).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { it.getString("name") to Title.fromJson(it.getJSONObject("title")) } } } }.getOrDefault(emptyList())
        private set(v) { field = v; writer.execute { runCatching { titleFile.writeText(org.json.JSONArray(v.map { (n, t) -> org.json.JSONObject().put("name", n).put("title", t.toJson()) }).toString()) } } }
    fun keepTitle(name: String, t: Title) { titles = listOf(name to t.copy(cue = null)) + titles.filter { it.first != name } }
    fun dropTitle(name: String) { titles = titles.filter { it.first != name } }

    private val compFile = File(dir, "composites.json")
    /** Composites and groups of tiles that the person kept, the newest first. Their times count from the start of a clip. */
    var comps: List<Pair<String, Comp>> = runCatching { org.json.JSONArray(compFile.readText()).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { it.getString("name") to Comp.fromJson(it.getJSONObject("comp")) } } } }.getOrDefault(emptyList())
        private set(v) { field = v; writer.execute { runCatching { val part = File(dir, "composites.part"); part.writeText(org.json.JSONArray(v.map { (n, c) -> org.json.JSONObject().put("name", n).put("comp", c.toJson()) }).toString()); part.renameTo(compFile) } } }
    fun keepComp(name: String, c: Comp) { comps = listOf(name to c) + comps.filter { it.first != name } }
    fun dropComp(name: String) { comps = comps.filter { it.first != name } }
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
        // FFmpeg's wrapper gives up with an OutOfMemoryError when the whole app holds more than four times the size of
        // Java's memory, 2 GB on most phones. Encoders alone may need that, and Android looks after the real limit.
        init { System.setProperty("org.bytedeco.javacpp.maxPhysicalBytes", "0") }
        @Synchronized fun get(c: Context) = one ?: Project(File(c.applicationContext.filesDir, "project").apply { mkdirs() }, c.applicationContext).also { one = it }

        fun sound(open: () -> ParcelFileDescriptor): FfmpegAudio {
            val fd = try { open() } catch (e: SecurityException) { throw java.io.IOException(e) }
            return try { FfmpegAudio("", fd.fd) { fd.close() } } catch (e: java.io.IOException) { fd.close(); throw e }
        }
    }
}
