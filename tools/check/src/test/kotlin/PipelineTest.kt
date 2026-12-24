import app.frame.color.*
import app.frame.gl.*
import app.frame.media.*
import org.junit.*
import org.junit.Assert.*
import org.lwjgl.BufferUtils
import org.lwjgl.egl.EGL
import org.lwjgl.egl.EGL14.*
import org.lwjgl.opengles.GLES
import org.lwjgl.opengles.GLES30 as G
import java.io.File
import java.util.Random
import kotlin.math.*

/** Runs the app's real decoder, renderer and shaders on this computer. Clips come from make-clips.sh. */
class PipelineTest {
    companion object {
        val clips = File(System.getProperty("clips", "/tmp/clips"))
        lateinit var r: Renderer

        @BeforeClass @JvmStatic fun gl() {
            val dpy = eglGetDisplay(0L) // EGL_PLATFORM=surfaceless, set in build.gradle.kts
            val v = IntArray(1)
            check(eglInitialize(dpy, v, IntArray(1)))
            eglBindAPI(EGL_OPENGL_ES_API)
            val cfg = BufferUtils.createPointerBuffer(1)
            eglChooseConfig(dpy, intArrayOf(EGL_SURFACE_TYPE, 0, EGL_RENDERABLE_TYPE, 0x40, EGL_NONE), cfg, v)
            val ctx = eglCreateContext(dpy, cfg[0], 0L, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE))
            check(eglMakeCurrent(dpy, 0L, 0L, ctx)) { "eglMakeCurrent" }
            GLES.createCapabilities()
            r = Renderer()
        }

        fun read(w: Int, h: Int): FloatArray = BufferUtils.createFloatBuffer(w * h * 4).let {
            G.glPixelStorei(G.GL_PACK_ALIGNMENT, 4); G.glReadPixels(0, 0, w, h, G.GL_RGBA, G.GL_FLOAT, it)
            FloatArray(w * h * 4).also { a -> it.get(a) }
        }
        fun draw(w: Int, h: Int, f: () -> Unit): FloatArray {
            val t = Target(w, h, G.GL_RGBA32F); t.bind(); f(); val o = read(w, h); assertEquals(0, G.glGetError()); t.release(); return o
        }
        fun std(i: VideoInfo) = YuvToCode(i.fullRange, i.bt2020, i.depth, false)
    }

    private fun smooth(a: Double, b: Double, x: Double) = ((x - a) / (b - a)).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

    /** Independent double-precision version of the grading shader. */
    private fun split(c: DoubleArray): DoubleArray { val y = .2126 * c[0] + .7152 * c[1] + .0722 * c[2]; return doubleArrayOf(y, (c[2] - y) / 1.8556, (c[0] - y) / 1.5748) }
    private fun join(s: DoubleArray): DoubleArray { val b = s[0] + s[1] * 1.8556; val r = s[0] + s[2] * 1.5748; return doubleArrayOf(r, (s[0] - .2126 * r - .0722 * b) / .7152, b) }
    private fun hue(s: DoubleArray) = ((atan2(s[2], s[1]) / 2 / PI) + 1) % 1.0
    private fun turn(x: Double, y: Double, a: Double) = (a * 2 * PI).let { doubleArrayOf(cos(it) * x - sin(it) * y, sin(it) * x + cos(it) * y) }

    private fun reference(g: Grade, code: DoubleArray, ft: Footage = Footage(), px: Double = .5, py: Double = .5): DoubleArray {
        val ft = ft.seenAs(g.look); val p = GradeParams(g); val inp = InputParams(ft); val b = 95 / 1023.0; val w = doubleArrayOf(.2126, .7152, .0722)
        var c = (p.lin * inp.matrix * DoubleArray(3) { ft.log.decode((code[it] * inp.codeScale + inp.codeAdd).coerceIn(-.1, 1.1)) }).map { SLog3.encode(it) }.toDoubleArray()
        c = DoubleArray(3) {
            var n = (c[it] - b) / (1 - b) * p.gain[it]
            n += p.lift[it] * (1 - n.coerceIn(0.0, 1.0))
            if (n > 0) n = n.pow(p.gamma[it].toDouble())
            val x = n * (1 - b) + b + p.offset[it]
            p.pivot + (x - p.pivot) * p.contrast
        }
        var y = (0..2).sumOf { c[it] * w[it] }
        val add = p.shadows * .15 * (1 - smooth(b, .5, y)) + p.highlights * .15 * smooth(.4, .8, y)
        c = DoubleArray(3) {
            val v = c[it] + add; val x = v.coerceIn(0.0, 1.0); val t = x * 1023; val i = min(t.toInt(), 1022)
            p.curves[i * 4 + it] + (p.curves[i * 4 + 4 + it] - p.curves[i * 4 + it]) * (t - i) + v - x
        }
        y = (0..2).sumOf { c[it] * w[it] }
        c = DoubleArray(3) { y + (c[it] - y) * p.saturation }
        if (p.hueOn) {
            val k = split(c); val t = hue(k) * 1024; val i = t.toInt() % 1024; val j = (i + 1) % 1024
            fun v(n: Int) = p.hue[i * 4 + n] + (p.hue[j * 4 + n] - p.hue[i * 4 + n]) * (t - floor(t))
            val w = smooth(0.0, .05, hypot(k[1], k[2])); val q = turn(k[1], k[2], v(0) * w); val m = 1 + (v(1) - 1) * w
            c = join(doubleArrayOf(k[0] + v(2) * w, q[0] * m, q[1] * m))
        }
        for (l in g.layers) {
            val k = split(c); var m = 1.0
            fun band(x: Double, a: Float, b2: Float, s: Double) = (s * .2 + .001).let { smooth(a - it, a.toDouble(), x) * (1 - smooth(b2.toDouble(), b2 + it, x)) }
            if (l.key) { val d = abs((hue(k) - l.hue + 1.5) % 1.0 - .5)
                m = (1 - smooth(l.hueWidth.toDouble(), l.hueWidth + l.soft * .12 + .002, d)) * band(hypot(k[1], k[2]) * 3, l.satLo, l.satHi, l.soft * .3) * band(k[0], l.lumLo, l.lumHi, l.soft.toDouble()) }
            val q = turn(px - l.cx, py - l.cy, -l.angle.toDouble()); q[0] /= l.rx.toDouble(); q[1] /= l.ry.toDouble()
            if (l.shape != Shape.NONE) { val f = if (l.shape == Shape.GRADIENT) 1.0 else l.feather.toDouble()
                val d = when (l.shape) { Shape.ELLIPSE -> hypot(q[0], q[1]); Shape.RECT -> max(abs(q[0]), abs(q[1])); else -> q[1] + 1 }
                m *= 1 - smooth(1 - f, 1 + f + .002, d) }
            if (l.invert) m = 1 - m
            val push = l.push.rgb(.1f, .3f)
            val a = split(DoubleArray(3) { p.pivot + (c[it] + l.exposure * GradeParams.STOP + push[it] - p.pivot) * l.contrast })
            val h = turn(a[1], a[2], l.hueShift.toDouble()); val z = join(doubleArrayOf(a[0], h[0] * l.saturation, h[1] * l.saturation))
            c = DoubleArray(3) { c[it] + (z[it] - c[it]) * m }
        }
        if (g.look == Look.REC709) {
            val l = Gamut.S_GAMUT3_CINE.to(Gamut.REC709) * DoubleArray(3) { SLog3.decode(min(c[it], 1.1)) }
            val pk = max(l.max(), 1e-6)
            c = l.map { val d = (pk - it) / pk; val o = max(d - .95, 0.0); Display.encode(pk - pk * (min(d, .95) + o / (1 + o / .05))) }.toDoubleArray()
        }
        if (g.look == Look.FILMIC) {
            var l = Gamut.S_GAMUT3_CINE.to(Gamut.REC709) * DoubleArray(3) { SLog3.decode(min(c[it], 1.1)) }
            val pk = max(l.max(), 1e-6)
            l = l.map { val d = (pk - it) / pk; val o = max(d - .8, 0.0); pk - pk * (min(d, .8) + o / (1 + o / .3)) }.toDoubleArray()
            c = l.map { val m = max(it, 0.0); (Tone.SCALE * (m / (m + Tone.S)).pow(Tone.POWER)).coerceIn(0.0, 1.0).pow(1 / 2.4) }.toDoubleArray()
        }
        return c.map { it.coerceIn(0.0, 1.0) }.toDoubleArray()
    }

    @Test fun matchesPublishedSonyColour() {
        // Values from the colour-science library.
        assertEquals(.18, SLog3.decode(420 / 1023.0), 1e-9)
        assertEquals(0.0, SLog3.decode(95 / 1023.0), 1e-9)
        for (i in 0..1023) assertEquals(i / 1023.0, SLog3.encode(SLog3.decode(i / 1023.0)), 1e-9)
        val want = doubleArrayOf(1.6269474, -.5401385, -.0868088, -.1785155, 1.4179409, -.2394254, -.0444361, -.1959199, 1.2403560)
        assertArrayEquals(want, Gamut.S_GAMUT3_CINE.to(Gamut.REC709).m, 2e-5)
    }

    @Test fun whiteBalanceDirections() {
        assertArrayEquals(Mat3.diag(doubleArrayOf(1.0, 1.0, 1.0)).m, GradeParams(Grade()).lin.m, 1e-9)
        val warm = GradeParams(Grade(temp = 40f)).lin * doubleArrayOf(1.0, 1.0, 1.0)
        assertTrue(warm.toList().toString(), warm[0] > 1.02 && warm[2] < .95)
        val magenta = GradeParams(Grade(tint = .02f)).lin * doubleArrayOf(1.0, 1.0, 1.0)
        assertTrue(magenta.toList().toString(), magenta[1] < magenta[0] && magenta[1] < magenta[2])
    }

    @Test fun decodes422TenBitExactly() {
        for (name in listOf("hevc422.mp4", "h264_422.mp4")) FfmpegSource(File(clips, name).path).use { s ->
            println(s.info)
            assertEquals("4:2:2", s.info.chroma); assertEquals(10, s.info.depth); assertTrue(s.info.fullRange)
            val raw = File(clips, "ramp.yuv").readBytes()
            val f = s.next()!!
            val w = f.width; val h = f.height
            val buf = java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var bad = 0; var at = 0
            for (p in 0..2) { val pw = if (p == 0) w else w / 2
                val d = f.data[p].order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for (y in 0 until h) for (x in 0 until pw) { if (d.getShort(y * f.strides[p] + x * 2) != buf.getShort(at)) bad++; at += 2 } }
            assertEquals(name, 0, bad)
            // GPU: neutral grade in log view returns the camera's code values.
            r.load(f, std(s.info))
            val o = draw(w, h) { r.grade(Grade(look = Look.LOG), Footage(), null, 0f, toSurface = false) }
            var e = 0f
            // The top half is a grey ramp: luma code = x % 1024.
            for (x in 0 until w) if (x % 1024 in 2..1021) for (k in 0..2) e = max(e, abs(o[(10 * w + x) * 4 + k] - x % 1024 / 1023f))
            println("$name grey ramp error ${e * 1023} codes"); assertTrue(e * 1023 < .6)
            var n = 1; var last = 0L; while (true) { val q = s.next() ?: break; assertTrue(q.timeUs > last); last = q.timeUs; n++ }
            assertEquals(12, n)
        }
    }

    @Test fun shaderMatchesReference() {
        val w = 40; val h = 40; val rnd = Random(3)
        // Random colours sent through 4:4:4-like planes so every pixel is independent.
        val d = Array(3) { java.nio.ByteBuffer.allocateDirect(w * h * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN) }
        for (i in 0 until w * h) { d[0].putShort(i * 2, (60 + rnd.nextInt(880)).toShort()); for (p in 1..2) d[p].putShort(i * 2, (512 + (rnd.nextGaussian() * 60).toInt()).toShort()) }
        val m = YuvToCode(true, false, 10, false)
        r.load(Planes(w, h, 10, 1, 1, d as Array<java.nio.ByteBuffer>, IntArray(3) { w * 2 }, 0), m)
        val src = draw(w, h) { r.copy(false) }
        fun f(s: Float) = (rnd.nextFloat() * 2 - 1) * s
        repeat(40) { n ->
            fun wh() = Wheel(f(.6f), f(.6f), f(.3f))
            val c = Curve(listOf(0f to .02f, .3f to .3f + f(.1f), .7f to .7f + f(.1f), 1f to .97f))
            val g = if (n == 0) Grade() else Grade(wh(), wh(), wh(), wh(), f(1.5f), f(50f), f(.02f), 1 + f(.4f), .41f, 1 + f(.8f), f(1f), f(1f),
                listOf(c, Curve(), c, Curve()),
                if (n % 2 == 0) List(3) { Curve(List(6) { i -> (i / 6f + .04f) to .5f + f(.3f) }) } else List(3) { FLAT },
                List(n % 5) { i -> Layer(i % 2 == 0, rnd.nextFloat(), .1f, .05f, .7f, .2f, .7f, .5f, Shape.entries[(n + i) % 4], .5f + f(.3f), .5f + f(.3f), .3f, .2f, f(.2f), .3f, i == 1, f(1f), 1 + f(.3f), 1 + f(.5f), f(.1f), Wheel(f(.5f), f(.5f), f(.2f))) },
                if (n % 4 == 0) Look.LOG else if (n % 4 == 1) Look.FILMIC else Look.REC709)
            val ft = Footage(Log.entries[n % Log.entries.size], if (n % 5 == 0) Levels.EXPAND else Levels.AUTO, n % 2 == 0)
            val o = draw(w, h) { r.grade(g, ft, null, 0f, toSurface = false) }
            var e = 0.0; var where = 0
            for (i in 0 until w * h) { val q = reference(g, DoubleArray(3) { src[i * 4 + it].toDouble() }, ft, (i % w + .5) / w, (i / w + .5) / h); for (k in 0..2) { // Close to black the display curve is so steep that only the linear difference is meaningful.
                val v = o[i * 4 + k].toDouble(); val x = if (g.look != Look.LOG && abs(q[k].pow(2.4) - v.pow(2.4)) < 1e-4) 0.0 else abs(q[k] - v); if (x > e) { e = x; where = i } } }
            assertTrue("grade $n off by ${e * 1023} codes, $ft at ${src.slice(where * 4..where * 4 + 2)} $g", e < 1.5 / 1023)
        }
    }

    /** Pictures drawn by version 0.2's single shader, kept in a file, must come out of the chain of passes the same. */
    @Test fun matchesVersion02() {
        val j = org.json.JSONObject(javaClass.getResource("/v0.2-grades.json")!!.readText()); val w = j.getInt("w"); val h = j.getInt("h")
        val d = Array<java.nio.ByteBuffer>(3) { p -> java.nio.ByteBuffer.allocateDirect(w * h * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> val a = j.getJSONArray("yuv").getJSONArray(p); for (i in 0 until w * h) b.putShort(i * 2, a.getInt(i).toShort()) } }
        r.load(Planes(w, h, 10, 1, 1, d, IntArray(3) { w * 2 }, 0), YuvToCode(true, false, 10, false))
        val all = j.getJSONArray("grades"); var most = 0.0
        for (n in 0 until all.length()) { val o = all.getJSONObject(n); val g = Grade.fromJson(o.getJSONObject("grade")).let { if (it.look == Look.REC709) it.copy(look = Look.FILMIC) else it }; val a = o.getJSONArray("rgb")
            val x = draw(w, h) { r.grade(g, Footage(Log.valueOf(o.getString("log")), Levels.valueOf(o.getString("levels")), o.getBoolean("videoRange")), null, 0f, toSurface = false) }
            for (i in 0 until w * h * 3) { val v = x[i / 3 * 4 + i % 3].toDouble(); val q = a.getInt(i) / 65535.0
                // Next to black the display curve is so steep that only the difference in light means anything.
                val e = if (g.look != Look.LOG && abs(q.pow(2.4) - v.pow(2.4)) < 1e-4) 0.0 else abs(q - v)
                most = max(most, e); assertTrue("grade $n is ${e * 1023} codes off", e <= 1.0 / 1023) } }
        println("largest difference from version 0.2: ${"%.2f".format(most * 1023)} codes")
    }

    @Test fun passesRunOnlyWhenNeeded() {
        load(); val a = Grade(exposure = .5f); val b = Grade(contrast = 1.2f, layers = listOf(Layer(exposure = 1f)))
        val t = Target(64, 64, G.GL_RGBA32F); t.bind()
        fun passes(f: () -> Unit) = r.drawn.let { f(); r.drawn - it }
        val f = Footage(Log.VLOG)
        assertEquals("input, two nodes, look", 4, passes { r.grade(listOf(a, b), f, null, 0f, false) })
        assertEquals("only the look", 1, passes { r.grade(listOf(a, b.copy(look = Look.LOG)), f, null, 0f, false) })
        assertEquals("second node and look", 2, passes { r.grade(listOf(a, b.copy(contrast = 1.1f)), f, null, 0f, false) })
        assertEquals("first node onwards", 3, passes { r.grade(listOf(a.copy(tint = .01f), b.copy(contrast = 1.1f)), f, null, 0f, false) })
        assertEquals("nothing to do but the look", 1, passes { r.grade(Grade(), Footage(), null, 0f, false) })
        val x = read(64, 64)
        load(); t.bind(); r.grade(listOf(a, b), f, null, 0f, false); val y = read(64, 64)
        assertFalse(x.contentEquals(y))
        // A graded chain equals its nodes run by hand, one after the other.
        val src = draw(64, 64) { r.copy(false) }; val o = draw(64, 64) { r.grade(listOf(a, b.copy(look = Look.LOG)), Footage(), null, 0f, false) }
        for (i in 0 until 4096 step 7) { val one = reference(a.copy(look = Look.LOG), DoubleArray(3) { src[i * 4 + it].toDouble() })
            val two = reference(b.copy(look = Look.LOG), one, Footage(), (i % 64 + .5) / 64, (i / 64 + .5) / 64)
            for (k in 0..2) if (one[k] < .99) assertEquals(two[k], o[i * 4 + k].toDouble(), 1.0 / 1023) }
        // Picking a colour sees the picture before the masks, and leaves the shown picture right.
        t.bind(); r.pick(listOf(b), 0, Footage(), 0); val p = read(64, 64)
        val q = split(reference(b.copy(layers = emptyList(), look = Look.LOG), DoubleArray(3) { src[2000 * 4 + it].toDouble() }))
        assertEquals(q[0], p[2000 * 4 + 2].toDouble(), 1e-3); assertEquals(hue(q), p[2000 * 4].toDouble(), 6e-3)
        t.release()
    }

    /** A close-up must be the same picture, masks included, as that part of the whole, for every way the phone was held. */
    @Test fun closeUpsMatchTheWhole() {
        load(); val g = listOf(Grade(contrast = 1.2f), Grade(exposure = .3f, layers = listOf(Layer(exposure = 1f, cx = .6f, rx = .2f))))
        for (rot in listOf(0, 90, 180, 270)) for (top in listOf(false, true)) for (f in listOf(Footage(), Footage(Log.VLOG))) {
            val whole = draw(64, 64) { r.grade(g, f, null, 0f, top, rot) }
            // The part 16..48 across and 8..40 down, at the same scale.
            val part = draw(32, 32) { r.grade(g, f, null, 0f, top, rot, crop = listOf(.25f, .125f, .5f, .5f)) }
            for (y in 0 until 32) for (x in 0 until 32) { val row = if (top) 63 - (8 + 31 - y) else 8 + y
                for (k in 0..2) assertEquals("$rot $top $x,$y", whole[(row * 64 + 16 + x) * 4 + k], part[(y * 32 + x) * 4 + k], 1.5e-3f) }
        }
    }

    @Test fun rec709LookIsSensible() {
        fun grey(stops: Double) = reference(Grade(), DoubleArray(3) { SLog3.encode(.18 * 2.0.pow(stops)) })[0]
        println((-6..7).joinToString { "$it:%.3f".format(grey(it.toDouble())) })
        // The Rec.709 camera curve on a gamma 2.4 screen, as grading programs put it out, up to middle grey.
        for (st in -7..0) { val x = .18 * 2.0.pow(st); assertEquals("$st stops", if (x < .018) 4.5 * x else 1.099 * x.pow(.45) - .099, grey(st.toDouble()), .02) }
        assertEquals("black is black", 0.0, reference(Grade(), DoubleArray(3) { 95 / 1023.0 })[0], 1e-6); assertEquals(1.0, reference(Grade(), DoubleArray(3) { 1.0 })[0], 1e-6)
        for (s in -6..6) assertTrue(grey(s + 1.0) >= grey(s.toDouble()))
    }

    @Test fun lutsAndLevels() {
        val n = 33
        val txt = StringBuilder("TITLE \"x\"\nLUT_3D_SIZE $n\n")
        for (b in 0 until n) for (g in 0 until n) for (q in 0 until n) txt.append("${1 - q / 32f} ${g / 32f} ${b / 64f}\n")
        val cube = Cube.parse(txt.toString().byteInputStream())
        val src = draw(64, 64) { load(); r.copy(false) }
        val o = draw(64, 64) { load(); r.grade(Grade(look = Look.LUT), Footage(), cube, 0f, toSurface = false) }
        for (i in 0 until 64 * 64) { val s = FloatArray(3) { src[i * 4 + it].coerceIn(0f, 1f) }
            assertEquals(1 - s[0], o[i * 4], 1.5e-3f); assertEquals(s[1], o[i * 4 + 1], 1.5e-3f); assertEquals(s[2] / 2, o[i * 4 + 2], 1.5e-3f) }
        assertThrows(IllegalArgumentException::class.java) { Cube.parse("LUT_3D_SIZE 2\n0 0 0\n".byteInputStream()) }
        // Grey code 420 stays 420 for full- and video-flagged camera files; proxies expand back.
        fun y(full: Boolean, exp: Boolean, code: Double) = YuvToCode(full, false, 10, exp).let { m -> (m.matrix * DoubleArray(3) { (if (it == 0) code else 512.0) / 1023 - m.offset[it] })[1] + m.add }
        assertEquals(420 / 1023.0, y(true, false, 420.0), 1e-9); assertEquals(420 / 1023.0, y(false, false, 420.0), 1e-9)
        assertEquals(420 / 1023.0, y(false, true, 64 + 876 * 420 / 1023.0), 1e-9)
    }

    @Test fun logsMatchPublishedCurves() {
        // Scene light at signals .12 .2 .35 .42 .6 .8 .95, from the colour-science library.
        val want = mapOf(
            Log.SLOG2 to listOf(.010423959, .047917347, .19531032, .32779606, 1.1017179, 3.9359515, 10.070922),
            Log.VLOG to listOf(-.00089285714, .013719644, .085089143, .17413464, 1.008521, 6.8388558, 28.607966),
            Log.CLOG2 to listOf(.0030531398, .018382066, .109779, .22387878, 1.2939755, 8.7802042, 36.759506),
            Log.CLOG3 to listOf(-.0023335956, .037636724, .1901587, .32801924, 1.1395235, 4.1432664, 10.704943),
            Log.FLOG to listOf(.003379853, .017807823, .077886132, .1344832, .48728849, 1.9014966, 5.2088678),
            Log.FLOG2 to listOf(.0033853248, .020233238, .11875782, .23995625, 1.351679, 8.9008014, 36.425246),
            Log.NLOG to listOf(-.00076355809, .023687231, .15964407, .28132495, .96592734, 3.7785235, 10.510065),
            Log.DLOG to listOf(.0044979253, .021176385, .11235052, .22006672, 1.1502416, 6.9733983, 26.814586),
            Log.LOGC3 to listOf(.0050657131, .022557012, .11986426, .23872805, 1.3176076, 8.5406785, 34.567902),
            Log.LOGC4 to listOf(.0096583507, .061534437, .4202089, .92049561, 6.4815837, 55.2769, 275.17034),
            Log.APPLE to listOf(-.0060353967, .0086235893, .052179075, .099395416, .45947685, 2.36395, 7.9978976),
        )
        val at = listOf(.12, .2, .35, .42, .6, .8, .95)
        for ((l, v) in want) v.forEachIndexed { i, x -> assertEquals("${l.label} at ${at[i]}", x, l.decode(at[i]), abs(x) * 2e-3 + 2e-5) }
        // Table 1 of Samsung's white paper.
        for ((x, y) in listOf(0.0 to .125124, .01 to .206562, .18 to .527859, .9 to .7087, 12.0 to 1.0)) assertEquals(y, Log.SAMSUNG.encode(x), 2e-5)
        for (l in Log.entries) { assertEquals(l.label, FLAT, FLAT); for (i in 26..95) assertEquals("${l.label} round trip at $i", i / 100.0, l.encode(l.decode(i / 100.0)), 2e-4) }
    }

    @Test fun ordinaryVideoAndLutsPassThrough() {
        load(); val src = draw(64, 64) { r.copy(false) }
        // Greys of normal video leave the Rec.709 look as they came in.
        for (v in listOf(.1, .4, .7, .95)) for (k in listOf(Look.REC709, Look.FILMIC)) assertEquals(v, reference(Grade(look = k), DoubleArray(3) { v }, Footage(Log.REC709))[1], 3e-3)
        // A do-nothing LUT made for the clip's log must give back the clip's own signal.
        val n = 2; val cube = Cube(n, FloatArray(3), FloatArray(3) { 1f }, FloatArray(24) { val i = it / 3; (if (it % 3 == 0) i % 2 else if (it % 3 == 1) i / 2 % 2 else i / 4).toFloat() })
        for (l in listOf(Log.SAMSUNG, Log.SLOG3, Log.VLOG, Log.APPLE)) {
            val o = draw(64, 64) { r.grade(Grade(look = Look.LUT), Footage(l), cube, 0f, toSurface = false) }
            for (i in 0 until 4096) for (k in 0..2) if (src[i * 4 + k] in .2f.. .9f && (0..2).all { src[i * 4 + it] in .15f.. .95f }) assertEquals("${l.label}", src[i * 4 + k], o[i * 4 + k], 1.2e-3f)
        }
    }
    private var fbo = IntArray(1)
    private fun load() {
        G.glGetIntegerv(G.GL_FRAMEBUFFER_BINDING, fbo); val f = fbo[0]
        val d = Array<java.nio.ByteBuffer>(3) { p -> java.nio.ByteBuffer.allocateDirect(64 * 64 * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> val q = Random(p + 5L); for (i in 0 until 4096) b.putShort(i * 2, (if (p == 0) 200 + q.nextInt(600) else 470 + q.nextInt(80)).toShort()) } }
        r.load(Planes(64, 64, 10, 1, 1, d, IntArray(3) { 128 }, 0), YuvToCode(true, false, 10, false))
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, f)
    }

    @Test fun rotationAndSound() {
        FfmpegSource(File(clips, "rotated.mp4").path).use { s ->
            println(s.info); assertEquals(90, s.info.rotation); assertTrue(s.info.hasAudio)
        }
        var n = 0; var peak = 0
        FfmpegAudio(File(clips, "rotated.mp4").path).use { a -> while (true) { val b = (a.next() ?: break).first; n += b.size; java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { while (it.hasRemaining()) peak = max(peak, abs(it.get().toInt())) } } }
        println("sound: ${n / 4} frames, peak $peak"); assertEquals(48000.0, n / 4.0, 1200.0); assertTrue(peak in 2800..3000)
        // 90 degrees: the stored bottom-left corner lands at the display's top left.
        val d = Array<java.nio.ByteBuffer>(3) { p -> java.nio.ByteBuffer.allocateDirect(8) .order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> for (i in 0..3) b.putShort(i * 2, (if (p == 0) 200 + 100 * i else 512).toShort()) } }
        r.load(Planes(2, 2, 10, 1, 1, d, IntArray(3) { 4 }, 0), YuvToCode(true, false, 10, false))
        val o = draw(2, 2) { r.grade(Grade(look = Look.LOG), Footage(), null, 0f, toSurface = false, rotation = 90) }
        assertEquals(listOf(400, 200, 500, 300), (0..3).map { (o[it * 4] * 1023).roundToInt() })
        val s = draw(2, 2) { r.grade(Grade(look = Look.LOG), Footage(), null, 0f, toSurface = true) }
        assertEquals("surfaces are bottom-up", listOf(400, 500, 200, 300), (0..3).map { (s[it * 4] * 1023).roundToInt() })
    }

    @Test fun seeksAndCutsExactly() {
        // counter.mp4: 25 fps, luma of frame n is 100 + n, 1 kHz tone from 0.5 s on; H.265 with B-frames and a long GOP.
        FfmpegSource(File(clips, "counter.mp4").path).use { s ->
            for (n in listOf(0, 37, 12, 49, 48, 1)) { s.seek(n * 40_000L); val f = s.next()!!
                assertEquals("frame at $n", 100 + n, f.data[0].order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(100 * f.strides[0] + 200).toInt() / 4) }
        }
        fun item(id: String, start: Long, a: Long, b: Long, v: Float, sound: Boolean = true) = Playable(id, start, a, b, 25.0, v, "f", { error("") }, if (sound) ({ FfmpegAudio(File(clips, "counter.mp4").path) }) else null)
        val items = listOf(item("a", 0, 400_000, 600_000, 1f), item("b", 200_000, 0, 100_000, 1f, false), item("c", 300_000, 700_000, 1_000_000, .5f))
        fun pcm(from: Long): ShortArray { val o = java.io.ByteArrayOutputStream(); timelineSound(items, from) { o.write(it); true }
            return ShortArray(o.size() / 4).also { a -> val b = java.nio.ByteBuffer.wrap(o.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN); for (i in a.indices) a[i] = b.getShort(i * 4) } }
        val x = pcm(0)
        assertEquals(28_800, x.size)
        fun peak(a: Int, b: Int) = (a until b).maxOf { abs(x[it].toInt()) }
        assertEquals("silent before the tone starts at 0.5 s", 0, peak(0, 4700)); val full = peak(5100, 9000); assertTrue("$full", full > 3000)
        assertEquals(0, peak(9600, 14400)); assertEquals(full / 2.0, peak(15000, 28000).toDouble(), 60.0)
        val y = pcm(350_000); assertEquals(28_800 - 16_800, y.size)
        for (i in 300 until 11_000) assertEquals(x[16_800 + i].toInt(), y[i].toInt())
    }

    @Test fun readsThroughDescriptor() {
        // Same route the app uses for files picked on the phone.
        val raf = java.io.RandomAccessFile(File(clips, "hevc422.mp4"), "r")
        val fd = java.io.FileDescriptor::class.java.getDeclaredField("fd").also { it.isAccessible = true }.getInt(raf.fd)
        FfmpegSource("", fd).use { assertNotNull(it.next()) }
    }

    private fun flat(e: Renderer, w: Int, h: Int, v: Int) {
        fun plane(n: Int, x: Int) = java.nio.ByteBuffer.allocateDirect(n * 2).order(java.nio.ByteOrder.nativeOrder()).also { b -> for (i in 0 until n) b.putShort(i * 2, x.toShort()) }
        e.load(Planes(w, h, 10, 1, 1, arrayOf(plane(w * h, v), plane(w * h, 512), plane(w * h, 512)), intArrayOf(w * 2, w * 2, w * 2), 0), YuvToCode(true, false, 10, false))
    }
    private val asIs = listOf(Grade(look = Look.LOG))
    private fun pic(e: Renderer, w: Int, h: Int, fill: Boolean = false, o: Float = 1f, b: app.frame.Blend = app.frame.Blend.NORMAL, g: List<Grade> = asIs) = Picture(e, g, Footage(), null, 0, w, h, fill, o, b)

    @Test fun stacksTracks() {
        val a = Renderer(r); val b = Renderer(r); val m = Compositor(); flat(a, 64, 36, 700); flat(b, 36, 64, 300)
        val va = 700 / 1023f; val vb = 300 / 1023f; val all = Box(0f, 0f, 128f, 72f)
        fun at(o: FloatArray, x: Int, y: Int) = o[(y * 128 + x) * 4]
        // An upright clip over a wide one: the wide one shows at its sides. Filled, it covers everything.
        for (up in listOf(false, true)) { val o = draw(128, 72) { m.draw(listOf(pic(a, 64, 36), pic(b, 36, 64)), 64 to 36, all, 0f, up) }; assertEquals(va, at(o, 5, 36), .001f); assertEquals(vb, at(o, 64, 36), .001f); assertEquals(va, at(o, 122, 3), .001f) }
        draw(128, 72) { m.draw(listOf(pic(a, 64, 36), pic(b, 36, 64, fill = true)), 64 to 36, all, 0f, false) }.let { for (x in listOf(0, 64, 127)) assertEquals(vb, at(it, x, 70), .001f) }
        // Alone it gets black bars, and nothing at all is black.
        draw(128, 72) { m.draw(listOf(pic(b, 36, 64)), 64 to 36, all, 0f, false) }.let { assertEquals(0f, at(it, 5, 36), 0f); assertEquals(vb, at(it, 64, 36), .001f) }
        draw(128, 72) { m.draw(emptyList(), 64 to 36, all, 0f, true) }.let { assertEquals(0f, it.filterIndexed { i, _ -> i % 4 < 3 }.max(), 0f) }
        flat(b, 64, 36, 300)
        val want = mapOf("NORMAL" to vb, "MULTIPLY" to va * vb, "SCREEN" to va + vb - va * vb, "OVERLAY" to 1 - 2 * (1 - va) * (1 - vb), "SOFT" to va - (1 - 2 * vb) * va * (1 - va), "ADD" to min(1f, va + vb), "DARKEN" to vb, "LIGHTEN" to va, "DIFFERENCE" to va - vb)
        for (x in app.frame.Blend.entries) for (o in listOf(1f, .25f)) { val c = draw(128, 72) { m.draw(listOf(pic(a, 64, 36), pic(b, 64, 36, o = o, b = x)), 64 to 36, all, 0f, true) }; assertEquals("$x $o", va + (want.getValue(x.name) - va) * o, at(c, 60, 30), .0015f) }
        // The scopes' small picture is the same frame.
        val s = draw(32, 18) { val p = listOf(pic(a, 64, 36), pic(b, 64, 36, o = .5f)); m.draw(p, 64 to 36, Box(0f, 0f, 32f, 18f), 0f, false); m.again(p, false) }; assertEquals((va + vb) / 2, s[0], .001f)
    }

    /** One plain clip takes the same path as in 0.4, to the last bit, and a stack of it with nothing on top differs by less than a code. */
    @Test fun oneTrackLooksAsBefore() {
        val m = Compositor(); FfmpegSource(File(clips, "hevc422.mp4").path).use { s -> r.load(s.next()!!, std(s.info)) }
        val g = listOf(Grade(exposure = .4f, contrast = 1.2f, saturation = 1.3f))
        val old = draw(1920, 1080) { r.grade(g, Footage(), null, 0f, true) }; val new = draw(1920, 1080) { m.draw(listOf(pic(r, 1920, 1080, g = g)), 3840 to 2160, Box(0f, 0f, 1920f, 1080f), 0f, true) }
        assertArrayEquals(old, new, 0f)
        val e = Renderer(r); flat(e, 64, 36, 0); val stack = draw(1920, 1080) { m.draw(listOf(pic(r, 1920, 1080, g = g), pic(e, 64, 36, o = 0f)), 3840 to 2160, Box(0f, 0f, 1920f, 1080f), 0f, true) }
        assertEquals(0f, old.indices.maxOf { abs(old[it] - stack[it]) }, 1f / 1023)
        // Zoomed in, a stack shows the same detail as the matching part of the whole.
        val z = draw(480, 270) { m.draw(listOf(pic(r, 1920, 1080, g = g), pic(e, 64, 36, o = 0f)), 3840 to 2160, Box(-960f, -270f, 1920f, 1080f), 0f, true) }
        var worst = 0f; for (y in 2 until 268) for (x in 2 until 478) for (c in 0..2) worst = max(worst, abs(z[(y * 480 + x) * 4 + c] - old[((1080 - 270 - 270 + y) * 1920 + 960 + x) * 4 + c])); assertEquals(0f, worst, 1.5f / 1023)
    }

    @Test fun mixesTracks() {
        fun item(id: String, start: Long, a: Long, b: Long, v: Float) = Playable(id, start, a, b, 25.0, v, "f", { error("") }, { FfmpegAudio(File(clips, "counter.mp4").path) })
        fun pcm(l: List<Playable>, end: Long, from: Long = 0): ShortArray { val o = java.io.ByteArrayOutputStream(); timelineSound(l, from, end) { o.write(it); true }
            return ShortArray(o.size() / 4).also { a -> val b = java.nio.ByteBuffer.wrap(o.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN); for (i in a.indices) a[i] = b.getShort(i * 4) } }
        val one = pcm(listOf(item("a", 0, 500_000, 1_500_000, 1f)), 2_000_000); assertEquals("silence fills the end", 96_000, one.size); assertEquals(0, one.drop(48_000).maxOf { abs(it.toInt()) })
        // The same sound twice is twice as loud, and a cut that changes nothing is not heard at all.
        val two = pcm(listOf(item("a", 0, 500_000, 1_500_000, 1f), item("b", 0, 500_000, 1_500_000, 1f)), 1_000_000); for (i in 300 until 47_000) assertEquals(one[i] * 2.0, two[i].toDouble(), 1.0)
        val cut = pcm(listOf(item("a", 0, 500_000, 900_000, 1f), item("b", 400_000, 900_000, 1_500_000, 1f)), 1_000_000); for (i in 0 until 48_000) assertEquals("at $i", one[i].toDouble(), cut[i].toDouble(), 1.0)
        // A second track that comes and goes leaves the first alone.
        val over = pcm(listOf(item("a", 0, 500_000, 1_500_000, 1f), item("b", 300_000, 500_000, 700_000, .5f)), 1_000_000); assertEquals(one[10_000], over[10_000]); assertEquals(one[30_000], over[30_000])
        val late = pcm(listOf(item("a", 0, 500_000, 1_500_000, 1f), item("b", 300_000, 500_000, 700_000, .5f)), 1_000_000, 200_000); for (i in 600 until 38_000) assertEquals(over[9_600 + i].toDouble(), late[i].toDouble(), 1.0)
        val loud = pcm(List(9) { item("$it", 0, 500_000, 900_000, 2f) }, 400_000); assertEquals("too loud stops at the limit instead of wrapping", 32767, loud.maxOf { it.toInt() })
    }

    @Test fun showsWhatIsOnTop() {
        fun p(id: String, a: Long, b: Long, lane: Int, covers: Boolean = true) = Playable(id, a, 0, b - a, 25.0, 1f, id, { error("") }, null, 0, lane, covers)
        val l = listOf(p("main", 0, 100, 0), p("broll", 20, 40, 1), p("title", 30, 60, 2, false))
        fun at(t: Long) = Player.inView(l, t, 100).map { it.id }
        assertEquals(listOf("main"), at(0)); assertEquals(listOf("broll"), at(20)); assertEquals(listOf("broll", "title"), at(30)); assertEquals(listOf("main", "title"), at(40)); assertEquals(listOf("main"), at(100)); assertEquals(listOf(30L, 40L), Player.turns(l, 20, 50))
    }

    /** Frame n of this clip has luma 100 + n, so every picture tells which one it is. */
    @Test fun scrubbingShowsANewFrameEachStep() {
        val seen = ArrayList<Pair<Int, Int>>(); FfmpegSource(File(clips, "counter.mp4").path).use { s -> s.spread(STRIP) { k, f -> seen += k to (f.data[0].order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(0) / 4 - 100) } }
        assertEquals("40 different frames out of 50", STRIP, seen.map { it.second }.distinct().size); assertEquals((0 until STRIP).toList(), seen.map { it.first })
        for ((k, n) in seen) assertEquals("step $k", k * 50.0 / STRIP, n.toDouble(), 1.0)
    }

    /** Playing a 4K camera file without a proxy loads it at half its size. */
    @Test fun loadsSmaller() {
        FfmpegSource(File(clips, "hevc422.mp4").path).use { src ->
            val f = src.next()!!; r.load(f, std(src.info)); val g = listOf(Grade(look = Look.LOG)); val w = f.width; val h = f.height
            val full = draw(w, h) { r.grade(g, Footage(), null, 0f, false) }; val e = Renderer(r); e.load(f, std(src.info), 2)
            val half = draw(w / 2, h / 2) { e.grade(g, Footage(), null, 0f, false) }
            var worst = 0f
            for (y in 0 until h / 2 step 3) for (x in 0 until w / 2 step 3) for (c in 0..2) { fun a(dx: Int, dy: Int) = full[((y * 2 + dy) * w + x * 2 + dx) * 4 + c]
                val l = listOf(a(0, 0), a(1, 0), a(0, 1), a(1, 1)); if (l.all { it in .02f.. .98f }) worst = max(worst, abs(half[(y * (w / 2) + x) * 4 + c] - l.average().toFloat())) }
            assertEquals(0f, worst, 2f / 1023)
        }
    }

    private fun yuv(y: Int, u: Int, v: Int, full: Boolean, matrix: YuvToCode) {
        fun plane(n: Int, x: Int) = java.nio.ByteBuffer.allocateDirect(n * 2).order(java.nio.ByteOrder.nativeOrder()).also { b -> for (i in 0 until n) b.putShort(i * 2, x.toShort()) }
        r.load(Planes(16, 16, 10, 2, 1, arrayOf(plane(256, y), plane(128, u), plane(128, v)), intArrayOf(32, 16, 16), 0), matrix)
    }

    /** A grey in the file has to be the same grey on the screen, whatever the file, the recording type or the look. */
    @Test fun greyStaysNeutral() {
        var worst = 0f
        for (l in Log.choices) for (look in listOf(Look.REC709, Look.FILMIC)) for (full in listOf(true, false)) for (bt2020 in listOf(true, false)) for (y in 100..900 step 160) {
            yuv(y, 512, 512, full, YuvToCode(full, bt2020, 10, false)); val o = draw(8, 8) { r.grade(Grade(look = look), Footage(l, videoRange = !full), null, 0f, false) }
            worst = max(worst, maxOf(abs(o[0] - o[1]), abs(o[2] - o[1])))
        }
        println("neutral greys differ by at most ${worst * 1023} of 1023"); assertEquals(0f, worst, .5f / 1023)
        // The proxy's own round trip through 10-bit video.
        for (c in 100..900 step 50) { val y = Math.round(64 + 876.0 * c / 1023).toInt(); yuv(y, 512, 512, false, PROXY_YUV); val o = draw(8, 8) { r.grade(Grade(look = Look.LOG), Footage(), null, 0f, false) }; for (k in 0..2) assertEquals(c / 1023f, o[k], 1f / 1023) }
    }

    @Test fun picksWhite() {
        for ((t, i) in listOf(25.0 to .01, -90.0 to -.02, 0.0 to 0.0, 50.0 to .0)) {
            // A white wall under a light that this correction would undo.
            val g = Gamut.S_GAMUT3_CINE.toXyz; val lit = (g.inverse() * whiteBalance(t, i) * g).inverse() * DoubleArray(3) { .4 }
            val (a, b) = neutralize(lit)!!; assertEquals(t, a, .05); assertEquals(i, b, 1e-4)
            val o = reference(Grade(temp = a.toFloat(), tint = b.toFloat()), DoubleArray(3) { SLog3.encode(lit[it]) }); assertEquals(o[1], o[0], 2e-3); assertEquals(o[1], o[2], 2e-3)
        }
        assertNull(neutralize(DoubleArray(3)))
        // The picker hands over what the file has there.
        yuv(500, 480, 560, true, YuvToCode(true, false, 10, false)); val o = draw(8, 8) { r.pick(listOf(Grade(exposure = 1f)), 0, Footage(), 0, plain = true) }
        assertEquals(500 / 1023f + 1.5748f * 48 / 1023, o[0], .0006f); assertEquals(500 / 1023f - 1.8556f * 32 / 1023, o[2], .0006f)
    }
}
