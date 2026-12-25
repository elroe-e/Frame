package app.frame.motion

import app.frame.ai.Area
import app.frame.ai.Matte
import app.frame.ai.Tracker
import app.frame.color.Layer
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/** A small upright picture: red, green, blue and one more byte for each pixel, row by row. */
class Colors(val width: Int, val height: Int, val v: ByteArray)

/** An outline in heights of a picture that is [aspect] times as wide as high. */
internal class Outline(l: Layer, private val aspect: Double) {
    private val x: DoubleArray; private val y: DoubleArray
    init {
        val (cx, cy) = l.middle(aspect); val a = l.angle * 2 * PI; val k = cos(a); val s = sin(a); val o = l.outline()
        x = DoubleArray(o.size) { cx + k * o[it].first * l.rx - s * o[it].second * l.ry }; y = DoubleArray(o.size) { cy + s * o[it].first * l.rx + k * o[it].second * l.ry }
    }
    val left = x.min(); val right = x.max(); val top = y.min(); val bottom = y.max()
    /** The longer side of the box around it. */
    val size = maxOf(right - left, bottom - top)

    /** How far a place is from the line, below 0 inside. */
    fun distance(px: Double, py: Double): Double {
        var d = 1e9; var inside = false; var j = x.size - 1
        for (i in x.indices) {
            val dx = x[j] - x[i]; val dy = y[j] - y[i]; val t = (((px - x[i]) * dx + (py - y[i]) * dy) / (dx * dx + dy * dy).coerceAtLeast(1e-12)).coerceIn(0.0, 1.0)
            d = minOf(d, hypot(x[i] + t * dx - px, y[i] + t * dy - py))
            if ((y[i] > py) != (y[j] > py) && px < dx * (py - y[i]) / dy + x[i]) inside = !inside
            j = i
        }
        return if (inside) -d else d
    }
    /** The box around it, [by] larger on each side, in shares of the picture. */
    fun box(by: Double) = Area(((left - by) / aspect).toFloat(), (top - by).toFloat(), ((right - left + 2 * by) / aspect).toFloat(), (bottom - top + 2 * by).toFloat())
}

/**
 * Tells by color what in and around a spot belongs to the subject. A spot goes along with what it lies on, but a head that
 * turns changes its outline, and then a part of the background gets into the spot. In each frame the colors close by that the
 * mask model is sure of, on the subject and behind it, say which of the two a place in the spot looks like.
 */
internal class Belongs(private val aspect: Double) {
    /** Some typical colors of one side, each with how much it varies. */
    private class Mix(val mid: DoubleArray, val inv: DoubleArray, val rest: Double)
    /** Those of the frame before, from which the next search starts, so that the result does not jump. */
    private val centers = arrayOfNulls<Array<DoubleArray>>(2)

    /** A mask of the surroundings of the spot [l], or null when too little around it is known. [m] is the subject's own mask. */
    fun look(us: Long, c: Colors, l: Layer, m: Matte): Matte? {
        val o = Outline(l, aspect); val halo = l.halo.toDouble(); val h = c.height.toDouble()
        val x0 = ((o.left - o.size) * h).toInt().coerceIn(0, c.width - 1); val x1 = ((o.right + o.size) * h).toInt().coerceIn(x0 + 1, c.width)
        val y0 = ((o.top - o.size) * h).toInt().coerceIn(0, c.height - 1); val y1 = ((o.bottom + o.size) * h).toInt().coerceIn(y0 + 1, c.height)
        val k = ceil(maxOf(x1 - x0, y1 - y0) / CELLS.toDouble()).toInt(); val w = (x1 - x0) / k; val n = (y1 - y0) / k
        if (w < 8 || n < 8) return null
        val f = features(c, x0, y0, k, w, n); val soft = blur(f, 3, w, n, SOFT * h / k)
        // From 0 at the spot's reach around it to 1 on its line, and up to 2 within.
        val inside = FloatArray(w * n) { i -> val x = (x0 + (i % w + .5) * k) / h; val y = (y0 + (i / w + .5) * k) / h
            if (x > o.left - halo && x < o.right + halo && y > o.top - halo && y < o.bottom + halo) (1 - o.distance(x, y) / halo).coerceIn(0.0, 2.0).toFloat() else 0f }
        val said = FloatArray(w * n) { i -> m.at(((x0 + (i % w + .5f) * k) / c.width), ((y0 + (i / w + .5f) * k) / c.height)) }
        // What is inside the spot is in question, so it teaches nothing.
        fun side(sure: (Float) -> Boolean) = (0 until w * n).filter { inside[it] == 0f && sure(said[it]) }
        val behind = side { it < -4 }.ifFew { side { it < -2 } } ?: return null; val hers = side { it > 2.5f }.ifFew { side { it > 1 } } ?: return null
        val a = mixes(soft, behind, 0); val b = mixes(soft, hers, 1)
        val s = blur(FloatArray(w * n) { (far(soft, it, a) - far(soft, it, b) / 2 - EVEN + l.spot * GIVEN * (inside[it] - 1).coerceAtLeast(0f)).coerceIn(-15.0, 15.0).toFloat() }, 1, w, n, CALM * h / k)
        val area = o.box(halo * 1.5 + o.size * .1); val e = Tracker.MASK
        return Matte(us, area, ByteArray(e * e) { i ->
            val x = (((area.x + (i % e + .5f) / e * area.w) * c.width - x0) / k - .5f).coerceIn(0f, w - 1.001f); val y = (((area.y + (i / e + .5f) / e * area.h) * c.height - y0) / k - .5f).coerceIn(0f, n - 1.001f)
            val u = x.toInt(); val v = y.toInt(); val p = x - u; val q = y - v; val j = v * w + u
            Math.round(((s[j] * (1 - p) + s[j + 1] * p) * (1 - q) + (s[j + w] * (1 - p) + s[j + w + 1] * p) * q) / 2 * Matte.STEP + 128).toByte() }, 1f)
    }

    private fun List<Int>.ifFew(f: () -> List<Int>) = if (size >= FEW) this else f().takeIf { it.size >= FEW }

    /** For squares of [k] pixels: how light they are, and red and blue against green, all as logarithms of light. */
    private fun features(c: Colors, x0: Int, y0: Int, k: Int, w: Int, n: Int) = FloatArray(w * n * 3).also { f ->
        for (j in 0 until n) for (i in 0 until w) {
            var r = 0f; var g = 0f; var b = 0f
            for (y in 0 until k) { var p = ((y0 + j * k + y) * c.width + x0 + i * k) * 4; repeat(k) { r += LIGHT[c.v[p].toInt() and 255]; g += LIGHT[c.v[p + 1].toInt() and 255]; b += LIGHT[c.v[p + 2].toInt() and 255]; p += 4 } }
            val o = (j * w + i) * 3; val z = k * k
            f[o] = ln(g / z); f[o + 1] = ln(r / g); f[o + 2] = ln(b / g)
        }
    }

    private fun blur(f: FloatArray, each: Int, w: Int, n: Int, sigma: Double): FloatArray {
        if (sigma < .4) return f
        val r = ceil(sigma * 2.5).toInt(); val g = FloatArray(r + 1) { exp(-it * it / (2 * sigma * sigma)).toFloat() }; val sum = 2 * g.sum() - g[0]
        fun way(a: FloatArray, count: Int, step: Int, at: (Int) -> Int) = FloatArray(a.size) { i -> val p = at(i / each); var s = 0f
            for (d in -r..r) s += a[i + ((p + d).coerceIn(0, count - 1) - p) * step * each] * g[if (d < 0) -d else d]; s / sum }
        return way(way(f, w, 1) { it % w }, n, w) { it / w }
    }

    /** Sorts the colors of [of] into a few groups. */
    private fun mixes(f: FloatArray, of: List<Int>, which: Int): List<Mix> {
        val step = maxOf(1, of.size / MOST); val l = of.indices.step(step).map { of[it] }.toIntArray()
        fun at(i: Int, c: Int) = f[l[i] * 3 + c] * (if (c == 0) 1.0 else TINT)
        fun off(i: Int, m: DoubleArray): Double { val a = at(i, 0) - m[0]; val b = at(i, 1) - m[1]; val c = at(i, 2) - m[2]; return a * a + b * b + c * c }
        val old = centers[which]; val r = java.util.Random(7)
        val mid = old ?: ArrayList<DoubleArray>().also { m ->
            m += DoubleArray(3) { c -> at(l.size / 2, c) }
            while (m.size < GROUPS) { val d = DoubleArray(l.size) { i -> m.minOf { off(i, it) } }; var t = r.nextDouble() * d.sum(); val i = d.indices.firstOrNull { t -= d[it]; t <= 0 } ?: 0; m += DoubleArray(3) { c -> at(i, c) } }
        }.toTypedArray()
        val group = IntArray(l.size); val out = Array(GROUPS) { mid[it].copyOf() }
        repeat(if (old == null) 15 else 3) {
            for (i in l.indices) { var b = 0; var d = Double.MAX_VALUE; for (g in 0 until GROUPS) { val e = off(i, out[g]); if (e < d) { d = e; b = g } }; group[i] = b }
            val s = Array(GROUPS) { DoubleArray(4) }; for (i in l.indices) { val q = s[group[i]]; for (c in 0..2) q[c] += at(i, c); q[3] += 1.0 }
            for (g in 0 until GROUPS) if (s[g][3] > 0) for (c in 0..2) out[g][c] = s[g][c] / s[g][3]
        }
        centers[which] = out
        return (0 until GROUPS).mapNotNull { g ->
            val n = group.count { it == g }; if (n < LEAST) return@mapNotNull null
            val m = DoubleArray(3) { c -> out[g][c] / (if (c == 0) 1.0 else TINT) }; val v = DoubleArray(6)
            for (i in l.indices) if (group[i] == g) { val a = f[l[i] * 3] - m[0]; val b = f[l[i] * 3 + 1] - m[1]; val c = f[l[i] * 3 + 2] - m[2]; v[0] += a * a; v[1] += a * b; v[2] += a * c; v[3] += b * b; v[4] += b * c; v[5] += c * c }
            for (i in 0..5) v[i] /= n.toDouble()
            // Nothing is ever quite one color.
            v[0] += .03 * .03; v[3] += .01 * .01; v[5] += .01 * .01
            val a = v[3] * v[5] - v[4] * v[4]; val b = v[2] * v[4] - v[1] * v[5]; val c = v[1] * v[4] - v[2] * v[3]; val det = v[0] * a + v[1] * b + v[2] * c
            Mix(m, doubleArrayOf(a / det, b / det, c / det, (v[0] * v[5] - v[2] * v[2]) / det, (v[1] * v[2] - v[0] * v[4]) / det, (v[0] * v[3] - v[1] * v[1]) / det), ln(det / 1e-10) - 2 * ln(n / l.size.toDouble()))
        }
    }

    /** How unlike the nearest of [l] a color is. */
    private fun far(f: FloatArray, i: Int, l: List<Mix>): Double {
        var best = Double.MAX_VALUE
        for (g in l) { val a = f[i * 3] - g.mid[0]; val b = f[i * 3 + 1] - g.mid[1]; val c = f[i * 3 + 2] - g.mid[2]; val v = g.inv
            best = minOf(best, v[0] * a * a + v[3] * b * b + v[5] * c * c + 2 * (v[1] * a * b + v[2] * a * c + v[4] * b * c) + g.rest) }
        return best
    }

    private companion object {
        /** Squares along the longer side of what is looked at. */
        const val CELLS = 256
        /** Fewest squares to learn a side from, most that are used, and fewest for a group. */
        const val FEW = 60; const val MOST = 3000; const val LEAST = 12
        const val GROUPS = 4; const val TINT = 4.0
        /** Softening of the picture and of the result, in heights of the picture. */
        const val SOFT = .0031; const val CALM = .0042
        /** From here on a place counts as the subject's. Found with a person in front of a wall of nearly her color. */
        const val EVEN = 8.0
        /** How much the finger's word counts in the middle of the loop. */
        const val GIVEN = 14.0
        val LIGHT = FloatArray(256) { (it / 255f).pow(2.2f) + .01f }
    }
}
