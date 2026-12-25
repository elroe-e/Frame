package app.frame.motion

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** How much of the camera's movement the stabilizer looks at. */
enum class Calm(val label: String) { MOVE("Position"), TURN("Also zoom, turn"), LEAN("Also tilt") }

/**
 * A steadier picture for one piece of a clip. [track] is the movement of its camera, [smooth] over how many seconds it is evened out,
 * [strength] how much of that is used, and [zoom] the most that the picture may be enlarged to hide its edges, or 0 to leave them in view.
 * [lock] holds the camera still instead.
 */
data class Steady(val track: Int, val how: Calm = Calm.TURN, val smooth: Float = 1f, val strength: Float = 1f, val zoom: Float = 1.25f, val lock: Boolean = false, val on: Boolean = true)

/**
 * The warps that make a clip steady: from places in the picture that is shown to places in the camera's picture, in heights of
 * the picture, for each frame of the camera's movement. The enlargement is the same for the whole piece.
 */
class Steadied(private val motion: Motion, val warps: List<Warp>, val zoom: Double,
    /** The share of the frames that had to be held back to keep the edges out of view. */
    val held: Double) {
    fun at(us: Long) = warps[motion.frame(us)]

    companion object {
        /**
         * [motion] holds the step from the frame before to each frame.
         * A frame's better place is the mean of where the frames around it are, the nearest counting the most.
         */
        fun of(motion: Motion, s: Steady, from: Long, to: Long, aspect: Double): Steadied {
            val steps = when (s.how) { Calm.MOVE -> motion.move; Calm.TURN -> motion.flat; Calm.LEAN -> motion.deep }
            val a = motion.frame(from); val b = maxOf(a, motion.frame(to - Motion.SLACK - 1))
            val times = motion.times
            val span = if (b > a) (times[b] - times[a]) / 1e6 / (b - a) else .04
            val sigma = (s.smooth / 2 / span).coerceAtLeast(.01)
            val n = (sigma * 2.5).roundToInt().coerceIn(1, 400)
            val forth = Array(b - a + 1) { if (it == 0) Warp.NONE else steps[a + it].even() }
            val back = Array(b - a + 1) { forth[it].inverse() }
            val weights = DoubleArray(n + 1) { exp(-.5 * (it / sigma) * (it / sigma)) }
            val fix: List<Warp> = if (s.lock) held(forth) else java.util.stream.IntStream.rangeClosed(0, b - a).parallel().mapToObj { i ->
                // Where places in frame i are in the frames around it.
                val lo = maxOf(0, i - n); val hi = minOf(b - a, i + n); val w = Array(hi - lo + 1) { Warp.NONE }
                for (j in i + 1..hi) w[j - lo] = (forth[j] * w[j - 1 - lo]).even()
                for (j in i - 1 downTo lo) w[j - lo] = (back[j + 1] * w[j + 1 - lo]).even()
                // Past the ends the camera goes on as it moved before them, so that a pan keeps its pace there.
                fun at(j: Int): Warp { val e = j.coerceIn(0, b - a); return if (e == j) w[j - lo] else w[e - lo] * w[(2 * e - j).coerceIn(lo, hi) - lo].inverse() * w[e - lo] }
                val sum = DoubleArray(9); var all = 0.0
                for (k in -n..n) { val g = weights[abs(k)]; val m = at(i + k).even().m; for (q in 0..8) sum[q] += g * m[q]; all += g }
                Warp(DoubleArray(9) { sum[it] / all }).even()
            }.toArray().map { it as Warp }
            // [fix] moves the camera's picture to its better place. What is shown at a place comes from where that takes it back to.
            return fit(motion, fix.map { it.inverse().part(s.strength.toDouble()) }, a, s.zoom.toDouble(), aspect)
        }

        /** Everything back to the frame in the middle. */
        private fun held(forth: Array<Warp>): List<Warp> {
            val mid = forth.size / 2; val out = arrayOfNulls<Warp>(forth.size); out[mid] = Warp.NONE
            // To the middle frame from frame i, one step at a time from the middle outwards.
            for (i in mid + 1 until forth.size) out[i] = (out[i - 1]!! * forth[i].inverse()).even()
            for (i in mid - 1 downTo 0) out[i] = (out[i + 1]!! * forth[i + 1]).even()
            return out.map { it!! }
        }

        /** Whether the picture enlarged by [zoom] shows nothing from outside the camera's. */
        private fun inside(w: Warp, zoom: Double, aspect: Double): Boolean {
            for (cx in doubleArrayOf(-.5, .5)) for (cy in doubleArrayOf(-.5, .5)) {
                val x = aspect / 2 + cx * aspect / zoom; val y = .5 + cy / zoom
                if (w.m[6] * x + w.m[7] * y + w.m[8] <= .2) return false
                if (w.x(x, y) !in -EDGE..aspect + EDGE || w.y(x, y) !in -EDGE..1 + EDGE) return false
            }
            return true
        }
        private const val EDGE = 1e-6

        private fun fit(frames: Motion, l: List<Warp>, a: Int, most: Double, aspect: Double): Steadied {
            fun full(at: List<Warp>) = List(frames.times.size) { at[(it - a).coerceIn(0, at.size - 1)] }
            if (most <= 1.0) return Steadied(frames, full(l), 1.0, 0.0)
            fun need(w: Warp): Double { var lo = 1.0; var hi = 8.0; if (inside(w, 1.0, aspect)) return 1.0; repeat(22) { val m = (lo + hi) / 2; if (inside(w, m, aspect)) hi = m else lo = m }; return hi }
            val zoom = minOf(l.maxOf(::need), most)
            // Where even that is not enough the movement is only partly taken away, and that part changes slowly.
            val part = DoubleArray(l.size) { i -> if (inside(l[i], zoom, aspect)) 1.0 else { var lo = 0.0; var hi = 1.0; repeat(20) { val m = (lo + hi) / 2; if (inside(l[i].part(m), zoom, aspect)) lo = m else hi = m }; lo } }
            val held = part.count { it < .999 } / part.size.toDouble()
            var out = l
            if (held > 0) {
                val r = 12
                val low = DoubleArray(part.size) { i -> var m = 1.0; for (k in maxOf(0, i - r)..minOf(part.size - 1, i + r)) m = minOf(m, part[k]); m }
                out = l.indices.map { i -> var s = 0.0; for (k in -r..r) s += low[(i + k).coerceIn(0, part.size - 1)]; l[i].part(s / (2 * r + 1)) }
            }
            val z = Warp(doubleArrayOf(1 / zoom, 0.0, aspect / 2 * (1 - 1 / zoom), 0.0, 1 / zoom, .5 * (1 - 1 / zoom), 0.0, 0.0, 1.0))
            // Holding back in between can, with a strong perspective, still let a corner show. Then a little less is always enough.
            val sure = out.map { w -> var k = 1.0; while (k > 0 && !inside(w.part(k), zoom, aspect)) k = if (k < .02) 0.0 else k * .95; (w.part(k) * z).even() }
            return Steadied(frames, full(sure), zoom, held)
        }
    }
}
