package app.frame

import app.frame.color.Anim
import app.frame.color.Ease
import app.frame.gl.Box
import app.frame.motion.Warp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** What can be set about a picture's place in the frame, and can change over time. Places are shares of the frame, crops shares of the picture. */
enum class Prop(val label: String, val rest: Float, val lo: Float, val hi: Float) {
    ZOOM("Zoom", 1f, .05f, 5f), X("Left and right", 0f, -1.5f, 1.5f), Y("Up and down", 0f, -1.5f, 1.5f), ANGLE("Turn", 0f, -180f, 180f), OPACITY("Opacity", 1f, 0f, 1f),
    LEFT("Crop left", 0f, 0f, 1f), RIGHT("Crop right", 0f, 0f, 1f), TOP("Crop top", 0f, 0f, 1f), BOTTOM("Crop bottom", 0f, 0f, 1f), SOFT("Soft edges", 0f, 0f, .5f);

    fun show(v: Float) = when (this) { ANGLE -> "%.1f°".format(v); X, Y -> "%+.1f%%".format(v * 100); else -> "%.0f%%".format(v * 100) }
}

/** Where a piece's picture goes: values that stay, and [keys] for those that change. The times of the keys are clock times of the piece, see [Speed]. */
data class Pose(val values: Map<Prop, Float> = emptyMap(), val keys: Map<Prop, Anim> = emptyMap(), val flipX: Boolean = false, val flipY: Boolean = false) {
    val plain get() = keys.isEmpty() && !flipX && !flipY && values.all { (p, v) -> v == p.rest }

    /** Puts every key at another time. */
    fun timed(f: (Long) -> Long): Pose = if (keys.isEmpty()) this else copy(keys = keys.mapValues { (_, a) -> Anim(a.keys.map { it.copy(us = f(it.us)) }.distinctBy { it.us }.sortedBy { it.us }) })

    fun toJson(): JSONObject = JSONObject().put("flipX", flipX).put("flipY", flipY).put("values", JSONObject().also { o -> for (p in Prop.entries) values[p]?.let { o.put(p.name, it.toDouble()) } })
        .put("keys", JSONObject().also { o -> for (p in Prop.entries) keys[p]?.let { o.put(p.name, it.toJson()) } })

    companion object {
        /** How near a key counts as at the playhead. Rounding to frames moves pieces by a microsecond now and then. */
        const val NEAR = 1500L

        fun fromJson(j: JSONObject): Pose { val v = j.getJSONObject("values"); val k = j.getJSONObject("keys")
            return Pose(Prop.entries.filter { v.has(it.name) }.associateWith { v.getDouble(it.name).toFloat() }, Prop.entries.filter { k.has(it.name) }.associateWith { Anim.fromJson(k.getJSONArray(it.name)) }, j.getBoolean("flipX"), j.getBoolean("flipY")) }

        /** Pictures in a corner over the one below. */
        fun corner(right: Boolean, low: Boolean, zoom: Float = .32f): Map<Prop, Float> { val by = .5f - zoom / 2 - .04f; return mapOf(Prop.ZOOM to zoom, Prop.X to if (right) by else -by, Prop.Y to if (low) by else -by) }
    }
}

/**
 * What is around a picture that does not fill the frame. [round] is a share of half its shorter side. [border], [soft] and [away] are
 * shares of the height of the frame. The shadow falls toward [angle], where 0 is right and 90 is down.
 */
data class Decor(val round: Float = 0f, val border: Float = 0f, val color: Int = 0xFFFFFF, val shadow: Float = 0f, val soft: Float = .03f, val away: Float = .015f, val angle: Float = 45f) {
    fun toJson(): JSONObject = JSONObject().put("round", round.toDouble()).put("border", border.toDouble()).put("color", color).put("shadow", shadow.toDouble()).put("soft", soft.toDouble()).put("away", away.toDouble()).put("angle", angle.toDouble())
    companion object { fun fromJson(j: JSONObject): Decor {
        fun f(n: String) = j.getDouble(n).toFloat()
        return Decor(f("round"), f("border"), j.getInt("color"), f("shadow"), f("soft"), f("away"), f("angle"))
    } }
}

/** Ways to show several clips at once: each place as left, top, width and height in the frame, from the lowest track up. */
enum class Layout(val label: String, val places: List<Box>) {
    BESIDE("Side by side", listOf(Box(0f, 0f, .5f, 1f), Box(.5f, 0f, .5f, 1f))), STACKED("One above the other", listOf(Box(0f, 0f, 1f, .5f), Box(0f, .5f, 1f, .5f))),
    THREE("Three beside each other", List(3) { Box(it / 3f, 0f, 1 / 3f, 1f) }), LARGE("One large, two small", listOf(Box(0f, 0f, 2 / 3f, 1f), Box(2 / 3f, 0f, 1 / 3f, .5f), Box(2 / 3f, .5f, 1 / 3f, .5f))),
    FOUR("Four", List(4) { Box(it % 2 * .5f, it / 2 * .5f, .5f, .5f) }), NINE("Nine", List(9) { Box(it % 3 / 3f, it / 3 / 3f, 1 / 3f, 1 / 3f) });
}

/** Puts pieces into the places of a layout, each cut so that it fills its place. [gap] is a share of the frame's height. */
fun Timeline.laid(ids: List<String>, how: Layout, gap: Float, shape: (Segment) -> Pair<Int, Int>): Timeline = map { s ->
    val p = how.places.getOrNull(ids.indexOf(s.id)) ?: return@map s; val g = gap / 2; val gx = g * height / width
    // Half a gap on each side, and a whole one along the edge of the frame.
    val l = p.x + if (p.x < .01f) gx * 2 else gx; val r = p.x + p.w - if (p.x + p.w > .99f) gx * 2 else gx; val t = p.y + if (p.y < .01f) g * 2 else g; val b = p.y + p.h - if (p.y + p.h > .99f) g * 2 else g
    val at = app.frame.gl.Compositor.place(shape(s), width to height, s.fill); val z = maxOf((r - l) / at.w, (b - t) / at.h).coerceIn(Prop.ZOOM.lo, Prop.ZOOM.hi)
    val x = ((1 - (r - l) / (at.w * z)) / 2).coerceIn(0f, .49f); val y = ((1 - (b - t) / (at.h * z)) / 2).coerceIn(0f, .49f)
    val v = mapOf(Prop.ZOOM to z, Prop.X to (l + r) / 2 - .5f, Prop.Y to (t + b) / 2 - .5f, Prop.ANGLE to 0f, Prop.LEFT to x, Prop.RIGHT to x, Prop.TOP to y, Prop.BOTTOM to y)
    s.copy(pose = s.pose.copy(values = s.pose.values + v, keys = s.pose.keys - v.keys))
}

/** A [Pose] at one moment. */
data class Posed(val x: Float, val y: Float, val zoom: Float, val angle: Float, val left: Float, val top: Float, val right: Float, val bottom: Float, val soft: Float, val flipX: Boolean, val flipY: Boolean, val decor: Decor? = null) {
    companion object { val REST = Posed(0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, false, false) }

    /** From a place in the picture to the place in the timeline's frame, both in shares from 0 to 1. [at] is where the picture lies without the pose. */
    fun forth(at: Box, canvas: Pair<Int, Int>): Warp {
        val (w, h) = canvas; val a = angle * PI / 180
        val kx = at.w * w * zoom * (if (flipX) -1 else 1); val ky = at.h * h * zoom * (if (flipY) -1 else 1)
        val c = cos(a); val s = sin(a)
        // From the middle of the picture, enlarged and turned, to the middle of the frame and beyond.
        return Warp(doubleArrayOf(c * kx / w, -s * ky / w, .5 + x - (c * kx - s * ky) / 2 / w, s * kx / h, c * ky / h, .5 + y - (s * kx + c * ky) / 2 / h, 0.0, 0.0, 1.0))
    }
}

/** A setting of the piece at a time of the timeline. */
fun Segment.value(p: Prop, us: Long): Float = pose.keys[p]?.at(clock(us))?.get(0) ?: if (p == Prop.OPACITY) opacity else pose.values[p] ?: p.rest

fun Segment.posed(us: Long): Posed? {
    if (pose.plain || pose.keys.keys == setOf(Prop.OPACITY) && pose.copy(keys = emptyMap()).plain) return decor?.let { Posed.REST.copy(decor = it) }
    fun v(p: Prop) = value(p, us)
    return Posed(v(Prop.X), v(Prop.Y), v(Prop.ZOOM), v(Prop.ANGLE), v(Prop.LEFT), v(Prop.TOP), v(Prop.RIGHT), v(Prop.BOTTOM), v(Prop.SOFT), pose.flipX, pose.flipY, decor)
}

private fun Anim.near(clock: Long) = keys.firstOrNull { abs(it.us - clock) <= Pose.NEAR }?.us
fun Segment.keyAt(p: Prop, us: Long) = pose.keys[p]?.near(clock(us))

/** Changes a setting. One with keys gets or moves a key at that time. */
fun Segment.set(p: Prop, v: Float, us: Long): Segment { val a = pose.keys[p]
    return if (a != null) copy(pose = pose.copy(keys = pose.keys + (p to a.with(a.near(clock(us)) ?: clock(us), listOf(v))))) else if (p == Prop.OPACITY) copy(opacity = v) else copy(pose = pose.copy(values = pose.values + (p to v))) }

/** Puts a key at that time, or takes away the one that is there. Without its last key a setting stays as it was. */
fun Segment.keyed(p: Prop, us: Long): Segment {
    val a = pose.keys[p] ?: return copy(pose = pose.copy(keys = pose.keys + (p to Anim(listOf(app.frame.color.Key(clock(us), listOf(value(p, us)), Ease.SMOOTH))))))
    val there = a.near(clock(us)) ?: return copy(pose = pose.copy(keys = pose.keys + (p to a.with(clock(us), listOf(value(p, us))))))
    val left = a.without(there) ?: return unkeyed(p, us)
    return copy(pose = pose.copy(keys = pose.keys + (p to left)))
}

/** Keeps a setting as it is at that time. */
fun Segment.unkeyed(p: Prop, us: Long): Segment { val v = value(p, us); return copy(pose = pose.copy(keys = pose.keys - p)).set(p, v, us) }
fun Segment.keys(p: Prop, f: (Anim) -> Anim) = pose.keys[p]?.let { copy(pose = pose.copy(keys = pose.keys + (p to f(it)))) } ?: this
