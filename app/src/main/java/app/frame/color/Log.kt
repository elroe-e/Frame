package app.frame.color

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

/** The common shape of camera logs: a line up to [cut], then log10. */
private class Curve10(val cut: Double, val a: Double, val b: Double, val c: Double, val d: Double, val e: Double, val f: Double) {
    private val yCut = e * cut + f
    fun dec(y: Double) = if (y < yCut) (y - f) / e else (10.0.pow((y - d) / c) - b) / a
    fun enc(x: Double) = if (x < cut) e * x + f else c * log10(a * x + b) + d
}

private val V = Curve10(.01, 1.0, .00873, .241514, .598206, 5.6, .125)
private val F1 = Curve10(.00089, .555556, .009468, .344676, .790453, 8.735631, .092864)
private val F2 = Curve10(.000889, 5.555556, .064829, .245281, .384316, 8.799461, .092864)
private val D = Curve10(.0078, .9892, .0108, .256663, .584555, 6.025, .0929)
private val LC3 = Curve10(.010591, 5.555556, .052272, .247190, .385537, 5.367655, .092809)

/**
 * How a clip was recorded. [decode] turns a signal of 0..1 into scene light where mid grey is 0.18.
 *
 * [expand] says how to read files flagged as video range. Some makers define their log on the stored code value
 * itself, others on the signal after the usual stretch from video to full range.
 */
enum class Log(val label: String, val gamut: Gamut, val expand: Boolean, val decode: (Double) -> Double, val encode: (Double) -> Double) {
    SLOG3_CINE("S-Log3 / S-Gamut3.Cine", Gamut.S_GAMUT3_CINE, false, SLog3::decode, SLog3::encode),
    SLOG3("S-Log3 / S-Gamut3", Gamut.S_GAMUT3, false, SLog3::decode, SLog3::encode),
    SLOG2("S-Log2", Gamut.S_GAMUT, false,
        { y -> ((y * 1023 - 64) / 876).let { if (it >= .030001222851889303) 10.0.pow((it - .646596) / .432699) - .037584 else (it - .030001222851889303) / 5 } * .9 * 219 / 155 },
        { x -> (x / .9 * 155 / 219).let { if (it >= 0) .432699 * log10(it + .037584) + .646596 else it * 5 + .030001222851889303 }.let { (it * 876 + 64) / 1023 } }),
    SAMSUNG("Samsung Log", Gamut.REC2020, true,
        { y -> if (y >= .206561909) 10.0.pow((y - .720504856) / .258984868) - .0003645 else .016904 - 10.0.pow((y.coerceAtLeast(0.0) + .24597) / -.20942) },
        { x -> if (x >= .01) .258984868 * log10(x + .0003645) + .720504856 else -.20942 * log10(.016904 - x.coerceAtLeast(-.05)) - .24597 }),
    APPLE("Apple Log", Gamut.REC2020, true,
        { y -> if (y >= 47.28711236 * (.01 + .05641088).pow(2)) 2.0.pow((y - .69336945) / .08550479) - .00964052 else sqrt(y.coerceAtLeast(0.0) / 47.28711236) - .05641088 },
        { x -> if (x >= .01) .08550479 * log2(x + .00964052) + .69336945 else 47.28711236 * (x.coerceAtLeast(-.05641088) + .05641088).pow(2) }),
    VLOG("Panasonic V-Log", Gamut.V_GAMUT, false, V::dec, V::enc),
    CLOG2("Canon Log 2", Gamut.CINEMA_GAMUT, false,
        { y -> (y - .092864125).let { sign(it) * (10.0.pow(abs(it) / .24136077) - 1) / 87.09937546 * .9 } },
        { x -> .092864125 + sign(x) * .24136077 * log10(abs(x) / .9 * 87.09937546 + 1) }),
    CLOG3("Canon Log 3", Gamut.CINEMA_GAMUT, false,
        { y -> .9 * if (y < .097465473) -(10.0.pow((.12783901 - y) / .36726845) - 1) / 14.98325 else if (y <= .15277891) (y - .12512219) / 1.9754798 else (10.0.pow((y - .12240537) / .36726845) - 1) / 14.98325 },
        { x -> (x / .9).let { if (it < -.014) -.36726845 * log10(1 - 14.98325 * it) + .12783901 else if (it <= .014) 1.9754798 * it + .12512219 else .36726845 * log10(14.98325 * it + 1) + .12240537 } }),
    FLOG("Fujifilm F-Log", Gamut.REC2020, false, F1::dec, F1::enc),
    FLOG2("Fujifilm F-Log2", Gamut.REC2020, false, F2::dec, F2::enc),
    NLOG("Nikon N-Log", Gamut.REC2020, false,
        { y -> if (y < 452 / 1023.0) (y / (650 / 1023.0)).pow3() - .0075 else exp((y - 619 / 1023.0) / (150 / 1023.0)) },
        { x -> if (x < .328) 650 / 1023.0 * cbrt(x + .0075) else 150 / 1023.0 * ln(x) + 619 / 1023.0 }),
    DLOG("DJI D-Log", Gamut.D_GAMUT, false, D::dec, D::enc),
    LOGC3("ARRI LogC3", Gamut.ARRI_WG3, true, LC3::dec, LC3::enc),
    LOGC4("ARRI LogC4", Gamut.ARRI_WG4, true, { y -> (2.0.pow(14 * (y - C4C) / C4B + 6) - 64) / C4A }, { x -> (log2((C4A * x + 64).coerceAtLeast(1.0)) - 6) / 14 * C4B + C4C }),
    HLG("HLG (HDR video)", Gamut.REC2020, true,
        { y -> 3.75 * if (y <= .5) y.coerceAtLeast(0.0).pow(2) / 3 else (exp((y - .55991073) / .17883277) + .28466892) / 12 },
        { x -> (x / 3.75).let { if (it <= 1 / 12.0) sqrt(3 * it.coerceAtLeast(0.0)) else .17883277 * ln(12 * it - .28466892) + .55991073 } }),
    /** Meant for a screen of 1000 nits, whose curve is taken back out, so that the same scene looks alike in both kinds of HDR. */
    PQ("HDR10 (PQ video)", Gamut.REC2020, true,
        { y -> y.coerceIn(0.0, 1.2).pow(1 / PQ2).let { ((it - PQ_C1).coerceAtLeast(0.0) / (PQ_C2 - PQ_C3 * it)).pow(1 / PQ1) * 10 }.pow(1 / 1.2) * 3.75 },
        { x -> ((x.coerceAtLeast(0.0) / 3.75).pow(1.2) / 10).pow(PQ1).let { ((PQ_C1 + PQ_C2 * it) / (1 + PQ_C3 * it)).pow(PQ2) } }),
    REC709("Rec.709 (normal video)", Gamut.REC709, true,
        { y -> Tone.inverse(y.coerceAtLeast(0.0).pow(2.4)) },
        { x -> (Tone.SCALE * (x.coerceAtLeast(0.0) / (x.coerceAtLeast(0.0) + Tone.S)).pow(Tone.POWER)).coerceIn(0.0, 1.0).pow(1 / 2.4) }),
    /** The picture that [Display] makes for a screen, and so also ordinary video on its way through it. Not a choice for a clip. */
    REC709_DISPLAY("Rec.709 (screen), before 0.9.5", Gamut.REC709, true, Display::decode, Display::encode),
    /** The same with the highlights rolled off in S-Gamut3.Cine. For anything but greys that takes [Display.screen], since the channels then depend on each other. */
    REC709_SCREEN("Rec.709 (screen)", Gamut.REC709, true, Display::decode, Display::encode);

    /** A finished picture. */
    val shown get() = this == REC709_DISPLAY || this == REC709_SCREEN

    /** [decode] over signals -0.1..1.1. */
    val decodeTable by lazy { FloatArray(TABLE) { decode(-.1 + 1.2 * it / (TABLE - 1)).toFloat() } }

    /** Our working S-Log3 code, -0.1..1.2, to this log's signal. Used to feed LUTs made for it. */
    val encodeTable by lazy { FloatArray(TABLE) { encode(SLog3.decode(-.1 + 1.3 * it / (TABLE - 1))).toFloat() } }

    companion object {
        const val TABLE = 4096
        /** What a clip can be marked as. */
        val choices = entries.filter { !it.shown }
        /** What a node can read or make. */
        val spaces = listOf(REC709_SCREEN) + (choices - REC709)
    }
}

private const val PQ1 = 2610 / 16384.0
private const val PQ2 = 2523 / 32.0
private const val PQ_C1 = 3424 / 4096.0
private const val PQ_C2 = 2413 / 128.0
private const val PQ_C3 = 2392 / 128.0
private const val C4A = (262144.0 - 16) / 117.45
private const val C4B = (1023.0 - 95) / 1023
private const val C4C = 95.0 / 1023
private fun Double.pow3() = this * this * this

enum class Levels(val label: String) { AUTO("Automatic"), AS_IS("Leave as recorded"), EXPAND("Expand video range") }

/** How to read one media file. [videoRange] is the file's own flag. */
data class Footage(val log: Log = Log.SLOG3_CINE, val levels: Levels = Levels.AUTO, val videoRange: Boolean = false) {
    val expanded get() = when (levels) { Levels.AUTO -> videoRange && log.expand; Levels.AS_IS -> false; Levels.EXPAND -> true }
}
