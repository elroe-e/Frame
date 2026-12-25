package app.frame.color

import kotlin.math.log10
import kotlin.math.pow

/** Sony S-Log3. `x` is the 10-bit code value divided by 1023; linear 0.18 is mid grey (code 420). */
object SLog3 {
    const val BLACK = 95f / 1023f
    const val GREY = 420f / 1023f

    fun decode(x: Double): Double =
        if (x >= 171.2102946929 / 1023.0) 10.0.pow((x * 1023.0 - 420.0) / 261.5) * 0.19 - 0.01
        else (x * 1023.0 - 95.0) * 0.01125 / (171.2102946929 - 95.0)

    fun encode(l: Double): Double =
        if (l >= 0.01125) (420.0 + log10((l + 0.01) / 0.19) * 261.5) / 1023.0
        else (l * (171.2102946929 - 95.0) / 0.01125 + 95.0) / 1023.0
}

/** Row-major 3x3 matrix. */
class Mat3(val m: DoubleArray) {
    operator fun times(o: Mat3) = Mat3(DoubleArray(9) { i ->
        (0..2).sumOf { k -> m[i / 3 * 3 + k] * o.m[k * 3 + i % 3] }
    })

    operator fun times(v: DoubleArray) = DoubleArray(3) { r -> (0..2).sumOf { m[r * 3 + it] * v[it] } }

    fun inverse(): Mat3 {
        val (a, b, c) = m
        val d = m[3]; val e = m[4]; val f = m[5]; val g = m[6]; val h = m[7]; val i = m[8]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        return Mat3(doubleArrayOf(
            e * i - f * h, c * h - b * i, b * f - c * e,
            f * g - d * i, a * i - c * g, c * d - a * f,
            d * h - e * g, b * g - a * h, a * e - b * d,
        ).map { it / det }.toDoubleArray())
    }

    /** Column-major floats, the layout OpenGL expects. */
    fun gl() = FloatArray(9) { m[it % 3 * 3 + it / 3].toFloat() }

    companion object {
        fun diag(v: DoubleArray) = Mat3(doubleArrayOf(v[0], 0.0, 0.0, 0.0, v[1], 0.0, 0.0, 0.0, v[2]))
    }
}

enum class Gamut(val label: String, vararg p: Double) {
    S_GAMUT3_CINE("S-Gamut3.Cine", .766, .275, .225, .800, .089, -.087),
    S_GAMUT3("S-Gamut3", .730, .280, .140, .855, .100, -.050),
    REC709("Rec.709", .640, .330, .300, .600, .150, .060),
    REC2020("Rec.2020", .708, .292, .170, .797, .131, .046),
    S_GAMUT("S-Gamut", .730, .280, .140, .855, .100, -.050),
    V_GAMUT("V-Gamut", .730, .280, .165, .840, .100, -.030),
    CINEMA_GAMUT("Cinema Gamut", .740, .270, .170, 1.140, .080, -.100),
    D_GAMUT("D-Gamut", .710, .310, .210, .880, .090, -.080),
    ARRI_WG3("ARRI Wide Gamut 3", .684, .313, .221, .848, .0861, -.102),
    ARRI_WG4("ARRI Wide Gamut 4", .7347, .2653, .1424, .8576, .0991, -.0308);

    /** Linear RGB to XYZ, D65 white. */
    val toXyz: Mat3 = run {
        val cols = Mat3(doubleArrayOf(
            p[0], p[2], p[4],
            p[1], p[3], p[5],
            1 - p[0] - p[1], 1 - p[2] - p[3], 1 - p[4] - p[5],
        ))
        cols * Mat3.diag(cols.inverse() * D65)
    }

    fun to(o: Gamut) = o.toXyz.inverse() * toXyz
}

private val D65 = doubleArrayOf(.3127 / .3290, 1.0, (1 - .3127 - .3290) / .3290)

private val CAT02 = Mat3(doubleArrayOf(.7328, .4296, -.1624, -.7036, 1.6975, .0061, .0030, .0136, .9834))

/** White balance as a CAT02 adaptation in XYZ. temp is in mireds (+ warmer), tint is + magenta. */
fun whiteBalance(temp: Double, tint: Double): Mat3 {
    // Krystek's approximation of the Planckian locus in CIE 1960 uv.
    fun locus(mired: Double): Pair<Double, Double> {
        val t = 1e6 / mired
        return (.860117757 + 1.54118254e-4 * t + 1.28641212e-7 * t * t) / (1 + 8.42420235e-4 * t + 7.08145163e-7 * t * t) to
            (.317398726 + 4.22806245e-5 * t + 4.20481691e-8 * t * t) / (1 - 2.89741816e-5 * t + 1.61456053e-7 * t * t)
    }
    val d = -2 * .3127 + 12 * .3290 + 3
    val base = locus(1e6 / 6504)
    val src = locus(1e6 / 6504 - temp)
    val u = 4 * .3127 / d + src.first - base.first - .763 * tint // across the locus, towards green
    val v = 6 * .3290 / d + src.second - base.second + .646 * tint
    val n = 2 * u - 8 * v + 4
    val x = 3 * u / n
    val y = 2 * v / n
    val from = CAT02 * doubleArrayOf(x / y, 1.0, (1 - x - y) / y)
    val to = CAT02 * D65
    return CAT02.inverse() * Mat3.diag(DoubleArray(3) { to[it] / from[it] }) * CAT02
}

/**
 * Scene light to a Rec.709 picture for a gamma 2.4 screen. The range of S-Log3 is rolled off so that its peak becomes white,
 * and the standard Rec.709 camera curve turns the rest into signal. That curve is what gives full blacks: near black it falls
 * in proportion to the light. This is how a color space transform with tone mapping works in other grading programs.
 */
object Display {
    /** S-Log3 at its highest code, where white is 1. */
    val PEAK = SLog3.decode(1.0)
    /** The brightness that the roll-off leaves almost alone, for a screen of 100 nits. */
    private const val ADAPTED = .09
    val B = PEAK * (1 - ADAPTED) / (PEAK - 1)
    val A = (PEAK + B) / PEAK

    fun encode(scene: Double) = curve(scene.coerceIn(0.0, PEAK).let { A * it / (it + B) })

    private fun curve(t: Double) = if (t < .018053968511) 4.5 * t else 1.099296826809 * t.pow(.45) - .099296826809

    /** Scene light that [encode] turns into this signal, so ordinary video passes through unchanged. */
    fun decode(signal: Double): Double {
        val t = light(signal)
        return B * t / (A - t)
    }
    private fun light(signal: Double) = signal.coerceIn(0.0, 1.0).let { y -> if (y < 4.5 * .018053968511) y / 4.5 else ((y + .099296826809) / 1.099296826809).pow(1 / .45) }

    /** Scene light in S-Gamut3.Cine to the picture for the screen. The roll-off comes before the change to Rec.709, so bright colors keep more of their color. What the screen cannot show is cut off. */
    fun screen(scene: DoubleArray) = (Gamut.S_GAMUT3_CINE.to(Gamut.REC709) * DoubleArray(3) { i -> minOf(scene[i], PEAK).let { if (it > 0) A * it / (it + B) else it * A / B } }).let { t -> DoubleArray(3) { curve(t[it].coerceIn(0.0, 1.0)) } }
    /** The scene that [screen] turns into this picture. */
    fun scene(picture: DoubleArray) = (Gamut.REC709.to(Gamut.S_GAMUT3_CINE) * DoubleArray(3) { light(picture[it]) }).let { t -> DoubleArray(3) { B * t[it] / (A - t[it]) } }
}

/**
 * The temperature and tint that turn a color of the scene (linear, in [gamut]) into neutral grey, as far as the controls
 * reach. Null for a color too dark to tell.
 */
fun neutralize(rgb: DoubleArray, gamut: Gamut = Gamut.S_GAMUT3_CINE): Pair<Double, Double>? {
    if (rgb.min() < .001) return null
    val g = gamut.toXyz
    // How far red and blue are from green after a correction.
    fun off(t: Double, i: Double) = (g.inverse() * whiteBalance(t, i) * g * rgb).let { doubleArrayOf(kotlin.math.ln(it[0].coerceAtLeast(1e-6) / it[1].coerceAtLeast(1e-6)), kotlin.math.ln(it[2].coerceAtLeast(1e-6) / it[1].coerceAtLeast(1e-6))) }
    var t = 0.0; var i = 0.0
    repeat(30) {
        val o = off(t, i); val a = off(t + .5, i); val b = off(t, i + .0005)
        val m = doubleArrayOf((a[0] - o[0]) / .5, (b[0] - o[0]) / .0005, (a[1] - o[1]) / .5, (b[1] - o[1]) / .0005)
        val det = m[0] * m[3] - m[1] * m[2]
        if (kotlin.math.abs(det) < 1e-12) return null
        t = (t - (m[3] * o[0] - m[1] * o[1]) / det).coerceIn(TEMP_RANGE); i = (i - (m[0] * o[1] - m[2] * o[0]) / det).coerceIn(TINT_RANGE)
    }
    return t to i
}
val TEMP_RANGE = -120.0..60.0
val TINT_RANGE = -.03..0.03

/** The Rec.709 look of versions before 0.5.2, kept for grades made with it: a filmic curve that maps mid grey to 0.11 and linear 16 (6.5 stops over grey) to 1.0. */
object Tone {
    const val POWER = 1.2
    val S: Double
    val SCALE: Double

    init {
        fun scale(s: Double) = ((16 + s) / 16).pow(POWER)
        var lo = .01; var hi = 20.0
        repeat(60) {
            val s = (lo + hi) / 2
            if (scale(s) * (.18 / (.18 + s)).pow(POWER) > .11) lo = s else hi = s
        }
        S = lo; SCALE = scale(lo)
    }

    /** Scene light that the look turns into this Rec.709 display light, so ordinary video passes through unchanged. */
    fun inverse(display: Double): Double {
        val r = (display.coerceIn(0.0, .9999) / SCALE).pow(1 / POWER)
        return S * r / (1 - r)
    }
}

/**
 * Turns stored YUV samples, normalised to 0..1, into S-Log3 code values.
 *
 * S-Log3 is defined on the 10-bit code value itself (grey = 420), so a clip flagged as video range must NOT be
 * stretched to full range: luma 420 is grey either way. [expand] is only for our own proxies, which store the code
 * values as ordinary video-range RGB.
 */
class YuvToCode(fullRange: Boolean, bt2020: Boolean, depth: Int, expand: Boolean) {
    val matrix: Mat3
    val offset: DoubleArray

    /** Added after the matrix. */
    val add: Double

    init {
        val max = ((1 shl depth) - 1).toDouble()
        val u = (1 shl (depth - 8)).toDouble()
        val kr = if (bt2020) .2627 else .2126
        val kb = if (bt2020) .0593 else .0722
        val kg = 1 - kr - kb
        val back = if (fullRange || expand) 1.0 else 219 * u / max
        val ys = if (fullRange) 1.0 else max / (219 * u) * back
        val cs = if (fullRange) 1.0 else max / (224 * u) * back
        offset = doubleArrayOf(if (fullRange) 0.0 else 16 * u / max, 128 * u / max, 128 * u / max)
        add = if (fullRange || expand) 0.0 else 16 * u / max
        matrix = Mat3(doubleArrayOf(
            ys, 0.0, cs * 2 * (1 - kr),
            ys, -cs * 2 * (1 - kb) * kb / kg, -cs * 2 * (1 - kr) * kr / kg,
            ys, cs * 2 * (1 - kb), 0.0,
        ))
    }
}
