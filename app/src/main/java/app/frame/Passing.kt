package app.frame

import app.frame.color.Ease
import org.json.JSONArray
import org.json.JSONObject

/** How one picture gives way to the next. The order is the shader's. [turns] says whether it has a direction, [soft] whether its edge can be soft. */
enum class Way(val label: String, val turns: Boolean = false, val soft: Boolean = false) {
    DISSOLVE("Dissolve"), LIGHT("Light dissolve"), DIP("Through a color"), WIPE("Wipe", true, true), ROUND("Circle", soft = true),
    PUSH("Push", true), SLIDE("Slide over", true), ZOOM("Zoom through"), BLUR("Blur through")
}

/** A transition of [lengthUs]. [angle] is where it moves to, 0 being to the right and 90 down. Between two sounds it is a cross-fade, whichever [way] it says. */
data class Passing(val way: Way = Way.DISSOLVE, val lengthUs: Long = 1_000_000, val ease: Ease = Ease.LINEAR, val angle: Float = 0f, val color: Int = 0, val soft: Float = .1f) {
    fun toJson(): JSONObject = JSONObject().put("way", way.name).put("length", lengthUs).put("ease", ease.toJson()).put("angle", angle.toDouble()).put("color", color).put("soft", soft.toDouble())
    companion object { fun fromJson(j: JSONObject) = Passing(Way.valueOf(j.getString("way")), j.getLong("length"), easeOf(j.getJSONArray("ease")), j.getDouble("angle").toFloat(), j.getInt("color"), j.getDouble("soft").toFloat()) }
}

internal fun Ease.toJson() = JSONArray(listOf(x1, y1, x2, y2).map(Float::toDouble))
internal fun easeOf(a: JSONArray): Ease { fun x(i: Int) = a.getDouble(i).toFloat()
    return Ease(x(0), x(1), x(2), x(3)) }

/**
 * A piece's part in a transition between two times. The one that [leaves] is the earlier of two. Without a [partner] the piece
 * comes out of what lies below it, or goes back into that.
 */
data class Turning(val how: Passing, val fromUs: Long, val toUs: Long, val leaves: Boolean, val partner: String?,
    /** Two pictures that fill the frame hide what is below them together. */
    val tight: Boolean = false) {
    operator fun contains(us: Long) = us in fromUs until toUs
    /** How far it has come, 0 at the first frame and just short of 1 at the last. */
    fun at(us: Long): Float { val t = ((us - fromUs).toFloat() / (toUs - fromUs)).coerceIn(0f, 1f); return how.ease.at(t) }
    fun later(by: Long, name: String) = copy(fromUs = fromUs + by, toUs = toUs + by, partner = partner?.let { name + it })
}

/** A piece with what it needs beyond its ends for the transitions there. [ownFrom] and [ownTo] are where it starts and ends without them. */
class Met(val s: Segment, val ownFrom: Long, val ownTo: Long, val intro: Turning?, val outro: Turning?)

/**
 * Works out the transitions on a track. One between two clips lies around the cut, moved to the side where the files have
 * more to give. Where both have too little left, the first or last picture stands still.
 */
fun Document.met(t: Timeline, l: Lane): List<Met> {
    val all = l.items.filter { it.on && get(it.media)?.info != null }
    if (all.none { it.intro != null || it.outro != null }) return all.map { Met(it, it.startUs, it.endUs, null, null) }
    fun beside(i: Int) = i > 0 && all[i - 1].endUs == all[i].startUs
    fun crossed(i: Int) = i in 1 until all.size && beside(i) && all[i].intro != null
    /** How much of a piece a transition may take. */
    fun room(i: Int, start: Boolean): Long { val s = all[i]; val other = if (start) s.outro != null || crossed(i + 1) else s.intro != null; return if (other) t.rate.floor(s.startUs + s.lengthUs / 2) - s.startUs else s.lengthUs }
    val intro = arrayOfNulls<Turning>(all.size); val outro = arrayOfNulls<Turning>(all.size)
    val frame = t.rate.us(1)
    for (i in all.indices) {
        val s = all[i]
        s.intro?.let { p ->
            if (!crossed(i)) { val end = t.rate.snap(s.startUs + minOf(p.lengthUs, room(i, true)).coerceAtLeast(frame)); intro[i] = Turning(p, s.startUs, minOf(end, s.endUs), false, null); return@let }
            val a = all[i - 1]; val into = room(i, true); val back = room(i - 1, false); val length = minOf(p.lengthUs, into + back)
            val tail = if (a.made) Long.MAX_VALUE / 4 else maxOf(0, a.wholeUs(get(a.media)!!.info!!.durationUs) - a.outUs); val head = if (s.made) Long.MAX_VALUE / 4 else maxOf(0, s.inUs)
            var after = length / 2
            if (tail + head >= length) after = after.coerceIn(maxOf(0, length - head), maxOf(maxOf(0, length - head), minOf(tail, length)))
            after = after.coerceIn(minOf(into, maxOf(0, length - back)), minOf(into, length))
            val cut = s.startUs; val to = t.rate.snap(cut + after).coerceAtMost(cut + into); var from = t.rate.snap(cut + after - length).coerceAtLeast(cut - back)
            if (from >= to) from = t.rate.us(t.rate.frame(to) - 1)
            val x = Turning(p, from, to, false, a.id); intro[i] = x; outro[i - 1] = x.copy(leaves = true, partner = s.id)
        }
        if (s.outro != null && !crossed(i + 1)) { val from = t.rate.snap(s.endUs - minOf(s.outro.lengthUs, room(i, false)).coerceAtLeast(frame)); outro[i] = Turning(s.outro, maxOf(from, s.startUs), s.endUs, true, null) }
    }
    return all.mapIndexed { i, s ->
        val before = intro[i]?.takeIf { it.partner != null }?.let { s.startUs - it.fromUs } ?: 0; val after = outro[i]?.takeIf { it.partner != null }?.let { it.toUs - s.endUs } ?: 0
        Met(if (before == 0L && after == 0L) s else s.copy(startUs = s.startUs - before, inUs = s.inUs - before, outUs = s.outUs + after), s.startUs, s.endUs, intro[i], outro[i])
    }
}

/** The transition at one end of a piece. Where two clips meet it belongs to the later one. */
fun Timeline.passing(s: Segment, start: Boolean): Passing? = if (start) s.intro else after(s)?.intro ?: s.outro
/** The piece that begins where this one ends. */
fun Timeline.after(s: Segment): Segment? = laneOf(s.id)?.items?.firstOrNull { it.startUs == s.endUs && it.id != s.id }
fun Timeline.before(s: Segment): Segment? = laneOf(s.id)?.items?.firstOrNull { it.endUs == s.startUs && it.id != s.id }

/** Sets or takes away the transition at one end of pieces. */
fun Timeline.pass(ids: Set<String>, start: Boolean, p: Passing?): Timeline {
    freeAll(ids)
    val into = HashMap<String, Passing?>(); val out = HashMap<String, Passing?>()
    for (s in items.filter { it.id in ids }) if (start) into[s.id] = p else { val n = after(s); if (n != null) { into[n.id] = p; out[s.id] = null } else out[s.id] = p }
    return map { s -> if (s.id !in into && s.id !in out) s else s.copy(intro = if (s.id in into) into[s.id] else s.intro, outro = if (s.id in out) out[s.id] else s.outro) }
}

/** A sound that gets louder or softer between two times. */
data class Ramp(val fromUs: Long, val toUs: Long, val up: Boolean) { fun later(by: Long) = copy(fromUs = fromUs + by, toUs = toUs + by) }
internal val Met.ramps get() = listOfNotNull(intro?.let { Ramp(it.fromUs, it.toUs, true) }, outro?.let { Ramp(it.fromUs, it.toUs, false) })
