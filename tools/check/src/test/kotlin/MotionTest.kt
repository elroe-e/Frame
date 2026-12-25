import app.frame.color.*
import app.frame.motion.*
import app.frame.motion.Warp
import org.junit.*
import org.junit.Assert.*
import java.util.Random
import kotlin.math.*

/** Tracking and stabilizing with pictures whose movement is known. */
class MotionTest {
    companion object {
        /** A pattern with details of all sizes, without edges to run out of. */
        private val tiles = Random(3).let { r -> List(5) { FloatArray(64 * 64) { r.nextFloat() * 2 - 1 } } }
        fun pattern(x: Double, y: Double, seed: Int = 0): Float {
            var s = 0.0; var size = 5.0
            for (o in 0..4) { val t = tiles[(o + seed) % 5]; val u = x / size + seed * 17; val v = y / size; val i = floor(u).toInt(); val j = floor(v).toInt(); val f = u - i; val g = v - j
                fun q(a: Int, b: Int) = t[(b and 63) * 64 + (a and 63)]
                val a = f * f * (3 - 2 * f); val b = g * g * (3 - 2 * g)
                s += (6 + 5 * o) * ((q(i, j) * (1 - a) + q(i + 1, j) * a) * (1 - b) + (q(i, j + 1) * (1 - a) + q(i + 1, j + 1) * a) * b); size *= 2.1 }
            return (120 + s).toFloat()
        }
        const val W = 640; const val H = 360; const val ASPECT = 16 / 9.0
        /** A frame in which the background moved by [back] and a disc with a pattern of its own by [front]. */
        fun frame(back: Warp, front: Warp?, seed: Int = 1, light: Float = 1f): Grey {
            val b = back.inverse(); val f = front?.inverse(); val r = Random(seed.toLong())
            return Grey(W, H, FloatArray(W * H) { i -> val x = (i % W + .5) / H; val y = (i / W + .5) / H
                val u = f?.x(x, y) ?: 9.0; val v = f?.y(x, y) ?: 9.0
                val p = if (f != null && hypot(u - .8, v - .5) < .2) pattern(u * H, v * H, 1) else pattern(b.x(x, y) * H, b.y(x, y) * H)
                (p * light + r.nextGaussian().toFloat() * 2).coerceIn(0f, 255f) })
        }
    }

    private fun window(u: Double, v: Double) = 1 - hypot((u - .8) / .17, (v - .5) / .17)

    @Test fun windowStaysOnWhatMoves() {
        // The disc wanders, grows and turns in front of a background that moves the other way, while the light changes.
        fun front(n: Int) = Warp.of(.8 + .008 * n + .02 * sin(n / 5.0), .5 + .06 * sin(n / 9.0), 1 + .008 * n, .012 * n) * Warp.of(-.8, -.5)
        val t = WindowTracker(frame(Warp.NONE, front(0)), ::window); assertTrue(t.able)
        var worst = 0.0
        for (n in 1..60) {
            assertTrue("frame $n", t.next(frame(Warp.of(-.006 * n, .003 * n), front(n), n, 1 - .004f * n)))
            val w = front(n); worst = maxOf(worst, hypot(t.flat.x(.8, .5) - w.x(.8, .5), t.flat.y(.8, .5) - w.y(.8, .5)))
            assertEquals("zoom $n", w.scaleAt(.8, .5), t.flat.scaleAt(.8, .5), .02); assertEquals("turn $n", w.turnAt(.8, .5), t.flat.turnAt(.8, .5), .015)
        }
        println("a window is off by at most ${"%.2f".format(worst / ASPECT * 100)}% of the width"); assertTrue("$worst", worst / ASPECT < .003)
    }

    @Test fun perspectiveIsFollowed() {
        fun lean(n: Int) = Warp(doubleArrayOf(1 + .003 * n, .002 * n, -.002 * n, -.001 * n, 1.0, .001 * n, .004 * n, -.002 * n, 1.0))
        val t = WindowTracker(frame(lean(0), null)) { x, y -> minOf(1 - abs(x - .8) / .3, 1 - abs(y - .5) / .3) }
        for (n in 1..40) assertTrue(t.next(frame(lean(n), null, n)))
        for ((x, y) in listOf(.5 to .2, 1.1 to .2, 1.1 to .8, .5 to .8)) assertTrue("corner $x $y", hypot(t.deep.x(x, y) - lean(40).x(x, y), t.deep.y(x, y) - lean(40).y(x, y)) < .004)
    }

    @Test fun saysWhenItIsLost() {
        fun front(n: Int) = Warp.of(.004 * n, 0.0)
        val t = WindowTracker(frame(Warp.NONE, front(0)), ::window)
        for (n in 1..5) assertTrue(t.next(frame(Warp.NONE, front(n), n)))
        // Covered for a moment, and back.
        for (n in 6..9) assertFalse("covered $n", t.next(frame(Warp.NONE, null, n)))
        assertEquals(4, t.gone); assertTrue(t.next(frame(Warp.NONE, front(10), 10))); assertEquals(.84, t.flat.x(.8, .5), .003); assertEquals(0, t.gone)
        for (n in 11..20) assertFalse("gone $n", t.next(frame(Warp.NONE, null, n)))
        assertFalse("nothing to hold on to", WindowTracker(Grey(W, H, FloatArray(W * H) { 90f }), ::window).able)
    }

    /** A camera in a shaky hand that also pans. Something large moves through the picture on its own. */
    @Test fun shakyCameraComesOutSteady() {
        val r = Random(5); val n = 60
        val shake = List(n) { Warp.of(ASPECT / 2 + r.nextGaussian() * .006, .5 + r.nextGaussian() * .006, 1 + r.nextGaussian() * .003, r.nextGaussian() * .004) * Warp.of(-ASPECT / 2, -.5) }
        val pan = List(n) { Warp.of(-.004 * it, 0.0) }
        val views = List(n) { shake[it] * pan[it] }
        val steps = ArrayList<CameraStep>(); var last: Grey? = null
        for (i in 0 until n) { val f = frame(views[i], Warp.of(.01 * i - .3, 0.0), i); steps += last?.let { CameraStep.between(it, f) } ?: CameraStep(Warp.NONE, Warp.NONE, Warp.NONE); last = f }
        for (i in 1 until n) { val w = views[i] * views[i - 1].inverse(); for (x in listOf(0.0, ASPECT)) for (y in listOf(0.0, 1.0)) assertTrue("step $i ${hypot(steps[i].flat.x(x, y) - w.x(x, y), steps[i].flat.y(x, y) - w.y(x, y))}", hypot(steps[i].flat.x(x, y) - w.x(x, y), steps[i].flat.y(x, y) - w.y(x, y)) < .003) }
        val m = Motion("m", LongArray(n) { it * 40_000L }, steps.map { it.flat }, steps.map { it.deep }, steps.map { it.move })
        for (how in Calm.entries) {
            val s = Steadied.of(m, Steady(1, how, 1.5f), 0, n * 40_000L, ASPECT)
            // How a point of the scene jumps on the screen: its second difference, before and after.
            fun jumps(at: (Int) -> Pair<Double, Double>) = (1 until n - 1).map { i -> val (a, b) = at(i - 1); val (c, d) = at(i); val (e, f) = at(i + 1); hypot(a - 2 * c + e, b - 2 * d + f) }.average()
            val was = jumps { views[it].x(.9, .5) to views[it].y(.9, .5) }
            val now = jumps { i -> val o = s.warps[i].inverse(); val x = views[i].x(.9, .5); val y = views[i].y(.9, .5); o.x(x, y) to o.y(x, y) }
            println("$how: shake ${"%.4f".format(was)} to ${"%.4f".format(now)}, zoom ${"%.3f".format(s.zoom)}"); assertTrue("$how $was $now", now < was * (if (how == Calm.MOVE) .4 else .15))
            // No edge shows, and the pan is still there.
            for (w in s.warps) for (x in listOf(0.0, ASPECT)) for (y in listOf(0.0, 1.0)) { assertTrue(w.x(x, y) in -1e-5..ASPECT + 1e-5); assertTrue(w.y(x, y) in -1e-5..1 + 1e-5) }
            val a = s.warps[2].inverse(); val b = s.warps[n - 3].inverse(); val moved = b.x(views[n - 3].x(.9, .5), .5) - a.x(views[2].x(.9, .5), .5); assertEquals("pan", -.004 * (n - 5) * s.zoom, moved, .03)
            assertTrue(s.zoom < 1.25)
        }
        // Held still, everything stays where it was in the middle frame. With hardly any room it does what fits.
        val still = Steadied.of(m, Steady(1, Calm.TURN, lock = true, zoom = 0f), 0, n * 40_000L, ASPECT)
        val p = List(n) { i -> still.warps[i].inverse().let { it.x(views[i].x(.9, .5), views[i].y(.9, .5)) } }; assertTrue("${p.max() - p.min()}", p.max() - p.min() < .02)
        val tight = Steadied.of(m, Steady(1, lock = true, zoom = 1.02f), 0, n * 40_000L, ASPECT); assertEquals(1.02, tight.zoom, 1e-6); assertTrue(tight.held > .3)
        for (w in tight.warps) for (x in listOf(0.0, ASPECT)) for (y in listOf(0.0, 1.0)) assertTrue(w.x(x, y) in -1e-5..ASPECT + 1e-5 && w.y(x, y) in -1e-5..1 + 1e-5)
        assertTrue(Steadied.of(m, Steady(1, strength = 0f), 0, n * 40_000L, ASPECT).warps.all { w -> abs(w.x(.3, .7) - .3) < 1e-9 })
    }

    /** Frames of 40 ms. */
    class Film(private val n: Int, private val make: (Int) -> Grey) : Greys {
        override fun walk(fromUs: Long, toUs: Long, each: (Long, Grey) -> Boolean) { val a = ((fromUs + 20_000) / 40_000).toInt(); val b = ((toUs + 20_000) / 40_000).toInt().coerceAtMost(n - 1); for (i in if (b >= a) a..b else (a downTo maxOf(b, 0))) if (!each(i * 40_000L, make(i))) return }
        override fun close() {}
    }

    @Test fun clipsAreFollowedBothWays() {
        fun front(n: Int) = Warp.of(.01 * (n - 20), .02 * sin(n / 6.0) - .02 * sin(20 / 6.0))
        // Out of sight in frames 28 to 31, and gone for good from frame 45.
        val film = Film(75) { n -> frame(Warp.of(-.004 * n, 0.0), if (n in 28..31 || n >= 45) null else front(n), n) }
        val said = ArrayList<Float>(); val m = Watch.follow(film, "a", ::window, 800_000, 0, 2_999_999, true, true) { said += it }!!
        assertEquals(0L, m.from); assertEquals(44 * 40_000L, m.to); assertEquals(45, m.times.size); assertEquals(800_000L, m.start); assertEquals(said.sorted(), said); assertEquals(1f, said.last(), .01f)
        for (n in 0..44) { val w = m.at(n * 40_000L, Motion.FLAT, .8, .5); assertEquals("$n", front(n).x(.8, .5), w.x(.8, .5), .006); assertEquals("$n", front(n).y(.8, .5), w.y(.8, .5), if (n in 27..32) .02 else .006) }
        assertNull(Watch.follow(Film(9) { Grey(W, H, FloatArray(W * H) { 90f }) }, "a", ::window, 0, 0, 300_000, true, false) {})
        // Someone goes on from where it ended, with the window put on something else that stands still in the picture.
        val more = Watch.follow(Film(75) { frame(Warp.NONE, null, it) }, "a", ::window, 60 * 40_000L, 0, 2_999_999, true, false) {}!!; val j = m.joined(more, 60 * 40_000L, false); assertEquals(60, j.times.size); assertEquals(m.flat.last().x(.8, .5), j.flat.last().x(.8, .5), .002)
        assertEquals(j.frame(50 * 40_000L), 44)
    }

    /** Windows of every kind say where their inside is the way the picture shows them. */
    @Test fun windowsKnowTheirInside() {
        for (s in listOf(Shape.ELLIPSE, Shape.RECT, Shape.POLYGON, Shape.CURVE)) { val f = Watch.inside(Layer(cx = .5f, cy = .5f, rx = .4f, ry = .1f, angle = .25f).shaped(s), ASPECT); val x = ASPECT / 2; assertTrue("$s", f(x, .5) > 0 && f(x, .8) > 0 && f(x + .05, .5) > 0); assertTrue("$s", f(x + .2, .5) <= 0 && f(x, .95) <= 0) }
    }

    /** A face in front of wood of nearly its color. The mask model misses a strip along its edge, and the loop around that strip lies partly on the wood. */
    @Test fun aSpotTakesOnlyTheSubjectsColors() {
        val w = 480; val h = 270; val r = Random(3); val by = Belongs(ASPECT); val n = app.frame.ai.Tracker.MASK
        for (f in 0..5) {
            val edge = 240 + 3 * f // she turns, so that her edge moves away from where the loop is
            val c = Colors(w, h, ByteArray(w * h * 4) { i -> val x = i / 4 % w; val skin = x > edge; (listOf(if (skin) 176 else 170, if (skin) 132 else 142, if (skin) 100 else 96, 255)[i % 4] + (r.nextGaussian() * 3).toInt()).toByte() })
            // Sure of the wall up to 20 pixels before her, and of her from 30 pixels behind the edge.
            val m = app.frame.ai.Matte(0, app.frame.ai.Area.WHOLE, ByteArray(n * n) { i -> val x = (i % n + .5) / n * w; (128 + (if (x < edge - 5) -6 else if (x > edge + 30) 6 else -3) * app.frame.ai.Matte.STEP).toInt().toByte() }, 9f)
            val l = Layer.loop(List(80) { val t = it * .08; ((250 + 25 * cos(t)) / w).toFloat() to ((135 + 60 * sin(t)) / h).toFloat() }, ASPECT, 1, 1)!!
            val o = by.look(f * 40_000L, c, l, m)!!
            for (y in listOf(100, 135, 170)) { assertTrue("$f her edge", o.at((edge + 8f) / w, y / 270f) > 0); assertTrue("$f her strip", o.at((edge + 20f) / w, y / 270f) > 0); assertTrue("$f the wood", o.at((edge - 9f) / w, y / 270f) < 0) }
            assertTrue("the area covers the loop", o.area.x < 225f / w && o.area.x + o.area.w > 275f / w)
        }
        assertNull("nothing to compare with", by.look(0, Colors(w, h, ByteArray(w * h * 4) { 100 }), Layer.loop(List(80) { val t = it * .08; (.5 + .1 * cos(t)).toFloat() to (.5 + .1 * sin(t)).toFloat() }, ASPECT, 1, 1)!!, app.frame.ai.Matte(0, app.frame.ai.Area.WHOLE, ByteArray(n * n) { 100 }, 9f)))
        val dir = java.nio.file.Files.createTempDirectory("m").toFile(); val all = Motions(dir); val id = all.add(Motion("a", longArrayOf(0), listOf(Warp.NONE))); fun one(us: Long) = app.frame.ai.Matte(us, app.frame.ai.Area.WHOLE, ByteArray(n * n) { 9 }, 1f)
        assertNull(all.spot(id, 0, 25.0)); all.spots(id) { for (i in 0..4) it(one(i * 40_000L)) }; val t = Motions(dir).spot(id, 41_000, 25.0)!!; assertEquals(40_000L, t.now.us); assertEquals(0L, t.before!!.us); assertEquals(80_000L, t.after!!.us); assertNull(all.spot(id, 500_000, 25.0))
        assertThrows(IllegalStateException::class.java) { all.spots(id) { throw IllegalStateException() } }; assertEquals(2, dir.list()!!.size); all.tidy(setOf(id)); assertEquals(2, dir.list()!!.size); all.tidy(emptySet()); assertEquals(0, dir.list()!!.size)
    }

    @Test fun movementsAreKept() {
        val m = Motion("clip", LongArray(5) { 1000 + it * 40_000L }, List(5) { Warp.of(.1 * it, -.05 * it, 1 + .1 * it, .1 * it) })
        val dir = java.nio.file.Files.createTempDirectory("m").toFile(); val all = Motions(dir); val id = all.add(m); val b = Motions(dir)[id]!!
        assertEquals("clip", b.media); assertEquals(3, b.frame(1000 + 3 * 40_000L - 500)); assertEquals(2, b.frame(1000 + 3 * 40_000L - 20_000)); assertEquals(4, b.frame(9_999_999)); assertEquals(0, b.frame(0))
        assertEquals(m.flat[3].x(.5, .5), b.at(1000 + 120_000L, Motion.FLAT, .5, .5).x(.5, .5), 1e-6)
        // Only sideways: no height, no zoom, no turn.
        val x = b.at(1000 + 120_000L, Motion.X, .5, .5); assertEquals(m.flat[3].x(.5, .5), x.x(.5, .5), 1e-6); assertEquals(.5, x.y(.5, .5), 1e-9); assertEquals(1.0, x.scaleAt(.5, .5), 1e-9)
        // Tracked again from the third frame on.
        val new = Motion("clip", LongArray(4) { 1000 + (it + 2) * 40_000L }, List(4) { Warp.of(.01 * it, 0.0) }); val j = b.joined(new, 1000 + 80_000L, false)
        assertEquals(6, j.times.size); assertEquals(m.flat[1].x(.5, .5), j.flat[1].x(.5, .5), 1e-6); assertEquals(m.flat[2].x(.5, .5) + .03, j.flat[5].x(.5, .5), 1e-6)
        val k = b.joined(Motion("clip", LongArray(3) { 1000 + it * 40_000L }, List(3) { Warp.of(.01 * (2 - it), 0.0) }), 1000 + 80_000L, true); assertEquals(5, k.times.size); assertEquals(m.flat[4].x(.5, .5), k.flat[4].x(.5, .5), 1e-6); assertEquals(m.flat[2].x(.5, .5) + .02, k.flat[0].x(.5, .5), 1e-6)
        all.tidy(emptySet()); assertNull(Motions(dir)[id]); assertNull(all[0])
    }

    @Test fun windowsMoveAlong() {
        val w = Warp.of(.1, .05, 1.5, .2); val l = Layer(shape = Shape.ELLIPSE, cx = .4f, cy = .5f, rx = .2f, ry = .1f).moved(w, ASPECT)
        assertEquals(w.x(.4 * ASPECT, .5) / ASPECT, l.cx.toDouble(), 1e-5); assertEquals(.3f, l.rx, 1e-4f); assertEquals(.2 / (2 * PI), l.angle.toDouble(), 1e-5); assertEquals(Shape.ELLIPSE, l.shape)
        val lean = Warp(doubleArrayOf(1.0, .1, 0.0, 0.0, 1.0, 0.0, .2, .1, 1.0))
        for (s in listOf(Shape.RECT, Shape.ELLIPSE, Shape.CURVE)) {
            val a = Layer(cx = .5f, cy = .5f, rx = .2f, ry = .1f, angle = .1f).shaped(s); val b = a.moved(lean, ASPECT); assertTrue(b.shape.free)
            // Every point of the old outline lies on the new one once it is moved.
            val t = a.angle * 2 * PI; val old = if (s == Shape.CURVE) a.outline() else if (s == Shape.RECT) listOf(1f to 0f, .3f to 1f, -1f to -1f) else List(9) { cos(it * .7f) to sin(it * .7f) }
            val o = b.outline().map { (u, v) -> b.cx * ASPECT + u * b.rx to b.cy.toDouble() + v * b.ry }
            for ((u, v) in old) { val x = a.cx * ASPECT + cos(t) * u * a.rx - sin(t) * v * a.ry; val y = a.cy + sin(t) * u * a.rx + cos(t) * v * a.ry; val px = lean.x(x, y); val py = lean.y(x, y)
                val d = o.indices.minOf { i -> val (ax, ay) = o[i]; val (bx, by) = o[(i + 1) % o.size]; val vx = bx - ax; val vy = by - ay; val k = (((px - ax) * vx + (py - ay) * vy) / (vx * vx + vy * vy)).coerceIn(0.0, 1.0); hypot(ax + k * vx - px, ay + k * vy - py) }
                assertTrue("$s $d", d < .0015) }
        }
    }
}
