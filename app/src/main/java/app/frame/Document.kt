package app.frame

import app.frame.color.Footage
import app.frame.color.Grade
import app.frame.color.Levels
import app.frame.color.Log
import app.frame.media.VideoInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Take(val label: String) { NONE("No tag"), GOOD("Good take"), REJECTED("Rejected") }

/** Sound for a clip from a separate recording: [media] at [offsetUs] past the clip's own time. */
data class SoundLink(val media: String, val offsetUs: Long)

/** An imported file. The camera file stays where it is; only the proxy and thumbnail are ours. */
data class Media(
    val id: String, val uri: String, val name: String, val info: VideoInfo? = null,
    val proxy: Boolean = false, val ready: Boolean = false, val error: String? = null,
    val log: Log = Log.SLOG3_CINE, val levels: Levels = Levels.AUTO,
    /** A sound recording without a picture. */
    val soundOnly: Boolean = false,
    /** What the camera noted, such as its name and lens. Null until the file has been read for it. */
    val notes: Map<String, String>? = null,
    val bin: String? = null, val rating: Int = 0, val take: Take = Take.NONE,
    val sound: SoundLink? = null,
    /** Shorter side of the proxy; 0 is the clip's own size. */
    val proxySide: Int = 1080,
) {
    val footage get() = Footage(log, levels, info?.fullRange == false)
}

/** One step of a clip's grade. */
data class Node(val id: String, val grade: Grade = Grade())

/** A piece of a file on the timeline. [outUs] is -1 until the file has been read. [nodes] run one after another. */
data class Segment(val id: String, val media: String, val inUs: Long = 0, val outUs: Long = -1, val nodes: List<Node>, val volume: Float = 1f) {
    constructor(id: String, media: String, inUs: Long = 0, outUs: Long = -1, grade: Grade = Grade(), volume: Float = 1f) : this(id, media, inUs, outUs, listOf(Node("1", grade)), volume)

    val lengthUs get() = maxOf(0L, outUs - inUs)
    /** The grade the controls work on, until there is a node editor to choose another. */
    val grade get() = nodes[0].grade
    fun with(g: Grade) = copy(nodes = listOf(nodes[0].copy(grade = g)) + nodes.drop(1))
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

/** Which clips to show. Empty fields let everything through. */
data class Filter(val text: String = "", val rating: Int = 0, val take: Take? = null, val log: Log? = null, val unused: Boolean = false) {
    fun shows(m: Media, used: Set<String>) = m.rating >= rating && (take == null || m.take == take) && (log == null || (m.log == log && !m.soundOnly)) && !(unused && m.id in used) &&
        text.lowercase().split(' ').all { w -> w.isEmpty() || w in m.name.lowercase() || m.notes?.values?.any { w in it.lowercase() } == true }
}

/** A place for clips, or with a [filter] a smart bin that fills itself. */
data class Bin(val id: String, val name: String, val filter: Filter? = null)

enum class Kind { VIDEO, AUDIO }

/** Pieces that play one after another. */
data class Lane(val id: String, val kind: Kind = Kind.VIDEO, val items: List<Segment> = emptyList())

data class Timeline(val id: String, val name: String, val lanes: List<Lane>)

/** Everything a project file holds. It never changes: every edit makes a new one that shares whatever stayed the same. */
data class Document(val media: List<Media> = emptyList(), val timelines: List<Timeline> = listOf(Timeline("1", "Timeline 1", listOf(Lane("1")))), val open: String = timelines[0].id,
    val bins: List<Bin> = emptyList()) {
    val timeline get() = timelines.first { it.id == open }
    /** The main picture lane of the open timeline. */
    val segments get() = timeline.lanes.first { it.kind == Kind.VIDEO }.items

    operator fun get(id: String?) = media.firstOrNull { it.id == id }

    private fun mapItems(f: (Lane) -> List<Segment>) = copy(timelines = timelines.map { t -> t.copy(lanes = t.lanes.map { l -> f(l).let { if (it == l.items) l else l.copy(items = it) } }) })

    fun withSegments(l: List<Segment>): Document {
        val lane = timeline.lanes.first { it.kind == Kind.VIDEO }
        return copy(timelines = timelines.map { t -> if (t.id != open) t else t.copy(lanes = t.lanes.map { if (it === lane) it.copy(items = l) else it }) })
    }
    fun withMedia(id: String, f: (Media) -> Media) = copy(media = media.map { if (it.id == id) f(it) else it })
    fun without(id: String) = copy(media = media.filter { it.id != id })
    fun used() = timelines.flatMap { t -> t.lanes.flatMap { l -> l.items.map { it.media } } }.toSet()

    /** Pieces added before their file was read get their length once it is known. Whatever points to a forgotten file or bin goes. */
    fun settled(): Document {
        val ids = media.mapTo(HashSet()) { it.id }
        val places = bins.mapTo(HashSet()) { it.id }
        val m = media.map { if ((it.sound == null || it.sound.media in ids) && (it.bin == null || it.bin in places)) it else it.copy(sound = it.sound?.takeIf { s -> s.media in ids }, bin = it.bin?.takeIf { b -> b in places }) }
        return (if (m == media) this else copy(media = m)).settleItems()
    }
    private fun settleItems() = mapItems { l -> l.items.map { if (it.outUs < 0) it.copy(outUs = get(it.media)?.info?.durationUs ?: -1) else it }.filter { get(it.media) != null } }

    fun toJson(): JSONObject = JSONObject().put("version", VERSION).put("open", open)
        .put("media", JSONArray(media.map { c ->
            JSONObject().put("id", c.id).put("uri", c.uri).put("name", c.name).put("info", c.info?.toJson())
                .put("proxy", c.proxy).put("ready", c.ready).put("error", c.error).put("log", c.log.name).put("levels", c.levels.name)
                .put("soundOnly", c.soundOnly).put("notes", c.notes?.let { JSONObject(it) }).put("bin", c.bin).put("rating", c.rating).put("take", c.take.name)
                .put("sound", c.sound?.let { JSONObject().put("media", it.media).put("offset", it.offsetUs) }).put("proxySide", c.proxySide)
        }))
        .put("bins", JSONArray(bins.map { b -> JSONObject().put("id", b.id).put("name", b.name).put("filter", b.filter?.let {
            JSONObject().put("text", it.text).put("rating", it.rating).put("take", it.take?.name).put("log", it.log?.name).put("unused", it.unused) }) }))
        .put("timelines", JSONArray(timelines.map { t -> JSONObject().put("id", t.id).put("name", t.name).put("tracks", JSONArray(t.lanes.map { l ->
            JSONObject().put("id", l.id).put("kind", l.kind.name).put("items", JSONArray(l.items.map {
                JSONObject().put("id", it.id).put("media", it.media).put("in", it.inUs).put("out", it.outUs).put("volume", it.volume.toDouble())
                    .put("nodes", JSONArray(it.nodes.map { n -> JSONObject().put("id", n.id).put("grade", n.grade.toJson()) }))
            }))
        })) }))

    companion object {
        const val VERSION = 3

        private fun <T> JSONArray.map(f: (JSONObject) -> T) = List(length()) { f(getJSONObject(it)) }

        private fun media(o: JSONObject, log: Log = Log.valueOf(o.getString("log")), levels: Levels = Levels.valueOf(o.getString("levels"))) =
            Media(o.getString("id"), o.getString("uri"), o.getString("name"), o.optJSONObject("info")?.let(VideoInfo::fromJson),
                o.optBoolean("proxy"), o.optBoolean("ready"), o.optString("error").ifEmpty { null }, log, levels,
                o.optBoolean("soundOnly"), o.optJSONObject("notes")?.let { n -> n.keys().asSequence().associateWith { n.getString(it) } }, o.optString("bin").ifEmpty { null }, o.optInt("rating"),
                Take.valueOf(o.optString("take", "NONE")), o.optJSONObject("sound")?.let { SoundLink(it.getString("media"), it.getLong("offset")) }, o.optInt("proxySide", 1080))

        private fun bin(o: JSONObject) = Bin(o.getString("id"), o.getString("name"), o.optJSONObject("filter")?.let {
            Filter(it.optString("text"), it.optInt("rating"), it.optString("take").ifEmpty { null }?.let(Take::valueOf), it.optString("log").ifEmpty { null }?.let(Log::valueOf), it.optBoolean("unused")) })

        /** Reads any version Frame has ever written. App versions 0.1 and 0.2 did not number their files; format 2 (0.3) had no media pool. */
        fun fromJson(j: JSONObject): Document = when {
            j.optInt("version") > VERSION -> throw IllegalArgumentException("This project was saved by a newer version of Frame.")
            j.has("clips") -> version01(j.getJSONArray("clips"))
            j.has("segments") -> Document(j.getJSONArray("media").map { media(it) }).withSegments(j.getJSONArray("segments").map {
                Segment(it.getString("id"), it.getString("media"), it.getLong("in"), it.getLong("out"), Grade.fromJson(it.getJSONObject("grade")), it.optDouble("volume", 1.0).toFloat()) })
            else -> Document(j.getJSONArray("media").map { media(it) }, j.getJSONArray("timelines").map { t ->
                Timeline(t.getString("id"), t.getString("name"), t.getJSONArray("tracks").map { l ->
                    Lane(l.getString("id"), Kind.valueOf(l.getString("kind")), l.getJSONArray("items").map {
                        Segment(it.getString("id"), it.getString("media"), it.getLong("in"), it.getLong("out"),
                            it.getJSONArray("nodes").map { n -> Node(n.getString("id"), Grade.fromJson(n.getJSONObject("grade"))) }, it.getDouble("volume").toFloat())
                    })
                })
            }, j.getString("open"), j.optJSONArray("bins")?.map(::bin) ?: emptyList())
        }

        /** One grade per file and no timeline. LUTs were always fed S-Log3 / S-Gamut3.Cine then. */
        private fun version01(clips: JSONArray): Document {
            val media = clips.map { val g = it.getJSONObject("grade")
                media(it, if (g.optString("gamut") == "S_GAMUT3") Log.SLOG3 else Log.SLOG3_CINE, if (g.optBoolean("expandLevels")) Levels.EXPAND else Levels.AUTO) }
            return Document(media).withSegments(clips.map { it }.zip(media) { o, m ->
                Segment(m.id, m.id, 0, m.info?.durationUs ?: -1, Grade.fromJson(o.getJSONObject("grade")).copy(lutSLog3 = true)) })
        }
    }
}

/**
 * The document with every step that led to it. An edit's command is the pair of documents around it: applying it puts back
 * one, reverting it the other, so no edit can ever undo wrongly. The documents share their unchanged parts.
 */
class History(var now: Document) {
    private val past = ArrayList<Document>()
    private val future = ArrayList<Document>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    /** Something the person did. */
    fun change(f: (Document) -> Document): Boolean {
        val next = f(now).settled()
        if (next == now) return false
        past += now; future.clear(); now = next
        return true
    }

    /** Something Frame found out, such as a finished proxy. It holds for every step, so undo never takes it back. */
    fun amend(f: (Document) -> Document) {
        val g = { d: Document -> f(d).settled() }
        now = g(now); past.replaceAll(g); future.replaceAll(g)
    }

    fun undo() = move(past, future)
    fun redo() = move(future, past)
    private fun move(from: MutableList<Document>, to: MutableList<Document>): Boolean {
        to += now.also { now = from.removeLastOrNull() ?: return false }
        return true
    }
}
