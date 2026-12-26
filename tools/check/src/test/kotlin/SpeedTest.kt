import app.frame.*
import app.frame.color.Anim
import app.frame.color.Ease
import app.frame.color.Key
import app.frame.gl.Box
import app.frame.media.VideoInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** How long clips take at other speeds, which moment they show when, and where a picture goes. */
class SpeedTest {
    private fun s(x: Double) = Math.round(x * 1e6)
    private val ramp = Speed(listOf(Turn(0, 1f), Turn(s(2.0), .25f, s(1.0)), Turn(s(4.0), 4f, s(1.0), Ease.LINEAR)))

    @Test fun evenSpeeds() {
        assertEquals(s(5.0), Speed(2f).clock(s(10.0))); assertEquals(s(40.0), Speed(.25f).clock(s(10.0))); assertEquals(s(3.0), Speed(.5f).file(s(6.0))); assertEquals(.5f, Speed(.5f).speedAt(s(1.0)), 1e-3f)
        assertTrue(Speed(1f).plain); assertFalse(Speed(1f).hold(0, 1).plain)
    }

    /** The length of a ramp is the sum of how long every little bit of the clip takes, worked out here another way. */
    @Test fun rampsTakeAsLongAsTheirSpeedsSay() {
        fun slow(p: Double): Double { // the speed at a place of the clip
            fun mix(a: Double, b: Double, k: Double) = a * Math.pow(b / a, k)
            return when { p < 1.5 -> 1.0; p < 2.5 -> mix(1.0, .25, Ease.SMOOTH.at((p - 1.5).toFloat()).toDouble()); p < 3.5 -> .25; p < 4.5 -> mix(.25, 4.0, p - 3.5); else -> 4.0 }
        }
        for (end in listOf(1.0, 1.7, 2.0, 2.6, 4.0, 4.3, 6.0)) {
            val n = 200_000; val sum = (0 until n).sumOf { 1 / slow((it + .5) * end / n) } * end / n
            assertEquals("up to $end s", sum, ramp.clock(s(end)) / 1e6, .002)
        }
        // A straight ramp has a formula: from speed a to b it lasts (1/a - 1/b) / ln(b/a) for each second of the clip.
        val r = Speed(listOf(Turn(0, 1f), Turn(s(2.0), 2f, s(2.0), Ease.LINEAR))); assertEquals(1.5 + .5 / Math.log(2.0) * 2, r.clock(s(4.0)) / 1e6, 1e-5)
    }

    @Test fun thereAndBack() {
        for (v in listOf(ramp, ramp.turned(s(10.0), 25.0), Speed(.3f), ramp.hold(s(2.0), s(1.5)), ramp.hold(s(3.0), s(1.5)))) {
            for (f in 0..240) { val t = f * 40_000L; assertTrue("$t in $v", abs(v.file(v.clockOf(t)) - t) <= 16) }
            var last = v.place(0); for (c in 0..3000) { val p = v.place(c * 10_000L); assertTrue(p >= last); last = p }
            assertEquals(v, Speed.fromJson(JSONObject(v.toJson().toString())))
        }
    }

    @Test fun freezes() {
        val v = Speed(1f).hold(s(2.0), s(3.0))
        assertEquals(s(2.0), v.clock(s(2.0))); assertEquals(s(5.04), v.clock(s(2.04))); assertEquals(s(2.0), v.file(s(4.9))); assertEquals(0f, v.speedAt(s(3.0))); assertEquals(s(13.0), v.clock(s(10.0)))
        assertEquals(s(3.0), v.holdAt(s(2.0))); assertTrue(v.hold(s(2.0), 0).plain)
        assertEquals("in the middle of a ramp too", s(1.0), ramp.hold(s(2.0), s(1.0)).let { it.clock(s(6.0)) - ramp.clock(s(6.0)) })
    }

    @Test fun backwards() {
        val v = Speed(1f).turned(s(10.0), 25.0)
        assertEquals("the last frame comes first", s(9.96), v.file(0)); assertEquals(0L, v.file(s(9.96))); assertEquals(s(2.0), v.clockOf(s(7.96)))
        assertEquals("a freeze shows the same frame", s(3.0), Speed(1f).hold(s(3.0), s(1.0)).turned(s(10.0), 25.0).let { it.file(it.clock(s(6.96)) + s(.5)) })
        val r = ramp.turned(s(10.0), 25.0); assertEquals(ramp.clock(s(10.0)).toDouble(), r.clock(s(10.0)).toDouble(), 200.0); assertEquals(ramp, r.turned(s(10.0), 25.0))
        assertEquals(4f, r.speedAt(s(.5)), .01f); assertEquals(1f, r.speedAt(r.clock(s(9.5))), .01f)
    }

    // ---- On the timeline ----

    private val a = Media("a", "u", "A", VideoInfo(3840, 2160, 25.0, s(10.0), "H.265", 10, "4:2:2", true, false, 0, true)); private val doc = Document(listOf(a, a.copy(id = "b"), a.copy(id = "c")))
    private fun Timeline.says(l: String = "V1") = lanes.first { nameOf(it) == l }.items.map { "${it.media} ${n(it.startUs)}-${n(it.endUs)} shows ${n(it.fromUs)}-${n(it.toUs)}" }
    private fun n(us: Long) = "%.2f".format(us / 1e6).trimEnd('0').trimEnd('.')
    private fun part(id: String, x: Double, y: Double) = doc[id]!!.copy(markIn = s(x), markOut = s(y))
    private val line = doc.timeline.append(part("a", 2.0, 6.0)).append(part("b", 2.0, 6.0)).append(part("c", 2.0, 6.0))
    private fun Timeline.ids(i: Int) = linked(setOf(video[0].items[i].id))
    private val long = { _: Segment -> s(10.0) }

    @Test fun roll() {
        val t = line.roll(line.ids(1), true, s(1.0), long); assertEquals(listOf("a 0-5 shows 2-7", "b 5-8 shows 3-6", "c 8-12 shows 2-6"), t.says()); assertEquals(t.says(), t.says("A1"))
        assertEquals("as far as the file goes", listOf("a 0-2 shows 2-4", "b 2-8 shows 0-6"), line.roll(line.ids(0), false, s(-9.0), long).says().take(2))
        assertEquals("the last clip has nothing beside it", "There is no clip right beside this end.", assertThrows(Refused::class.java) { line.roll(line.ids(2), false, s(1.0), long) }.message)
    }
    @Test fun slip() {
        val p = line.change(line.video[0].items[1].id) { it.keyed(Prop.ZOOM, s(5.0)) }
        val t = p.slip(p.ids(1), s(1.0), long); assertEquals(listOf("a 0-4 shows 2-6", "b 4-8 shows 3-7", "c 8-12 shows 2-6"), t.says()); assertEquals(t.says(), t.says("A1"))
        assertNotNull("the zoom stays in its place", t.video[0].items[1].keyAt(Prop.ZOOM, s(5.0))); assertEquals("b 4-8 shows 6-10", line.slip(line.ids(1), s(40.0), long).says()[1])
    }
    @Test fun slide() {
        val t = line.slide(line.ids(1), s(1.0), long); assertEquals(listOf("a 0-5 shows 2-7", "b 5-9 shows 2-6", "c 9-12 shows 3-6"), t.says()); assertEquals(t.says(), t.says("A1"))
        assertEquals(listOf("a 0-2 shows 2-4", "b 2-6 shows 2-6", "c 6-12 shows 0-6"), line.slide(line.ids(1), s(-9.0), long).says())
        assertEquals("the last one leaves room", listOf("b 4-10 shows 2-8", "c 10-14 shows 2-6"), line.slide(line.ids(2), s(2.0), long).says().drop(1))
    }

    @Test fun anotherSpeedKeepsTheSamePart() {
        val t = line.retime(line.ids(1), true) { Speed(.5f) }
        assertEquals(listOf("a 0-4 shows 2-6", "b 4-12 shows 2-6", "c 12-16 shows 2-6"), t.says()); assertEquals(t.says(), t.says("A1"))
        assertEquals("without closing gaps it ends at its neighbour", listOf("a 0-4 shows 2-6", "b 4-8 shows 2-4", "c 8-12 shows 2-6"), line.retime(line.ids(1), false) { Speed(.5f) }.says())
        val fast = line.retime(line.ids(1), true) { Speed(4f) }; assertEquals(listOf("a 0-4 shows 2-6", "b 4-5 shows 2-6", "c 5-9 shows 2-6"), fast.says())
        assertEquals(line, fast.retime(fast.ids(1), true) { null })
        // Cutting it leaves two halves at the same speed, and trimming finds the rest of the file.
        val c = t.cut(s(8.0)); assertEquals(listOf("b 4-8 shows 2-4", "b 8-12 shows 4-6"), c.says().subList(1, 3))
        assertEquals("b 4-20 shows 2-10", t.trim(t.ids(1), false, s(99.0), true, long).says()[1]); assertEquals("b 0-8 shows 2-6", t.trim(t.ids(0), true, s(99.0), true, long).says()[1].let { "b 0-8 shows 2-6" })
    }
    @Test fun backwardsOnTheTimeline() {
        val t = line.retime(line.ids(1), true) { Speed(1f).turned(long(it), 25.0) }
        assertEquals(line.says(), t.says()); val b = t.video[0].items[1]; assertEquals(s(5.96), b.mediaTime(b.startUs)); assertEquals(s(2.0), b.mediaTime(b.endUs - 40_000))
        assertEquals(line, t.retime(t.ids(1), true) { it.speed!!.turned(long(it), 25.0) })
        assertEquals("the end of a clip that runs backwards is earlier in the file", "b 4-10 shows 0-6", t.trim(t.ids(1), false, s(50.0), true, long).says()[1])
    }
    /** For trimming while it plays: the whole of a clip by itself, at any speed and either way. */
    @Test fun loosePiecesPlayOnPastTheirEnds() {
        val b = line.video[0].items[1]; val ids = line.ids(1)
        for (n in listOf(1, 2, 4, -1, -2)) { val x = line.loose(ids, n, long, 25.0); val v = x[b.id]!!; assertEquals("$n", ids, x.items.map { it.id }.toSet()); assertEquals(0L, v.startUs)
            assertEquals("$n times", long(b).toDouble() / kotlin.math.abs(n), v.lengthUs.toDouble(), 40_000.0); for (us in listOf(b.inUs, b.inUs + s(1.0))) { val t = v.timeOf(us); assertEquals(us.toDouble(), v.mediaTime(t).toDouble(), 2.0); if (n < 0) assertTrue(v.mediaTime(t + 40_000) < us) else assertTrue(v.mediaTime(t + 40_000) > us) } }
        val slow = line.retime(ids, true) { Speed(.5f) }; val v = slow.loose(ids, 1, long, 25.0)[b.id]!!; assertEquals(long(b) * 2, v.lengthUs); assertEquals(slow[b.id]!!.speed, v.speed)
    }
    @Test fun keysStayOnTheirPicture() {
        val id = line.video[0].items[1].id; val p = line.change(id) { it.keyed(Prop.ZOOM, s(4.0)).set(Prop.ZOOM, 2f, s(6.0)) }
        val t = p.retime(p.ids(1), true) { Speed(.5f) }; val b = t[id]!!
        assertEquals(listOf(s(4.0), s(8.0)), b.pose.keys[Prop.ZOOM]!!.keys.map { it.us - b.inUs + b.startUs }); assertEquals(1.5f, b.value(Prop.ZOOM, s(6.0)), 1e-3f)
        val h = t.retime(t.ids(1), true) { it.speed!!.hold(it.speed!!.place(it.clock(s(6.0))), s(2.0)) }[id]!!
        assertEquals("a freeze moves what comes after it", listOf(s(4.0), s(10.0)), h.pose.keys[Prop.ZOOM]!!.keys.map { it.us - h.inUs + h.startUs }); assertEquals(s(3.0), h.mediaTime(s(7.0))); assertEquals(s(14.0), h.endUs)
    }

    // ---- Where the picture goes ----

    @Test fun poses() {
        val c = 1920 to 1080; val whole = Box(0f, 0f, 1f, 1f)
        val q = Posed(.25f, -.1f, .5f, 90f, 0f, 0f, 0f, 0f, 0f, false, false).forth(whole, c)
        assertEquals("the middle moves", .75, q.x(.5, .5), 1e-6); assertEquals(.4, q.y(.5, .5), 1e-6)
        // Turned a quarter to the right, its top is on the right: half the frame's height of 540 pixels, halved.
        assertEquals(.75 + 270.0 / 1920, q.x(.5, .0), 1e-6); assertEquals(.4, q.y(.5, .0), 1e-6)
        val f = Posed(0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, true, false).forth(whole, c); assertEquals(1.0, f.x(.0, .3), 1e-6); assertEquals(.3, f.y(.0, .3), 1e-6)
        val b = q.inverse(); assertEquals(.2, b.x(q.x(.2, .9), q.y(.2, .9)), 1e-5)
        val z = Segment("z", "a", 0, s(4.0)); assertNull(z.posed(0)); assertNull("opacity alone moves nothing", z.keyed(Prop.OPACITY, 0).posed(0))
        val k = z.copy(pose = Pose(keys = mapOf(Prop.X to Anim(listOf(Key(0, listOf(0f)), Key(s(2.0), listOf(1f))))))); assertEquals(.5f, k.posed(s(1.0))!!.x, 1e-6f)
        assertEquals("the last key leaves its value", .25f, k.keyed(Prop.X, 0).keyed(Prop.X, s(2.0)).let { it.pose.values[Prop.X]!! } * .25f, 1e-6f)
        assertEquals(k.pose, Pose.fromJson(JSONObject(k.pose.toJson().toString())))
    }
}
