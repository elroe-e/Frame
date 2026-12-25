import app.frame.color.*
import app.frame.gl.*
import app.frame.media.*
import org.junit.*
import org.junit.Assert.*
import org.lwjgl.opengles.GLES30 as G
import kotlin.math.*

/** HDR pictures and the scopes that measure them, with the app's real shaders. */
class HdrTest {
    companion object { @BeforeClass @JvmStatic fun gl() = PipelineTest.gl() }
    private val r get() = PipelineTest.r
    private val N = 16

    /** Loads a picture of the camera codes that [f] gives for each place. Returns the codes as 10 bits of brightness and color difference hold them. */
    private fun load(f: (Int) -> DoubleArray): List<DoubleArray> {
        val d = Array<java.nio.ByteBuffer>(3) { java.nio.ByteBuffer.allocateDirect(N * N * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN) }
        for (i in 0 until N * N) { val (x, y, z) = f(i).toList(); val l = .2126 * x + .7152 * y + .0722 * z
            listOf(l, (z - l) / 1.8556 + 512 / 1023.0, (x - l) / 1.5748 + 512 / 1023.0).forEachIndexed { p, v -> d[p].putShort(i * 2, (v * 1023).roundToInt().coerceIn(0, 1023).toShort()) } }
        val m = YuvToCode(true, false, 10, false)
        r.load(Planes(N, N, 10, 1, 1, d, IntArray(3) { N * 2 }, 0), m)
        return List(N * N) { i -> m.matrix * DoubleArray(3) { d[it].getShort(i * 2) / 1023.0 - m.offset[it] } }
    }
    private fun shot(x: Recipe): List<DoubleArray> = PipelineTest.draw(N, N) { r.grade(x, 0f, false) }.let { a -> List(N * N) { i -> DoubleArray(3) { a[i * 4 + it].toDouble() } } }
    private fun hdr(l: Log, m: Master, peak: Int = 1000, o: Output = Output(), n: List<Node> = emptyList()) = Recipe(n, Footage(l), o, master = m, peak = peak)
    private fun same(what: String, want: DoubleArray, got: DoubleArray, codes: Double) { for (k in 0..2) assertEquals("$what: ${want.toList()} became ${got.toList()}", want[k], got[k], codes / 1023) }
    private val luma = doubleArrayOf(.2627, .678, .0593)
    /** Light on a screen of 1000 nits from HLG codes, as BT.2100 has it. */
    private fun shown(hlg: DoubleArray): DoubleArray { val e = DoubleArray(3) { Log.HLG.decode(hlg[it]) / 3.75 }; val y = (0..2).sumOf { luma[it] * e[it] }; return DoubleArray(3) { 1000 * y.pow(.2) * e[it] } }

    @Test fun curvesMatchTheStandards() {
        // Known pairs from BT.2408 and SMPTE ST 2084.
        for ((n, c) in listOf(100.0 to .5081, 203.0 to .5807, 1000.0 to .7518, 4000.0 to .9026, 10000.0 to 1.0)) { assertEquals(c, Hdr.pq(n), 1e-4); assertEquals(n, Hdr.nits(c), n * .002) }
        assertEquals(.75, Hdr.hlg(203.0), .002); assertEquals(1.0, Hdr.hlg(1000.0), 1e-6); assertEquals(.38, Hdr.hlg(26.0), .003)
        // The roll-off starts gently, never turns back, and ends right at the peak.
        for (peak in Hdr.PEAKS) for (l in listOf(Log.SLOG3_CINE, Log.SAMSUNG, Log.APPLE)) { val room = Hdr.room(peak); val reach = Hdr.reach(l); var was = 0.0
            for (i in 1..2000) { val e = i / 2000.0 * maxOf(reach, room); val v = Hdr.roll(e, reach, room); assertTrue(v >= was - 1e-12 && v <= e + 1e-9 && v <= room + 1e-9); was = v }
            assertEquals(room, was, 1e-6); assertEquals(.301, Hdr.roll(.301, reach, room), 1e-4) }
        assertEquals("HDR video passes as it is", .9, Hdr.roll(.9, Hdr.reach(Log.HLG), 1.0), 1e-9)
    }

    @Test fun logBecomesHdr() {
        val rnd = java.util.Random(5); val want = List(N * N) { i -> if (i == 0) DoubleArray(3) { 420 / 1023.0 } else if (i == 1) DoubleArray(3) { 1.0 } else if (i == 2) DoubleArray(3) { SLog3.encode(.995) } else rnd.nextDouble().let { b -> DoubleArray(3) { (b * .7 + .12 + rnd.nextDouble() * .16) } } }
        val c = load { want[it] }
        for ((m, peak) in listOf(Master.HDR10 to 600, Master.HDR10 to 1000, Master.HDR10 to 4000, Master.HLG to 1000)) {
            val o = shot(hdr(Log.SLOG3_CINE, m, peak)); val room = if (m == Master.HLG) 1.0 else Hdr.room(peak)
            for (i in c.indices) { // worked out again here with double precision
                val e = (Gamut.S_GAMUT3_CINE.to(Gamut.REC2020) * DoubleArray(3) { SLog3.decode(c[i][it]) / 3.75 }).map { Hdr.roll(max(it, 0.0), Hdr.reach(Log.SLOG3_CINE), room) }
                val y = (0..2).sumOf { luma[it] * e[it] }
                same("$m $peak", DoubleArray(3) { if (m == Master.HLG) Log.HLG.encode(e[it] * 3.75) else Hdr.pq(1000 * y.pow(.2) * e[it]) }, o[i], if (e.min() < .001) 4.0 else 1.5)
            }
            if (m == Master.HDR10) { assertEquals("mid grey", 26.0, Hdr.nits(o[0][1]), 1.0); assertEquals("the brightest", peak.toDouble(), Hdr.nits(o[1][1]), peak * .02); assertEquals("white paper", 203.0, Hdr.nits(o[2][1]), 5.0) }
            else { assertEquals(.38, o[0][1], .005); assertEquals(1.0, o[1][1], .003) }
        }
    }

    @Test fun hdrVideoStaysAsItWas() {
        val rnd = java.util.Random(7); val want = List(N * N) { rnd.nextDouble().let { b -> DoubleArray(3) { b * .5 + .05 + rnd.nextDouble() * .19 } } }; val c = load { want[it] }
        // Within the colors that the working space can hold, video comes out of its own kind as it went in.
        fun inside(e: DoubleArray) = (Gamut.REC2020.to(Gamut.S_GAMUT3_CINE) * e).min() > .002
        var n = 0
        shot(hdr(Log.HLG, Master.HLG)).forEachIndexed { i, o -> if (inside(DoubleArray(3) { Log.HLG.decode(c[i][it]) })) { same("HLG", c[i], o, 1.5); n++ } }
        shot(hdr(Log.PQ, Master.HDR10)).forEachIndexed { i, o -> if (inside(DoubleArray(3) { Hdr.nits(c[i][it]) / 100 })) { same("PQ", c[i], o, 1.5); n++ } }
        // From one kind to the other a screen shows the same light.
        shot(hdr(Log.HLG, Master.HDR10)).forEachIndexed { i, o -> if (inside(DoubleArray(3) { Log.HLG.decode(c[i][it]) })) { same("HLG to PQ", shown(c[i]).map(Hdr::pq).toDoubleArray(), o, 2.0); n++ } }
        shot(hdr(Log.PQ, Master.HLG)).forEachIndexed { i, o -> if (o.max() < .999 && inside(DoubleArray(3) { Hdr.nits(c[i][it]) / 100 })) { same("PQ to HLG", c[i], shown(o).map(Hdr::pq).toDoubleArray(), 2.0); n++ } }
        assertTrue("$n", n > 600)
    }

    @Test fun normalVideoIsLaidIntoHdr() {
        val c = List(N * N) { i -> DoubleArray(3) { k -> when (i) { 0 -> 1.0; 1 -> .5; 2 -> 0.0; else -> ((i * (k * 2 + 3)) % 200 + 20) / 255.0 } } }; load { c[it] }
        val plain = shot(hdr(Log.REC709, Master.SDR))
        for (m in listOf(Master.HDR10, Master.HLG)) shot(hdr(Log.REC709, m)).forEachIndexed { i, o ->
            val want = Gamut.REC709.to(Gamut.REC2020) * DoubleArray(3) { plain[i][it].pow(2.4) * 203 }; val got = if (m == Master.HLG) shown(o) else o.map(Hdr::nits).toDoubleArray()
            for (k in 0..2) assertEquals("$m $i", Hdr.pq(want[k]), Hdr.pq(got[k]), if (want[k] < .05) .03 else .006) }
        assertEquals(203.0, Hdr.nits(shot(hdr(Log.REC709, Master.HDR10))[0][1]), 2.0)
        // The same goes for a LUT, for a picture without its transform and for one that a node finished.
        val lut = Cube(2, FloatArray(3), FloatArray(3) { 1f }, FloatArray(24) { val i = it / 3; ((i shr (it % 3)) and 1).toFloat() }); val space = Node("1", tool = Tool.SPACE)
        fun way(l: Log = Log.SLOG3_CINE, o: Output = Output(), n: List<Node> = emptyList(), m: Master = Master.HDR10, cube: Cube? = null) = Recipe(n, Footage(l), o, cube, master = m).rise
        assertEquals(listOf(1, 1, 2, 2, 2, 2, 0), listOf(way(), way(Log.HLG), way(o = Output(Look.LUT, "x"), cube = lut), way(o = Output(on = false)), way(n = listOf(space)), way(Log.REC709), way(m = Master.SDR)))
        // A node may make HDR itself. Then nothing more is done to it.
        val own = listOf(space.copy(to = Log.HLG)); assertEquals(3, way(o = Output(Look.LOG), n = own, m = Master.HLG)); assertEquals(2, way(o = Output(Look.LOG), n = own))
        load { c[it] }; val a = shot(hdr(Log.SLOG3_CINE, Master.HLG, o = Output(Look.LOG), n = own)); val b = shot(hdr(Log.SLOG3_CINE, Master.SDR, o = Output(Look.LOG), n = own)); for (i in a.indices) same("own", b[i], a[i], .1)
    }

    @Test fun otherScreensGetTheirOwnPicture() {
        val x = hdr(Log.SLOG3_CINE, Master.HLG); assertEquals(Master.HDR10 to 1000, x.seenOn(true).let { it.master to it.peak }); assertEquals(Master.SDR, x.seenOn(false).master)
        val h = hdr(Log.SLOG3_CINE, Master.HDR10, 4000); assertSame(h, h.seenOn(true)); val n = hdr(Log.SLOG3_CINE, Master.SDR); assertSame(n, n.seenOn(true))
        // Only the last step differs, so the nodes do not run again for the second kind.
        val g = listOf(Node("1", Grade(exposure = .3f))); load { DoubleArray(3) { .4 } }; val y = hdr(Log.SLOG3_CINE, Master.HLG, n = g)
        PipelineTest.draw(N, N) { r.grade(y.seenOn(true), 0f, false) }; val was = r.drawn; val a = PipelineTest.draw(N, N) { r.again(y, 0f, false) }; assertEquals(1, r.drawn - was)
        assertEquals(shot(y)[5][0], a[20].toDouble(), 1e-4)
    }

    @Test fun hdr10SaysHowItWasMade() {
        val b = java.nio.ByteBuffer.wrap(Hdr.about(1000)).order(java.nio.ByteOrder.LITTLE_ENDIAN); assertEquals(25, b.capacity()); assertEquals(0, b.get().toInt())
        assertEquals(listOf(34000, 16000, 13250, 34500, 7500, 3000, 15635, 16450, 1000, 50, 0, 0), List(12) { b.getShort().toInt() and 0xffff })
    }

    // ---- Scopes ----

    /** A finished picture of upright bars of these codes, and what the scopes make of it. */
    private fun measure(bars: List<DoubleArray>, m: Meter, master: Master, w: Int = 960, h: Int = 540): java.nio.ByteBuffer {
        val t = Target(w, h, G.GL_RGBA16F); t.bind(); G.glEnable(G.GL_SCISSOR_TEST)
        bars.forEachIndexed { i, c -> G.glScissor(i * w / bars.size, 0, w / bars.size + 1, h); G.glClearColor(c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), 1f); G.glClear(G.GL_COLOR_BUFFER_BIT) }
        G.glDisable(G.GL_SCISSOR_TEST)
        val out = java.nio.ByteBuffer.allocateDirect(Meters.W * Meters.H * 4).order(java.nio.ByteOrder.nativeOrder())
        Meters().use { x -> repeat(2) { x.start(t, listOf(Meter.WAVE, m), master); var n = 0; assertTrue(x.fetch(5000) { i, k, z, b -> n++; assertEquals(master, z); if (i == 1) { assertEquals(m, k); out.clear(); out.put(b); out.flip() } }); assertEquals(2, n) } }
        t.release(); assertEquals(0, G.glGetError()); return out
    }
    private fun java.nio.ByteBuffer.lit(x: Int, y: Int, k: Int = 1) = get((y * Meters.W + x) * 4 + k).toInt() and 255
    private fun java.nio.ByteBuffer.places(from: Int = 0, to: Int = Meters.W, k: Int = 1) = (from until to).flatMap { x -> (0 until Meters.H).filter { lit(x, it, k) > 40 }.map { x to Meters.H - 1 - it } }

    @Test fun aPqPatternShowsItsNits() {
        val nits = listOf(1.0, 10.0, 100.0, 203.0, 1000.0, 4000.0); val b = measure(nits.map { n -> DoubleArray(3) { Hdr.pq(n) } }, Meter.WAVE, Master.HDR10)
        nits.forEachIndexed { i, n -> val x = Meters.W * (2 * i + 1) / (2 * nits.size); val l = b.places(x, x + 1); assertEquals("one line for $n nits", 1, l.size)
            val read = Hdr.nits(l[0].second / 255.0); println("$n nits reads as ${"%.1f".format(read)}"); assertEquals(Hdr.pq(n), l[0].second / 255.0, .7 / 255) }
    }

    @Test fun scopesPutColorsWhereTheyBelong() {
        val red = doubleArrayOf(.901, .201, .101); val p = measure(listOf(red), Meter.PARADE, Master.SDR); val third = Meters.W / 3
        for (k in 0..2) assertEquals(setOf((red[k] * 255).roundToInt()), p.places(k * third + 4, k * third + third - 8, k).map { it.second }.toSet())
        val h = measure(listOf(DoubleArray(3) { .25 }, DoubleArray(3) { .75 }), Meter.HISTOGRAM, Master.SDR).asIntBuffer(); val at = { v: Double -> (v * 511).roundToInt() }
        for (k in 0..2) { assertEquals(960 * 270, h.get(k * 512 + at(.25)).toInt()); assertEquals(960 * 270, h.get(k * 512 + at(.75))); assertEquals(960 * 540, (0 until 512).sumOf { h.get(k * 512 + it) }) }
        // The vectorscope: grey in the middle, and 75% bars in their boxes, in both kinds of video.
        for ((m, w) in listOf(Master.SDR to doubleArrayOf(.2126, .7152, .0722), Master.HDR10 to luma)) {
            assertTrue(measure(listOf(DoubleArray(3) { .5 }), Meter.VECTOR, m).places().all { (x, y) -> abs(x - 256) <= 1 && abs(y - 128) <= 1 })
            for (c in listOf(doubleArrayOf(.75, .0, .0), doubleArrayOf(.0, .75, .75))) { val y = (0..2).sumOf { w[it] * c[it] }; val (px, py) = measure(listOf(c), Meter.VECTOR, m).places(k = if (c[0] > 0) 0 else 1).single()
                assertEquals(256 + (c[2] - y) / (2 - 2 * w[2]) * 256, px.toDouble(), 1.5); assertEquals(128 + (c[0] - y) / (2 - 2 * w[0]) * 256, py.toDouble(), 1.5) }
        }
        // Each kind's pure colors sit at the corners of its triangle.
        for ((m, g) in listOf(Master.SDR to listOf(.64 to .33, .3 to .6, .15 to .06), Master.HDR10 to listOf(.708 to .292, .17 to .797, .131 to .046), Master.HLG to listOf(.708 to .292, .17 to .797, .131 to .046)))
            for (k in 0..2) { val (x, y) = measure(listOf(DoubleArray(3) { if (it == k) .8 else 0.0 }), Meter.CIE, m).places(k = k).single(); assertEquals("$m $k", g[k].first, (x - 128) / 256.0 * .9, .004); assertEquals("$m $k", g[k].second, y / 256.0 * .9, .004) }
        val black = measure(listOf(DoubleArray(3) { .001 }), Meter.CIE, Master.SDR); assertTrue(black.places().isEmpty())
    }

    @Test fun falseColorsAndStripes() {
        fun see(v: Double, w: Watch, m: Master = Master.SDR): List<Double> { val t = Target(64, 64, G.GL_RGBA16F); t.bind(); G.glClearColor(v.toFloat(), v.toFloat(), v.toFloat(), 1f); G.glClear(G.GL_COLOR_BUFFER_BIT)
            val o = PipelineTest.draw(64, 64) { Compositor().watch(t, w, m, listOf(0f, 0f, 64f, 32f)) }; t.release()
            assertEquals("outside the picture nothing changes", v, o[(63 * 64 + 5) * 4].toDouble(), .001); return (0 until 64).flatMap { x -> listOf(0, 1, 2).map { o[(8 * 64 + x) * 4 + it].toDouble() } } }
        val f = Watch(Exposure.NORMAL); fun color(n: Int) = listOf(n shr 16 and 255, n shr 8 and 255, n and 255).map { it / 255.0 }
        for ((v, b) in listOf(.01 to 0, .05 to 1, .39 to 3, .57 to 5, .93 to 7, 1.0 to 8)) { val o = see(v, f); color(Exposure.NORMAL[b].color!!).forEachIndexed { k, c -> assertEquals("$v", c, o[k], .002) } }
        assertEquals(.2, see(.2, f)[0], .002)
        val h = Watch(Exposure.hdr(1000)); assertEquals("grey stays", Hdr.pq(10.0), see(Hdr.pq(10.0), h, Master.HDR10)[1], .003)
        val mid = see(Hdr.pq(26.0), h, Master.HDR10); assertTrue(mid[1] > mid[0] && mid[1] > mid[2]); val top = see(Hdr.pq(990.0), h, Master.HDR10); assertTrue(top[0] > top[1] + .1)
        assertTrue(Exposure.NORMAL.size <= Exposure.MOST && Exposure.hdr(4000).size <= Exposure.MOST)
        assertEquals(1, see(.9, Watch(zebra = .95f)).distinctBy { (it * 500).toInt() }.size); val z = see(.96, Watch(zebra = .95f)); assertTrue(z.max() - z.min() > .5)
        assertEquals(1, see(Hdr.pq(190.0), Watch(zebra = 203f), Master.HDR10).distinctBy { (it * 500).toInt() }.size); assertTrue(see(Hdr.pq(210.0), Watch(zebra = 203f), Master.HDR10).let { it.max() - it.min() } > .3)
    }

    @Test fun countingKeepsUp() {
        val t = Target(960, 540, G.GL_RGBA16F); t.bind(); G.glClearColor(.3f, .5f, .2f, 1f); G.glClear(G.GL_COLOR_BUFFER_BIT)
        Meters().use { x -> val began = System.nanoTime(); repeat(10) { x.start(t, listOf(Meter.PARADE, Meter.VECTOR), Master.SDR); x.fetch(5000) { _, _, _, _ -> } }; println("both scopes: ${(System.nanoTime() - began) / 10_000_000} ms a frame on this computer's processor") }
        t.release()
    }
}
