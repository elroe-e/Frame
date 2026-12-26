package app.frame

import app.frame.ai.Tap
import app.frame.color.Footage
import app.frame.comp.Comp
import app.frame.color.Grade
import app.frame.color.Levels
import app.frame.color.Layer
import app.frame.color.Look
import app.frame.color.Shape
import app.frame.color.Log
import app.frame.color.Cube
import app.frame.color.Management
import app.frame.color.Master
import app.frame.color.Node
import app.frame.color.Output
import app.frame.color.Tool
import app.frame.color.Recipe
import app.frame.color.chain
import app.frame.media.VideoInfo
import app.frame.motion.Calm
import app.frame.motion.Motion
import app.frame.motion.Steady
import app.frame.motion.middle
import app.frame.motion.moved
import app.frame.sound.Bus
import app.frame.sound.Strip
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
    /** The part chosen in the source viewer; -1 is the clip's own start or end. */
    val markIn: Long = -1, val markOut: Long = -1,
    /** Goes to the end of the timeline as soon as its length is known. */
    val place: Boolean = false,
    /** Grades that every piece of this clip can share. */
    val grades: List<Version> = emptyList(),
    /** What masks follow in this clip. */
    val subjects: List<Subject> = emptyList(),
) {
    /** The phone cannot play the camera file smoothly, and there is no proxy. */
    val bare get() = !ready && !soundOnly && info != null && error == null
    val hasSound get() = soundOnly || info?.hasAudio == true || sound != null
    /** Width and height the way the clip is meant to be seen. */
    val shape get() = info?.takeIf { it.width > 0 }?.let { if (it.rotation % 180 != 0) it.height to it.width else it.width to it.height } ?: (16 to 9)
    val footage get() = Footage(log, levels, info?.fullRange == false)
}

/** The taps on one frame, at [us] of the file. [base] names the mask that they correct, or is null when they stand for themselves. */
data class Mark(val us: Long, val taps: List<Tap>, val base: String? = null)

/** A person or thing that masks can follow. [marks] are in order of time. The masks that follow from them are files that can be made again. */
data class Subject(val id: Int, val marks: List<Mark> = emptyList()) {
    fun with(m: Mark) = copy(marks = (marks.filter { it.us != m.us } + m).sortedBy { it.us })
    fun without(us: Long) = copy(marks = marks.filter { it.us != us })

    companion object {
        /** Numbers that a mask can hold exactly, and that no other clip's subject has by chance. */
        fun newId() = 1 + kotlin.random.Random.nextInt(0xfffffe)
    }
}

/** A grade kept under a name: its nodes and its output, or null for the timeline's. */
data class Version(val id: String, val name: String, val nodes: List<Node>, val out: Output? = null)

/** Clips that are graded together: [pre] runs before each clip's own nodes and [post] after them. */
data class Group(val id: String, val name: String, val pre: List<Node> = emptyList(), val post: List<Node> = emptyList())

/** A picture kept for comparing, with the grade that made it. The picture itself is a file named after the [id]. */
data class Still(val id: String, val name: String, val nodes: List<Node>, val out: Output)

enum class Blend(val label: String) { NORMAL("Normal"), MULTIPLY("Multiply"), SCREEN("Screen"), OVERLAY("Overlay"), SOFT("Soft light"), ADD("Add"), DARKEN("Darken"), LIGHTEN("Lighten"), DIFFERENCE("Difference") }

/**
 * A piece of a file on a track, from [startUs] of the timeline. [inUs] and [outUs] are times in the file, unless it has a [speed]. All times are whole
 * microseconds that stand for exact frames: see [Rate]. A picture's [nodes] are the graph of its grade. Pieces with the same
 * [link], such as a clip's picture and its sound, are chosen, moved and cut together.
 */
data class Segment(
    val id: String, val media: String, val inUs: Long = 0, val outUs: Long = -1, val nodes: List<Node>, val volume: Float = 1f,
    val startUs: Long = 0, val link: String? = null, val on: Boolean = true,
    val opacity: Float = 1f, val blend: Blend = Blend.NORMAL,
    /** Covers the whole frame and loses what sticks out, instead of showing all of the clip with bars. */
    val fill: Boolean = false,
    /** What happens after the nodes, or null for what the timeline does. */
    val out: Output? = null,
    /** This piece's own grades, and which one [nodes] and [out] belong to. The one in use is only brought up to date here when another is chosen. */
    val versions: List<Version> = emptyList(), val version: String? = null,
    /** True when [version] is one of the clip's shared [Media.grades]. */
    val shared: Boolean = false,
    /** The timeline's [Group] this piece is in. */
    val group: String? = null,
    /** Takes the shaking out of the picture. */
    val steady: Steady? = null,
    /** Nodes after its own that only one kind of video gets, so that HDR and normal video can be finished differently. */
    val trims: Map<Master, List<Node>> = emptyMap(),
    /** How fast it runs, or null for the speed it was recorded at. [inUs] and [outUs] are then times of the clip as it runs. */
    val speed: Speed? = null,
    /** Where the picture goes in the frame. */
    val pose: Pose = Pose(),
    /** What Frame draws for a piece without a file, see [Made]. */
    val paint: Paint? = null,
    /** The text of a title or of a line of subtitles. */
    val title: Title? = null,
    /** The transition into it, from the piece before if that ends where this one starts, and the one out of it into nothing. */
    val intro: Passing? = null, val outro: Passing? = null,
    /** What the sound goes through before it gets to its track. */
    val sound: Strip? = null,
    /** Effects that work on the graded picture, in this order. Their keys count like those of the nodes. */
    val effects: List<Node> = emptyList(),
    /** Corners, border and shadow. */
    val decor: Decor? = null,
    /** What is made of the picture before its nodes get it. Its keys count like those of the nodes. */
    val comp: Comp? = null,
) {
    constructor(id: String, media: String, inUs: Long = 0, outUs: Long = -1, grade: Grade = Grade(), volume: Float = 1f) : this(id, media, inUs, outUs, listOf(Node("1", grade)), volume)

    val lengthUs get() = maxOf(0L, outUs - inUs)
    val endUs get() = startUs + lengthUs
    /** The moment of the file that is on screen at a time of the timeline. Keys count from the start of the file. */
    fun mediaTime(us: Long) = clock(us).let { speed?.file(it) ?: it }
    /** The time of the clip as it runs, see [Speed]. */
    fun clock(us: Long) = us - startUs + inUs
    /** The time of the timeline at which a moment of the file shows. */
    fun timeOf(fileUs: Long) = (speed?.clockOf(fileUs) ?: fileUs) - inUs + startUs
    /** The stretch of the file that is used. */
    val fromUs get() = speed?.let { if (it.back > 0) maxOf(0, it.back - it.place(outUs)) else it.place(inUs) } ?: inUs
    val toUs get() = speed?.let { maxOf(fromUs + 1, if (it.back > 0) it.back - it.place(inUs) else it.place(outUs)) } ?: outUs
    /** How long the whole clip is as it runs, for a file of that length. */
    fun wholeUs(fileUs: Long) = speed?.clock(fileUs) ?: fileUs
}

fun newId() = UUID.randomUUID().toString()

/** Frames per second as a fraction, such as 24000/1001. Times are kept as whole microseconds, and every one of them is some frame's. */
data class Rate(val num: Int, val den: Int = 1) {
    val fps get() = num.toDouble() / den
    val label get() = "%.3f".format(java.util.Locale.ROOT, fps).trimEnd('0').trimEnd('.')
    fun us(frame: Long) = Math.floorDiv(frame * 2_000_000 * den + num, 2L * num)
    /** The frame nearest to a time. */
    fun frame(us: Long) = Math.floorDiv(us * 2 * num + 1_000_000L * den, 2_000_000L * den)
    fun snap(us: Long) = us(frame(us))
    /** The last frame that starts no later than a time. */
    fun floor(us: Long) = frame(us).let { if (us(it) > us) us(it - 1) else us(it) }

    companion object {
        val ALL = listOf(Rate(24000, 1001), Rate(24), Rate(25), Rate(30000, 1001), Rate(30), Rate(48), Rate(50), Rate(60000, 1001), Rate(60), Rate(100), Rate(120000, 1001), Rate(120))
        fun of(fps: Double) = ALL.minBy { kotlin.math.abs(kotlin.math.ln(it.fps / fps.coerceIn(1.0, 1000.0))) }
    }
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

/** Pieces in order of time that never overlap. Later video lanes lie on top. */
data class Lane(
    val id: String, val kind: Kind = Kind.VIDEO, val items: List<Segment> = emptyList(),
    /** Shown or heard at all. */
    val on: Boolean = true, val locked: Boolean = false, val solo: Boolean = false,
    /** New clips go here. */
    val target: Boolean = false,
    /** Makes this a track of subtitles, which all look like this. */
    val caps: Words? = null,
    /** Fader, side and effects of an audio track, and the submix it goes to, or null for the main one. */
    val strip: Strip = Strip(), val bus: String? = null,
)

data class Marker(val id: String, val us: Long, val color: Int = 0, val note: String = "")

/** [width] is 0 until the first clip decides the size and frame rate. */
data class Timeline(
    val id: String, val name: String, val lanes: List<Lane>, val width: Int = 0, val height: Int = 0, val rate: Rate = Rate(25),
    val markers: List<Marker> = emptyList(),
    val color: Management = Management(), val groups: List<Group> = emptyList(),
    /** A grade over every picture of the timeline. Its keys count from the timeline's start. */
    val nodes: List<Node> = emptyList(),
    /** Lives only inside of a compound clip, and goes when that is gone. */
    val nest: Boolean = false,
    /** Submixes, and what everything goes through at the end. */
    val buses: List<Bus> = emptyList(), val main: Strip = Strip(),
) {
    val video get() = lanes.filter { it.kind == Kind.VIDEO }
    /** The video tracks that take clips, which are all but those of subtitles. */
    val plain get() = lanes.filter { it.kind == Kind.VIDEO && it.caps == null }
    val audio get() = lanes.filter { it.kind == Kind.AUDIO }
    val items get() = lanes.flatMap { it.items }
    val endUs get() = lanes.maxOfOrNull { it.items.lastOrNull()?.endUs ?: 0 } ?: 0
    /** Audio lanes that are heard: the soloed ones if there are any. */
    val heard get() = audio.filter { it.on }.let { l -> if (audio.any { it.solo }) audio.filter { it.solo } else l }

    operator fun get(id: String?) = if (id == null) null else lanes.firstNotNullOfOrNull { l -> l.items.firstOrNull { it.id == id } }
    fun laneOf(id: String?) = lanes.firstOrNull { l -> l.items.any { it.id == id } }
    fun map(f: (Segment) -> Segment) = copy(lanes = lanes.map { l -> l.copy(items = l.items.map(f)) })
    fun change(id: String?, f: (Segment) -> Segment) = map { if (it.id == id) f(it) else it }

    /**
     * Everything that makes the picture of a piece at one moment of the timeline. [shown] is the time in the file of the frame
     * that is there, where windows find their place in a [motion].
     */
    fun recipe(s: Segment, m: Media, us: Long, motion: (Int) -> Motion? = { null }, shown: Long = s.mediaTime(us), master: Master = color.master,
        /** For a piece in a compound clip: how much later its own times are there, and the nodes over the timelines around it, as they are now. */
        laterUs: Long = 0, around: List<List<Node>> = emptyList(), cube: (String) -> Cube?): Recipe {
        val g = groups.firstOrNull { it.id == s.group }
        val t = s.mediaTime(us)
        val out = s.out ?: color.output
        val aspect = m.shape.let { (w, h) -> w / h.toDouble() }
        fun follow(l: Layer): Layer = motion(l.track)?.takeIf { it.media == m.id && l.shape != Shape.SUBJECT }?.let { x -> l.middle(aspect).let { (u, v) -> l.moved(x.at(shown, l.use, u, v), aspect) } } ?: l
        val own = s.nodes.map { it.at(t) }.map { n -> if (n.grade.layers.none { it.track != 0 }) n else n.copy(grade = n.grade.copy(layers = n.grade.layers.map(::follow))) }
        // Some effects move by themselves, also where nothing has keys.
        val trim = (s.trims[master] ?: emptyList()).map { it.at(t) }
        // What lies below an adjustment, or inside of a compound clip, had the nodes over the whole timeline already.
        val all = if (s.finished) emptyList() else (listOf(nodes.map { it.at(us - laterUs) }) + around).filter { it.isNotEmpty() }.mapIndexed { i, l -> (if (i == 0) "all" else "all$i") to l }
        val fx = s.effects.map { it.at(t) }
        val nodes = if (g == null && all.isEmpty() && trim.isEmpty() && fx.isEmpty()) own
            else chain("pre" to (g?.pre ?: emptyList()).map { it.at(t) }, "" to own, "trim" to trim, "post" to (g?.post ?: emptyList()).map { it.at(t) }, "fx" to fx, *all.toTypedArray())
        if (s.finished) return Recipe(nodes, out = Output(Look.LOG), working = null, master = master, peak = color.peak, done = true)
        return Recipe(nodes, m.footage, out, if (out.look == Look.LUT) cube(out.lut) else null, color.working, master, color.peak)
    }

    companion object {
        fun empty(id: String, name: String) = Timeline(id, name, listOf(Lane("v1", target = true), Lane("a1", Kind.AUDIO, target = true)))
    }
}

/** Everything a project file holds. It never changes: every edit makes a new one that shares whatever stayed the same. */
data class Document(val media: List<Media> = emptyList(), val timelines: List<Timeline> = listOf(Timeline.empty("1", "Timeline 1")), val open: String = timelines[0].id,
    val bins: List<Bin> = emptyList(), val stills: List<Still> = emptyList()) {
    val timeline get() = timelines.first { it.id == open }
    /** The bottom picture lane of the open timeline. */
    val segments get() = timeline.video.first().items

    operator fun get(id: String?): Media? = if (id?.startsWith("*") == true) made(id) else media.firstOrNull { it.id == id }

    fun withTimeline(t: Timeline) = copy(timelines = timelines.map { if (it.id == t.id) t else it })

    /** Lays pieces end to end on the first lane, each with its sound beside it. Older projects were made this way. */
    fun withSegments(l: List<Segment>): Document {
        var t = timeline.copy(lanes = Timeline.empty("", "").lanes)
        l.firstNotNullOfOrNull { get(it.media)?.takeIf { m -> m.info != null && !m.soundOnly } }?.let { t = t.shaped(it) }
        val v = ArrayList<Segment>(); val a = ArrayList<Segment>()
        var end = 0L // before rounding, so that rounding never adds up
        for (s in l) {
            val m = get(s.media) ?: continue
            val out = if (s.outUs >= 0) s.outUs else m.info?.durationUs ?: continue
            val from = t.rate.snap(end)
            end += out - s.inUs
            val to = t.rate.snap(end)
            if (to <= from) continue
            val link = if (m.hasSound) s.id else null
            v += s.copy(startUs = from, outUs = s.inUs + to - from, link = link)
            if (link != null) a += Segment("${s.id}.a", s.media, s.inUs, s.inUs + to - from, volume = s.volume).copy(startUs = from, link = link)
        }
        return withTimeline(t.copy(lanes = listOf(t.lanes[0].copy(items = v), t.lanes[1].copy(items = a))))
    }
    /** Changes a subject of a clip, or adds it. One without marks is gone. */
    fun withSubject(media: String, id: Int, f: (Subject) -> Subject) = withMedia(media) { m -> val s = f(m.subjects.firstOrNull { it.id == id } ?: Subject(id))
        m.copy(subjects = if (s.marks.isEmpty()) m.subjects.filter { it.id != id } else if (m.subjects.any { it.id == id }) m.subjects.map { if (it.id == id) s else it } else m.subjects + s) }
    fun withMedia(id: String, f: (Media) -> Media) = copy(media = media.map { if (it.id == id) f(it) else it })

    /** Keeps the grade of a piece in the version it belongs to. Every piece that uses a shared version changes with it. */
    fun synced(id: String): Document {
        val s = timeline[id]?.takeIf { it.version != null } ?: return this
        fun List<Version>.with() = map { if (it.id == s.version) it.copy(nodes = s.nodes, out = s.out) else it }
        if (!s.shared) return withTimeline(timeline.change(id) { it.copy(versions = it.versions.with()) })
        return withMedia(s.media) { it.copy(grades = it.grades.with()) }.copy(timelines = timelines.map { t -> t.map { if (it.shared && it.media == s.media && it.version == s.version) it.copy(nodes = s.nodes, out = s.out) else it } })
    }

    /** Starts a new version from the grade as it is, for this piece alone or for all pieces of the clip that choose it. */
    fun newVersion(id: String, name: String, share: Boolean, version: String): Document {
        if (share && timeline[id]?.made == true) return newVersion(id, name, false, version) // no other piece could use it
        var d = synced(id)
        // The first grade of a piece only becomes a version once there is a second one.
        val s = (d.timeline[id] ?: return this).let { if (it.version != null) it else it.copy(versions = listOf(Version("1", "Version 1", it.nodes, it.out)), version = "1") }
        val v = Version(version, name, s.nodes, s.out)
        if (share) d = d.withMedia(s.media) { it.copy(grades = it.grades + v) }
        return d.withTimeline(d.timeline.change(id) { s.copy(version = version, shared = share, versions = if (share) s.versions else s.versions + v) })
    }

    fun useVersion(id: String, version: String, share: Boolean): Document {
        val d = synced(id)
        val s = d.timeline[id] ?: return this
        val v = (if (share) d[s.media]!!.grades else s.versions).firstOrNull { it.id == version } ?: return this
        return d.withTimeline(d.timeline.change(id) { it.copy(nodes = v.nodes, out = v.out, version = v.id, shared = share) })
    }

    /** Forgets a version that is not in use here. Other pieces that used a shared one keep its grade as their own. */
    fun dropVersion(id: String, version: String, share: Boolean): Document {
        val s = timeline[id] ?: return this
        if (s.version == version && s.shared == share) return this
        if (!share) return withTimeline(timeline.change(id) { it.copy(versions = it.versions.filter { v -> v.id != version }) })
        return withMedia(s.media) { it.copy(grades = it.grades.filter { v -> v.id != version }) }.copy(timelines = timelines.map { t -> t.map {
            if (it.shared && it.media == s.media && it.version == version) it.copy(shared = false, version = null, versions = emptyList()) else it } })
    }
    fun without(id: String) = copy(media = media.filter { it.id != id })
    /** The movements that anything here still goes by. */
    fun tracks(): Set<Int> {
        val nodes = timelines.flatMap { t -> t.nodes + t.groups.flatMap { it.pre + it.post } + t.items.flatMap { s -> s.nodes + s.trims.values.flatten() + s.versions.flatMap { it.nodes } } } + media.flatMap { m -> m.grades.flatMap { it.nodes } } + stills.flatMap { it.nodes }
        return (nodes.flatMap { n -> n.layers().map { it.track } } + timelines.flatMap { t -> t.items.flatMap { listOfNotNull(it.steady?.track) + (it.comp?.tracks ?: emptyList()) } }).toSet()
    }
    fun used() = timelines.flatMap { t -> t.items.map { it.media } }.toSet()

    /** Clips waiting for a place get it once their length is known. Whatever points to a forgotten file or bin goes. */
    fun settled(): Document {
        val ids = media.mapTo(HashSet()) { it.id }; val lines = timelines.mapTo(HashSet()) { it.id }
        fun there(s: Segment) = if (s.made) s.line.let { it == null || it in lines } else s.media in ids
        val places = bins.mapTo(HashSet()) { it.id }
        val m = media.map { if ((it.sound == null || it.sound.media in ids) && (it.bin == null || it.bin in places)) it else it.copy(sound = it.sound?.takeIf { s -> s.media in ids }, bin = it.bin?.takeIf { b -> b in places }) }
        var d = if (m == media) this else copy(media = m)
        if (timelines.any { t -> t.lanes.any { l -> !l.items.all(::there) } })
            d = d.copy(timelines = d.timelines.map { t -> t.copy(lanes = t.lanes.map { l -> l.copy(items = l.items.filter(::there)) }) })
        // A compound clip that is nowhere any more takes its timeline with it.
        while (d.timelines.any { it.nest }) { val used = d.timelines.flatMap { t -> t.items.mapNotNull { it.line } }.toSet(); val left = d.timelines.filter { !it.nest || it.id == d.open || it.id in used }; if (left.size == d.timelines.size) break; d = d.copy(timelines = left) }
        // In the order they were added, so one that is read quickly does not overtake the others.
        while (true) {
            val next = d.media.firstOrNull { it.place } ?: return d
            if (next.info == null) return d
            // The name of the piece follows from the clip's, because this runs again for every step of the undo history.
            d = d.withMedia(next.id) { it.copy(place = false) }.let { x -> try { x.withTimeline(x.timeline.append(next.copy(place = false), next.id)) } catch (e: Refused) { x } } // too short for a single frame: it stays in the pool
        }
    }

    fun toJson(): JSONObject = JSONObject().put("version", VERSION).put("open", open)
        .put("media", JSONArray(media.map { c ->
            JSONObject().put("id", c.id).put("uri", c.uri).put("name", c.name).put("info", c.info?.toJson())
                .put("proxy", c.proxy).put("ready", c.ready).put("error", c.error).put("log", c.log.name).put("levels", c.levels.name)
                .put("soundOnly", c.soundOnly).put("notes", c.notes?.let { JSONObject(it) }).put("bin", c.bin).put("rating", c.rating).put("take", c.take.name)
                .put("sound", c.sound?.let { JSONObject().put("media", it.media).put("offset", it.offsetUs) }).put("proxySide", c.proxySide)
                .put("markIn", c.markIn).put("markOut", c.markOut).put("place", c.place).put("grades", json(c.grades)).put("subjects", JSONArray(c.subjects.map { x -> JSONObject().put("id", x.id).put("marks", JSONArray(x.marks.map { m -> JSONObject().put("at", m.us).put("base", m.base).put("taps", JSONArray(m.taps.flatMap { listOf(it.x.toDouble(), it.y.toDouble(), if (it.on) 1 else 0) })) })) }))
        }))
        .put("stills", JSONArray(stills.map { JSONObject().put("id", it.id).put("name", it.name).put("nodes", graph(it.nodes)).put("out", it.out.toJson()) }))
        .put("bins", JSONArray(bins.map { b -> JSONObject().put("id", b.id).put("name", b.name).put("filter", b.filter?.let {
            JSONObject().put("text", it.text).put("rating", it.rating).put("take", it.take?.name).put("log", it.log?.name).put("unused", it.unused) }) }))
        .put("timelines", JSONArray(timelines.map { t -> JSONObject().put("id", t.id).put("name", t.name).put("nest", t.nest).put("main", if (t.main == Strip()) null else t.main.toJson()).put("buses", JSONArray(t.buses.map { JSONObject().put("id", it.id).put("name", it.name).put("strip", it.strip.toJson()) }))
            .put("width", t.width).put("height", t.height).put("rate", t.rate.num).put("per", t.rate.den)
            .put("working", t.color.working?.name).put("output", t.color.output.toJson()).put("master", t.color.master.name).put("peak", t.color.peak).put("nodes", graph(t.nodes))
            .put("groups", JSONArray(t.groups.map { JSONObject().put("id", it.id).put("name", it.name).put("pre", graph(it.pre)).put("post", graph(it.post)) }))
            .put("markers", JSONArray(t.markers.map { JSONObject().put("id", it.id).put("at", it.us).put("color", it.color).put("note", it.note) }))
            .put("tracks", JSONArray(t.lanes.map { l ->
                JSONObject().put("id", l.id).put("kind", l.kind.name).put("on", l.on).put("locked", l.locked).put("solo", l.solo).put("target", l.target).put("caps", l.caps?.toJson()).put("strip", if (l.strip == Strip()) null else l.strip.toJson()).put("bus", l.bus).put("items", JSONArray(l.items.map {
                    JSONObject().put("id", it.id).put("media", it.media).put("start", it.startUs).put("in", it.inUs).put("out", it.outUs).put("volume", it.volume.toDouble())
                        .put("link", it.link).put("on", it.on).put("opacity", it.opacity.toDouble()).put("blend", it.blend.name).put("fill", it.fill)
                        .put("nodes", graph(it.nodes)).put("output", it.out?.toJson()).put("versions", json(it.versions)).put("version", it.version).put("shared", it.shared).put("group", it.group).put("trims", JSONObject().also { o -> it.trims.forEach { (m, n) -> o.put(m.name, graph(n)) } })
                        .put("steady", it.steady?.let { x -> JSONObject().put("track", x.track).put("how", x.how.name).put("smooth", x.smooth.toDouble()).put("strength", x.strength.toDouble()).put("zoom", x.zoom.toDouble()).put("lock", x.lock).put("on", x.on) })
                        .put("paint", it.paint?.toJson()).put("title", it.title?.toJson()).put("intro", it.intro?.toJson()).put("outro", it.outro?.toJson()).put("sound", it.sound?.toJson()).put("speed", it.speed?.toJson()).put("pose", if (it.pose.plain) null else it.pose.toJson())
                        .put("effects", if (it.effects.isEmpty()) null else graph(it.effects)).put("decor", it.decor?.toJson()).put("comp", it.comp?.toJson())
                }))
            })) }))

    companion object {
        const val VERSION = 19

        private fun graph(l: List<Node>) = JSONArray(l.map { it.toJson() })
        private fun json(l: List<Version>) = JSONArray(l.map { JSONObject().put("id", it.id).put("name", it.name).put("nodes", graph(it.nodes)).put("out", it.out?.toJson()) })
        private fun graph(j: JSONArray?) = j?.map(Node::fromJson) ?: emptyList()
        private fun versions(j: JSONArray?) = j?.map { Version(it.getString("id"), it.getString("name"), graph(it.getJSONArray("nodes")), it.optJSONObject("out")?.let(Output::fromJson)) } ?: emptyList()

        private fun <T> JSONArray.map(f: (JSONObject) -> T) = List(length()) { f(getJSONObject(it)) }

        private fun media(o: JSONObject, log: Log = Log.valueOf(o.getString("log")), levels: Levels = Levels.valueOf(o.getString("levels"))) =
            Media(o.getString("id"), o.getString("uri"), o.getString("name"), o.optJSONObject("info")?.let(VideoInfo::fromJson),
                o.optBoolean("proxy"), o.optBoolean("ready"), o.optString("error").ifEmpty { null }, log, levels,
                o.optBoolean("soundOnly"), o.optJSONObject("notes")?.let { n -> n.keys().asSequence().associateWith { n.getString(it) } }, o.optString("bin").ifEmpty { null }, o.optInt("rating"),
                Take.valueOf(o.optString("take", "NONE")), o.optJSONObject("sound")?.let { SoundLink(it.getString("media"), it.getLong("offset")) }, o.optInt("proxySide", 1080),
                o.optLong("markIn", -1), o.optLong("markOut", -1), o.optBoolean("place"), versions(o.optJSONArray("grades")),
                o.optJSONArray("subjects")?.map { x -> Subject(x.getInt("id"), x.getJSONArray("marks").map { m -> Mark(m.getLong("at"), m.getJSONArray("taps").let { t -> List(t.length() / 3) { i -> Tap(t.getDouble(i * 3).toFloat(), t.getDouble(i * 3 + 1).toFloat(), t.getInt(i * 3 + 2) == 1) } }, m.optString("base").ifEmpty { null }) }) } ?: emptyList())

        private fun bin(o: JSONObject) = Bin(o.getString("id"), o.getString("name"), o.optJSONObject("filter")?.let {
            Filter(it.optString("text"), it.optInt("rating"), it.optString("take").ifEmpty { null }?.let(Take::valueOf), it.optString("log").ifEmpty { null }?.let(Log::valueOf), it.optBoolean("unused")) })

        /** Reads any version Frame has ever written. App versions 0.1 and 0.2 did not number their files; format 2
         *  (0.3) had no media pool, and format 3 (0.4) one lane of pieces without places of their own. */
        fun fromJson(j: JSONObject): Document = read(j).let { if (j.optInt("version") < 11) it.screened(j.optInt("version") >= 6) else it }

        private fun read(j: JSONObject): Document = when {
            j.optInt("version") > VERSION -> throw IllegalArgumentException("This project was saved by a newer version of Frame.")
            j.has("clips") -> version01(j.getJSONArray("clips"))
            j.has("segments") -> Document(j.getJSONArray("media").map { media(it) }).waiting(j.getJSONArray("segments").map {
                Segment(it.getString("id"), it.getString("media"), it.getLong("in"), it.getLong("out"), Grade.fromJson(it.getJSONObject("grade")), it.optDouble("volume", 1.0).toFloat())
                    .copy(out = output(it.getJSONObject("grade"), 2)) })
            else -> Document(j.getJSONArray("media").map { media(it) }, j.getJSONArray("timelines").map { t -> timeline(t, j.getInt("version")) }, j.getString("open"), j.optJSONArray("bins")?.map(::bin) ?: emptyList(),
                j.optJSONArray("stills")?.map { Still(it.getString("id"), it.getString("name"), graph(it.getJSONArray("nodes")), Output.fromJson(it.getJSONObject("out"))) } ?: emptyList())
                .let { d -> if (j.getInt("version") >= 4) d else d.waiting(d.segments) }
        }

        private fun timeline(t: JSONObject, version: Int) = Timeline(t.getString("id"), t.getString("name"), t.getJSONArray("tracks").map { l ->
            Lane(l.getString("id"), Kind.valueOf(l.getString("kind")), l.getJSONArray("items").map {
                val nodes = it.getJSONArray("nodes")
                Segment(it.getString("id"), it.getString("media"), it.getLong("in"), it.getLong("out"),
                    if (version >= 6) graph(nodes) else nodes.map { n -> n }.let { l -> l.mapIndexed { i, n -> Node(n.getString("id"), Grade.fromJson(n.getJSONObject("grade")), listOf(if (i == 0) Node.START else l[i - 1].getString("id"))) } }, it.getDouble("volume").toFloat(),
                    it.optLong("start"), it.optString("link").ifEmpty { null }, it.optBoolean("on", true), it.optDouble("opacity", 1.0).toFloat(), Blend.valueOf(it.optString("blend", "NORMAL")), it.optBoolean("fill"),
                    if (version >= 6) it.optJSONObject("output")?.let(Output::fromJson) else output(nodes.getJSONObject(nodes.length() - 1).getJSONObject("grade"), version),
                    versions(it.optJSONArray("versions")), it.optString("version").ifEmpty { null }, it.optBoolean("shared"), it.optString("group").ifEmpty { null },
                    it.optJSONObject("steady")?.let { x -> Steady(x.getInt("track"), Calm.valueOf(x.getString("how")), x.getDouble("smooth").toFloat(), x.getDouble("strength").toFloat(), x.getDouble("zoom").toFloat(), x.getBoolean("lock"), x.getBoolean("on")) },
                    it.optJSONObject("trims")?.let { o -> Master.entries.filter { m -> o.has(m.name) }.associateWith { m -> graph(o.getJSONArray(m.name)) } } ?: emptyMap(),
                    it.optJSONObject("speed")?.let(Speed::fromJson), it.optJSONObject("pose")?.let(Pose::fromJson) ?: Pose(), it.optJSONObject("paint")?.let(Paint::fromJson),
                    it.optJSONObject("title")?.let(Title::fromJson), it.optJSONObject("intro")?.let(Passing::fromJson), it.optJSONObject("outro")?.let(Passing::fromJson), it.optJSONObject("sound")?.let(Strip::fromJson),
                    graph(it.optJSONArray("effects")), it.optJSONObject("decor")?.let(Decor::fromJson), it.optJSONObject("comp")?.let(Comp::fromJson))
            }, l.optBoolean("on", true), l.optBoolean("locked"), l.optBoolean("solo"), l.optBoolean("target"), l.optJSONObject("caps")?.let(Words::fromJson), l.optJSONObject("strip")?.let(Strip::fromJson) ?: Strip(), l.optString("bus").ifEmpty { null })
        }, t.optInt("width"), t.optInt("height"), Rate(t.optInt("rate", 25), t.optInt("per", 1)),
            t.optJSONArray("markers")?.map { Marker(it.getString("id"), it.getLong("at"), it.getInt("color"), it.getString("note")) } ?: emptyList(),
            if (version >= 6) Management(t.optString("working").ifEmpty { null }?.let(Log::valueOf), Output.fromJson(t.getJSONObject("output")), Master.valueOf(t.optString("master", "SDR")), t.optInt("peak", 1000)) else Management(output = Output(Look.REC709)),
            t.optJSONArray("groups")?.map { Group(it.getString("id"), it.getString("name"), graph(it.getJSONArray("pre")), graph(it.getJSONArray("post"))) } ?: emptyList(), graph(t.optJSONArray("nodes")), t.optBoolean("nest"),
            t.optJSONArray("buses")?.map { Bus(it.getString("id"), it.getString("name"), Strip.fromJson(it.getJSONObject("strip"))) } ?: emptyList(), t.optJSONObject("main")?.let(Strip::fromJson) ?: Strip())

        /**
         * Until format 5 the output was a part of the grade. Null when it was the usual one, which the timeline has too.
         * Until format 4 (0.5.1), REC709 meant today's FILMIC: grades made with it keep it, and clips nobody graded get the new one.
         */
        private fun output(grade: JSONObject, version: Int) = Output.fromJson(grade)
            .let { if (version < 5 && it.look == Look.REC709 && !Grade.fromJson(grade).neutral) it.copy(look = Look.FILMIC) else it }.takeIf { it != Output(Look.REC709) }

        /** Until format 10 (0.9.4) the usual output was [Look.REC709]. What was graded with it keeps it, and everything else gets the new one. */
        private fun Document.screened(own: Boolean): Document {
            fun List<Node>.plain() = all { it.tool == Tool.GRADE && it.grade.neutral && it.keys.isEmpty() }
            fun Output.now(plain: Boolean) = if (plain && look == Look.REC709) copy(look = Look.SCREEN) else this
            fun Version.now(usual: Output) = if (out == null && !nodes.plain()) copy(out = usual.takeIf { it.look == Look.REC709 }) else this
            return copy(media = media.map { m -> m.copy(grades = m.grades.map { it.now(timeline.color.output) }) }, timelines = timelines.map { t ->
                val old = t.color.output; val new = old.now(true); val over = t.nodes.plain()
                t.copy(color = t.color.copy(output = new), lanes = t.lanes.map { l -> l.copy(items = l.items.map { s ->
                    val out = (s.out ?: old).now(s.nodes.plain() && over && s.group == null)
                    s.copy(out = if (out == new && (s.out == null || !own)) null else out, versions = s.versions.map { it.now(old) })
                }) })
            })
        }

        /** Older timelines: pieces end to end, and perhaps some whose file had not been read yet. */
        private fun Document.waiting(l: List<Segment>): Document {
            val new = l.filter { it.outUs < 0 && get(it.media)?.info == null }.map { it.media }.toSet()
            return copy(media = media.map { if (it.id in new) it.copy(place = true) else it }).withSegments(l)
        }

        /** One grade per file and no timeline. LUTs were always fed S-Log3 / S-Gamut3.Cine then. */
        private fun version01(clips: JSONArray): Document {
            val media = clips.map { val g = it.getJSONObject("grade")
                media(it, if (g.optString("gamut") == "S_GAMUT3") Log.SLOG3 else Log.SLOG3_CINE, if (g.optBoolean("expandLevels")) Levels.EXPAND else Levels.AUTO) }
            return Document(media).waiting(clips.map { it }.zip(media) { o, m ->
                val g = o.getJSONObject("grade")
                Segment(m.id, m.id, 0, m.info?.durationUs ?: -1, Grade.fromJson(g)).copy(out = output(g, 1)?.let { if (it.look == Look.LUT) it.copy(lutSLog3 = true) else it }) })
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
