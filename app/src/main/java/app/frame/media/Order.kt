package app.frame.media

import app.frame.Document
import app.frame.Rate
import app.frame.Segment
import app.frame.Timeline
import app.frame.color.Master
import org.json.JSONArray
import org.json.JSONObject

/** Kinds of files. [codec] is what FFmpeg calls the encoder, where Frame uses that. */
enum class Format(val label: String, val ext: String, val says: String, val picture: Boolean = true, val sound: Boolean = true, val codec: String = "") {
    H265("H.265", "mp4", "Small files in high quality. Phones, computers and YouTube take it."),
    H264("H.264", "mp4", "Plays everywhere. Always 8-bit."),
    AV1("AV1", "mp4", "The smallest files. Slow to make without a chip for it.", codec = "libsvtav1"),
    PRORES("ProRes", "mov", "Large files in 10-bit 4:2:2, to go on working with in other programs.", codec = "prores_ks"),
    PNG("PNG pictures", "png", "One picture for every frame, with 16 bits.", sound = false, codec = "png"),
    TIFF("TIFF pictures", "tif", "One picture for every frame, with 16 bits.", sound = false, codec = "tiff"),
    EXR("EXR pictures", "exr", "One picture for every frame, as linear light for visual effects.", sound = false, codec = "exr"),
    WAV("WAV sound", "wav", "Only the sound, exactly as mixed, with 24 bits.", picture = false),
    AAC("AAC sound", "m4a", "Only the sound, small.", picture = false, codec = "aac"),
    FLAC("FLAC sound", "flac", "Only the sound, exactly as mixed but smaller than WAV.", picture = false, codec = "flac");

    val series get() = picture && !sound
    val video get() = picture && sound
}

/** What a finished file is to be like. */
data class Order(
    val format: Format = Format.H265,
    /** The shorter side in pixels, or 0 for the timeline's. */
    val side: Int = 0,
    /** Width and height of another shape than the timeline's, such as 9 to 16, and whether the picture is cut to it or gets bars. */
    val shape: Pair<Int, Int>? = null, val fill: Boolean = true,
    val rate: Rate? = null,
    val ten: Boolean = true,
    /** Megabits a second, or 0 for what suits the size. */
    val mbps: Int = 0,
    /** Quality of ProRes, from 0 (Proxy) to 3 (HQ). */
    val prores: Int = 3,
    /** Null for what the timeline is graded for. */
    val kind: Master? = null,
    val burn: Boolean = true, val asFile: Boolean = false,
    /** A file for each clip of the lowest picture track. */
    val each: Boolean = false,
    /** Only a part of the timeline. */
    val fromUs: Long = 0, val toUs: Long = Long.MAX_VALUE,
    /** Writes the time, the clip's name or a text into the picture. */
    val time: Boolean = false, val clip: Boolean = false, val note: String = "", val top: Boolean = false,
) {
    fun size(t: Timeline): Pair<Int, Int> {
        val (a, b) = shape ?: (t.width to t.height); val short = if (side > 0) side else minOf(t.width, t.height)
        val k = short / minOf(a, b).toDouble()
        return even(a * k) to even(b * k)
    }
    fun rate(t: Timeline) = rate ?: t.rate
    fun kind(t: Timeline) = if (!format.video && !format.series) Master.SDR else if (format == Format.H264) Master.SDR else (kind ?: t.color.master)
    val deep get() = ten && format != Format.H264
    /** Bits a second for the encoder. */
    fun bits(w: Int, h: Int, fps: Double): Long = if (mbps > 0) mbps * 1_000_000L else
        ((if (minOf(w, h) > 1440) 100e6 else if (minOf(w, h) > 1080) 60e6 else if (minOf(w, h) > 720) 40e6 else 20e6) * (fps / 30).coerceAtLeast(1.0) * when (format) { Format.H264 -> 1.2; Format.AV1 -> .6; else -> 1.0 }).toLong()
    /** The part of a timeline that it covers, on whole frames. */
    fun span(t: Timeline): Pair<Long, Long> { val a = t.rate.snap(fromUs.coerceIn(0, t.endUs)); val b = if (toUs >= t.endUs) t.endUs else t.rate.snap(toUs); return if (b > a) a to b else 0L to t.endUs }
    /** What it makes: a name and a part of the timeline for every file. */
    fun parts(d: Document): List<Triple<String, Long, Long>> {
        val t = d.timeline; val (a, b) = span(t)
        if (!each) return listOf(Triple(t.name, a, b))
        val l = t.plain.firstOrNull { it.on && it.items.isNotEmpty() }?.items?.filter { it.on && it.startUs < b && it.endUs > a } ?: return emptyList()
        return l.mapIndexed { i, s: Segment -> Triple("%02d %s".format(i + 1, (d[s.media]?.name ?: "Clip").substringBeforeLast('.')), maxOf(a, s.startUs), minOf(b, s.endUs)) }
    }

    fun toJson(): JSONObject = JSONObject().put("format", format.name).put("side", side).put("shape", shape?.let { JSONArray(listOf(it.first, it.second)) }).put("fill", fill).put("rate", rate?.let { JSONArray(listOf(it.num, it.den)) })
        .put("ten", ten).put("mbps", mbps).put("prores", prores).put("kind", kind?.name).put("burn", burn).put("asFile", asFile).put("each", each).put("from", fromUs).put("to", toUs)
        .put("time", time).put("clip", clip).put("note", note).put("top", top)

    companion object {
        private fun even(v: Double) = maxOf(2, Math.round(v / 2).toInt() * 2)
        fun fromJson(j: JSONObject): Order {
            fun two(k: String) = j.optJSONArray(k)?.let { it.getInt(0) to it.getInt(1) }
            return Order(Format.entries.firstOrNull { it.name == j.optString("format") } ?: Format.H265, j.optInt("side"), two("shape"), j.optBoolean("fill", true), two("rate")?.let { Rate(it.first, it.second) }, j.optBoolean("ten", true), j.optInt("mbps"), j.optInt("prores", 3),
                Master.entries.firstOrNull { it.name == j.optString("kind") }, j.optBoolean("burn", true), j.optBoolean("asFile"), j.optBoolean("each"), j.optLong("from"), j.optLong("to", Long.MAX_VALUE), j.optBoolean("time"), j.optBoolean("clip"), j.optString("note"), j.optBoolean("top"))
        }
        private val TALL = 9 to 16
        /** Starting points for where videos go. They name no more than the usual size and quality there. */
        val PRESETS: List<Pair<String, Order>> = listOf(
            "Best quality" to Order(),
            "YouTube" to Order(burn = false, asFile = true),
            "TikTok" to Order(Format.H264, 1080, TALL, mbps = 20, kind = Master.SDR),
            "Instagram" to Order(Format.H264, 1080, TALL, rate = Rate(30), mbps = 16, kind = Master.SDR),
            "X" to Order(Format.H264, 1080, mbps = 25, kind = Master.SDR),
            "Master file" to Order(Format.PRORES, 0),
            "For review" to Order(Format.H264, 720, mbps = 6, kind = Master.SDR, time = true, clip = true),
        )
    }
}

/** An order in the queue, for a timeline of this project. */
class Task(val id: String, val name: String, val timeline: String, val order: Order, /** The project as it was when it was ordered. It is not kept when Frame is closed. */ val doc: Document?) {
    enum class State { WAITING, RUNNING, DONE, FAILED, STOPPED }
    @Volatile var state = State.WAITING
    /** How it went, for the list. */
    @Volatile var says = ""
    /** The phone is warm, so it goes slower. */
    @Volatile var cooling = false
    /** The finished files. */
    @Volatile var files: List<String> = emptyList()

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("timeline", timeline).put("order", order.toJson()).put("state", (if (state == State.RUNNING) State.STOPPED else state).name).put("says", says).put("files", JSONArray(files))
    companion object {
        fun fromJson(j: JSONObject) = Task(j.getString("id"), j.getString("name"), j.getString("timeline"), Order.fromJson(j.getJSONObject("order")), null).also { t ->
            t.state = State.valueOf(j.getString("state")).let { if (it == State.WAITING) State.STOPPED else it }; t.says = j.optString("says"); t.files = j.getJSONArray("files").let { a -> List(a.length()) { a.getString(it) } } }
    }
}

/** The queue of a project, and orders kept under a name. */
class Orders(private val file: java.io.File) {
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    var tasks: List<Task> = emptyList(); private set
    var own: List<Pair<String, Order>> = emptyList(); private set
    init {
        runCatching { val j = JSONObject(file.readText()); fun <T> all(k: String, f: (JSONObject) -> T) = j.getJSONArray(k).let { a -> List(a.length()) { f(a.getJSONObject(it)) } }
            tasks = all("tasks", Task::fromJson); own = all("own") { it.getString("name") to Order.fromJson(it.getJSONObject("order")) } }
    }
    fun listen(f: () -> Unit) { listeners += f }
    fun unlisten(f: () -> Unit) { listeners -= f }
    fun add(t: Task) { synchronized(this) { tasks = tasks + t }; changed() }
    /** Takes a task off the list. The file it made stays. */
    fun drop(id: String) { synchronized(this) { tasks = tasks.filter { it.id != id } }; changed() }
    fun keep(name: String, o: Order) { own = own.filter { it.first != name } + (name to o); changed() }
    fun forget(name: String) { own = own.filter { it.first != name }; changed() }
    @Synchronized fun changed() {
        val part = java.io.File(file.path + ".part")
        runCatching { part.writeText(JSONObject().put("tasks", JSONArray(tasks.map { it.toJson() })).put("own", JSONArray(own.map { JSONObject().put("name", it.first).put("order", it.second.toJson()) })).toString()); part.renameTo(file) }
        listeners.forEach { it() }
    }
}
