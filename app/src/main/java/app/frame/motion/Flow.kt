package app.frame.motion

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/** A picture in shades of grey from 0 to 255, with smaller copies, each half the size of the one before. */
class Grey(val width: Int, val height: Int, val v: FloatArray) {
    val half: Grey? by lazy {
        if (minOf(width, height) < 48) null else {
            val w = width / 2; val h = height / 2
            // Softened a little on the way, so that small movements in the small copies are not lost in jagged edges.
            val t = FloatArray(w * height)
            for (y in 0 until height) for (x in 0 until w) { val r = y * width; val c = 2 * x; t[y * w + x] = (v[r + maxOf(c - 1, 0)] + 3 * v[r + c] + 3 * v[r + c + 1] + v[r + minOf(c + 2, width - 1)]) / 8 }
            Grey(w, h, FloatArray(w * h) { i -> val x = i % w; val c = i / w * 2; (t[maxOf(c - 1, 0) * w + x] + 3 * t[c * w + x] + 3 * t[(c + 1) * w + x] + t[minOf(c + 2, height - 1) * w + x]) / 8 })
        }
    }

    /** The shade between four pixels. Positions count from the middle of the first pixel. */
    fun at(x: Float, y: Float): Float {
        val a = x.coerceIn(0f, width - 1.001f); val b = y.coerceIn(0f, height - 1.001f)
        val i = a.toInt(); val j = b.toInt(); val f = a - i; val g = b - j; val k = j * width + i
        return (v[k] * (1 - f) + v[k + 1] * f) * (1 - g) + (v[k + width] * (1 - f) + v[k + width + 1] * f) * g
    }
}

/** A small square of a picture around a point, with a pixel to spare on each side for its slopes. */
private class Patch(p: Grey, x: Float, y: Float) {
    val v = FloatArray(SIDE * SIDE) { p.at(x + it % SIDE - R - 1, y + it / SIDE - R - 1) }

    companion object {
        /** Pixels from the middle to the edge. */
        const val R = 7
        const val SIDE = 2 * R + 3
        const val N = (2 * R + 1) * (2 * R + 1)
    }
}

/** Looks for [t] near [x], [y] of [p], where it is scaled and turned by [a] and [b]. Returns the place and how alike it is there, from -1 to 1, or null if there is nothing to hold on to. */
private fun find(t: Patch, p: Grey, x: Float, y: Float, a: Float = 1f, b: Float = 0f, steps: Int = 12): FloatArray? {
    val r = Patch.R; val s = Patch.SIDE; val v = t.v
    var xx = 0f; var xy = 0f; var yy = 0f; var mean = 0f
    for (j in 1 until s - 1) for (i in 1 until s - 1) { val k = j * s + i; val gx = (v[k + 1] - v[k - 1]) / 2; val gy = (v[k + s] - v[k - s]) / 2; xx += gx * gx; xy += gx * gy; yy += gy * gy; mean += v[k] }
    mean /= Patch.N
    val det = xx * yy - xy * xy
    if ((xx + yy - sqrt((xx - yy) * (xx - yy) + 4 * xy * xy)) / 2 < Patch.N * .5f || det <= 0) return null
    var u = x; var w = y; var like = 0f
    val q = FloatArray(Patch.N)
    for (n in 0..steps) {
        var m = 0f; var c = 0
        for (j in -r..r) for (i in -r..r) { val z = p.at(u + a * i - b * j, w + b * i + a * j); q[c++] = z; m += z }
        m /= Patch.N
        // Light may change between the frames, so only the pattern counts: both without their mean, at the same strength.
        var tt = 0f; var qq = 0f; var tq = 0f; c = 0
        for (j in 1 until s - 1) for (i in 1 until s - 1) { val d = v[j * s + i] - mean; val e = q[c++] - m; tt += d * d; qq += e * e; tq += d * e }
        like = tq / sqrt(tt * qq + 1e-3f)
        if (n == steps) break
        val gain = if (qq > 1e-3f) (tq / qq).coerceIn(.4f, 2.5f) else 1f
        var bx = 0f; var by = 0f; c = 0
        for (j in 1 until s - 1) for (i in 1 until s - 1) { val k = j * s + i; val d = v[k] - mean - gain * (q[c++] - m); bx += d * (v[k + 1] - v[k - 1]) / 2; by += d * (v[k + s] - v[k - s]) / 2 }
        val dx = (yy * bx - xy * by) / det; val dy = (xx * by - xy * bx) / det
        u += a * dx - b * dy; w += b * dx + a * dy
        if (abs(u - x) > 4 * r || abs(w - y) > 4 * r) return null
        if (abs(dx) + abs(dy) < .02f) { if (n > 0) break }
    }
    return if (u < 0 || w < 0 || u > p.width - 1 || w > p.height - 1) null else floatArrayOf(u, w, like)
}

/** Follows a point from one frame to the next, from the smallest of [copies] to the full size. */
private fun follow(a: Grey, b: Grey, x: Float, y: Float, tx: Float, ty: Float, copies: Int = 5): FloatArray? {
    val pa = generateSequence(a) { it.half }.take(copies).toList(); val pb = generateSequence(b) { it.half }.take(copies).toList()
    var u = tx; var w = ty; var got: FloatArray? = null
    for (l in pa.indices.reversed()) {
        val k = 1f / (1 shl l); val o = (k - 1) / 2
        // What cannot be seen in a small copy may still be found in a larger one.
        val f = find(Patch(pa[l], x * k + o, y * k + o), pb[l], u * k + o, w * k + o)
        if (f == null) { if (l == 0) return null; continue }
        u = (f[0] - o) / k; w = (f[1] - o) / k; got = f
    }
    return got?.let { floatArrayOf(u, w, it[2]) }
}

/** Points that are easy to find again: the best one in each cell of [step] pixels, best first. [weight] is 0 where none are wanted. */
internal fun corners(g: Grey, step: Int, weight: (Float, Float) -> Float): List<FloatArray> {
    val out = ArrayList<FloatArray>(); val edge = Patch.R + 2; val w = g.width
    for (cy in edge until g.height - edge step step) for (cx in edge until w - edge step step) {
        if (weight(cx + step / 2f, cy + step / 2f) <= 0) continue
        var best = 0f; var bx = 0; var by = 0
        for (y in cy until minOf(cy + step, g.height - edge) step 2) for (x in cx until minOf(cx + step, w - edge) step 2) {
            var xx = 0f; var xy = 0f; var yy = 0f
            for (j in -3..3) for (i in -3..3) { val k = (y + j) * w + x + i; val gx = (g.v[k + 1] - g.v[k - 1]) / 2; val gy = (g.v[k + w] - g.v[k - w]) / 2; xx += gx * gx; xy += gx * gy; yy += gy * gy }
            val s = (xx + yy - sqrt((xx - yy) * (xx - yy) + 4 * xy * xy)) / 2 / 49
            if (s > best) { best = s; bx = x; by = y }
        }
        if (best > .6f) out += floatArrayOf(bx.toFloat(), by.toFloat(), best * weight(bx.toFloat(), by.toFloat()))
    }
    return out.sortedByDescending { it[2] }
}

/** A pair of places of the same thing, in heights of the picture, and how much it counts. */
internal class Pair4(val ax: Double, val ay: Double, val bx: Double, val by: Double, val weight: Double = 1.0)

/** Works out the movement that most pairs agree on. */
internal object Fit {
    /** The best movement without a turn or zoom for weighted pairs, or with them if [turns]. */
    fun flat(l: List<Pair4>, k: (Pair4) -> Double, turns: Boolean = true): Warp? {
        var s = 0.0; var ax = 0.0; var ay = 0.0; var bx = 0.0; var by = 0.0
        for (p in l) { val w = p.weight * k(p); s += w; ax += w * p.ax; ay += w * p.ay; bx += w * p.bx; by += w * p.by }
        if (s <= 0) return null
        ax /= s; ay /= s; bx /= s; by /= s
        if (!turns) return Warp.of(bx - ax, by - ay)
        var d = 0.0; var c = 0.0; var n = 0.0
        for (p in l) { val w = p.weight * k(p); val x = p.ax - ax; val y = p.ay - ay; val u = p.bx - bx; val v = p.by - by; d += w * (x * u + y * v); c += w * (x * v - y * u); n += w * (x * x + y * y) }
        if (n < 1e-12) return null
        val a = d / n; val b = c / n
        return Warp(doubleArrayOf(a, -b, bx - a * ax + b * ay, b, a, by - b * ax - a * ay, 0.0, 0.0, 1.0))
    }

    fun miss(w: Warp, p: Pair4) = sqrt(miss2(w, p))
    /** The same squared: a phone works out roots slowly, and this is asked hundreds of thousands of times for each frame. */
    private fun miss2(w: Warp, p: Pair4): Double {
        val m = w.m; val d = m[6] * p.ax + m[7] * p.ay + m[8]
        val x = (m[0] * p.ax + m[1] * p.ay + m[2]) / d - p.bx; val y = (m[3] * p.ax + m[4] * p.ay + m[5]) / d - p.by
        return x * x + y * y
    }

    /** Tries the movements of [tries] random pairs of points and keeps the one that suits the most others within [near]. Returns it and the share that it suits. */
    fun most(l: List<Pair4>, near: Double, turns: Boolean = true, tries: Int = 200): Pair<Warp, Double>? {
        if (l.size < 3) return null
        val r = java.util.Random(7); val all = l.sumOf { it.weight }
        var best: Warp? = null; var score = 0.0
        repeat(if (turns) tries else minOf(tries, l.size)) { n ->
            val w = if (turns) { val a = l[r.nextInt(l.size)]; val b = l[r.nextInt(l.size)]; if (a === b || hypot(a.ax - b.ax, a.ay - b.ay) < near * 4) return@repeat; flat(listOf(a, b), { 1.0 }) } else flat(listOf(l[n * l.size / minOf(tries, l.size)]), { 1.0 }, false)
            w ?: return@repeat
            // Nothing grows or shrinks to a third from one mark to the next without being lost first.
            if (turns && hypot(w.m[0], w.m[3]) !in .15..6.0) return@repeat
            var s = 0.0; for (i in l.indices) { val p = l[i]; val m = miss2(w, p) / (near * near); if (m < 1) s += p.weight * (1 - m) }
            if (s > score) { score = s; best = w }
        }
        var w = best ?: return null
        repeat(4) { val now = w; flat(l, { p -> val m = miss2(now, p) / (near * near); if (m < 1) (1 - m) * (1 - m) else 0.0 }, turns)?.let { w = it } }
        val end = w
        return w to l.sumOf { if (miss(end, it) < near) it.weight else 0.0 } / all
    }

    /** Lets [from] lean where the pairs ask for it. The fewer and closer together the points, the more it stays as it is. */
    fun deep(l: List<Pair4>, from: Warp, near: Double, hold: Double): Warp {
        val good = l.filter { miss(from, it) < near * 2.5 }
        if (good.size < 8) return from
        // Around the middle of the points, in units of their spread, the eight numbers are about equally large.
        val mx = good.sumOf { it.ax } / good.size; val my = good.sumOf { it.ay } / good.size
        val r = good.sumOf { hypot(it.ax - mx, it.ay - my) } / good.size
        if (r < 1e-4) return from
        val unit = Warp(doubleArrayOf(r, 0.0, mx, 0.0, r, my, 0.0, 0.0, 1.0)); val start = (from * unit).even().m
        val h = start.copyOf()
        repeat(6) {
            val n = Array(8) { DoubleArray(9) }
            for (p in good) {
                val x = (p.ax - mx) / r; val y = (p.ay - my) / r; val d = h[6] * x + h[7] * y + 1
                val u = (h[0] * x + h[1] * y + h[2]) / d; val v = (h[3] * x + h[4] * y + h[5]) / d
                val e = hypot(u - p.bx, v - p.by) / near; val w = p.weight / (1 + e * e) / (1 + e * e)
                val ju = doubleArrayOf(x / d, y / d, 1 / d, 0.0, 0.0, 0.0, -u * x / d, -u * y / d, p.bx - u); val jv = doubleArrayOf(0.0, 0.0, 0.0, x / d, y / d, 1 / d, -v * x / d, -v * y / d, p.by - v)
                for (i in 0..7) for (j in 0..8) n[i][j] += w * (ju[i] * ju[j] + jv[i] * jv[j])
            }
            for (i in 0..7) { val k = if (i < 6) 1e-6 * good.size else hold * good.size * r * r; n[i][i] += k; n[i][8] += k * (start[i] - h[i]) }
            val s = solve(n) ?: return from
            for (i in 0..7) h[i] += s[i]
        }
        val w = (Warp(h) * unit.inverse()).even()
        return if (w.m.all { it.isFinite() } && good.sumOf { minOf(miss(w, it), near) } <= good.sumOf { minOf(miss(from, it), near) }) w else from
    }

    private fun solve(a: Array<DoubleArray>): DoubleArray? {
        val n = a.size
        for (i in 0 until n) {
            val p = (i until n).maxBy { abs(a[it][i]) }; if (abs(a[p][i]) < 1e-14) return null
            val t = a[i]; a[i] = a[p]; a[p] = t
            for (k in i + 1 until n) { val f = a[k][i] / a[i][i]; for (j in i..n) a[k][j] -= f * a[i][j] }
        }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) { var s = a[i][n]; for (j in i + 1 until n) s -= a[i][j] * x[j]; x[i] = s / a[i][i] }
        return x
    }
}

/**
 * Follows what is in a window. Each point is found again in two steps: from the frame before, and then against the way it
 * looked when it was picked, so that small errors do not add up. The movement is the one that most points agree on.
 * [inside] says how deep a place of the first frame, in heights of the picture, lies in the window: 1 in the middle, 0 at its edge and below 0 outside.
 */
class WindowTracker(first: Grey, private val inside: (Double, Double) -> Double) {
    /** [x], [y]: where it is in the first frame. [u], [v]: where it was seen last. [scale] and [turn] are the window's when it was picked. */
    private class Point(val x: Double, val y: Double, var u: Float, var v: Float, val look: Patch, val a: Double, val b: Double) { var bad = 0 }
    private val h = first.height.toDouble()
    private var points = ArrayList<Point>()
    private var last = first
    private var now = Warp.NONE
    /** The movement from the frame before to this one, to begin looking in the right place. */
    private var pace = Warp.NONE
    private var missed = 0
    /** The movement up to the newest frame that was good. */
    val flat get() = now
    var deep = Warp.NONE
        private set
    /** Points in use. */
    val count get() = points.size
    private val step: Int
    /** The middle of the window and about how far it reaches, in heights of the picture. */
    private val mx: Double; private val my: Double; private val reach: Double
    /** How far a point may be off and still go along. A face or a coat is never quite stiff. */
    private val loose: Double
    /** Places all over the window. */
    private val spots: List<DoubleArray>
    init {
        // As many cells as give a good number of points, in a window of any size.
        val wide = first.width / h; var n = 0; var x0 = 9.0; var x1 = -9.0; var y0 = 9.0; var y1 = -9.0
        for (j in 0 until 120) for (i in 0 until 200) { val x = (i + .5) / 200 * wide; val y = (j + .5) / 120; if (inside(x, y) > 0) { n++; x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) } }
        val area = n / 24000.0 * wide
        step = sqrt(area * h * h / 90).toInt().coerceIn(6, 40)
        mx = (x0 + x1) / 2; my = (y0 + y1) / 2; reach = sqrt(area / Math.PI)
        loose = (reach * .05).coerceIn(2 / 540.0, 12 / 540.0)
        spots = if (n == 0) emptyList() else List(GRID * GRID) { doubleArrayOf(x0 + (x1 - x0) * (it % GRID + .5) / GRID, y0 + (y1 - y0) * (it / GRID + .5) / GRID) }.filter { inside(it[0], it[1]) > 0 }
        fill()
    }

    /** The copy of a picture whose pixels are about as far apart as the [spots]. */
    private fun small(g: Grey): Grey { var s = g; while (true) s = s.half?.takeIf { it.height * reach * 2 / GRID >= .8 } ?: return s }
    /** The window's picture where [w] and then a move by [dx], [dy] put it. */
    private fun look(g: Grey, w: Warp, dx: Double, dy: Double): FloatArray { val s = small(g); val k = s.height
        return FloatArray(spots.size) { val (x, y) = spots[it]; s.at(((w.x(x, y) + dx) * k - .5).toFloat(), ((w.y(x, y) + dy) * k - .5).toFloat()) } }
    private fun alike(a: FloatArray, b: FloatArray): Double { val ma = a.average(); val mb = b.average(); var aa = 0.0; var bb = 0.0; var ab = 0.0; for (i in a.indices) { val u = a[i] - ma; val v = b[i] - mb; aa += u * u; bb += v * v; ab += u * v }; return ab / sqrt(aa * bb + 1.0) }

    /** Where the window's picture [what] is in [g], as a move from [w] no further than [far]. Returns the move and how alike it is there. */
    private fun search(g: Grey, what: FloatArray, w: Warp, far: Double): Triple<Double, Double, Double> {
        val d = reach * 2 / GRID; val n = (far / d).toInt().coerceIn(2, 30)
        val rows = java.util.stream.IntStream.rangeClosed(-n, n).parallel().mapToObj { j ->
            (-n..n).map { i -> val a = alike(what, look(g, w, i * d, j * d)); Triple(i * d, j * d, a - .1 * hypot(i.toDouble(), j.toDouble()) / n) }.maxBy { it.third } }.toArray()
        @Suppress("UNCHECKED_CAST") var best = (rows.toList() as List<Triple<Double, Double, Double>>).maxBy { it.third }.let { (x, y) -> Triple(x, y, alike(what, look(g, w, x, y))) }
        for (e in listOf(d / 2, d / 4)) for (j in -1..1) for (i in -1..1) { val x = best.first + i * e; val y = best.second + j * e; val a = alike(what, look(g, w, x, y)); if (a > best.third) best = Triple(x, y, a) }
        return best
    }
    /** False when there is nothing in the window to hold on to. */
    val able get() = points.size >= 6

    private fun fill() {
        val back = now.inverse()
        val s = hypot(now.m[0], now.m[3]); val a = now.m[0]; val b = now.m[3]
        val near = step * .7f
        val spots = corners(last, maxOf(5, (step * s.coerceIn(.5, 2.0)).toInt())) { x, y -> val u = (x + .5) / h; val v = (y + .5) / h; inside(back.x(u, v), back.y(u, v)).let { if (it <= 0) 0f else (.3 + it).toFloat() } }
        for (c in spots) {
            if (points.size >= MOST) break
            if (points.any { abs(it.u - c[0]) < near && abs(it.v - c[1]) < near }) continue
            val u = (c[0] + .5) / h; val v = (c[1] + .5) / h
            points += Point(back.x(u, v), back.y(u, v), c[0], c[1], Patch(last, c[0], c[1]), a, b)
        }
    }

    /** Looks at the next frame. Returns false if the subject was not found there. */
    fun next(p: Grey): Boolean {
        // First the window as a whole, which finds it also after a jerk of the camera, and then each of its points from there.
        var guess = pace * now
        val whole = search(p, look(last, now, 0.0, 0.0), guess, .2 + .1 * missed)
        guess = if (whole.third > .5) Warp.of(whole.first, whole.second) * guess else guess
        val seen = java.util.Arrays.stream(points.toTypedArray()).parallel().map { q ->
            val gx = (guess.x(q.x, q.y) - now.x(q.x, q.y)) * h; val gy = (guess.y(q.x, q.y) - now.y(q.x, q.y)) * h
            follow(last, p, q.u, q.v, (q.u + gx).toFloat(), (q.v + gy).toFloat(), 3)?.takeIf { it[2] > .6f }
        }.toArray()
        fun pairs(l: List<Pair<Point, FloatArray>>) = l.map { (q, f) -> Pair4(q.x, q.y, (f[0] + .5) / h, (f[1] + .5) / h, .3 + inside(q.x, q.y).coerceIn(0.0, 1.0)) }
        val first = points.indices.mapNotNull { i -> (seen[i] as FloatArray?)?.let { points[i] to it } }
        val rough = if (first.size < 5) null else Fit.most(pairs(first), loose * 1.5)?.takeIf { it.second > .3 }
        if (rough == null) { missed++; return false }
        // Now against the first look of each point, turned and zoomed by what is known of the movement.
        val r = rough.first
        val sure = java.util.Arrays.stream(first.toTypedArray()).parallel().map { (q, f) ->
            val n = q.a * q.a + q.b * q.b; val a = ((r.m[0] * q.a + r.m[3] * q.b) / n).toFloat(); val b = ((r.m[3] * q.a - r.m[0] * q.b) / n).toFloat()
            find(q.look, p, f[0], f[1], a, b, 8)?.takeIf { it[2] > .75f && hypot(it[0] - f[0], it[1] - f[1]) < 3 }
        }.toArray()
        // After a gap something else may be in the way, so it has to look like the thing itself before the window goes on.
        if (missed > 0 && sure.count { it != null } < maxOf(6.0, points.size * .35)) { missed++; return false }
        val all = first.indices.map { i -> first[i].first to ((sure[i] as FloatArray?) ?: first[i].second.also { first[i].first.bad++ }) }
        val fit = Fit.most(pairs(all), loose) ?: Fit.most(pairs(first), loose * 1.5)!!
        if (fit.second < .3 || fit.first.x(mx, my) !in 0.0..p.width / h || fit.first.y(mx, my) !in 0.0..1.0) { missed++; return false }
        pace = if (missed == 0) fit.first * now.inverse() else Warp.NONE
        missed = 0
        now = fit.first
        val l = pairs(all)
        deep = Fit.deep(l, now, loose, .02)
        last = p
        // Points that went another way, or look different for long, belong to something else or have turned away.
        val keep = ArrayList<Point>()
        for (i in all.indices) { val (q, f) = all[i]; if (sure[i] != null) q.bad = 0; q.u = f[0]; q.v = f[1]; if (minOf(Fit.miss(now, l[i]), Fit.miss(deep, l[i])) < loose * 2 && q.bad < 4) keep += q }
        points = keep
        if (points.size < MOST * .75) fill()
        return true
    }

    /** Frames in a row in which nothing was found. */
    val gone get() = missed

    private companion object { const val MOST = 110; const val GRID = 17 }
}

/** How the camera moved between two frames next to each other: the warp from places in [a] to places in [b]. What most of the picture does counts. */
class CameraStep(val move: Warp, val flat: Warp, val deep: Warp) {
    companion object {
        fun between(a: Grey, b: Grey): CameraStep {
            val h = a.height.toDouble()
            val c = corners(a, maxOf(a.height / 12, 20)) { _, _ -> 1f }
            val seen = java.util.Arrays.stream(c.toTypedArray()).parallel().map { q -> follow(a, b, q[0], q[1], q[0], q[1])?.takeIf { it[2] > .7f }?.let { Pair4((q[0] + .5) / h, (q[1] + .5) / h, (it[0] + .5) / h, (it[1] + .5) / h) } }.toArray()
            @Suppress("UNCHECKED_CAST") val l = seen.filterNotNull() as List<Pair4>
            val flat = Fit.most(l, 1.5 / 540)?.takeIf { it.second > .2 }?.first ?: return CameraStep(Warp.NONE, Warp.NONE, Warp.NONE)
            return CameraStep(Fit.most(l, 3.0 / 540, false)?.first ?: Warp.NONE, flat, Fit.deep(l, flat, 1.5 / 540, 1e-4))
        }
    }
}
