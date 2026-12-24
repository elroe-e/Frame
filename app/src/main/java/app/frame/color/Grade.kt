package app.frame.color

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** A colour wheel: puck position inside the unit circle plus the master slider. */
data class Wheel(val x: Float = 0f, val y: Float = 0f, val master: Float = 0f) {
    /** Colour push per channel. Red sits at 100 degrees and green at 220, as on a vectorscope. */
    fun rgb(color: Float, m: Float) = FloatArray(3) { k ->
        val a = (100 + 120 * k) * PI / 180
        master * m + color * (x * cos(a) + y * sin(a)).toFloat()
    }
}

/** Curve through sorted control points in 0..1, monotone cubic so it never overshoots. */
data class Curve(val points: List<Pair<Float, Float>> = listOf(0f to 0f, 1f to 1f)) {
    fun sample(n: Int): FloatArray {
        val p = points
        val s = FloatArray(p.size - 1) { (p[it + 1].second - p[it].second) / (p[it + 1].first - p[it].first) }
        val t = FloatArray(p.size) {
            when {
                it == 0 -> s[0]
                it == p.size - 1 -> s[it - 1]
                s[it - 1] * s[it] <= 0 -> 0f
                else -> 2 * s[it - 1] * s[it] / (s[it - 1] + s[it])
            }
        }
        var k = 0
        return FloatArray(n) {
            val x = it / (n - 1f)
            while (k < p.size - 2 && x > p[k + 1].first) k++
            val (x0, y0) = p[k]
            val (x1, y1) = p[k + 1]
            if (x <= x0) y0 else if (x >= x1) y1 else {
                val h = x1 - x0
                val u = (x - x0) / h
                val v = 1 - u
                y0 * (1 + 2 * u) * v * v + t[k] * h * u * v * v + y1 * u * u * (3 - 2 * u) - t[k + 1] * h * u * u * v
            }
        }
    }
}

/** A curve around the colour circle: the ends join up, and 0.5 means no change. */
fun Curve.sampleAround(n: Int): FloatArray {
    val p = points
    val all = p.takeLast(2).map { it.first - 1 to it.second } + p + p.take(2).map { it.first + 1 to it.second }
    val lo = all.first().first
    val span = all.last().first - lo
    val s = Curve(all.map { (it.first - lo) / span to it.second }).sample(n * 4)
    return FloatArray(n) {
        val x = (it / n.toFloat() - lo) / span * (s.size - 1)
        val i = x.toInt().coerceIn(0, s.size - 2)
        s[i] + (s[i + 1] - s[i]) * (x - i)
    }
}

val FLAT = Curve(List(6) { (it / 6f + 1 / 24f) to .5f })

/** What happens after the last node. [FILMIC] is the Rec.709 output of versions before 0.5.2. The order is the shader's. */
enum class Look { FILMIC, LOG, LUT, REC709 }
enum class Shape(val label: String) { NONE("Whole picture"), ELLIPSE("Oval"), RECT("Box"), GRADIENT("Gradient") }

/**
 * A correction limited to part of the picture: a colour key, a shape, or both together.
 * Hue runs 0..1 around the vectorscope, positions are fractions of the picture and sizes are fractions of its height.
 */
data class Layer(
    val key: Boolean = false, val hue: Float = .3f, val hueWidth: Float = .06f, val satLo: Float = .02f, val satHi: Float = 1f,
    val lumLo: Float = 0f, val lumHi: Float = 1f, val soft: Float = .3f,
    val shape: Shape = Shape.ELLIPSE, val cx: Float = .5f, val cy: Float = .5f, val rx: Float = .3f, val ry: Float = .3f,
    val angle: Float = 0f, val feather: Float = .3f, val invert: Boolean = false,
    val exposure: Float = 0f, val contrast: Float = 1f, val saturation: Float = 1f, val hueShift: Float = 0f, val push: Wheel = Wheel(),
) {
    internal fun numbers() = floatArrayOf(if (key) 1f else 0f, hue, hueWidth, satLo, satHi, lumLo, lumHi, soft, shape.ordinal.toFloat(), cx, cy, rx, ry,
        angle, feather, if (invert) 1f else 0f, exposure, contrast, saturation, hueShift, push.x, push.y, push.master)

    companion object {
        const val MAX = 4
        internal fun of(n: FloatArray) = Layer(n[0] > 0, n[1], n[2], n[3], n[4], n[5], n[6], n[7], Shape.entries[n[8].toInt()], n[9], n[10], n[11], n[12],
            n[13], n[14], n[15] > 0, n[16], n[17], n[18], n[19], Wheel(n[20], n[21], n[22]))
    }
}

data class Grade(
    val lift: Wheel = Wheel(), val gamma: Wheel = Wheel(), val gain: Wheel = Wheel(), val offset: Wheel = Wheel(),
    val exposure: Float = 0f, val temp: Float = 0f, val tint: Float = 0f,
    val contrast: Float = 1f, val pivot: Float = SLog3.GREY, val saturation: Float = 1f,
    val shadows: Float = 0f, val highlights: Float = 0f,
    /** Master, red, green, blue. */
    val curves: List<Curve> = List(4) { Curve() },
    /** Hue against hue, saturation and brightness. */
    val hueCurves: List<Curve> = List(3) { FLAT },
    val layers: List<Layer> = emptyList(),
    val look: Look = Look.REC709, val lut: String = "", val lutMix: Float = 1f,
    /** True when the LUT was made for S-Log3 / S-Gamut3.Cine rather than for the clip's own log. */
    val lutSLog3: Boolean = false,
) {
    /** The same output with no creative changes, for the compare button. */
    fun neutral() = Grade(look = look, lut = lut, lutMix = lutMix, lutSLog3 = lutSLog3)

    /** True when this step leaves the picture alone, so it need not be drawn. */
    val neutral get() = this == neutral()

    fun toJson(): JSONObject = JSONObject().apply {
        listOf("lift" to lift, "gamma" to gamma, "gain" to gain, "offset" to offset).forEach { (n, w) ->
            put(n, JSONArray(listOf(w.x.toDouble(), w.y.toDouble(), w.master.toDouble())))
        }
        listOf("exposure" to exposure, "temp" to temp, "tint" to tint, "contrast" to contrast, "pivot" to pivot,
            "saturation" to saturation, "shadows" to shadows, "highlights" to highlights, "lutMix" to lutMix)
            .forEach { (n, v) -> put(n, v.toDouble()) }
        fun of(l: List<Curve>) = JSONArray(l.map { c -> JSONArray(c.points.flatMap { listOf(it.first.toDouble(), it.second.toDouble()) }) })
        put("curves", of(curves)); put("hueCurves", of(hueCurves))
        put("layers", JSONArray(layers.map { l -> JSONArray(l.numbers().map { it.toDouble() }) }))
        put("look", look.name); put("lut", lut); put("lutSLog3", lutSLog3)
    }

    companion object {
        fun fromJson(j: JSONObject): Grade {
            val d = Grade()
            fun w(n: String) = j.optJSONArray(n)?.let { Wheel(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat()) } ?: Wheel()
            fun f(n: String, v: Float) = j.optDouble(n, v.toDouble()).toFloat()
            fun curves(n: String, d: List<Curve>) = j.optJSONArray(n)?.let { a ->
                List(a.length()) { i -> a.getJSONArray(i).let { c -> Curve(List(c.length() / 2) { c.getDouble(it * 2).toFloat() to c.getDouble(it * 2 + 1).toFloat() }) } }
            } ?: d
            val layers = j.optJSONArray("layers")?.let { a -> List(a.length()) { i -> a.getJSONArray(i).let { l -> Layer.of(FloatArray(l.length()) { l.getDouble(it).toFloat() }) } } }
            return Grade(
                w("lift"), w("gamma"), w("gain"), w("offset"),
                f("exposure", 0f), f("temp", 0f), f("tint", 0f), f("contrast", 1f), f("pivot", d.pivot), f("saturation", 1f),
                f("shadows", 0f), f("highlights", 0f), curves("curves", d.curves), curves("hueCurves", d.hueCurves), layers ?: emptyList(),
                Look.valueOf(j.optString("look", d.look.name)), j.optString("lut"), f("lutMix", 1f), j.optBoolean("lutSLog3"),
            )
        }
    }
}

/** Brings a clip into the space every grade works in, from its recording type and levels. */
class InputParams(f: Footage) {
    val matrix = f.log.gamut.to(Gamut.S_GAMUT3_CINE)
    val codeScale = if (f.expanded) 1023f / 876f else 1f
    val codeAdd = if (f.expanded) -64f / 876f else 0f
    /** True when the clip is in that space already. */
    val nothing = f.log == Log.SLOG3_CINE && !f.expanded
}

/** The numbers the grading shader needs, worked out once per change. */
class GradeParams(g: Grade) {
    /** White balance and exposure, in linear light. */
    val lin: Mat3 = run {
        val wb = whiteBalance(g.temp.toDouble(), g.tint.toDouble())
        val m = Gamut.S_GAMUT3_CINE.toXyz.inverse() * wb * Gamut.S_GAMUT3_CINE.toXyz
        Mat3(DoubleArray(9) { m.m[it] * 2.0.pow(g.exposure.toDouble()) })
    }
    val linOn = g.temp != 0f || g.tint != 0f || g.exposure != 0f
    val lift = g.lift.rgb(.15f, .3f)
    val gamma = g.gamma.rgb(.4f, 1f).map { 2f.pow(-it) }.toFloatArray()
    val gain = g.gain.rgb(.3f, 1f).map { 2f.pow(it) }.toFloatArray()
    val offset = g.offset.rgb(.1f, .3f)
    val contrast = g.contrast
    val pivot = g.pivot
    val saturation = g.saturation
    val shadows = g.shadows
    val highlights = g.highlights

    /** RGBA rows of [CURVE_SIZE] texels: the master curve followed by each channel's own curve. */
    val curves: FloatArray = run {
        val s = g.curves.map { it.sample(CURVE_SIZE) }
        fun at(c: FloatArray, x: Float): Float {
            val p = x.coerceIn(0f, 1f) * (CURVE_SIZE - 1)
            val i = p.toInt().coerceAtMost(CURVE_SIZE - 2)
            return c[i] + (c[i + 1] - c[i]) * (p - i)
        }
        FloatArray(CURVE_SIZE * 4) { if (it % 4 == 3) 1f else at(s[1 + it % 4], s[0][it / 4]) }
    }

    /** RGBA rows: hue turn (0..1 is a full circle), saturation gain and brightness change, by hue. */
    val hue: FloatArray = run {
        val s = g.hueCurves.map { it.sampleAround(CURVE_SIZE) }
        FloatArray(CURVE_SIZE * 4) { val v = if (it % 4 == 3) 0f else s[it % 4][it / 4]; when (it % 4) { 0 -> (v - .5f) / 3; 1 -> v * 2; 2 -> (v - .5f) * .4f; else -> 1f } }
    }
    val hueOn = g.hueCurves.any { c -> c.points.any { !near(it.second, .5f) } }

    // Shader arrays, four numbers per layer.
    private fun pack(g: Grade, f: (Layer) -> List<Float>) = FloatArray(Layer.MAX * 4).also { a -> g.layers.take(Layer.MAX).forEachIndexed { i, l -> f(l).forEachIndexed { k, v -> a[i * 4 + k] = v } } }
    val layers = g.layers.size.coerceAtMost(Layer.MAX)
    val keyA = pack(g) { listOf(it.hue, it.hueWidth, it.soft, if (it.key) 1f else 0f) }
    val keyB = pack(g) { listOf(it.satLo, it.satHi, it.lumLo, it.lumHi) }
    val shapeA = pack(g) { listOf(it.cx, it.cy, it.rx.coerceAtLeast(.001f), it.ry.coerceAtLeast(.001f)) }
    val shapeB = pack(g) { listOf(it.angle, it.feather, it.shape.ordinal.toFloat(), if (it.invert) 1f else 0f) }
    val adjustA = pack(g) { listOf(it.exposure * STOP, it.contrast, it.saturation, it.hueShift) }
    val adjustB = pack(g) { it.push.rgb(.1f, .3f).toList() + 0f }

    companion object {
        const val CURVE_SIZE = 1024
        /** One stop in S-Log3 code, away from the toe. */
        const val STOP = .076949f
    }
}

/** True when two floats are close enough to treat a control as untouched. */
fun near(a: Float, b: Float) = abs(a - b) < 1e-4f
