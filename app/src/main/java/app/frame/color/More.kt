package app.frame.color

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * A range of brightness with a wheel of its own. [edge] is where it begins to work, in stops from mid grey, and [fall] how many
 * stops the way in takes. The wheel's master is exposure, [REACH] stops at its end.
 */
data class Zone(val wheel: Wheel = Wheel(), val saturation: Float = 1f, val edge: Float = 0f, val fall: Float = 1f) {
    internal fun numbers() = listOf(wheel.x, wheel.y, wheel.master, saturation, edge, fall)

    companion object {
        const val REACH = 3f
        val NAMES = listOf("Black", "Dark", "Shadow", "Light", "Highlight", "Specular", "Global")
        /** The first three work below their edge, the next three above it, and the last one everywhere. */
        val ALL = listOf(-4f, -1.5f, 1f, -1f, 1.5f, 4f, 0f).map { Zone(edge = it) }
        internal fun of(n: List<Float>) = Zone(Wheel(n[0], n[1], n[2]), n[3], n[4], n[5])
    }
}

/** Moves a color, and what lies within [reach] of it, to another place on the color circle. Without a move it holds the color still. */
data class Stroke(val x: Float, val y: Float, val toX: Float, val toY: Float, val reach: Float = .15f)

/**
 * The tools that most nodes do without. The picture goes through them in the order: blur and its relatives, zones,
 * log wheels, mixer, color boost, the two curves, warper.
 */
data class More(
    /** Shadows, midtones and highlights of the log wheels, and the codes where the midtones begin and end. */
    val logs: List<Wheel> = List(3) { Wheel() }, val logLow: Float = .3f, val logHigh: Float = .55f,
    val zones: List<Zone> = Zone.ALL,
    /** What each new channel takes from red, green and blue. */
    val mixer: List<Float> = MIXER, val keepLight: Boolean = false,
    val boost: Float = 0f, val detail: Float = 0f,
    /** Saturation by brightness and by saturation, where 0.5 means no change. */
    val satCurves: List<Curve> = List(2) { LEVEL },
    /** How far each point of the warper's nets is moved, across and up. The first net has the center and then ring by ring. */
    val warpHue: List<Float> = STILL_HUE, val warpLight: List<Float> = STILL_LIGHT,
    /** Which hue the second net shows on its right, from 0 to 1 around the circle. */
    val warpAxis: Float = .33f,
    val strokes: List<Stroke> = emptyList(),
    val blur: Float = 0f, val sharpen: Float = 0f, val sharpenSize: Float = .3f, val mist: Float = 0f, val mistSize: Float = .4f,
) {
    /** True when the picture around a pixel matters. */
    val spatial get() = blur > 0 || sharpen > 0 || mist > 0 || detail != 0f
    fun flat() = if (spatial) copy(blur = 0f, sharpen = 0f, mist = 0f, detail = 0f) else this

    fun toJson(): JSONObject = JSONObject().apply {
        fun of(l: List<Float>) = JSONArray(l.map { it.toDouble() })
        put("logs", of(logs.flatMap { listOf(it.x, it.y, it.master) })); put("logLow", logLow.toDouble()); put("logHigh", logHigh.toDouble())
        put("zones", of(zones.flatMap { it.numbers() })); put("mixer", of(mixer)); put("keepLight", keepLight); put("boost", boost.toDouble()); put("detail", detail.toDouble())
        put("satCurves", JSONArray(satCurves.map { c -> of(c.points.flatMap { listOf(it.first, it.second) }) }))
        if (warpHue != STILL_HUE) put("warpHue", of(warpHue))
        if (warpLight != STILL_LIGHT) put("warpLight", of(warpLight))
        put("warpAxis", warpAxis.toDouble()); put("strokes", of(strokes.flatMap { it.numbers() }))
        for ((n, v) in listOf("blur" to blur, "sharpen" to sharpen, "sharpenSize" to sharpenSize, "mist" to mist, "mistSize" to mistSize)) put(n, v.toDouble())
    }

    companion object {
        /** The nets: hues around and rings outward, and steps of color and of brightness. */
        const val HUES = 12; const val RINGS = 5; const val SIDE = 7
        val MIXER = listOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val STILL_HUE = List((1 + HUES * RINGS) * 2) { 0f }
        val STILL_LIGHT = List(SIDE * SIDE * 2) { 0f }
        val LEVEL = Curve(listOf(0f to .5f, 1f to .5f))
        val NONE = More()

        fun fromJson(j: JSONObject): More {
            fun l(n: String) = j.optJSONArray(n)?.let { a -> List(a.length()) { a.getDouble(it).toFloat() } }
            fun f(n: String, d: Float) = j.optDouble(n, d.toDouble()).toFloat()
            return More(l("logs")!!.chunked(3) { Wheel(it[0], it[1], it[2]) }, f("logLow", .3f), f("logHigh", .55f), l("zones")!!.chunked(6) { Zone.of(it.toList()) }, l("mixer")!!, j.optBoolean("keepLight"),
                f("boost", 0f), f("detail", 0f), j.getJSONArray("satCurves").let { a -> List(a.length()) { i -> a.getJSONArray(i).let { c -> Curve(List(c.length() / 2) { c.getDouble(it * 2).toFloat() to c.getDouble(it * 2 + 1).toFloat() }) } } },
                l("warpHue") ?: STILL_HUE, l("warpLight") ?: STILL_LIGHT, f("warpAxis", .33f), strokes(l("strokes") ?: emptyList()),
                f("blur", 0f), f("sharpen", 0f), f("sharpenSize", .3f), f("mist", 0f), f("mistSize", .4f))
        }
        internal fun Stroke.numbers() = listOf(x, y, toX, toY, reach)
        internal fun strokes(l: List<Float>) = l.chunked(5) { Stroke(it[0], it[1], it[2], it[3], it[4]) }
    }
}

/** What the shader needs for [More], worked out once per change. */
class MoreParams(m: More, space: Log) {
    val logs = m.logs.flatMap { it.rgb(.1f, .3f).toList() }.toFloatArray()
    val logOn = m.logs.any { it != Wheel() }
    val logLow = m.logLow; val logHigh = maxOf(m.logHigh, m.logLow + .02f)
    /** Four numbers a zone: stops for each channel and saturation. */
    val zones = m.zones.flatMap { it.wheel.rgb(1f, Zone.REACH).toList() + it.saturation }.toFloatArray()
    /** Edge, way in, and 1 for the zones that work above their edge, or -1 below, or 0 everywhere. */
    val edges = m.zones.flatMapIndexed { i, z -> listOf(z.edge, maxOf(z.fall, .05f), if (i < 3) -1f else if (i < 6) 1f else 0f, if (z.wheel != Wheel() || z.saturation != 1f) 1f else 0f) }.toFloatArray()
    val zonesOn = m.zones.any { it.wheel != Wheel() || it.saturation != 1f }
    /** How the space's red, green and blue add up to brightness. */
    val light = space.gamut.toXyz.m.let { floatArrayOf(it[3].toFloat(), it[4].toFloat(), it[5].toFloat()) }
    /** In the order that OpenGL wants, column by column. */
    val mixer = FloatArray(9).also { o ->
        for (r in 0..2) { val row = m.mixer.subList(r * 3, r * 3 + 3); val sum = row.sum(); val k = if (m.keepLight && abs(sum) > .05f) 1 / sum else 1f; for (c in 0..2) o[c * 3 + r] = row[c] * k }
    }
    val mixerOn = m.mixer != More.MIXER
    val boost = m.boost
    val satOn = m.satCurves.any { c -> c.points.any { !near(it.second, .5f) } }
    /** A row of the curves' texture: gain by brightness and by saturation. */
    val sat: FloatArray by lazy { val s = m.satCurves.map { it.sample(GradeParams.CURVE_SIZE) }; FloatArray(GradeParams.CURVE_SIZE * 4) { if (it % 4 < 2) s[it % 4][it / 4] * 2 else 0f } }
    val hueOn = m.warpHue.any { it != 0f } || m.strokes.isNotEmpty()
    val lightOn = m.warpLight.any { it != 0f }
    val axis = (m.warpAxis * 2 * PI).let { floatArrayOf(cos(it).toFloat(), sin(it).toFloat()) }

    /** The move of every color, by hue across ([AROUND] steps) and saturation down ([OUT] steps from grey to [Warp.EDGE]). */
    val hue: FloatArray by lazy {
        val t = FloatArray(AROUND * OUT * 2)
        val n = m.warpHue
        if (n.any { it != 0f }) for (k in 0..1) {
            // First along each ring, then outward. Going in past the center comes out on the other side.
            val rings = Array(More.RINGS + 1) { r -> FloatArray(AROUND) { a ->
                if (r == 0) n[k] else { val x = a * More.HUES / AROUND.toFloat(); val i = x.toInt(); fun p(j: Int) = n[(1 + (r - 1) * More.HUES + Math.floorMod(i + j, More.HUES)) * 2 + k]
                    between(p(-1), p(0), p(1), p(2), x - i) } } }
            for (o in 0 until OUT) { val y = o * More.RINGS / (OUT - 1f); val i = y.toInt().coerceAtMost(More.RINGS - 1)
                for (a in 0 until AROUND) {
                    fun p(j: Int) = if (i + j < 0) rings[-(i + j)][(a + AROUND / 2) % AROUND] else rings[(i + j).coerceAtMost(More.RINGS)][a]
                    t[(o * AROUND + a) * 2 + k] = between(p(-1), p(0), p(1), p(2), y - i)
                } }
        }
        if (m.strokes.isNotEmpty()) for (o in 0 until OUT) for (a in 0 until AROUND) {
            val r = o / (OUT - 1f); val x = r * cos(a * 2 * PI / AROUND).toFloat(); val y = r * sin(a * 2 * PI / AROUND).toFloat()
            var w = 0f; var dx = 0f; var dy = 0f
            for (s in m.strokes) { val d = hypot(x - s.x, y - s.y) / s.reach.coerceAtLeast(.02f); val g = exp(-d * d * 2); w += g; dx += g * (s.toX - s.x); dy += g * (s.toY - s.y) }
            val k = 1 / maxOf(1f, w); val i = (o * AROUND + a) * 2
            t[i] += dx * k; t[i + 1] += dy * k
        }
        t
    }
    /** The same by color along the axis and brightness: how far to move along the axis, and in brightness. */
    val lights: FloatArray by lazy {
        val n = m.warpLight; val s = More.SIDE
        FloatArray(FINE * FINE * 2) { q ->
            val k = q % 2; val x = q / 2 % FINE * (s - 1) / (FINE - 1f); val y = q / 2 / FINE * (s - 1) / (FINE - 1f); val i = x.toInt().coerceAtMost(s - 2); val j = y.toInt().coerceAtMost(s - 2)
            fun p(a: Int, b: Int) = n[((j + b).coerceIn(0, s - 1) * s + (i + a).coerceIn(0, s - 1)) * 2 + k]
            fun row(b: Int) = between(p(-1, b), p(0, b), p(1, b), p(2, b), x - i)
            between(row(-1), row(0), row(1), row(2), y - j)
        }
    }

    companion object {
        const val AROUND = 192; const val OUT = 49; const val FINE = 33
        /** A smooth way from [b] to [c] through all points. */
        private fun between(a: Float, b: Float, c: Float, d: Float, t: Float) = b + t * ((c - a) + t * ((2 * a - 5 * b + 4 * c - d) + t * (3 * (b - c) + d - a))) / 2
    }
}

object Warp {
    /** The color difference at the edge of the warper's circle. */
    const val EDGE = 1 / 3f
    /** Where a point of the first net rests, inside a circle of radius 1. Up is positive. */
    fun hue(i: Int): Pair<Float, Float> { if (i == 0) return 0f to 0f; val r = ((i - 1) / More.HUES + 1f) / More.RINGS; val a = (i - 1) % More.HUES * 2 * PI / More.HUES; return (r * cos(a)).toFloat() to (r * sin(a)).toFloat() }
    /** Where a point of the second net rests, from 0 to 1 across and up. */
    fun light(i: Int) = i % More.SIDE / (More.SIDE - 1f) to i / More.SIDE / (More.SIDE - 1f)
}
