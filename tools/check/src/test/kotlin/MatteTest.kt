import app.frame.*
import app.frame.ai.*
import app.frame.color.*
import app.frame.gl.Renderer
import app.frame.media.*
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.*

/**
 * Masks that follow a subject, from the clip to the picture, with everything but the model itself. In its place stands one
 * that goes by color: it finds the discs in the clip that were tapped.
 */
class MatteTest {
    companion object { @BeforeClass @JvmStatic fun gl() = PipelineTest.gl() }

    /** After [good] frames it takes the other disc for the subject, the way a real one can lose its way. */
    private class ByColor(val good: Int = 1000) : Finder {
        var red = false; var blue = false; var n = 0; val log = ArrayList<String>()
        override fun step(rgb: FloatArray, taps: List<Tap>?, rough: FloatArray?): Seen {
            fun at(x: Int, y: Int) = ((y.coerceIn(0, 511) * 512 + x.coerceIn(0, 511)) * 3).let { val d = rgb[it] - rgb[it + 2]; if (d > 90) 1 else if (d < -90) 2 else 0 }
            if (taps != null) {
                n = 0; red = false; blue = false
                if (rough != null) { val c = (0 until 512 * 512).filter { rough[it] > 0 }.groupingBy { at(it % 512, it / 512) }.eachCount(); red = (c[1] ?: 0) > 50; blue = (c[2] ?: 0) > 50 }
                for (t in taps) { val k = at((t.x * 512).toInt(), (t.y * 512).toInt()); if (k == 1) red = t.on; if (k == 2) blue = t.on }
                log += "mark ${taps.size}${if (rough != null) " rough" else ""}"
            }
            n++
            val r = if (n > good) blue else red; val b = if (n > good) red else blue
            val m = FloatArray(128 * 128) { i -> var s = 0; for (q in 0..15) { val k = at(i % 128 * 4 + q % 4, i / 128 * 4 + q / 4); if (k == 1 && r || k == 2 && b) s++ }; (s - 8) * .75f }
            return Seen(m, if (m.any { it > 0 }) 5f else -5f, .9f)
        }
    }

    private val src = FfmpegSource(File(PipelineTest.clips, "discs.mp4").path)
    private val media = Media("m", "", "discs.mp4", src.info, log = Log.REC709)
    private val frames = Frames(src, media, {})
    private val dir = java.nio.file.Files.createTempDirectory("mattes").toFile()
    private val fps = 25.0
    private fun us(n: Int) = n * 40_000L
    @After fun close() { frames.close(); dir.deleteRecursively() }

    /** Middle and size of a matte, in pixels of the clip. */
    private fun Matte.told(): Triple<Float, Float, Float> { var x = 0f; var y = 0f; var n = 0; for (j in 0 until 180) for (i in 0 until 320) if (at((i + .5f) / 320, (j + .5f) / 180) > 0) { x += i * 2 + 1; y += j * 2 + 1; n++ }; return Triple(x / n, y / n, n * 4f) }
    private fun red(n: Int) = Tap((80 + 6 * n) / 640f, .5f)
    private val blue = Tap(500 / 640f, 290 / 360f)
    private fun Mattes.follow(s: Subject, a: Int, b: Int, f: Finder = ByColor(), p: (Float) -> Unit = {}) = follow(s, missing(s, us(a), us(b), fps), us(a), us(b), f, frames, p)
    private fun Mattes.right(s: Subject, n: Int, what: String = "") { val m = at(s, us(n), fps) ?: throw AssertionError("$what: nothing at $n"); val (x, y, a) = m.told(); assertEquals("$what $n x", 80f + 6 * n, x, 1.5f); assertEquals("$what $n y", 180f, y, 1.5f); assertEquals("$what $n size", PI * 1600, a.toDouble(), 350.0) }

    @Test fun followsForwardAndBack() {
        val m = Mattes(dir); val s = Subject(7, listOf(Mark(us(30), listOf(red(30))))); val seen = ArrayList<Float>()
        assertTrue(frames.goTo(us(30))); m.mark(s, s.marks[0], ByColor(), frames); m.right(s, 30); assertNull(m.at(s, us(31), fps))
        assertEquals(2, m.missing(s, 0, us(80), fps).size); m.follow(s, 0, 80) { seen += it }
        for (n in (0..59) + (70..79)) m.right(s, n)
        assertEquals(seen.sorted(), seen); assertTrue("${seen.last()}", seen.last() > .97f && seen.size == 31 + 50)
        assertTrue("looked at from close by", m.at(s, us(20), fps)!!.area.let { it.h < .5f && it.w * 640 < it.h * 360 + 2 })
        assertEquals("gone", (60..69).map(::us), m.lost(s, 0, us(80))); assertTrue(m.at(s, us(64), fps)!!.empty); assertEquals(emptyList<Span>(), m.missing(s, 0, us(80), fps))
        assertNull("only what was asked for", Mattes(dir).at(s, us(200), fps))
        // From the files again, also when the last frame was only half written.
        val back = Mattes(dir); for (n in listOf(0, 29, 30, 59, 75)) back.right(s, n, "read back"); assertEquals(emptyList<Span>(), back.missing(s, 0, us(80), fps)); assertEquals(10, back.lost(s, 0, us(80)).size)
        val f = File(dir, "7").listFiles()!!.first { it.name.startsWith("after") }; println("${f.length() / 50} bytes a frame"); java.io.RandomAccessFile(f, "rw").use { it.setLength(it.length() - 40) }
        val cut = Mattes(dir); cut.right(s, 50, "cut off"); assertEquals("the end was lost, so it is followed again", 1, cut.missing(s, 0, us(90), fps).size)
        val th = back.three(s, us(40), fps)!!; assertEquals(listOf(39, 40, 41).map(::us), listOf(th.before!!.us, th.now.us, th.after!!.us)); assertSame(th.now, back.at(s, us(40), fps))
    }

    @Test fun severalTapsAndNotThis() {
        fun size(vararg t: Tap): Float { val m = Mattes(dir); val x = Mark(us(10), t.toList()); assertTrue(frames.goTo(us(10))); val r = m.mark(Subject(1), x, ByColor(), frames); return if (r.empty) 0f else r.told().third }
        val one = PI.toFloat() * 1600; val two = one + PI.toFloat() * 1225
        assertEquals(one, size(red(10)), 200f); assertEquals("both", two, size(red(10), blue), 400f); assertEquals("without the other", one, size(red(10), blue.copy(on = false)), 200f); assertEquals("nothing there", 0f, size(Tap(.02f, .02f)), 0f)
    }

    /** The model gets the taps it needs, and always has room left over. */
    @Test fun tapsThatSayNothingNewStayOut() {
        fun Int.off() = Tap(.03f + .01f * this, .05f, false)
        fun told(taps: List<Tap>, f: ByColor = ByColor()): Pair<List<String>, Matte> { assertTrue(frames.goTo(us(10))); return Mattes(dir).mark(Subject(1), Mark(us(10), taps), f, frames).let { f.log to it } }
        val near = List(4) { red(10).copy(x = red(10).x + (it - 1.5f) * .02f) }
        assertEquals("nothing to leave out", listOf("mark 4", "mark 4 rough"), told(near + List(4) { it.off() }).first)
        assertEquals("never 8", listOf("mark 7", "mark 7 rough"), told(near + near.map { it.copy(y = .52f) }).first)
        // A model that takes both discs for the subject has to hear that one of them is not.
        val both = object : Finder { val f = ByColor(); override fun step(rgb: FloatArray, taps: List<Tap>?, rough: FloatArray?) = f.step(rgb, taps?.let { t -> if (t.all { it.on }) t + blue else t }, rough) }
        assertTrue(frames.goTo(us(10))); val m = Mattes(dir).mark(Subject(2), Mark(us(10), near + List(3) { it.off() } + blue.copy(on = false)), both, frames)
        assertEquals(listOf("mark 5", "mark 5", "mark 5 rough"), both.f.log); assertEquals(PI.toFloat() * 1600, m.told().third, 250f)
    }

    /** Masks that 0.9.3 made for such taps show until they are tracked again. */
    @Test fun olderMasksStayUntilTrackedAgain() {
        val a = Mark(us(0), listOf(red(0), blue.copy(on = false))); val s = Subject(6, listOf(a)); val n = Span(a, null); val m = Mattes(dir); assertNotEquals(n.name(6), n.name(6, old = true))
        val plain = Span(Mark(us(0), listOf(red(0))), null); assertEquals("other masks stay valid", plain.name(6), plain.name(6, old = true))
        m.follow(s, 0, 50); assertFalse(m.older(s)); File(dir, "6").listFiles()!!.filter { it.name == n.name(6) }.forEach { assertTrue(it.renameTo(File(dir, "6/" + n.name(6, old = true)))) }
        val b = Mattes(dir); b.tidy(listOf(media.copy(subjects = listOf(s)))); b.right(s, 30, "the old one"); assertTrue(b.older(s)); assertEquals(1, b.missing(s, 0, us(50), fps).size)
        b.follow(s, 0, 50); b.right(s, 30, "the new one"); assertFalse(b.older(s)); assertEquals(0, b.missing(s, 0, us(50), fps).size)
    }

    @Test fun aCorrectionMendsWhatCameBefore() {
        val m = Mattes(dir); val a = Mark(us(0), listOf(red(0))); val s = Subject(3, listOf(a)); val lost = ByColor(good = 20)
        m.follow(s, 0, 50, lost); m.right(s, 15); val wrong = m.at(s, us(45), fps)!!
        assertTrue("it lost its way", wrong.told().let { abs(it.first - 350) > 50 || it.first.isNaN() })
        // At frame 45 the right disc is tapped, and the wrong one is taken away. Between the two marks both ways count.
        val b = Mark(us(45), listOf(red(45), blue.copy(on = false)), if (wrong.empty) null else m.keep(3, wrong)); val t = s.with(b)
        assertTrue(frames.goTo(us(45))); m.mark(t, b, lost, frames); m.right(t, 45, "corrected"); assertEquals(2, m.missing(t, 0, us(50), fps).size)
        m.follow(t, 0, 50, ByColor(good = 27)); for (n in 0..50) m.right(t, n, "after the correction")
        // Taking the correction back finds the old masks again, without any work.
        assertEquals(emptyList<Span>(), m.missing(s, 0, us(50), fps)); assertEquals(wrong.us, m.at(s, us(45), fps)!!.us); assertTrue(m.at(s, us(45), fps)!!.likeness(wrong) > .99f)
        // Only what marks still need is kept.
        val doc = media.copy(subjects = listOf(t)); Mattes(dir).tidy(listOf(doc)); val left = File(dir, "3").list()!!.sorted(); println(left); assertTrue(left.none { it.startsWith("after") && it == Span(a, null).name(3) }); val again = Mattes(dir); assertEquals(emptyList<Span>(), again.missing(t, 0, us(50), fps)); again.right(t, 48)
        Mattes(dir).tidy(emptyList()); assertFalse(File(dir, "3").exists())
    }

    @Test fun correctionsStartFromTheMaskThatWasThere() {
        val m = Mattes(dir); val s = Subject(4, listOf(Mark(us(5), listOf(red(5), blue)))); m.follow(s, 0, 20)
        val base = m.at(s, us(12), fps)!!; val f = ByColor(); val x = Mark(us(12), listOf(blue.copy(on = false)), m.keep(4, base)); assertTrue(frames.goTo(us(12))); val r = m.mark(s.with(x), x, f, frames)
        assertEquals("one tap to leave something out is enough", PI.toFloat() * 1600, r.told().third, 250f); assertEquals(listOf("mark 1 rough"), f.log)
    }

    @Test fun stoppingKeepsWhatIsDone() {
        val m = Mattes(dir); val s = Subject(5, listOf(Mark(us(0), listOf(red(0)))))
        assertThrows(CancellationException::class.java) { m.follow(s, 0, 50) { if (it > .5f) throw CancellationException() } }
        m.right(s, 20); assertNull(m.at(s, us(40), fps)); assertEquals(1, m.missing(s, 0, us(50), fps).size); m.follow(s, 0, 50); m.right(s, 50)
        // A longer piece needs more, a shorter one nothing.
        assertEquals(0, m.missing(s, us(3), us(40), fps).size); assertEquals(1, m.missing(s, 0, us(70), fps).size)
        val e = Mattes(dir); e.follow(s, 0, 500); assertEquals("the clip ends there", 0, e.missing(s, 0, us(500), fps).size)
    }

    private fun mask(l: Layer, n: Int, w: Int = 640, h: Int = 360, crop: List<Float> = Renderer.WHOLE, rotation: Int = 0): FloatArray {
        val r = PipelineTest.r; src.seek(us(n) - 1000); r.load(src.next()!!, cameraYuv(src.info))
        fun go(g: Grade) = PipelineTest.draw(w, h) { r.grade(Recipe(serial(g), media.footage, Output(Look.LOG)), 0f, false, crop = crop, rotation = rotation) }
        val a = go(Grade()); val b = go(Grade(layers = listOf(l.copy(push = Wheel(master = 1 / 3f))))); return FloatArray(w * h) { (b[it * 4 + 1] - a[it * 4 + 1]) * 10 }
    }

    /** From the clip to the pixels: the mask ends where the disc does, although the model's mask is a tenth as fine. */
    @Test fun thePictureGetsASharpMask() {
        val m = Mattes(dir); val s = Subject(9, listOf(Mark(us(20), listOf(red(20))))); m.follow(s, 10, 30); val r = PipelineTest.r; r.mattes = { id -> if (id == 9) m.three(s, us(20), fps) else null }
        val l = Layer(shape = Shape.SUBJECT, subject = 9); fun disc(x: Int, y: Int, k: Float = 1f) = 40 - hypot(x + .5f - 200 * k, y + .5f - 180 * k) / k
        fun off(a: FloatArray, from: Float) = a.indices.filter { abs(disc(it % 640, it / 640)) > from }.maxOf { abs(a[it] - if (disc(it % 640, it / 640) > 0) 1f else 0f) }
        val sharp = mask(l, 20); val raw = mask(l.copy(refine = 0f), 20)
        fun wrong(a: FloatArray) = a.indices.sumOf { abs(a[it] - (disc(it % 640, it / 640) + .5f).coerceIn(0f, 1f)).toDouble() }
        println("wrong pixels: ${wrong(sharp).toInt()} with the edges of the picture, ${wrong(raw).toInt()} without, of ${(PI * 1600).toInt()}"); assertTrue("half a pixel along the edge", wrong(sharp) < 2 * PI * 40 * .55 && wrong(sharp) < wrong(raw) * .95); assertTrue("${off(sharp, 3f)}", off(sharp, 3f) < .1f)
        for (x in listOf(0f, 1f)) { val o = mask(l.copy(hair = x), 20); assertTrue("hair $x: ${wrong(o)}", wrong(o) < 180); assertTrue(off(o, 5f) < .1f) }
        val turnedOut = mask(l.copy(invert = true), 20); assertEquals(1f, turnedOut[0], .02f); assertEquals(0f, turnedOut[180 * 640 + 200], .02f)
        val more = mask(l.copy(swell = .5f), 20).sum(); val less = mask(l.copy(swell = -.5f), 20).sum(); assertTrue("$less ${sharp.sum()} $more", less < sharp.sum() * .85 && more > sharp.sum() * 1.15)
        val soft = mask(l.copy(soften = 1f), 20); assertTrue("${soft[180 * 640 + 238]}", soft[180 * 640 + 238] in .3f.. .8f && soft[180 * 640 + 250] > .1f)
        // A close-up and a small copy show the same mask, and another subject's number shows nothing.
        val close = mask(l, 20, 640, 360, listOf(.25f, .25f, .25f, .25f)); assertEquals(1f, close[(2 * 90 + 100) * 640 + 60], .1f); val edge = (160 until 640).first { close[(180 - 90) * 4 * 640 - 640 + it] < .5f }; assertEquals("the edge at 240", (240 - 160) * 4f, edge.toFloat(), 8f)
        val tiny = mask(l, 20, 160, 90); assertEquals(sharp.sum() / 16, tiny.sum(), 25f); assertEquals(0f, mask(l.copy(subject = 8), 20).max(), .01f)
        // Together with a key and a second mask that shares the subject.
        val g = listOf(l.copy(push = Wheel(master = 1 / 3f)), l.copy(invert = true, push = Wheel(master = -1 / 3f))); val a = PipelineTest.draw(640, 360) { r.grade(Recipe(serial(Grade(layers = g)), media.footage, Output(Look.LOG)), 0f, false) }; val z = PipelineTest.draw(640, 360) { r.grade(Recipe(serial(Grade()), media.footage, Output(Look.LOG)), 0f, false) }
        assertEquals(.1f, a[(180 * 640 + 200) * 4] - z[(180 * 640 + 200) * 4], .005f); assertEquals(-.1f, a[4] - z[4], .005f)
        r.mattes = { null }
    }

    /**
     * Skin and wall that look alike, with dark hair beside them: no single rule from color to mask fits there, and the edge of
     * 0.9.2 dropped the shoulder and lit the wall. Where the model is sure, its mask has to stand.
     */
    @Test fun aShoulderBesideAWallOfItsColorStays() {
        val w = 640; val h = 640; val n = Tracker.MASK; val r = PipelineTest.r; val one = w / n
        fun plane(k: Int, f: (Int, Int) -> Int) = java.nio.ByteBuffer.allocateDirect((w / k) * (h / k)).also { b -> for (y in 0 until h / k) for (x in 0 until w / k) b.put(f(x * k, y * k).toByte()); b.rewind() }
        // The person is on the left. Dark hair hangs along the edge, with skin only a little lighter than the wall under it.
        fun edge(y: Int) = 320 + 60 * kotlin.math.sin(y / 90.0)
        fun light(x: Int, y: Int) = if (x >= edge(y)) 128 else if (y % 160 < 90 && x > edge(y) - 45) 50 else 136
        r.load(Planes(w, h, 8, 1, 1, arrayOf(plane(1, ::light), plane(1) { _, _ -> 128 }, plane(1) { _, _ -> 128 }), intArrayOf(w, w, w), 0), app.frame.color.YuvToCode(true, false, 8, false))
        val m = ByteArray(n * n) { i -> val x = (i % n + .5) * one; val y = (i / n + .5) * one; (128 + ((edge(y.toInt()) - x) / one * 1.5).coerceIn(-8.0, 8.0) * 15.875).toInt().coerceIn(0, 255).toByte() }
        r.mattes = { Mattes.Three(null, Matte(0, Area.WHOLE, m, 9f), null) }
        fun go(g: Grade) = PipelineTest.draw(w, h) { r.grade(Recipe(serial(g), media.footage, Output(Look.LOG)), 0f, false) }
        val a = go(Grade())
        for (hair in listOf(0f, .5f, 1f)) { val b = go(Grade(layers = listOf(Layer(shape = Shape.SUBJECT, subject = 1, hair = hair, push = Wheel(master = 1 / 3f)))))
            var lost = 0; var lit = 0; for (i in 0 until w * h) { val far = (edge(i / w) - i % w) / one; val v = (b[i * 4 + 1] - a[i * 4 + 1]) * 10; if (far > 1.5 && v < .8f) lost++; if (far < -1.5 - 2 * hair && v > .2f) lit++ }
            println("hair $hair: $lost lost, $lit lit"); assertTrue("lost at $hair: $lost", lost < 20); assertTrue("lit at $hair: $lit", lit < 20) }
        r.mattes = { null }
    }

    /** Spots add to a subject's mask or are cut out of it, as a whole or only where the colors say so. They correct nothing by themselves. */
    @Test fun spotsMendAMask() {
        val n = Tracker.MASK; val r = PipelineTest.r; fun plane() = java.nio.ByteBuffer.allocateDirect(256 * 256).also { b -> repeat(256 * 256) { b.put(128.toByte()) }; b.rewind() }
        r.load(Planes(256, 256, 8, 1, 1, arrayOf(plane(), plane(), plane()), intArrayOf(256, 256, 256), 0), app.frame.color.YuvToCode(true, false, 8, false))
        fun matte(f: (Int, Int) -> Boolean) = Mattes.Three(null, Matte(0, Area.WHOLE, ByteArray(n * n) { if (f(it % n, it / n)) 250.toByte() else 5 }, 9f), null)
        // The subject is the left half. What has its colors is the upper half.
        r.mattes = { if (it == 1) matte { x, _ -> x < 64 } else null }; r.spots = { if (it == 5) matte { _, y -> y < 64 } else null }
        fun go(g: Grade, limit: Boolean = false) = PipelineTest.draw(256, 256) { r.grade(Recipe(serial(g).map { it.copy(limit = limit) }, media.footage, Output(Look.LOG)), 0f, false) }
        val plain = go(Grade()); val s = Layer(shape = Shape.SUBJECT, subject = 1, push = Wheel(master = 1 / 3f))
        fun loop(x: Float, how: Int, track: Int = 0) = Layer.loop(List(60) { val t = it * .105; x + .1f * kotlin.math.cos(t).toFloat() to .5f + .2f * kotlin.math.sin(t).toFloat() }, 1.0, 1, how)!!.copy(track = track)
        fun at(l: List<Layer>, x: Int, y: Int, g: Grade = Grade(layers = l)) = (go(g)[(y * 256 + x) * 4 + 1] - plain[(y * 256 + x) * 4 + 1]) * 10
        val fill = loop(.75f, 1); val cut = loop(.25f, -1)
        assertEquals(1f, at(listOf(s, fill), 192, 100), .02f); assertEquals(1f, at(listOf(s, fill), 192, 150), .02f); assertEquals(0f, at(listOf(s, fill), 240, 128), .02f); assertEquals(1f, at(listOf(s, fill), 64, 128), .02f)
        assertEquals(0f, at(listOf(s, cut), 64, 128), .02f); assertEquals(1f, at(listOf(s, cut), 20, 128), .02f); assertEquals("in any order", 1f, at(listOf(cut, fill, s), 192, 128), .02f)
        // By color, the lower half of a filled spot stays out, and the upper half of a cut one stays in.
        assertEquals(1f, at(listOf(s, fill.copy(track = 5)), 192, 100), .03f); assertEquals(0f, at(listOf(s, fill.copy(track = 5)), 192, 150), .03f); assertEquals(1f, at(listOf(s, cut.copy(track = 5)), 64, 100), .03f); assertEquals(0f, at(listOf(s, cut.copy(track = 5)), 64, 150), .03f)
        assertEquals("all of the loop", 1f, at(listOf(s, fill.copy(track = 5, refine = 0f)), 192, 150), .02f); assertEquals("no colors for this frame", 1f, at(listOf(s, fill.copy(track = 6)), 192, 150), .02f)
        // Turned around, the whole mask is. A second mask on the same subject has the same spots, and one on another has none.
        assertEquals(0f, at(listOf(s.copy(invert = true), fill), 192, 128), .02f); assertEquals(1f, at(listOf(s.copy(invert = true), fill), 240, 128), .02f); assertEquals(0f, at(listOf(s.copy(subject = 2), fill), 192, 128), .02f)
        assertEquals("a spot alone does nothing", 0f, at(listOf(fill.copy(push = Wheel(master = 1f))), 192, 128), .001f)
        val whole = Grade(exposure = 1f, layers = listOf(s, fill)); val lim = go(whole, true); assertEquals(plain[(128 * 256 + 240) * 4 + 1], lim[(128 * 256 + 240) * 4 + 1], .002f); assertTrue(lim[(128 * 256 + 192) * 4 + 1] > plain[(128 * 256 + 192) * 4 + 1] + .05f)
        r.mattes = { null }; r.spots = { null }
    }

    /** Half-sure places as large as an arm are pointed out, and the narrow band along the outline is not. More of them come in with the slider. */
    @Test fun halfSurePlaces() {
        val n = Tracker.MASK; val a = Area(.1f, .2f, .5f, .5f)
        // A body on the left half, and an arm beside it that the model gives [arm].
        fun matte(arm: Float) = Matte(0, a, ByteArray(n * n) { i -> val x = i % n; val y = i / n; val v = if (x in 80..95 && y in 30..99) arm else ((64 - x) * 1.5f).coerceIn(-8f, 8f); (v * Matte.STEP + 128).toInt().coerceIn(0, 255).toByte() }, 9f)
        assertTrue(matte(6f).unsure().isEmpty()); assertTrue(matte(-6f).unsure().isEmpty())
        val u = matte(-.5f).unsure(); assertTrue("${u.size}", u.size in 1..3); for (t in u) assertTrue("$t", (t.x - .1f) / .5f * n in 80f..96f && (t.y - .2f) / .5f * n in 30f..100f)
        val r = PipelineTest.r; fun plane() = java.nio.ByteBuffer.allocateDirect(256 * 256).also { b -> repeat(256 * 256) { b.put(128.toByte()) }; b.rewind() }
        r.load(Planes(256, 256, 8, 1, 1, arrayOf(plane(), plane(), plane()), intArrayOf(256, 256, 256), 0), app.frame.color.YuvToCode(true, false, 8, false))
        r.mattes = { Mattes.Three(null, matte(-.5f).let { Matte(0, Area.WHOLE, it.mask, 9f) }, null) }
        fun arm(more: Float): Float { fun go(g: Grade) = PipelineTest.draw(256, 256) { r.grade(Recipe(serial(g), media.footage, Output(Look.LOG)), 0f, false) }[(128 * 256 + 176) * 4 + 1]
            return (go(Grade(layers = listOf(Layer(shape = Shape.SUBJECT, subject = 1, more = more, push = Wheel(master = 1 / 3f))))) - go(Grade())) * 10 }
        assertEquals(0f, arm(-.5f), .02f); assertTrue("${arm(0f)}", arm(0f) < .2f); assertTrue("${arm(.25f)}", arm(.25f) > .8f); assertEquals(1f, arm(.6f), .02f)
        r.mattes = { null }
    }

    /** A clip that was held upright: taps and masks count in the picture as it is seen. */
    @Test fun turnedClips() {
        val t = media.copy(info = src.info.copy(rotation = 90)); FfmpegSource(File(PipelineTest.clips, "discs.mp4").path).let { Frames(it, t, {}) }.use { f ->
            assertEquals(360 / 640f, f.aspect, .001f); val m = Mattes(dir); val x = Mark(us(20), listOf(Tap(.5f, 200 / 640f))); assertTrue(f.goTo(us(20))); val r = m.mark(Subject(1), x, ByColor(), f)
            assertTrue(r.at(.5f, 200 / 640f) > 0); assertTrue(r.at(.5f, 440 / 640f) < 0); PipelineTest.r.mattes = { Mattes.Three(null, r, null) }
            val o = mask(Layer(shape = Shape.SUBJECT, subject = 1), 20, 360, 640, rotation = 90); assertEquals(1f, o[200 * 360 + 180], .02f); assertEquals(0f, o[260 * 360 + 180], .02f); assertEquals(PI.toFloat() * 1600, o.sum(), 250f); PipelineTest.r.mattes = { null }
        }
    }

    /** Going backward hands out every frame once, from the last to the first. */
    @Test fun walksBothWays() {
        val a = ArrayList<Long>(); assertFalse(frames.walk(us(10), us(50)) { a += it; true }); assertEquals((10..50).map(::us), a)
        a.clear(); assertFalse(frames.walk(us(50), us(10)) { a += it; true }); assertEquals((10..50).reversed().map(::us), a)
        a.clear(); assertTrue(frames.walk(us(50), 0) { a += it; true }); assertEquals((0..50).reversed().map(::us), a); a.clear(); assertTrue(frames.walk(us(70), us(200)) { a += it; true }); assertEquals((70..79).map(::us), a)
        a.clear(); frames.walk(us(50), 0) { a += it; a.size < 3 }; assertEquals(3, a.size)
    }
}
