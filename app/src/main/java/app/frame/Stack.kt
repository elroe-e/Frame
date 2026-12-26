package app.frame

import app.frame.sound.Channel
import app.frame.sound.Desk
import app.frame.sound.Strip
import app.frame.color.Cube
import app.frame.color.Levels
import app.frame.color.Log
import app.frame.color.Management
import app.frame.color.Master
import app.frame.color.Node
import app.frame.color.Recipe
import app.frame.media.VideoInfo
import app.frame.motion.Motion
import org.json.JSONArray
import org.json.JSONObject

// ---- Clips that no camera recorded ----

enum class Fill(val label: String, val colors: Int) { SOLID("Color", 1), LINEAR("Gradient", 2), ROUND("Round gradient", 2), BARS("Color bars", 0), STEPS("Grey steps", 0) }

/** A picture that Frame draws itself. Colors are those of normal video, as 0xRRGGBB. [angle] turns a gradient, which runs from left to right at 0. */
data class Paint(val fill: Fill = Fill.SOLID, val a: Int = 0x202024, val b: Int = 0xE8E8EC, val angle: Float = 0f) {
    fun toJson(): JSONObject = JSONObject().put("fill", fill.name).put("a", a).put("b", b).put("angle", angle.toDouble())
    companion object { fun fromJson(j: JSONObject) = Paint(Fill.valueOf(j.getString("fill")), j.getInt("a"), j.getInt("b"), j.getDouble("angle").toFloat()) }
}

/** Names of clips without a file of their own. They stand where other pieces name their [Media]. */
object Made {
    /** Has no picture: its nodes work on everything below it. */
    const val ADJUST = "*adjust"
    const val PAINT = "*paint"
    /** Text, with nothing around it. */
    const val TITLE = "*title"
    /** A whole timeline as one clip. */
    fun line(id: String) = "*line:$id"
    fun lineOf(media: String) = if (media.startsWith("*line:")) media.substring(6) else null
    /** They start in the middle of nowhere, so that both ends can be dragged outwards. */
    const val FROM = 12 * 3_600_000_000L
    const val LENGTH = 24 * 3_600_000_000L
}

val Media.made get() = id.startsWith("*")
val Segment.made get() = media.startsWith("*")
val Segment.adjusts get() = media == Made.ADJUST
/** The timeline inside a compound clip. */
val Segment.line get() = Made.lineOf(media)
/** Whether its nodes get a finished picture, and nothing converts it after them. */
val Segment.finished get() = adjusts || line != null

/** Describes a clip without a file as if it had one. Null for a timeline that is gone. */
internal fun Document.made(id: String): Media? {
    fun media(name: String, w: Int, h: Int, fps: Double, length: Long, sound: Boolean) =
        Media(id, "", name, VideoInfo(w, h, fps, length, "", 8, "4:4:4", true, false, 0, sound), ready = true, log = Log.REC709, levels = Levels.AS_IS, notes = emptyMap())
    val t = timeline
    if (id == Made.ADJUST) return media("Adjustment", t.width, t.height, t.rate.fps, Made.LENGTH, false)
    if (id == Made.PAINT) return media("Color", t.width, t.height, t.rate.fps, Made.LENGTH, false)
    if (id == Made.TITLE) return media("Title", t.width, t.height, t.rate.fps, Made.LENGTH, false)
    val x = timelines.firstOrNull { it.id == Made.lineOf(id) } ?: return null
    return media(x.name, x.width, x.height, x.rate.fps, x.endUs, x.heard.any { l -> l.items.any { it.on && get(it.media)?.hasSound == true } })
}

/** Whether a timeline is the other one or has it somewhere inside. */
fun Document.holds(t: String, other: String): Boolean = t == other || timelines.firstOrNull { it.id == t }?.items?.mapNotNull { it.line }?.distinct()?.any { holds(it, other) } == true

/** Changes how color is treated, for the open timeline and for all compound clips that belong with it. */
fun Document.colored(c: Management): Document {
    val all = hashSetOf(open)
    fun inside(t: String) { timelines.firstOrNull { it.id == t }?.items?.mapNotNull { it.line }?.forEach { l -> if (timelines.any { it.id == l && it.nest } && all.add(l)) inside(l) } }
    // From inside of a compound clip up to the timelines that show it.
    var up = setOf(open)
    while (true) { up = timelines.filter { t -> t.id !in all && t.items.any { it.line in up } && up.any { u -> timelines.first { it.id == u }.nest } }.map { it.id }.toSet().ifEmpty { break }; all += up }
    all.toList().forEach(::inside)
    return copy(timelines = timelines.map { if (it.id in all) it.copy(color = c) else it })
}

// ---- What lies over what ----

/**
 * A piece in the stack of pictures of a timeline, or of a compound clip in it. Its times are those of the timeline that is
 * shown, wherever it comes from, and its name begins with those of the clips it is [inside] of.
 */
class Sheet(
    val s: Segment, val m: Media, /** The timeline it is on, with the colors of the one that is shown, and how much later its times are there. */ val t: Timeline, private val laterUs: Long,
    val inside: List<Sheet>, private val over: List<Pair<List<Node>, Long>>,
    /** Whether it hides everything below as far as it is up to this piece itself. */
    private val whole: Boolean,
    /** Where it starts and ends on its own timeline, without transitions and also where only a part of it is seen. Its text moves by that. */
    val ownFrom: Long, val ownTo: Long,
    val intro: Turning?, val outro: Turning?, /** Its text, if it is a title or a subtitle. */ val title: Title?,
    /** The number of its video track. */ val row: Int = 0,
) {
    val canvas get() = t.width to t.height
    /** The size of its picture. What Frame draws itself is as large as the frame it is in. */
    val shape get() = if (s.adjusts || s.media == Made.PAINT || s.titled) canvas else m.shape
    /** The transition that it is in at a time. */
    fun turning(us: Long): Turning? = intro?.takeIf { us in it } ?: outro?.takeIf { us in it }
    /** Two pieces that fill the frame hide everything below them together, which counts for the lower one. */
    private fun open(t: Turning) = !(t.leaves && t.tight)
    fun hides(us: Long): Boolean = whole && turning(us)?.let(::open) != true && !s.adjusts && (s.line == null || inside.any { us >= it.s.startUs && us < it.s.endUs && it.hides(us) })
    /** A piece of a file, whether it hides all that lies under it on the timeline shown, and the times when it does not. */
    data class Leaf(val sheet: Sheet, val covers: Boolean, val bare: List<Pair<Long, Long>>)
    fun files(open: Boolean = true, bare: List<Pair<Long, Long>> = emptyList()): List<Leaf> {
        val all = bare + listOfNotNull(intro, outro).filter(::open).map { it.fromUs to it.toUs }
        return if (s.line != null) inside.flatMap { it.files(open && whole, all) } else if (s.made) emptyList() else listOf(Leaf(this, open && whole, all))
    }

    fun recipe(us: Long, motion: (Int) -> Motion?, shown: Long, master: Master = t.color.master, cube: (String) -> Cube?): Recipe =
        t.recipe(s, m, us, motion, shown, master, laterUs, over.map { (n, later) -> n.map { it.at(us - later) } }, cube)
}

/** Everything that can be seen of a timeline, from the bottom up, with compound clips opened. */
fun Document.sheets(t: Timeline = timeline): List<Sheet> = sheets(t, 0, Long.MIN_VALUE, Long.MAX_VALUE, "", emptyList(), setOf(t.id))

private fun Document.sheets(t: Timeline, later: Long, from: Long, to: Long, name: String, over: List<Pair<List<Node>, Long>>, open: Set<String>, /** Whether a composite needs every track by itself, also what others hide. */ apart: Boolean = false): List<Sheet> =
    t.video.filter { it.on }.flatMap { l -> met(t, l).map { l to it } }.mapNotNull { (l, z) ->
        val o = z.s; val m = get(o.media)!!
        val s = o.within(later, from, to, name) ?: return@mapNotNull null
        val x = s.line?.let { id -> timelines.first { it.id == id }.takeIf { id !in open } ?: return@mapNotNull null }
        val inside = if (x == null) emptyList() else sheets(x.reaching(s).copy(color = t.color), s.startUs - s.inUs, s.startUs, s.endUs, "${s.id}>", (if (t.nodes.isEmpty()) emptyList() else listOf(t.nodes to later)) + over, open + x.id, s.comp?.on == true)
        // A picture that fills the frame does so with its neighbour in a transition too.
        fun Turning.seen() = later(later, name).copy(tight = l.items.firstOrNull { it.id == partner }?.let { p -> !p.finished && !o.finished && fills(p, get(p.media)!!, t) && fills(o, m, t) } == true)
        Sheet(s, m, t, later, inside, over, !apart && fills(s, m, t), z.ownFrom + later, z.ownTo + later, z.intro?.seen(), z.outro?.seen(), l.lettered(o), t.video.indexOf(l))
    }

/** With its first and last pieces drawn out to where a transition of the compound clip [s] looks beyond them. */
private fun Timeline.reaching(s: Segment): Timeline {
    val end = endUs; val before = maxOf(0, -s.inUs); val after = maxOf(0, s.outUs - end)
    return if (before == 0L && after == 0L) this else copy(lanes = lanes.map { l -> l.copy(items = l.items.map { p ->
        val a = if (p.startUs == 0L) before else 0; val b = if (p.endUs == end) after else 0
        if (a == 0L && b == 0L) p else p.copy(startUs = p.startUs - a, inUs = p.inUs - a, outUs = p.outUs + b) }) })
}

/** A piece as it is seen from another timeline: at a [later] time, and only between two times of that. */
private fun Segment.within(later: Long, from: Long, to: Long, name: String): Segment? {
    if (later == 0L && from == Long.MIN_VALUE) return this
    val a = startUs + later; val b = endUs + later; val x = maxOf(a, from); val y = minOf(b, to)
    return if (y <= x) null else copy(id = name + id, startUs = x, inUs = inUs + x - a, outUs = outUs + y - b, link = link?.let { name + it }, intro = intro.takeIf { x == a }, outro = outro.takeIf { y == b })
}

/** A sound with its cross-fades. */
class Heard(val s: Segment, val ramps: List<Ramp>, val to: Channel)

/** The sounds of a timeline, with those inside of compound clips. */
fun Document.heard(t: Timeline = timeline, desk: Desk = Desk(t)): List<Heard> = heard(t, 0, Long.MIN_VALUE, Long.MAX_VALUE, "", 1f, setOf(t.id), emptyList(), desk)
private fun Document.heard(t: Timeline, later: Long, from: Long, until: Long, name: String, volume: Float, open: Set<String>, over: List<Ramp>, desk: Desk): List<Heard> = t.heard.flatMap { l -> met(t, l).map { it to desk[l.id] } }.flatMap { (z, to) ->
    val s = z.s.within(later, from, until, name)?.let { it.copy(volume = it.volume * volume) } ?: return@flatMap emptyList()
    val ramps = over + z.ramps.map { it.later(later) }
    val id = s.line ?: return@flatMap listOf(Heard(s, ramps, to))
    val x = timelines.firstOrNull { it.id == id && id !in open } ?: return@flatMap emptyList()
    heard(x.reaching(s), s.startUs - s.inUs, s.startUs, s.endUs, "${s.id}>", s.volume, open + id, ramps, Desk(x, "${s.id}>", s.sound?.takeIf { !it.plain }?.let { Channel(s.id, it, to) } ?: to))
}

/** What is in view at a time, without what is hidden. */
fun List<Sheet>.seen(us: Long): List<Sheet> { val l = filter { us >= it.s.startUs && us < it.s.endUs }; return l.drop(maxOf(0, l.indexOfLast { it.hides(us) })) }

/** Whether a piece fills the frame and lets nothing through. */
private fun fills(s: Segment, m: Media, t: Timeline): Boolean {
    if (s.comp?.on == true || s.opacity < 1f || !s.pose.plain || s.decor != null || s.blend != Blend.NORMAL || s.titled || s.steady?.let { it.on && it.zoom <= 1 } == true) return false
    if (s.media == Made.PAINT) return true
    val (w, h) = m.shape
    return s.fill || kotlin.math.abs(w.toDouble() * t.height / h / t.width - 1) < .002
}

/** Whether a piece hides everything under it. */
fun Document.covers(s: Segment, t: Timeline = timeline): Boolean = get(s.media)?.let { m -> !s.finished && fills(s, m, t) } == true

/** The pieces of the timeline itself that are in view, from the lowest that can be seen to the top one. After the end, the last frame stays. */
fun Document.visible(us: Long, t: Timeline = timeline): List<Segment> {
    val at = us.coerceIn(0, maxOf(0, t.endUs - 1))
    val l = t.video.filter { it.on }.mapNotNull { v -> v.items.firstOrNull { it.on && at >= it.startUs && at < it.endUs } }
    return l.drop(maxOf(0, l.indexOfLast { covers(it, t) }))
}

// ---- Edits ----

/** Lays a clip that Frame makes itself over everything between two times, on a new track if there is none. */
fun Timeline.lay(s: Segment, from: Long, to: Long): Timeline {
    if (width == 0) return copy(width = 1920, height = 1080).lay(s, from, to)
    val a = rate.snap(maxOf(0, from)); val b = maxOf(rate.snap(to), rate.us(rate.frame(a) + 1))
    val new = s.copy(startUs = a, inUs = Made.FROM, outUs = Made.FROM + b - a)
    val v = plain; val above = v.drop(v.indexOfLast { l -> l.items.any { it.startUs < b && it.endUs > a } } + 1).firstOrNull { !it.locked }?.id
    val at = above ?: newId()
    return (if (above == null) addLane(Kind.VIDEO, at) else this).lanes { l -> if (l.id == at) l.copy(items = (l.items + new).sortedBy { it.startUs }) else l }
}

/**
 * Puts pieces into a compound clip: a timeline [id] of their own, which lies here as one piece. The pictures keep their
 * order among themselves and go to the lowest track of theirs that is free now, the sounds likewise.
 */
fun Document.compound(ids: Set<String>, id: String, name: String, piece: String = newId()): Document {
    val t = timeline
    t.freeAll(ids)
    val all = t.items.filter { it.id in ids }
    if (all.isEmpty()) throw Refused("Choose the clips first.")
    if (t.lanes.any { l -> l.caps != null && l.items.any { it.id in ids } }) throw Refused("Subtitles stay on their own track.")
    val a = all.minOf { it.startUs }; val b = all.maxOf { it.endUs }
    val (own, sounded) = t.lanes.filter { l -> l.items.any { it.id in ids } }.map { l -> l.copy(items = l.items.filter { it.id in ids }.map { x -> x.copy(startUs = x.startUs - a, intro = x.intro.takeIf { x.startUs > a || t.before(x) == null }) }, on = if (l.kind == Kind.VIDEO) l.on else l.id in t.heard.map { it.id }, locked = false, solo = false, target = false).evened(t.rate) }.let { l ->
        val s = l.filter { it.kind == Kind.AUDIO }; val sounded = s.size > 1 && s.any { !it.strip.plain || it.bus != null }
        l.map { it.copy(bus = null, strip = if (sounded) it.strip else Strip()) } to sounded }
    val blank = Timeline.empty("", "").lanes
    fun of(k: Kind) = own.filter { it.kind == k }.ifEmpty { blank.filter { it.kind == k } }.mapIndexed { i, l -> l.copy(target = i == 0) }
    val inner = Timeline(id, name, of(Kind.VIDEO) + of(Kind.AUDIO), t.width, t.height, t.rate, color = t.color, groups = t.groups.filter { g -> all.any { it.group == g.id } }, nest = true)
    var left = t.copy(lanes = t.lanes.map { l -> l.copy(items = l.items.filter { it.id !in ids }) })
    val s = Segment(piece, Made.line(id), 0, b - a, listOf(Node("1"))).copy(startUs = a, intro = all.firstNotNullOfOrNull { x -> x.intro?.takeIf { x.startUs == a && t.before(x) != null } }, link = piece.takeIf { own.map { it.kind }.toSet().size > 1 })
    for (k in own.map { it.kind }.distinct()) {
        val same = left.lanes.filter { it.kind == k && it.caps == null }; val first = own.first { it.kind == k }.id
        // Tracks that sound different keep that inside. A single one leaves it to the track that the new clip lies on.
        val mixed = k == Kind.AUDIO && sounded
        val free = if (mixed) null else same.drop(same.indexOfFirst { it.id == first }).firstOrNull { l -> !l.locked && l.items.none { it.startUs < b && it.endUs > a } }?.id
        val at = free ?: newId().also { left = left.addLane(k, it) }
        val x = if (k == Kind.VIDEO || own.none { it.kind == Kind.VIDEO }) s else s.copy(id = "$piece.a")
        left = left.lanes { l -> if (l.id == at) l.copy(items = (l.items + x).sortedBy { it.startUs }) else l }
    }
    return copy(timelines = timelines.map { if (it.id == t.id) left else it } + inner)
}

/** Lays what is inside of a compound clip back on the timeline, in its place. What was done to the clip as a whole is lost. */
fun Document.apart(ids: Set<String>): Document {
    val t = timeline
    val all = t.items.filter { it.id in ids && it.line != null }
    t.freeAll(all.mapTo(HashSet()) { it.id })
    var now = t
    val links = HashMap<String, String>()
    for (s in all) {
        val x = timelines.first { it.id == s.line }
        if (x.nodes.isNotEmpty()) throw Refused("\"${x.name}\" has a grade over the whole of it, which its clips could not keep. Open it and take that away first.")
        val kind = t.laneOf(s.id)!!.kind; var at = t.laneOf(s.id)!!.id
        now = now.copy(lanes = now.lanes.map { l -> l.copy(items = l.items.filter { it.id != s.id }) }, groups = now.groups + x.groups.filter { g -> now.groups.none { it.id == g.id } })
        var first = true
        for (l in if (kind == Kind.VIDEO) x.video else x.audio) {
            val heard = if (kind == Kind.VIDEO) l.on else x.heard.any { it.id == l.id }
            val new = l.items.mapNotNull { x -> (if (l.caps != null) x.copy(title = l.lettered(x)) else x).within(s.startUs - s.inUs, s.startUs, s.endUs, "") }.mapNotNull { p ->
                val a = t.rate.snap(p.startUs); val b = t.rate.snap(p.endUs)
                if (b <= a) null else p.copy(id = newId(), startUs = a, outUs = p.inUs + b - a, link = p.link?.let { links.getOrPut("${s.link ?: s.id} $it", ::newId) }, on = p.on && heard, volume = if (kind == Kind.AUDIO) p.volume * s.volume else p.volume, sound = p.sound ?: l.strip.takeIf { kind == Kind.AUDIO && !it.plain })
            }
            if (new.isEmpty()) continue
            val same = now.lanes.filter { it.kind == kind && it.caps == null }; val i = same.indexOfFirst { it.id == at }
            // Each track lies over the one before. Where the next ones are taken, a new one goes in between.
            val free = same.drop(if (first) i else i + 1).takeWhile { l -> !l.locked && l.items.none { p -> new.any { it.startUs < p.endUs && it.endUs > p.startUs } } }.firstOrNull()
            val to = free?.id ?: newId().also { n -> val k = now.lanes.indexOfFirst { it.id == at } + 1; now = now.copy(lanes = now.lanes.take(k) + Lane(n, kind) + now.lanes.drop(k)) }
            now = now.lanes { l -> if (l.id == to) l.copy(items = (l.items + new).sortedBy { it.startUs }) else l }
            at = to; first = false
        }
    }
    return withTimeline(now)
}

/** Shows another timeline as a clip here, over everything at that time. */
fun Document.nested(id: String, at: Long): Document {
    if (holds(id, open)) throw Refused("This timeline is inside of that one already.")
    val m = made(Made.line(id))!!
    if (m.info!!.durationUs == 0L) throw Refused("${m.name} is empty.")
    return withTimeline(timeline.onTop(m, at))
}
