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

enum class Look { REC709, LOG, LUT }

data class Grade(
    val lift: Wheel = Wheel(), val gamma: Wheel = Wheel(), val gain: Wheel = Wheel(), val offset: Wheel = Wheel(),
    val exposure: Float = 0f, val temp: Float = 0f, val tint: Float = 0f,
    val contrast: Float = 1f, val pivot: Float = SLog3.GREY, val saturation: Float = 1f,
    val shadows: Float = 0f, val highlights: Float = 0f,
    /** Master, red, green, blue. */
    val curves: List<Curve> = List(4) { Curve() },
    val gamut: Gamut = Gamut.S_GAMUT3_CINE,
    /** For footage whose S-Log3 codes were squeezed into video range by another tool. */
    val expandLevels: Boolean = false,
    val look: Look = Look.REC709, val lut: String = "", val lutMix: Float = 1f,
) {
    /** The same clip setup with no creative changes, for the compare button. */
    fun neutral() = Grade(gamut = gamut, expandLevels = expandLevels, look = look, lut = lut, lutMix = lutMix)

    fun toJson(): JSONObject = JSONObject().apply {
        listOf("lift" to lift, "gamma" to gamma, "gain" to gain, "offset" to offset).forEach { (n, w) ->
            put(n, JSONArray(listOf(w.x.toDouble(), w.y.toDouble(), w.master.toDouble())))
        }
        listOf("exposure" to exposure, "temp" to temp, "tint" to tint, "contrast" to contrast, "pivot" to pivot,
            "saturation" to saturation, "shadows" to shadows, "highlights" to highlights, "lutMix" to lutMix)
            .forEach { (n, v) -> put(n, v.toDouble()) }
        put("curves", JSONArray(curves.map { c -> JSONArray(c.points.flatMap { listOf(it.first.toDouble(), it.second.toDouble()) }) }))
        put("gamut", gamut.name); put("expandLevels", expandLevels); put("look", look.name); put("lut", lut)
    }

    companion object {
        fun fromJson(j: JSONObject): Grade {
            val d = Grade()
            fun w(n: String) = j.optJSONArray(n)?.let { Wheel(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat()) } ?: Wheel()
            fun f(n: String, v: Float) = j.optDouble(n, v.toDouble()).toFloat()
            val curves = j.optJSONArray("curves")?.let { a ->
                List(4) { i -> a.getJSONArray(i).let { c -> Curve(List(c.length() / 2) { c.getDouble(it * 2).toFloat() to c.getDouble(it * 2 + 1).toFloat() }) } }
            } ?: d.curves
            return Grade(
                w("lift"), w("gamma"), w("gain"), w("offset"),
                f("exposure", 0f), f("temp", 0f), f("tint", 0f), f("contrast", 1f), f("pivot", d.pivot), f("saturation", 1f),
                f("shadows", 0f), f("highlights", 0f), curves,
                Gamut.valueOf(j.optString("gamut", d.gamut.name)), j.optBoolean("expandLevels"),
                Look.valueOf(j.optString("look", d.look.name)), j.optString("lut"), f("lutMix", 1f),
            )
        }
    }
}

/** The numbers the grading shader needs, worked out once per change. */
class GradeParams(g: Grade) {
    val lin: Mat3 = run {
        val wb = whiteBalance(g.temp.toDouble(), g.tint.toDouble())
        val m = Gamut.S_GAMUT3_CINE.toXyz.inverse() * wb * g.gamut.toXyz
        Mat3(DoubleArray(9) { m.m[it] * 2.0.pow(g.exposure.toDouble()) })
    }
    val lift = g.lift.rgb(.15f, .3f)
    val gamma = g.gamma.rgb(.4f, 1f).map { 2f.pow(-it) }.toFloatArray()
    val gain = g.gain.rgb(.3f, 1f).map { 2f.pow(it) }.toFloatArray()
    val offset = g.offset.rgb(.1f, .3f)
    val contrast = g.contrast
    val pivot = g.pivot
    val saturation = g.saturation
    val shadows = g.shadows
    val highlights = g.highlights
    val codeScale = if (g.expandLevels) 1023f / 876f else 1f
    val codeAdd = if (g.expandLevels) -64f / 876f else 0f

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

    companion object { const val CURVE_SIZE = 1024 }
}

/** True when two floats are close enough to treat a control as untouched. */
fun near(a: Float, b: Float) = abs(a - b) < 1e-4f
