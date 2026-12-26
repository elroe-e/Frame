package app.frame.color

import kotlin.math.pow

/** What kind of video a timeline makes. The order is the shader's. */
enum class Master(val label: String, val short: String) {
    SDR("Normal (Rec.709)", "SDR"), HDR10("HDR10 (PQ)", "HDR10"), HLG("HLG", "HLG");
    val hdr get() = this != SDR
    /** The luma weights and the gamut of the finished picture. */
    val gamut get() = if (hdr) Gamut.REC2020 else Gamut.REC709
}

/**
 * Finished pictures brighter than ordinary video, after ITU-R BT.2100 and BT.2408. In between sits [Log.HLG]'s scene light:
 * mid grey of 0.18 is 26 nits, white paper 203 nits, and a screen of 1000 nits shows it as the camera meant it.
 */
object Hdr {
    /** Scene light that a screen of 1000 nits shows at its brightest. */
    const val WHITE = 3.75
    /** What HDR screens add to the contrast of a scene, by its brightness as a whole, so that colors keep their hue. */
    const val GAMMA = 1.2
    /** Brightness of ordinary video's white within an HDR picture. */
    const val PAPER = 203.0
    /** From this part of [WHITE] on, highlights are rolled off. Just above white paper. */
    const val KNEE = .3
    val PEAKS = listOf(600, 1000, 2000, 4000)

    /** The most scene light that a peak brightness has room for, 1 being [WHITE]. */
    fun room(peak: Int) = (peak / 1000.0).pow(1 / GAMMA)
    /** The most scene light that a recording can hold. HDR video was made for a screen already and is not rolled off. */
    fun reach(log: Log) = if (log == Log.HLG || log == Log.PQ) 0.0 else log.decode(1.0) / WHITE

    /** Fits scene light up to [reach] into [room]. That of HDR video passes unchanged; only the screen limits it. */
    fun roll(e: Double, reach: Double, room: Double): Double {
        if (e <= KNEE || reach == 0.0) return e
        val t = (e - KNEE) / (room - KNEE); val top = maxOf(1.0, (reach - KNEE) / (room - KNEE))
        return minOf(room, KNEE + (room - KNEE) * t * (1 + t / (top * top)) / (1 + t))
    }

    /** The PQ code of a brightness, and back. */
    fun pq(nits: Double) = (nits.coerceIn(0.0, 10000.0) / 10000).pow(2610 / 16384.0).let { ((3424 / 4096.0 + 2413 / 128.0 * it) / (1 + 2392 / 128.0 * it)).pow(2523 / 32.0) }
    fun nits(pq: Double) = pq.coerceIn(0.0, 1.0).pow(32 / 2523.0).let { ((it - 3424 / 4096.0).coerceAtLeast(0.0) / (2413 / 128.0 - 2392 / 128.0 * it)).pow(16384 / 2610.0) * 10000 }
    /** The signal for a color of ordinary video, given as 0xRRGGBB, in a finished picture of that kind. */
    fun signal(m: Master, rgb: Int): FloatArray {
        val c = DoubleArray(3) { (rgb shr (16 - 8 * it) and 255) / 255.0 }
        if (!m.hdr) return FloatArray(3) { c[it].toFloat() }
        val l = Gamut.REC709.to(Gamut.REC2020) * DoubleArray(3) { c[it].pow(2.4) }
        return FloatArray(3) { (if (m == Master.HLG) hlg(l[it].coerceAtLeast(0.0) * PAPER) else pq(l[it] * PAPER)).toFloat() }
    }
    /** The HLG code of a grey that a 1000 nit screen shows this bright. */
    fun hlg(nits: Double) = Log.HLG.encode((nits / 1000).pow(1 / GAMMA) * WHITE)

    /**
     * What an HDR10 file says about the screen it was made on, as CTA-861.3 lays it out: P3 colors, D65 white, [peak] nits.
     * The two numbers for the brightest spot and the brightest frame are 0, which means that nobody measured them.
     */
    fun about(peak: Int): ByteArray = java.nio.ByteBuffer.allocate(25).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
        put(0)
        for (v in listOf(.680, .320, .265, .690, .150, .060, .3127, .3290)) putShort(Math.round(v * 50000).toInt().toShort())
        putShort(peak.toShort()); putShort(50) // darkest: 0.005 nits, in steps of 0.0001
        putShort(0); putShort(0)
    }.array()
}
