package app.frame.media

import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/** How loud a sound is all the way through: one byte for each hundredth of a second, the root of the peak times 255. */
class Waves(private val b: ByteArray) {
    /** The highest peak between two times of the file, from 0 to 1. */
    fun peak(fromUs: Long, toUs: Long): Float {
        val a = (fromUs / STEP).coerceIn(0, b.size.toLong()).toInt(); val z = (toUs / STEP + 1).coerceIn(0, b.size.toLong()).toInt()
        var m = 0
        // Far out, every piece of the picture stands for minutes. A look at a part of them is enough.
        val by = maxOf(1, (z - a) / 200); var i = a; while (i < z) { m = maxOf(m, b[i].toInt() and 255); i += by }
        return m / 255f
    }

    companion object {
        const val STEP = 10_000L

        fun read(f: File) = Waves(f.readBytes())

        fun make(lengthUs: Long, to: File, progress: (Float) -> Unit, open: () -> FfmpegAudio) {
            var out = FloatArray((lengthUs / STEP + 100).toInt())
            open().use { a ->
                var at = 0L; var first = true; var turn = 0
                while (true) {
                    val (s, us) = a.next() ?: break
                    if (first) { at = maxOf(0, us * FfmpegAudio.RATE / 1_000_000); first = false }
                    for (i in 0 until s.size / 2) { val k = ((at + i) * 100 / FfmpegAudio.RATE).toInt(); if (k >= out.size) out = out.copyOf(k + 6000); val v = maxOf(abs(s[i * 2]), abs(s[i * 2 + 1])); if (v > out[k]) out[k] = v }
                    at += s.size / 2
                    if (turn++ % 50 == 0) progress((at * 1e6f / FfmpegAudio.RATE / maxOf(1, lengthUs)).coerceAtMost(.99f))
                }
            }
            val part = File(to.path + ".part")
            part.writeBytes(ByteArray(out.size) { Math.round(sqrt(out[it].coerceAtMost(1f)) * 255).toByte() })
            if (!part.renameTo(to)) throw java.io.IOException("Could not save the waveform.")
        }
    }
}
