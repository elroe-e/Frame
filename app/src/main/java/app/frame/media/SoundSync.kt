package app.frame.media

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/** Lines up two recordings of the same moment by how their loudness rises and falls. */
object SoundSync {
    /** Loudness readings per second, so a match is exact to about 5 ms: well inside one video frame. */
    const val RATE = 100

    /** [offsetUs] is how far into the recording the clip starts. [sure] says whether the match stands out from chance. */
    data class Match(val offsetUs: Long, val likeness: Double, val sure: Boolean)

    /** Loudness over time on a log scale, with slow changes taken out so that only speech, claps and noises count. */
    fun envelope(a: FfmpegAudio, stop: () -> Unit = {}): FloatArray {
        val step = FfmpegAudio.RATE / RATE
        var out = FloatArray(4096)
        var size = 0
        var sum = 0.0
        var n = 0
        while (true) {
            stop()
            val b = (a.next() ?: break).first
            var i = 0
            while (i < b.size) {
                val l = b[i].toInt() and 255 or (b[i + 1].toInt() shl 8)
                val r = b[i + 2].toInt() and 255 or (b[i + 3].toInt() shl 8)
                val v = (l + r) / 2.0
                sum += v * v
                i += 4
                if (++n == step) {
                    if (size == out.size) out = out.copyOf(size * 2)
                    out[size++] = ln(sqrt(sum / step) + 20).toFloat() // the 20 keeps hiss from counting as much as speech
                    sum = 0.0; n = 0
                }
            }
        }
        val e = out.copyOf(size)
        val add = DoubleArray(size + 1); for (i in 0 until size) add[i + 1] = add[i] + e[i]
        return FloatArray(size) { val from = maxOf(0, it - RATE); val to = minOf(size, it + RATE); (e[it] - (add[to] - add[from]) / (to - from)).toFloat() }
    }

    fun match(clip: FloatArray, recording: FloatArray): Match? {
        if (clip.size < 2 * RATE || recording.size < 2 * RATE) return null
        var n = 1
        while (n < clip.size + recording.size) n *= 2
        // Correlation for every possible shift at once: multiply the spectra, one of them mirrored.
        val ar = DoubleArray(n); val ai = DoubleArray(n); val br = DoubleArray(n); val bi = DoubleArray(n)
        for (i in clip.indices) ar[i] = clip[i].toDouble()
        for (i in recording.indices) br[i] = recording[i].toDouble()
        fft(ar, ai, false); fft(br, bi, false)
        for (i in 0 until n) { val r = ar[i] * br[i] + ai[i] * bi[i]; val m = ar[i] * bi[i] - ai[i] * br[i]; ar[i] = r; ai[i] = m }
        fft(ar, ai, true)
        fun energy(x: FloatArray) = DoubleArray(x.size + 1).also { for (i in x.indices) it[i + 1] = it[i] + x[i] * x[i] }
        val ea = energy(clip); val eb = energy(recording)
        // At least this much must overlap, or a few alike noises at the very ends would win.
        val least = maxOf(2 * RATE, minOf(clip.size, recording.size) / 2)
        val shifts = -(clip.size - least)..(recording.size - least)
        fun likeness(k: Int): Double {
            val from = maxOf(0, -k); val to = minOf(clip.size, recording.size - k)
            val e = (ea[to] - ea[from]) * (eb[to + k] - eb[from + k])
            return if (e <= 1e-9) 0.0 else ar[if (k >= 0) k else k + n] / n / sqrt(e)
        }
        /** How far a likeness stands above chance. Short overlaps look alike by luck far more easily than long ones. */
        fun weight(k: Int): Double {
            val r = likeness(k).coerceIn(-.999, .999)
            return ln((1 + r) / (1 - r)) / 2 * sqrt((minOf(clip.size, recording.size - k) - maxOf(0, -k)) / RATE.toDouble())
        }
        val best = shifts.maxByOrNull(::weight) ?: return null
        val top = likeness(best)
        val next = shifts.filter { it < best - RATE / 2 || it > best + RATE / 2 }.maxOfOrNull(::weight) ?: 0.0
        // Settle between two readings by the peak's shape.
        val l = likeness(best - 1); val r = likeness(best + 1)
        val bend = l - 2 * top + r
        val fine = if (best - 1 in shifts && best + 1 in shifts && bend < 0) ((l - r) / (2 * bend)).coerceIn(-.5, .5) else 0.0
        return Match(Math.round((best + fine) * 1e6 / RATE), top, weight(best) > 2.2 && weight(best) > next * 1.2) // unrelated talk stays below 1.8
    }

    private fun fft(re: DoubleArray, im: DoubleArray, back: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { re[i] = re[j].also { re[j] = re[i] }; im[i] = im[j].also { im[j] = im[i] } }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2
            val a = (if (back) 2 else -2) * PI / len
            val wr = DoubleArray(half) { cos(a * it) }; val wi = DoubleArray(half) { sin(a * it) }
            for (i in 0 until n step len) for (k in 0 until half) {
                val p = i + k; val q = p + half
                val xr = re[q] * wr[k] - im[q] * wi[k]; val xi = re[q] * wi[k] + im[q] * wr[k]
                re[q] = re[p] - xr; im[q] = im[p] - xi; re[p] += xr; im[p] += xi
            }
            len *= 2
        }
    }
}
