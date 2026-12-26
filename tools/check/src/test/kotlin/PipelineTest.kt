import app.frame.Posed
import app.frame.Segment
import app.frame.Speed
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

    /** Nodes one after another and then an output, the way most of these tests need them. */
    private fun Renderer.grade(l: List<Grade>, ft: Footage, cube: Cube?, dither: Float, toSurface: Boolean, rotation: Int = 0, matte: Int = -1, crop: List<Float> = Renderer.WHOLE, look: Look = Look.SCREEN) =
        grade(Recipe(serial(*l.toTypedArray()), ft, Output(look), cube), dither, toSurface, rotation, if (matte < 0) null else "${l.size}" to matte, crop)
    private fun Renderer.grade(g: Grade, ft: Footage, cube: Cube?, dither: Float, toSurface: Boolean, rotation: Int = 0, look: Look = Look.SCREEN) = grade(listOf(g), ft, cube, dither, toSurface, rotation, look = look)

    private fun smooth(a: Double, b: Double, x: Double) = ((x - a) / (b - a)).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

    /** Independent double-precision version of the grading shader. */
    private fun split(c: DoubleArray): DoubleArray { val y = .2126 * c[0] + .7152 * c[1] + .0722 * c[2]; return doubleArrayOf(y, (c[2] - y) / 1.8556, (c[0] - y) / 1.5748) }
    private fun join(s: DoubleArray): DoubleArray { val b = s[0] + s[1] * 1.8556; val r = s[0] + s[2] * 1.5748; return doubleArrayOf(r, (s[0] - .2126 * r - .0722 * b) / .7152, b) }
    private fun hue(s: DoubleArray) = ((atan2(s[2], s[1]) / 2 / PI) + 1) % 1.0
    private fun turn(x: Double, y: Double, a: Double) = (a * 2 * PI).let { doubleArrayOf(cos(it) * x - sin(it) * y, sin(it) * x + cos(it) * y) }

    private fun reference(g: Grade, code: DoubleArray, ft: Footage = Footage(), px: Double = .5, py: Double = .5, look: Look = Look.SCREEN): DoubleArray {
        val ft = Recipe(footage = ft, out = Output(look)).seen; val p = GradeParams(g); val b = 95 / 1023.0; val w = doubleArrayOf(.2126, .7152, .0722)
        var c = (p.lin * ft.log.gamut.to(Gamut.S_GAMUT3_CINE) * DoubleArray(3) { (if (ft.expanded) (code[it] * 1023 - 64) / 876 else code[it]).coerceIn(-.1, 1.1) }.let { v -> if (ft.log == Log.REC709_SCREEN) Gamut.S_GAMUT3_CINE.to(Gamut.REC709) * Display.scene(v) else DoubleArray(3) { ft.log.decode(v[it]) } }).map { SLog3.encode(it) }.toDoubleArray()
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
        if (look == Look.SCREEN) c = Display.screen(DoubleArray(3) { SLog3.decode(min(c[it], 1.1)) })
        if (look == Look.REC709) {
            val l = Gamut.S_GAMUT3_CINE.to(Gamut.REC709) * DoubleArray(3) { SLog3.decode(min(c[it], 1.1)) }
            val pk = max(l.max(), 1e-6)
            c = l.map { val d = (pk - it) / pk; val o = max(d - .95, 0.0); Display.encode(pk - pk * (min(d, .95) + o / (1 + o / .05))) }.toDoubleArray()
        }
        if (look == Look.FILMIC) {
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
            val o = draw(w, h) { r.grade(Grade(), Footage(), null, 0f, toSurface = false, look = Look.LOG) }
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
                List(n % 5) { i -> Layer(i % 2 == 0, rnd.nextFloat(), .1f, .05f, .7f, .2f, .7f, .5f, Shape.entries[(n + i) % 4], .5f + f(.3f), .5f + f(.3f), .3f, .2f, f(.2f), .3f, i == 1, f(1f), 1 + f(.3f), 1 + f(.5f), f(.1f), Wheel(f(.5f), f(.5f), f(.2f))) })
            val look = if (n % 4 == 0 && n > 0) Look.LOG else if (n % 4 == 1) Look.FILMIC else if (n % 4 == 2) Look.REC709 else Look.SCREEN
            val ft = Footage(Log.entries[n % Log.entries.size], if (n % 5 == 0) Levels.EXPAND else Levels.AUTO, n % 2 == 0)
            val o = draw(w, h) { r.grade(g, ft, null, 0f, toSurface = false, look = look) }
            var e = 0.0; var where = 0
            for (i in 0 until w * h) { val q = reference(g, DoubleArray(3) { src[i * 4 + it].toDouble() }, ft, (i % w + .5) / w, (i / w + .5) / h, look); for (k in 0..2) { // Close to black the display curve is so steep that only the linear difference is meaningful.
                val v = o[i * 4 + k].toDouble(); val x = if (look != Look.LOG && abs(q[k].pow(2.4) - v.pow(2.4)) < 1e-4) 0.0 else abs(q[k] - v); if (x > e) { e = x; where = i } } }
            assertTrue("grade $n off by ${e * 1023} codes, $ft at ${src.slice(where * 4..where * 4 + 2)} $g", e < 1.5 / 1023)
        }
    }

    /** Pictures drawn by version 0.2's single shader, kept in a file, must come out of the chain of passes the same. */
    @Test fun matchesVersion02() {
        val j = org.json.JSONObject(javaClass.getResource("/v0.2-grades.json")!!.readText()); val w = j.getInt("w"); val h = j.getInt("h")
        val d = Array<java.nio.ByteBuffer>(3) { p -> java.nio.ByteBuffer.allocateDirect(w * h * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> val a = j.getJSONArray("yuv").getJSONArray(p); for (i in 0 until w * h) b.putShort(i * 2, a.getInt(i).toShort()) } }
        r.load(Planes(w, h, 10, 1, 1, d, IntArray(3) { w * 2 }, 0), YuvToCode(true, false, 10, false))
        val all = j.getJSONArray("grades"); var most = 0.0
        for (n in 0 until all.length()) { val o = all.getJSONObject(n); val g = Grade.fromJson(o.getJSONObject("grade")); val look = Output.fromJson(o.getJSONObject("grade")).look.let { if (it == Look.REC709) Look.FILMIC else it }; val a = o.getJSONArray("rgb")
            val x = draw(w, h) { r.grade(g, Footage(Log.valueOf(o.getString("log")), Levels.valueOf(o.getString("levels")), o.getBoolean("videoRange")), null, 0f, toSurface = false, look = look) }
            for (i in 0 until w * h * 3) { val v = x[i / 3 * 4 + i % 3].toDouble(); val q = a.getInt(i) / 65535.0
                // Next to black the display curve is so steep that only the difference in light means anything.
                val e = if (look != Look.LOG && abs(q.pow(2.4) - v.pow(2.4)) < 1e-4) 0.0 else abs(q - v)
                most = max(most, e); assertTrue("grade $n is ${e * 1023} codes off", e <= 1.0 / 1023) } }
        println("largest difference from version 0.2: ${"%.2f".format(most * 1023)} codes")
    }

    @Test fun passesRunOnlyWhenNeeded() {
        load(); val a = Grade(exposure = .5f); val b = Grade(contrast = 1.2f, layers = listOf(Layer(exposure = 1f)))
        val t = Target(64, 64, G.GL_RGBA32F); t.bind()
        fun passes(f: () -> Unit) = r.drawn.let { f(); r.drawn - it }
        val f = Footage(Log.VLOG)
        assertEquals("input, two nodes, look", 4, passes { r.grade(listOf(a, b), f, null, 0f, false) })
        assertEquals("only the look", 1, passes { r.grade(listOf(a, b), f, null, 0f, false, look = Look.LOG) })
        assertEquals("second node and look", 2, passes { r.grade(listOf(a, b.copy(contrast = 1.1f)), f, null, 0f, false) })
        assertEquals("first node onwards", 3, passes { r.grade(listOf(a.copy(tint = .01f), b.copy(contrast = 1.1f)), f, null, 0f, false) })
        assertEquals("nothing to do but the look", 1, passes { r.grade(Grade(), Footage(), null, 0f, false) })
        val x = read(64, 64)
        load(); t.bind(); r.grade(listOf(a, b), f, null, 0f, false); val y = read(64, 64)
        assertFalse(x.contentEquals(y))
        // A graded chain equals its nodes run by hand, one after the other.
        val src = draw(64, 64) { r.copy(false) }; val o = draw(64, 64) { r.grade(listOf(a, b), Footage(), null, 0f, false, look = Look.LOG) }
        for (i in 0 until 4096 step 7) { val one = reference(a, DoubleArray(3) { src[i * 4 + it].toDouble() }, look = Look.LOG)
            val two = reference(b, one, Footage(), (i % 64 + .5) / 64, (i / 64 + .5) / 64, Look.LOG)
            for (k in 0..2) if (one[k] < .99) assertEquals(two[k], o[i * 4 + k].toDouble(), 1.0 / 1023) }
        // Picking a colour sees the picture before the masks, and leaves the shown picture right.
        t.bind(); r.pick(Recipe(serial(b)), "1", 0); val p = read(64, 64)
        val q = split(reference(b.copy(layers = emptyList()), DoubleArray(3) { src[2000 * 4 + it].toDouble() }, look = Look.LOG))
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
        val o = draw(64, 64) { load(); r.grade(Grade(), Footage(), cube, 0f, toSurface = false, look = Look.LUT) }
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

    /** A clip is what its file says it is. Ten bits alone do not make it a log. */
    @Test fun findsHowAClipWasRecorded() {
        fun find(n: String, xml: String = "") = FfmpegSource("/tmp/clips/tags-$n.mp4").use { it.findLog(xml) }
        fun sony(g: String, c: String) = """<Item name="CaptureGammaEquation" value="$g"/><Item name="CaptureColorPrimaries" value="$c"/>"""
        for ((n, l) in listOf("plain" to Log.REC709, "sdr" to Log.REC709, "old" to Log.REC709, "pq" to Log.PQ, "phone-pq" to Log.PQ, "phone-hlg" to Log.HLG, "phone-log" to Log.SAMSUNG,
            "phone-sdr" to Log.REC709, "iphone-log" to Log.APPLE, "sony" to Log.SLOG3_CINE)) assertEquals(n, l, find(n))
        // Sony's own description comes before everything else.
        assertEquals(Log.SLOG3_CINE, find("sony", sony("s-log3-cine", "s-gamut3-cine"))); assertEquals(Log.SLOG3_CINE, find("sdr", sony("s-log3-cine", "s-gamut3-cine")))
        assertEquals(Log.SLOG3, find("sony", sony("s-log3", "s-gamut3"))); assertEquals(Log.SLOG2, find("sony", sony("s-log2", "s-gamut")))
        assertEquals(Log.REC709, find("sony", sony("rec709", "rec709"))); assertEquals(Log.REC709, find("sony", sony("s-cinetone", "rec709"))); assertEquals(Log.HLG, find("sony", sony("rec2100-hlg", "rec2020")))
    }

    /** White on paper is 203 nits in both kinds of HDR, at 58% of one signal and 75% of the other. */
    @Test fun bothKindsOfHdrLookAlike() {
        assertEquals(1.0, Log.PQ.decode(.5807), .01)
        for ((pq, hlg) in listOf(.5807 to .75, .7518 to 1.0)) assertEquals(Log.HLG.decode(hlg), Log.PQ.decode(pq), Log.HLG.decode(hlg) * .02)
        assertEquals(0.0, Log.PQ.decode(0.0), 1e-9)
    }

    private fun shot(x: Recipe, w: Int = 64, matte: Pair<String, Int>? = null) = draw(w, w) { r.grade(x, 0f, false, 0, matte) }
    private fun codes(n: List<Node>, f: Footage = Footage()) = shot(Recipe(n, f, Output(Look.LOG)))
    private fun far(a: FloatArray, b: FloatArray) = a.indices.filter { it % 4 != 3 }.maxOf { abs(a[it] - b[it]) } * 1023

    @Test fun graphsAddUpAndLayer() {
        load(); val src = draw(64, 64) { r.copy(false) }
        val a = Grade(offset = Wheel(master = .1f)); val b = Grade(saturation = .3f, layers = listOf(Layer(cx = .3f, exposure = 1f)))
        val one = codes(serial(a)); val two = codes(serial(b))
        fun mix(t: Tool, f: (Node) -> Node = { it }) = listOf(Node("1", a), Node("2", b).let(f), Node("3", inputs = listOf("1", "2"), tool = t))
        val sum = codes(mix(Tool.PARALLEL)); for (i in sum.indices) if (i % 4 != 3 && sum[i] in .01f.. .99f && one[i] < .99f && two[i] in .001f.. .99f) assertEquals(one[i] + two[i] - src[i], sum[i], 1f / 1023)
        assertEquals("a branch that is off adds nothing", 0f, far(one, codes(mix(Tool.PARALLEL) { it.copy(on = false) })), .1f)
        // Without a mask the upper layer hides the lower one. With one it shows where the mask is.
        assertEquals(0f, far(two, codes(mix(Tool.LAYER))), .1f); assertEquals(0f, far(one, codes(mix(Tool.LAYER) { it.copy(on = false) })), .1f); assertEquals(0f, far(one, codes(mix(Tool.LAYER) { it.copy(grade = Grade()) })), .1f)
        val l = codes(mix(Tool.LAYER) { it.copy(limit = true) }); fun at(p: FloatArray, x: Int, y: Int) = p[(y * 64 + x) * 4 + 1]
        assertEquals(at(two, 19, 32), at(l, 19, 32), 1e-3f); assertEquals(at(one, 60, 4), at(l, 60, 4), 1e-3f)
    }

    @Test fun masksLimitWholeNodesAndTheirOutside() {
        load(); val src = draw(64, 64) { r.copy(false) }; val up = Grade(offset = Wheel(master = .2f), layers = listOf(Layer(rx = .2f, ry = .2f, feather = .05f)))
        fun at(p: FloatArray, x: Int, y: Int) = p[(y * 64 + x) * 4 + 1]
        val inside = codes(listOf(Node("1", up, limit = true))); assertEquals(at(src, 2, 2), at(inside, 2, 2), 1e-4f); assertTrue(at(inside, 32, 32) > at(src, 32, 32) + .03f)
        val out = codes(listOf(Node("1", up.copy(offset = Wheel())), Node("2", up.copy(layers = emptyList()), listOf("1"), outside = "1"))); assertEquals(at(src, 32, 32), at(out, 32, 32), 1e-4f); assertTrue(at(out, 2, 2) > at(src, 2, 2) + .03f)
        assertEquals("an outside node still has its area when the other node is off", 0f, far(out, codes(listOf(Node("1", up.copy(offset = Wheel()), on = false), Node("2", up.copy(layers = emptyList()), listOf("1"), outside = "1")))), .1f)
        val half = codes(listOf(Node("1", Grade(offset = Wheel(master = .2f)), strength = .5f))); val full = codes(serial(Grade(offset = Wheel(master = .2f)))); for (i in half.indices) if (i % 4 != 3 && full[i] < .99f && src[i] > .01f) assertEquals((src[i] + full[i]) / 2, half[i], 1e-3f)
        // The mask can be shown for any node, also under others.
        val m = shot(Recipe(listOf(Node("1", up), Node("2", Grade(exposure = .1f), listOf("1")))), matte = "1" to 0); assertTrue(at(m, 32, 32) > at(m, 2, 2) * 1.5f)
    }

    /** A color space node to the screen, with no output after it, is the automatic output, and it can be switched off. */
    @Test fun spaceNodeTakesThePlaceOfTheOutput() {
        load(); val g = Grade(exposure = .5f, saturation = 1.2f)
        for (f in listOf(Footage(), Footage(Log.SAMSUNG), Footage(Log.REC709))) {
            val auto = shot(Recipe(serial(g), f)); val end = Node("2", inputs = listOf("1"), tool = Tool.SPACE)
            assertEquals("${f.log}", 0f, far(auto, codes(listOf(Node("1", g), end), f)), .2f)
            // With the output left on as well, the picture is not converted twice.
            for (o in listOf(Output(), Output(Look.REC709), Output(Look.FILMIC), Output(on = false))) assertArrayEquals("${f.log} is converted once, with $o", shot(Recipe(listOf(Node("1", g), end), f, Output(Look.LOG))), shot(Recipe(listOf(Node("1", g), end), f, o)), 0f)
            if (f.log != Log.REC709) assertArrayEquals("${f.log} with all off is log", shot(Recipe(serial(g), f, Output(Look.LOG))), shot(Recipe(listOf(Node("1", g), end.copy(on = false)), f, Output(on = false))), 0f)
            if (f.log == Log.SLOG3_CINE) assertEquals(0f, far(codes(serial(g), f), codes(listOf(Node("1", g), end.copy(on = false)), f)), .1f)
        }
        // There and back again, through every space.
        val src = codes(emptyList()); for (l in Log.spaces - Log.REC709_SCREEN - Log.SLOG3_CINE) { val o = codes(listOf(Node("1", tool = Tool.SPACE, to = l), Node("2", inputs = listOf("1"), tool = Tool.SPACE, from = l, to = Log.SLOG3_CINE)))
            var e = 0f; for (i in src.indices) if ((0..2).all { src[i - i % 4 + it] in .2f..(if (l == Log.HLG) .6f else .8f) } && i % 4 != 3) // HLG ends 4 stops over grey
                e = max(e, abs(src[i] - o[i]) * 1023); assertTrue("$l is $e codes off", e < 1.5f) }
    }

    @Test fun workingSpaceChangesWhereNodesWork() {
        load(); val f = Footage(Log.VLOG); val plain = shot(Recipe(footage = f))
        for (w in listOf(Log.LOGC3, Log.VLOG, null)) { val x = shot(Recipe(footage = f, working = w)); var e = 0f; for (i in x.indices) if (i % 4 != 3 && plain[i] in .05f.. .95f) e = max(e, abs(x[i] - plain[i]) * 1023); assertTrue("$w is $e codes off", e < 2.5f) }
        // One stop of light is one stop in any space.
        val a = shot(Recipe(serial(Grade(exposure = 1f)), f)); val b = shot(Recipe(serial(Grade(exposure = 1f)), f, working = Log.VLOG)); var e = 0f; for (i in a.indices) if (i % 4 != 3 && a[i] in .1f.. .9f && plain[i] > .1f) e = max(e, abs(a[i] - b[i]) * 1023); assertTrue("exposure differs by $e", e < 3f)
    }

    @Test fun largeGraphsStayCheap() {
        load(); val l = serial(*Array(20) { Grade(exposure = .01f * (it + 1)) }); val t = Target(64, 64, G.GL_RGBA32F); t.bind(); val e = Renderer(r)
        val y = java.nio.ByteBuffer.allocateDirect(64 * 64 * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN); val p = Planes(64, 64, 10, 1, 1, arrayOf<java.nio.ByteBuffer>(y, y, y), IntArray(3) { 128 }, 0)
        fun passes(f: () -> Unit) = e.drawn.let { f(); e.drawn - it }
        fun go(x: List<Node>) = passes { t.bind(); e.grade(Recipe(x), 0f, false) }
        e.load(p, PROXY_YUV); assertEquals(21, go(l)); assertEquals("nothing changed", 1, go(l))
        fun turn(k: Int, v: Float) = l.change("$k") { it.copy(grade = Grade(exposure = v)) }
        // The first move finds out where the hand is. From then on only what follows it is drawn.
        go(turn(15, .1f)); assertEquals(7, go(turn(15, .2f))); assertEquals(7, go(turn(15, .3f)))
        val f = Renderer::class.java.getDeclaredField("chains").apply { isAccessible = true }.get(e) as List<*>
        val held = f[0]!!.let { c -> (c.javaClass.getDeclaredField("steps").apply { isAccessible = true }.get(c) as Map<*, *>).values.count { it!!.javaClass.getDeclaredField("picture").apply { isAccessible = true }.get(it) != null } +
            (c.javaClass.getDeclaredField("spare").apply { isAccessible = true }.get(c) as List<*>).size }
        assertTrue("$held pictures in memory", held <= 7); assertEquals(0, G.glGetError()); e.release(); assertEquals(0, G.glGetError()); t.release()
        // Letting go of pictures early must not change the result.
        load(); val a = Node("1", Grade(exposure = .3f)); val g = listOf(a, Node("2", Grade(contrast = 1.2f, layers = listOf(Layer())), listOf("1")), Node("3", Grade(temp = 9f), listOf("1")), Node("4", inputs = listOf("2", "3"), tool = Tool.PARALLEL), Node("5", Grade(tint = .01f), listOf("4"), outside = "2"))
        val keep = codes(g); r.keep = 0; load(); val none = codes(g); r.keep = 3; assertEquals(0f, far(keep, none), 0f)
    }

    /** A still in front of the line and the live picture behind it, also in a close-up. */
    @Test fun wipesAStillOverThePicture() {
        val m = Compositor(); val t = newTexture(G.GL_TEXTURE_2D, G.GL_NEAREST); val px = java.nio.ByteBuffer.allocateDirect(8 * 4 * 4)
        for (y in 0 until 4) for (x in 0 until 8) px.put((x * 30).toByte()).put((y * 60).toByte()).put(-1).put(-1); px.position(0)
        G.glPixelStorei(G.GL_UNPACK_ALIGNMENT, 4); G.glTexStorage2D(G.GL_TEXTURE_2D, 1, G.GL_RGBA8, 8, 4); G.glTexSubImage2D(G.GL_TEXTURE_2D, 0, 0, 0, 8, 4, G.GL_RGBA, G.GL_UNSIGNED_BYTE, px)
        fun at(o: FloatArray, w: Int, h: Int, x: Int, y: Int) = o.copyOfRange(((h - 1 - y) * w + x) * 4, ((h - 1 - y) * w + x) * 4 + 3) // the screen's first row is the lowest
        val a = draw(16, 8) { m.still(t, Box(0f, 0f, 16f, 8f), Box(0f, 0f, 8f, 8f)) }
        assertArrayEquals(floatArrayOf(90 / 255f, 60 / 255f, 1f), at(a, 16, 8, 7, 3), 1e-3f); assertArrayEquals(FloatArray(3), at(a, 16, 8, 8, 3), 0f)
        val b = draw(16, 8) { m.still(t, Box(-16f, -8f, 32f, 16f), Box(0f, 0f, 16f, 4f)) }; assertArrayEquals(floatArrayOf(120 / 255f, 120 / 255f, 1f), at(b, 16, 8, 1, 1), 1e-3f); assertEquals(0f, at(b, 16, 8, 1, 6)[2])
    }

    /** What another app makes of an exported LUT is what Frame shows. */
    @Test fun exportedLutMatchesThePreview() {
        load(); val g = listOf(Node("1", Grade(Wheel(.05f, -.1f, .02f), Wheel(-.1f, .1f, .1f), Wheel(.1f, .1f, .05f), exposure = .4f, temp = 12f, contrast = 1.15f, saturation = 1.2f, curves = listOf(Curve(listOf(0f to 0f, .3f to .27f, .7f to .74f, 1f to 1f))) + List(3) { Curve() })),
            Node("2", Grade(saturation = 1.1f, layers = listOf(Layer(shape = Shape.NONE, key = true, hue = .3f, hueWidth = .1f, soft = 1f, saturation = 1.2f))), listOf("1")))
        for (f in listOf(Footage(), Footage(Log.SAMSUNG, videoRange = true), Footage(Log.VLOG))) for (n in listOf(33, 65)) {
            val e = Renderer(r); val c = Cube.parse(e.table(Recipe(g, f), n).write("Test").byteInputStream()); e.release(); assertEquals(n, c.size)
            // The other app reads the clip's levels as Frame does, and then uses the table, tetrahedral as most do.
            load(); val src = draw(64, 64) { r.copy(false) }; val want = shot(Recipe(g, f)); val all = ArrayList<Double>(); val calm = ArrayList<Double>()
            for (i in 0 until 4096) { val v = DoubleArray(3) { src[i * 4 + it].toDouble().let { x -> if (f.expanded) (x * 1023 - 64) / 876 else x } }; if (v.any { it !in 0.1.. .9 }) continue
                val o = tetra(c, v); for (q in 0..2) { val d = abs(o[q] - want[i * 4 + q]); all += d; if (v.max() - v.min() < .06) calm += d } }
            all.sort(); calm.sort(); fun of(l: List<Double>) = "%.2f%% on average, %.2f%% for 19 of 20, %.2f%% at most".format(l.average() * 100, l[l.size * 19 / 20] * 100, l.last() * 100)
            println("LUT of $n points for ${f.log.label}: ${of(all)}; colors of ordinary strength ${of(calm)}")
            // A table is only exact at its points. In between, dark strong colors stray the most, and 33 points are coarse for log.
            assertTrue(all.average() < if (n == 65) .002 else .007); if (n == 65) assertTrue(all[all.size * 19 / 20] < .01) }
        assertTrue(Recipe(listOf(Node("1", Grade(layers = listOf(Layer())), limit = true))).forTable().nodes.none { it.on })
    }
    private fun tetra(c: Cube, v: DoubleArray): DoubleArray { val n = c.size; val x = DoubleArray(3) { v[it] * (n - 1) }; val i = IntArray(3) { min(x[it].toInt(), n - 2) }; val f = DoubleArray(3) { x[it] - i[it] }
        fun at(p: IntArray, k: Int) = c.rgb[(p[0] + p[1] * n + p[2] * n * n) * 3 + k].toDouble()
        val order = (0..2).sortedByDescending { f[it] }; val p = i.clone(); val o = DoubleArray(3) { at(p, it) }
        for (a in order) { val was = DoubleArray(3) { at(p, it) }; p[a]++; for (k in 0..2) o[k] += f[a] * (at(p, k) - was[k]) }
        return o }

    @Test fun ordinaryVideoAndLutsPassThrough() {
        load(); val src = draw(64, 64) { r.copy(false) }
        // Greys of normal video leave the Rec.709 look as they came in.
        for (v in listOf(.1, .4, .7, .95)) for (k in listOf(Look.SCREEN, Look.REC709, Look.FILMIC)) assertEquals(v, reference(Grade(), DoubleArray(3) { v }, Footage(Log.REC709), look = k)[1], 3e-3)
        // A do-nothing LUT made for the clip's log must give back the clip's own signal.
        val n = 2; val cube = Cube(n, FloatArray(3), FloatArray(3) { 1f }, FloatArray(24) { val i = it / 3; (if (it % 3 == 0) i % 2 else if (it % 3 == 1) i / 2 % 2 else i / 4).toFloat() })
        for (l in listOf(Log.SAMSUNG, Log.SLOG3, Log.VLOG, Log.APPLE)) {
            val o = draw(64, 64) { r.grade(Grade(), Footage(l), cube, 0f, toSurface = false, look = Look.LUT) }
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
        val o = draw(2, 2) { r.grade(Grade(), Footage(), null, 0f, toSurface = false, rotation = 90, look = Look.LOG) }
        assertEquals(listOf(400, 200, 500, 300), (0..3).map { (o[it * 4] * 1023).roundToInt() })
        val s = draw(2, 2) { r.grade(Grade(), Footage(), null, 0f, toSurface = true, look = Look.LOG) }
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
    private fun pic(e: Renderer, w: Int, h: Int, fill: Boolean = false, o: Float = 1f, b: app.frame.Blend = app.frame.Blend.NORMAL, g: List<Grade>? = null) = Picture(e, Recipe(serial(*(g ?: emptyList()).toTypedArray()), out = Output(if (g == null) Look.LOG else Look.SCREEN)), 0, w, h, fill, o, b)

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

    /** Frame n of this clip has the brightness 100 + n. Every speed shows the frames that its numbers say, in the export and for the players. */
    @Test fun otherSpeedsShowTheRightFrames() {
        FfmpegSource(File(clips, "counter.mp4").path).use { s ->
            fun frames(speed: Speed, from: Long = 0, n: Int): List<Double> {
                val p = Segment("s", "m", from, from + 60_000_000).copy(startUs = 1_000_000, speed = speed); var now = 0.0; var alone = 0.0
                fun value(f: Planes) = Math.round(f.timeUs / 40_000.0).also { k -> val l = f.data[0].duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(f.strides[0] * 20 + 40).toInt() and 0xffff; assertEquals("the picture of frame $k", (100.0 + k) * 4, l.toDouble(), 3.0) }.toDouble()
                return Turned(s, p, speed, { now = value(it); alone = now }) { f, part -> now = alone + (value(f) - alone) * part }.use { t -> List(n) { i -> t.show(p.startUs + i * 40_000L); now } }
            }
            assertEquals(List(30) { it / 2.0 }, frames(Speed(.5f), n = 30)); assertEquals(List(30) { (it / 2).toDouble() }, frames(Speed(.5f).copy(mix = false), n = 30))
            assertEquals(List(16) { it * 3.0 }, frames(Speed(3f), n = 16)); assertEquals(List(50) { 49.0 - it }, frames(Speed(1f).turned(2_000_000, 25.0), n = 50))
            assertEquals(List(60) { 49 - it / 2.0 }, frames(Speed(.5f).turned(2_000_000, 25.0), n = 60)); assertEquals(List(9) { 49.0 - 5 * it }, frames(Speed(5f).turned(2_000_000, 25.0), n = 9))
            assertEquals("a freeze", List(10) { it.toDouble() } + List(25) { 10.0 } + List(10) { 10.0 + it }, frames(Speed(1f).hold(400_000, 1_000_000), n = 45))
            assertEquals("from the middle", List(20) { 20 + it / 4.0 }, frames(Speed(.25f), 3_200_000, 20))
            // The players look for the frame that is less than half of one away from this time.
            for (v in listOf(Speed(.4f), Speed(2.5f), Speed(.4f).turned(2_000_000, 25.0), Speed(2.5f).turned(2_000_000, 25.0), Speed(1f).with(400_000) { it.copy(ramp = 300_000, speed = .3f) }.hold(480_000, 500_000))) {
                val out = Playable("s", 1_000_000, 0, 1_600_000, 25.0, 0f, "", { error("") }, null, speed = v)
                val want = frames(v.copy(mix = false), n = 18)
                for (i in 0 until 18) { val at = out.aim(1_000_000 + i * 40_000L); val f = (0..49).first { it * 40_000L >= at - 20_000 }; assertEquals("$v at $i", want[i], f.toDouble(), 0.0) }
            }
        }
    }

    @Test fun otherSpeedsOfSound() {
        // A tone of 1000 Hz that starts at 0.5 s.
        fun play(v: Speed, sec: Double, start: Long = 0): Pair<Double, (Double, Double) -> Double> {
            val o = java.io.ByteArrayOutputStream(); val p = Playable("s", start, 0, (sec * 1e6).toLong(), 25.0, 1f, "f", { error("") }, { FfmpegAudio(File(clips, "counter.mp4").path) }, speed = v)
            timelineSound(listOf(p), start) { o.write(it); true }; val b = java.nio.ByteBuffer.wrap(o.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN); val n = o.size() / 4; val x = FloatArray(n) { b.getShort(it * 4) / 32768f }
            fun hz(a: Double, z: Double): Double { val i = (a * 48000).toInt(); val j = min(n - 1, (z * 48000).toInt()); return (i until j).count { x[it] <= 0 && x[it + 1] > 0 } / ((j - i) / 48000.0) }
            assertEquals(sec, n / 48000.0, .001); return (0 until n).first { abs(x[it]) > .05f } / 48000.0 to ::hz
        }
        play(Speed(1f).with(1_900_000) { it.copy(speed = 1.01f) }, 1.8).let { (at, hz) -> assertEquals(.5, at, .002); assertEquals(1000.0, hz(.6, 1.6), 2.0) }
        play(Speed(2f), .9).let { (at, hz) -> assertEquals(.25, at, .002); assertEquals(2000.0, hz(.3, .8), 5.0) }
        play(Speed(.5f), 3.6).let { (at, hz) -> assertEquals(1.0, at, .002); assertEquals(500.0, hz(1.2, 3.4), 2.0) }
        play(Speed(1f).turned(2_000_000, 25.0), 1.9).let { (at, hz) -> assertEquals(0.0, at, .01); assertEquals(1000.0, hz(.1, 1.3), 2.0); assertEquals("quiet before it began", 0.0, hz(1.52, 1.85), 0.0) }
        play(Speed(1f).hold(1_000_000, 1_000_000), 2.8).let { (at, hz) -> assertEquals(.5, at, .002); assertEquals("silent in a freeze", 0.0, hz(1.02, 1.98), 1.0); assertEquals(1000.0, hz(2.05, 2.7), 2.0) }
    }

    /** Two frames laid over each other, and the first alone again. */
    @Test fun blendsFrames() {
        FfmpegSource(File(clips, "counter.mp4").path).use { s ->
            fun shot() = draw(16, 9) { r.grade(Recipe(emptyList(), out = Output(Look.LOG)), 0f, false) }[64 * 4]
            r.load(s.next()!!, std(s.info)); val a = shot(); s.seek(1_600_000); val f = s.next()!!; r.mix(f, std(s.info), .25f); val q = shot(); r.mix(f, std(s.info), .75f); val t = shot(); r.mix(f, std(s.info), 0f); val again = shot(); r.load(f, std(s.info)); val b = shot()
            assertTrue(b > a + .1f); assertEquals(a + (b - a) * .25f, q, .002f); assertEquals(a + (b - a) * .75f, t, .002f); assertEquals(a, again, 5e-4f)
        }
    }

    /** Pictures that were moved, zoomed, turned and cropped. */
    @Test fun posesPictures() {
        val a = Renderer(r); val b = Renderer(r); val m = Compositor(); flat(a, 64, 36, 700); flat(b, 64, 36, 300); val all = Box(0f, 0f, 160f, 90f); val c = 160 to 90; val va = 700 / 1023f; val vb = 300 / 1023f
        fun pose(x: Float = 0f, y: Float = 0f, z: Float = 1f, turn: Float = 0f, l: Float = 0f, t: Float = 0f, soft: Float = 0f) = Posed(x, y, z, turn, l, t, 0f, 0f, soft, false, false)
        fun of(e: Renderer, p: Posed?, o: Float = 1f) = Picture(e, Recipe(emptyList(), out = Output(Look.LOG)), 0, 64, 36, opacity = o, pose = p)
        fun at(o: FloatArray, x: Int, y: Int) = o[(y * 160 + x) * 4]
        val small = draw(160, 90) { m.draw(listOf(of(a, null), of(b, pose(.25f, .25f, .4f))), c, all, 0f, false) }
        // 64 by 36 pixels around (120, 67.5): from 88 to 152 and from 49.5 to 85.5.
        for ((x, y) in listOf(88 to 60, 151 to 60, 120 to 50, 120 to 84)) assertEquals("$x $y", vb, at(small, x, y), .002f)
        for ((x, y) in listOf(87 to 60, 152 to 60, 120 to 48, 120 to 86, 5 to 5)) assertEquals("$x $y", va, at(small, x, y), .002f)
        assertEquals("half a pixel at the edge", (va + vb) / 2, at(small, 120, 49), .01f)
        val turned = draw(160, 90) { m.draw(listOf(of(a, null), of(b, pose(z = .5f, turn = 90f))), c, all, 0f, false) }
        assertEquals(vb, at(turned, 80, 10), .002f); assertEquals(vb, at(turned, 60, 45), .002f); assertEquals(va, at(turned, 50, 45), .002f); assertEquals(va, at(turned, 110, 45), .002f)
        val cut = draw(160, 90) { m.draw(listOf(of(a, null), of(b, pose(l = .5f, t = .2f))), c, all, 0f, false) }; assertEquals(va, at(cut, 79, 60), .002f); assertEquals(vb, at(cut, 81, 60), .002f); assertEquals(va, at(cut, 120, 17), .002f); assertEquals(vb, at(cut, 120, 19), .002f)
        val soft = draw(160, 90) { m.draw(listOf(of(a, null), of(b, pose(l = .25f, soft = .4f))), c, all, 0f, false) }; assertEquals("a soft edge, in the middle of its way", (va + vb) / 2, at(soft, 40 + 18, 45), .03f)
        assertEquals("alone it lies on black", 0f, at(draw(160, 90) { m.draw(listOf(of(b, pose(z = .5f))), c, all, 0f, true) }, 10, 10), 0f)
        // A real picture: left where it is it stays the same, the view for the screen and the one for the file agree, and close up too.
        FfmpegSource(File(clips, "hevc422.mp4").path).use { s -> r.load(s.next()!!, std(s.info)) }; val g = Recipe(serial(Grade(exposure = .4f, contrast = 1.2f))); val big = Box(0f, 0f, 1920f, 1080f); val hd = 1920 to 1080
        fun one(p: Posed?) = listOf(Picture(r, g, 0, 1920, 1080, pose = p))
        val old = draw(1920, 1080) { m.draw(one(null), hd, big, 0f, false) }; val same = draw(1920, 1080) { m.draw(one(pose()), hd, big, 0f, false) }
        assertEquals(0f, old.indices.maxOf { abs(old[it] - same[it]) }, 1.5f / 1023)
        val q = pose(.1f, -.05f, 1.6f, 20f); val file = draw(1920, 1080) { m.draw(one(q), hd, big, 0f, false) }; val screen = draw(1920, 1080) { m.draw(one(q), hd, big, 0f, true) }; val close = draw(480, 270) { m.draw(one(q), hd, Box(-960f, -270f, 1920f, 1080f), 0f, false) }
        for (y in 0 until 1080 step 11) for (x in 0 until 1920 step 11) assertEquals(file[(y * 1920 + x) * 4], screen[((1079 - y) * 1920 + x) * 4], 1.5f / 1023)
        for (y in 0 until 270 step 7) for (x in 0 until 480 step 7) assertEquals(file[((270 + y) * 1920 + 960 + x) * 4], close[(y * 480 + x) * 4], 1.5f / 1023)
    }

    /** Compound clips and adjustments: put together off screen, and still the same pictures. */
    @Test fun picturesMadeOfOthers() {
        val m = Compositor(); val c = 160 to 90; val all = Box(0f, 0f, 160f, 90f); val log = Recipe(emptyList(), out = Output(Look.LOG)); val done = Recipe(emptyList(), out = Output(Look.LOG), working = null, done = true)
        val a = Renderer(r); val b = Renderer(r); val g = Renderer(r); val j = Renderer(r); flat(a, 64, 36, 700); flat(b, 64, 36, 300); val va = 700 / 1023f; val vb = 300 / 1023f
        fun pose(x: Float = 0f, y: Float = 0f, z: Float = 1f) = Posed(x, y, z, 0f, 0f, 0f, 0f, 0f, 0f, false, false)
        fun of(e: Renderer, p: Posed? = null, o: Float = 1f, blend: app.frame.Blend = app.frame.Blend.NORMAL) = Picture(e, log, 0, 64, 36, opacity = o, pose = p, blend = blend)
        fun group(l: List<Picture>, p: Posed? = null, o: Float = 1f, x: Recipe = done, blend: app.frame.Blend = app.frame.Blend.NORMAL) = Picture(g, x, 0, 160, 90, opacity = o, pose = p, inside = l, blend = blend)
        fun adjust(x: Recipe, p: Posed? = null, o: Float = 1f) = Picture(j, x, 0, 160, 90, opacity = o, pose = p, adjusts = true)
        fun shot(l: List<Picture>, f: Box = all, up: Boolean = false, w: Int = 160, h: Int = 90) = draw(w, h) { m.draw(l, c, f, 0f, up) }
        fun same(what: String, x: FloatArray, y: FloatArray, by: Float = 1.5f / 1023) = assertEquals(what, 0f, x.indices.maxOf { abs(x[it] - y[it]) }, by)
        val small = of(b, pose(.25f, .25f, .4f)); val plain = shot(listOf(of(a), small))
        same("one compound clip", plain, shot(listOf(group(listOf(of(a), small))))); same("over another clip", plain, shot(listOf(of(a), group(listOf(small))))); same("one inside of another", plain, shot(listOf(of(a), group(listOf(Picture(Renderer(r), done, 0, 160, 90, inside = listOf(small)))))))
        same("for a screen", shot(listOf(of(a), small), up = true), shot(listOf(of(a), group(listOf(small))), up = true))
        val near = Box(-100f, -60f, 320f, 180f); val close = shot(listOf(of(a), group(listOf(small))), near); val direct = shot(listOf(of(a), small), near); for ((x, y) in listOf(10 to 10, 100 to 50, 120 to 80, 60 to 30)) assertEquals("$x $y close up", direct[(y * 160 + x) * 4], close[(y * 160 + x) * 4], .002f)
        same("again for the scopes", plain, draw(160, 90) { val l = listOf(of(a), group(listOf(small))); m.draw(l, c, all, 0f, false); m.again(l, false) })
        // Half of it: each is a half of what is there, not a half of a half.
        val half = shot(listOf(of(a), group(listOf(of(b), of(a, pose(z = .5f))), o = .5f))); assertEquals((va + vb) / 2, half[(5 * 160 + 5) * 4], .002f); assertEquals(va, half[(45 * 160 + 80) * 4], .002f)
        // Moved, its empty parts stay empty and nothing dark comes in at the edges.
        val moved = shot(listOf(of(a), group(listOf(small), pose(-.2f, -.2f, .77f)))); assertTrue(moved.indices.filter { it % 4 == 0 }.all { moved[it] in vb - .003f..va + .003f }); assertTrue(moved.any { abs(it - vb) < .003f })
        val mult = shot(listOf(of(a), group(listOf(small), blend = app.frame.Blend.MULTIPLY))); assertEquals(va, mult[(5 * 160 + 5) * 4], .002f); assertEquals(va * vb, mult[(67 * 160 + 120) * 4], .002f)
        // An adjustment does to all below it what its nodes would do to that picture.
        val x = done.copy(nodes = serial(Grade(exposure = .5f, contrast = 1.1f))); val t = Target(160, 90, G.GL_RGBA16F); t.bind(); m.draw(listOf(of(a), small), c, all, 0f, false); val e = Renderer(r); e.load(t)
        val want = draw(160, 90) { e.grade(x, 0f, false) }; assertTrue(want[0] > va + .05f); same("adjusted", want, shot(listOf(of(a), small, adjust(x)))); same("half as strong", FloatArray(want.size) { (want[it] + plain[it]) / 2 }, shot(listOf(of(a), small, adjust(x, o = .5f))))
        val part = shot(listOf(of(a), adjust(x, pose().copy(left = .5f)))); assertEquals(va, part[(40 * 160 + 40) * 4], .002f); assertEquals(want[0], part[(40 * 160 + 120) * 4], .002f)
        // Inside of a compound clip it leaves the empty places empty.
        val held = shot(listOf(of(a), group(listOf(small, adjust(x))))); assertEquals(va, held[(5 * 160 + 5) * 4], .002f); assertEquals(want[(67 * 160 + 120) * 4], held[(67 * 160 + 120) * 4], .002f)
        same("a grade on the whole of it", want, shot(listOf(group(listOf(of(a), small), x = x)))); same("switched off it is not there", plain, shot(listOf(of(a), small, adjust(done))))
        listOf(a, b, g, j, e).forEach { it.release() }; t.release()
    }

    /** What Frame paints comes out with the colors that were chosen, through a timeline's usual color conversion. */
    @Test fun paintsColors() {
        val p = Renderer(r); val f = Footage(Log.REC709, Levels.AS_IS); fun shot(x: app.frame.Paint) = draw(160, 90) { p.load(x, 160, 90); p.grade(Recipe(serial(Grade()), f, Output()), 0f, false) }
        fun at(o: FloatArray, x: Int, y: Int) = List(3) { (o[(y * 160 + x) * 4 + it] * 255).roundToInt() }
        assertEquals(listOf(0x40, 0x80, 0xC0), at(shot(app.frame.Paint(app.frame.Fill.SOLID, 0x4080C0)), 50, 50))
        val l = shot(app.frame.Paint(app.frame.Fill.LINEAR, 0x000000, 0xFFFFFF)); assertEquals(1, at(l, 0, 5)[0], 1); assertEquals(128, at(l, 80, 85)[1], 1); assertEquals(254, at(l, 159, 45)[2], 1)
        val d = shot(app.frame.Paint(app.frame.Fill.LINEAR, 0x000000, 0xFFFFFF, 90f)); assertEquals(1, at(d, 80, 0)[0], 2); assertEquals(254, at(d, 5, 89)[0], 2)
        val o = shot(app.frame.Paint(app.frame.Fill.ROUND, 0xFF0000, 0x0000FF)); assertEquals(listOf(255, 0, 0), at(o, 80, 45)); assertTrue(at(o, 0, 0)[2] > 250)
        assertEquals(listOf(0, 0, 191), at(shot(app.frame.Paint(app.frame.Fill.BARS)), 155, 40)); assertEquals(listOf(128, 128, 128), at(shot(app.frame.Paint(app.frame.Fill.STEPS)), 80, 40)); p.release()
    }
    private fun assertEquals(a: Int, b: Int, by: Int) = assertEquals(a.toDouble(), b.toDouble(), by + .01)

    /** Halfway through a transition each place shows what it should, at any size and whatever lies below. */
    @Test fun passesFromOneToTheOther() {
        val m = Compositor(); val e = List(3) { Renderer(r) }; val f = Footage(Log.REC709, Levels.AS_IS); val colors = listOf(0x204060, 0xE0A040, 0x00FF00)
        val w = 320; val h = 180
        fun p(i: Int, t: app.frame.Turning?, us: Long, opacity: Float = 1f): Picture { e[i].load(app.frame.Paint(app.frame.Fill.SOLID, colors[i]), w, h); return Picture(e[i], Recipe(emptyList(), f, Output()), 0, w, h, opacity = opacity, us = us, turning = t) }
        fun shot(way: app.frame.Way, part: Float, angle: Float = 0f, lone: Boolean = false, w: Int = 320, h: Int = 180, vararg under: Picture): FloatArray { val how = app.frame.Passing(way, 1_000_000, app.frame.color.Ease.LINEAR, angle = angle, color = 0xFF0000, soft = 0f); val us = (part * 1_000_000).toLong()
            val a = app.frame.Turning(how, 0, 1_000_000, true, "b"); val b = app.frame.Turning(how, 0, 1_000_000, false, if (lone) null else "a")
            val l = under.toList() + listOfNotNull(if (lone) null else p(0, a, us), p(1, b, us)); return draw(w, h) { m.draw(l, 320 to 180, Box(0f, 0f, w.toFloat(), h.toFloat()), 0f, false) } }
        fun at(o: FloatArray, x: Float, y: Float, w: Int = 320, h: Int = 180) = List(3) { (o[((y * h).toInt() * w + (x * w).toInt()) * 4 + it] * 255).roundToInt() }
        fun rgb(c: Int) = List(3) { c shr (16 - 8 * it) and 255 }
        fun near(a: List<Int>, b: List<Int>, by: Int = 2) = assertTrue("$a is not $b", a.zip(b).all { (x, y) -> kotlin.math.abs(x - y) <= by })
        val a = rgb(colors[0]); val b = rgb(colors[1])
        for (way in app.frame.Way.entries) { near(at(shot(way, 0f), .3f, .6f), a, 3); near(at(shot(way, .9999f), .3f, .6f), b, 3); near(at(shot(way, 0f, lone = true), .3f, .6f), if (way == app.frame.Way.DIP) listOf(0, 0, 0) else listOf(0, 0, 0)) }
        near(at(shot(app.frame.Way.DISSOLVE, .5f), .5f, .5f), a.zip(b) { x, y -> (x + y) / 2 }); near(at(shot(app.frame.Way.DIP, .5f), .5f, .5f), listOf(255, 0, 0)); near(at(shot(app.frame.Way.BLUR, .5f), .5f, .5f), a.zip(b) { x, y -> (x + y) / 2 }, 4)
        val light = at(shot(app.frame.Way.LIGHT, .5f), .5f, .5f); assertTrue(light.zip(a.zip(b) { x, y -> (x + y) / 2 }).all { (x, y) -> x >= y }); assertTrue(light[0] > (a[0] + b[0]) / 2 + 10)
        // The same on the way to the right and down, small and large.
        for ((w, h) in listOf(320 to 180, 1280 to 720)) {
            val o = shot(app.frame.Way.WIPE, .5f, 0f, false, w, h); near(at(o, .25f, .5f, w, h), b); near(at(o, .75f, .5f, w, h), a); val d = shot(app.frame.Way.WIPE, .25f, 90f, false, w, h); near(at(d, .5f, .2f, w, h), b); near(at(d, .5f, .3f, w, h), a)
            val c = shot(app.frame.Way.ROUND, .5f, 0f, false, w, h); near(at(c, .5f, .5f, w, h), b); near(at(c, .02f, .05f, w, h), a)
            val s = shot(app.frame.Way.PUSH, .25f, 0f, false, w, h); near(at(s, .2f, .5f, w, h), b); near(at(s, .3f, .5f, w, h), a); near(at(shot(app.frame.Way.SLIDE, .75f, 180f, false, w, h), .2f, .5f, w, h), a)
        }
        // Coming out of a picture below, and with half its strength.
        near(at(shot(app.frame.Way.DISSOLVE, .5f, 0f, true, 320, 180, p(2, null, 0)), .5f, .5f), b.zip(rgb(colors[2])) { x, y -> (x + y) / 2 })
        val how = app.frame.Passing(app.frame.Way.DISSOLVE); val two = listOf(p(0, app.frame.Turning(how, 0, 1_000_000, true, "b"), 500_000, .5f), p(1, app.frame.Turning(how, 0, 1_000_000, false, "a"), 500_000, .5f)); val half = draw(w, h) { m.draw(two, w to h, Box(0f, 0f, w.toFloat(), h.toFloat()), 0f, false) }
        near(at(half, .5f, .5f), a.zip(b) { x, y -> (x + y) / 4 }); e.forEach { it.release() }
    }

    /** Fine stripes do not turn into coarse ones when a picture is made very small. */
    @Test fun smallPicturesStayClean() {
        val e = Renderer(r); val m = Compositor(); val w = 1920; val h = 1080; val y = java.nio.ByteBuffer.allocateDirect(w * h * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN); val u = java.nio.ByteBuffer.allocateDirect(w * h).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until w * h) y.putShort(i * 2, (if (i % w / 3 % 2 == 0) 200 else 800).toShort()); for (i in 0 until w * h / 2) u.putShort(i * 2, 512)
        e.load(Planes(w, h, 10, 2, 1, arrayOf(y, u, u), intArrayOf(w * 2, w, w), 0), YuvToCode(true, false, 10, false))
        val o = draw(480, 270) { m.draw(listOf(Picture(e, Recipe(emptyList(), out = Output(Look.LOG)), 0, w, h, pose = Posed(0f, 0f, .4f, 0f, 0f, 0f, 0f, 0f, 0f, false, false))), 1920 to 1080, Box(0f, 0f, 480f, 270f), 0f, false) }
        val l = (170 until 310).map { o[(135 * 480 + it) * 4] }; assertTrue("stripes of ${l.min()} to ${l.max()}", l.max() - l.min() < .15f)
    }

    /** A steadied picture is graded first and then warped. */
    @Test fun warpsThePicture() {
        val m = Compositor(); FfmpegSource(File(clips, "hevc422.mp4").path).use { s -> r.load(s.next()!!, std(s.info)) }
        val g = listOf(Grade(exposure = .4f, contrast = 1.2f, saturation = 1.3f)); val all = Box(0f, 0f, 1920f, 1080f)
        fun p(w: app.frame.motion.Warp?) = Picture(r, Recipe(serial(*g.toTypedArray())), 0, 1920, 1080, warp = w)
        val old = draw(1920, 1080) { m.draw(listOf(p(null)), 1920 to 1080, all, 0f, true) }
        fun worst(a: FloatArray, dx: Int, dy: Int): Float { var w = 0f; for (y in 60 until 1020 step 3) for (x in 60 until 1860 step 3) for (c in 0..2) w = max(w, abs(a[(y * 1920 + x) * 4 + c] - old[((y + dy) * 1920 + x + dx) * 4 + c])); return w }
        assertEquals("left alone it is the same picture", 0f, worst(draw(1920, 1080) { m.draw(listOf(p(app.frame.motion.Warp.NONE)), 1920 to 1080, all, 0f, true) }, 0, 0), 1.5f / 1023)
        // 24 pixels to the right in the camera's picture and 10 further down. This view is drawn upside down, the way screens want it.
        val move = app.frame.motion.Warp.of(24 / 1080.0, 10 / 1080.0); val moved = draw(1920, 1080) { m.draw(listOf(p(move)), 1920 to 1080, all, 0f, true) }
        assertEquals(0f, worst(moved, 24, -10), 1.5f / 1023); assertEquals("nothing outside the camera's picture", 0f, moved[(540 * 1920 + 1910) * 4], 0f)
        // The same in the exporter's direction, in a stack, zoomed in, and for the scopes.
        val e = Renderer(r); flat(e, 64, 36, 0)
        val down = draw(1920, 1080) { m.draw(listOf(p(move)), 1920 to 1080, all, 0f, false) }; val stack = draw(1920, 1080) { m.draw(listOf(p(move), pic(e, 64, 36, o = 0f)), 1920 to 1080, all, 0f, true) }
        for (y in 60 until 1020 step 7) for (x in 60 until 1860 step 7) for (c in 0..2) { assertEquals(moved[(y * 1920 + x) * 4 + c], down[((1079 - y) * 1920 + x) * 4 + c], 1.5f / 1023); assertEquals(moved[(y * 1920 + x) * 4 + c], stack[(y * 1920 + x) * 4 + c], 1.5f / 1023) }
        val close = draw(480, 270) { m.draw(listOf(p(move)), 1920 to 1080, Box(-960f, -270f, 1920f, 1080f), 0f, false) }; for (y in 0 until 270 step 7) for (x in 0 until 480 step 7) assertEquals(down[((270 + y) * 1920 + 960 + x) * 4], close[(y * 480 + x) * 4], 1.5f / 1023)
        val scope = draw(256, 144) { val l = listOf(p(move)); m.draw(l, 1920 to 1080, Box(0f, 0f, 256f, 144f), 0f, true); m.again(l, false) }; val direct = draw(256, 144) { m.draw(listOf(p(move)), 1920 to 1080, Box(0f, 0f, 256f, 144f), 0f, false) }; assertArrayEquals(direct, scope, 2f / 1023)
        // A turn of a window and the picture's own: the place that is shown is the one that the warp names.
        val w = app.frame.motion.Warp.of(.03, -.02, .9, .05); val o = draw(1920, 1080) { m.draw(listOf(p(w)), 1920 to 1080, all, 0f, false) }
        val flatUp = draw(1920, 1080) { m.draw(listOf(p(null)), 1920 to 1080, all, 0f, false) }; var sum = 0.0; var n = 0
        for (y in 200 until 900 step 9) for (x in 200 until 1700 step 9) { val u = w.x((x + .5) / 1080, (y + .5) / 1080) * 1080 - .5; val v = w.y((x + .5) / 1080, (y + .5) / 1080) * 1080 - .5; val i = u.toInt(); val j = v.toInt(); val a = (u - i).toFloat(); val b = (v - j).toFloat()
            fun q(i: Int, j: Int) = flatUp[(j * 1920 + i) * 4 + 1]
            sum += abs(o[(y * 1920 + x) * 4 + 1] - ((q(i, j) * (1 - a) + q(i + 1, j) * a) * (1 - b) + (q(i, j + 1) * (1 - a) + q(i + 1, j + 1) * a) * b)); n++ }
        assertEquals(0.0, sum / n, .004)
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
            val f = src.next()!!; r.load(f, std(src.info)); val w = f.width; val h = f.height
            val full = draw(w, h) { r.grade(Grade(), Footage(), null, 0f, false, look = Look.LOG) }; val e = Renderer(r); e.load(f, std(src.info), 2)
            val half = draw(w / 2, h / 2) { e.grade(Grade(), Footage(), null, 0f, false, look = Look.LOG) }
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
        for (l in Log.choices) for (look in listOf(Look.SCREEN, Look.REC709, Look.FILMIC)) for (full in listOf(true, false)) for (bt2020 in listOf(true, false)) for (y in 100..900 step 160) {
            yuv(y, 512, 512, full, YuvToCode(full, bt2020, 10, false)); val o = draw(8, 8) { r.grade(Grade(), Footage(l, videoRange = !full), null, 0f, false, look = look) }
            worst = max(worst, maxOf(abs(o[0] - o[1]), abs(o[2] - o[1])))
        }
        println("neutral greys differ by at most ${worst * 1023} of 1023"); assertEquals(0f, worst, .5f / 1023)
        // The proxy's own round trip through 10-bit video.
        for (c in 100..900 step 50) { val y = Math.round(64 + 876.0 * c / 1023).toInt(); yuv(y, 512, 512, false, PROXY_YUV); val o = draw(8, 8) { r.grade(Grade(), Footage(), null, 0f, false, look = Look.LOG) }; for (k in 0..2) assertEquals(c / 1023f, o[k], 1f / 1023) }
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
        yuv(500, 480, 560, true, YuvToCode(true, false, 10, false)); val o = draw(8, 8) { r.pick(Recipe(serial(Grade(exposure = 1f))), "1", 0, plain = true) }
        assertEquals(500 / 1023f + 1.5748f * 48 / 1023, o[0], .0006f); assertEquals(500 / 1023f - 1.8556f * 32 / 1023, o[2], .0006f)
    }

    // ---- The tools of version 0.7 ----

    /** Loads a picture of one's own: brightness and the two color differences by place, from 0 to 1. */
    private fun paint(n: Int = 64, f: (Int, Int) -> Triple<Float, Float, Float>) {
        G.glGetIntegerv(G.GL_FRAMEBUFFER_BINDING, fbo); val to = fbo[0]
        val d = Array<java.nio.ByteBuffer>(3) { java.nio.ByteBuffer.allocateDirect(n * n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN) }
        for (i in 0 until n * n) f(i % n, i / n).toList().forEachIndexed { p, v -> d[p].putShort(i * 2, (v * 1023).roundToInt().toShort()) }
        r.load(Planes(n, n, 10, 1, 1, d, IntArray(3) { n * 2 }, 0), YuvToCode(true, false, 10, false)); G.glBindFramebuffer(G.GL_FRAMEBUFFER, to)
    }
    private fun with(m: More, vararg l: Layer) = codes(listOf(Node("1", Grade(more = m, layers = l.toList()))))
    private fun at(p: FloatArray, x: Int, y: Int, n: Int = 64) = DoubleArray(3) { p[(y * n + x) * 4 + it].toDouble() }
    /** Checks every pixel against [f], which gets the codes that the node gets. */
    private fun same(what: String, o: FloatArray, src: FloatArray, tol: Double = .15, f: (DoubleArray) -> DoubleArray) {
        var worst = 0.0; for (y in 0 until 64) for (x in 0 until 64) { val c = at(src, x, y); if (c.any { it > .99 || it < .01 }) continue; val w = f(c); if (w.any { it > .99 || it < .01 }) continue; val h = at(o, x, y); for (k in 0..2) worst = max(worst, abs(w[k] - h[k]) * 1023) }
        println("$what: at most ${"%.3f".format(worst)} codes off"); assertEquals(what, 0.0, worst, tol)
    }

    /** The shader with every tool draws the same as the one for most nodes when none of the tools is used. */
    @Test fun toolsAtRestChangeNothing() {
        load(); val q = Random(4)
        for (k in 0 until 12) { fun f(a: Float) = (q.nextFloat() - .5f) * a
            val g = Grade(Wheel(f(1f), f(1f), f(.4f)), Wheel(f(1f), f(1f), f(.4f)), Wheel(f(1f), f(1f), f(.4f)), exposure = f(2f), temp = f(20f), contrast = 1 + f(.5f), saturation = 1 + f(1f), shadows = f(1f), curves = listOf(Curve(listOf(0f to 0f, .4f to .5f, 1f to 1f)), Curve(), Curve(), Curve()),
                hueCurves = FLAT.let { l -> listOf(Curve(l.points.map { it.first to .5f + f(.4f) }), l, l) }, layers = List(k % 4) { Layer(it % 2 == 0, q.nextFloat(), .1f, shape = Shape.entries[(k + it) % 4], feather = .2f, exposure = f(2f), invert = it == 1) })
            assertEquals(0f, far(codes(serial(g)), codes(serial(g.copy(more = More(logLow = .31f))))), .05f) }
        // Softness that differs inside and out keeps the other side as it was.
        val l = Layer(rx = .25f, ry = .25f, feather = .4f, exposure = 2f); val a = codes(serial(Grade(layers = listOf(l)))); val b = codes(serial(Grade(layers = listOf(l.copy(outer = 0f)))))
        assertArrayEquals(at(a, 38, 32), at(b, 38, 32), 1e-5); assertTrue(at(a, 50, 32)[1] - at(b, 50, 32)[1] > .002)
    }

    @Test fun logAndZoneWheels() {
        load(); val src = codes(emptyList()); val w = doubleArrayOf(.2126, .7152, .0722)
        val m = More(logs = listOf(Wheel(.5f, .2f, .1f), Wheel(-.3f, .4f, 0f), Wheel(0f, -.5f, -.2f)))
        same("log wheels", with(m), src) { c -> val y = (0..2).sumOf { c[it] * w[it] }; val lo = 1 - smooth(.22, .38, y); val hi = smooth(.47, .63, y); val p = m.logs.map { it.rgb(.1f, .3f) }; DoubleArray(3) { c[it] + lo * p[0][it] + (1 - lo - hi) * p[1][it] + hi * p[2][it] } }
        val z = More(zones = Zone.ALL.mapIndexed { i, x -> when (i) { 2 -> x.copy(wheel = Wheel(.2f, 0f, .3f)); 4 -> x.copy(wheel = Wheel(0f, .1f, -.4f), saturation = .5f, edge = 1f, fall = .5f); 6 -> x.copy(saturation = 1.3f); else -> x } })
        val g = Gamut.S_GAMUT3_CINE.toXyz.m
        same("zones", with(z), src, .3) { c ->
            var l = DoubleArray(3) { SLog3.decode(c[it]) }; val s = ln(max((0..2).sumOf { l[it] * g[3 + it] }, 1e-5) / .18) / ln(2.0)
            val a = 1 - smooth(0.0, 2.0, s); val b = smooth(.5, 1.5, s); val p = z.zones[2].wheel.rgb(1f, 3f); val q = z.zones[4].wheel.rgb(1f, 3f)
            l = DoubleArray(3) { l[it] * 2.0.pow(a * p[it] + b * q[it]) }; val y = (0..2).sumOf { l[it] * g[3 + it] }; val sat = (1 - .5 * b) * 1.3
            DoubleArray(3) { SLog3.encode(y + (l[it] - y) * sat) } }
        // Exposure of all zones together is plain exposure.
        assertEquals(0f, far(codes(serial(Grade(exposure = 1f))), with(More(zones = Zone.ALL.mapIndexed { i, x -> if (i == 6) x.copy(wheel = Wheel(master = 1 / 3f)) else x }))), .05f)
    }

    @Test fun mixerBoostAndCurves() {
        load(); val src = codes(emptyList()); val b = 95 / 1023.0
        val m = More(mixer = listOf(.8f, .3f, 0f, .1f, .9f, .1f, -.1f, .2f, .8f)); same("mixer", with(m), src) { c -> DoubleArray(3) { r -> (0..2).sumOf { m.mixer[r * 3 + it] * (c[it] - b) } + b } }
        same("mixer that keeps the light", with(m.copy(keepLight = true)), src) { c -> DoubleArray(3) { r -> (0..2).sumOf { m.mixer[r * 3 + it] * (c[it] - b) } / (0..2).sumOf { m.mixer[r * 3 + it].toDouble() } + b } }
        same("color boost", with(More(boost = .8f)), src) { c -> val s = split(c); val k = 1 + .8 * (1 - smooth(0.0, .5, hypot(s[1], s[2]) * 3)); join(doubleArrayOf(s[0], s[1] * k, s[2] * k)) }
        val up = Curve(listOf(0f to .5f, .5f to .9f, 1f to .5f)); val t = up.sample(1025)
        for (i in 0..1) same("saturation curve $i", with(More(satCurves = List(2) { if (it == i) up else More.LEVEL })), src, .2) { c -> val s = split(c); val k = t[((if (i == 0) s[0] else hypot(s[1], s[2]) * 3).coerceIn(0.0, 1.0) * 1024).roundToInt()] * 2; join(doubleArrayOf(s[0], s[1] * k, s[2] * k)) }
    }

    @Test fun warperMovesWhatItIsPulledBy() {
        // A disc of all hues at one brightness.
        paint { x, y -> Triple(.45f, .5f + (x - 32) / 64f * .5f, .5f + (y - 32) / 64f * .5f) }; val src = codes(emptyList())
        fun chroma(c: DoubleArray) = split(c).let { it[1] * 3 to it[2] * 3 }
        val i = 1 + 12 * 2 + 3; val (px, py) = Warp.hue(i); val n = More.STILL_HUE.toMutableList().also { it[i * 2] = .1f; it[i * 2 + 1] = -.05f }; val o = with(More(warpHue = n))
        var best = 9.0; var moved = 0.0 to 0.0; var still = 0.0
        for (y in 4 until 60) for (x in 4 until 60) { val a = chroma(at(src, x, y)); val b = chroma(at(o, x, y)); val d = hypot(a.first - px, a.second - py); if (d < best) { best = d; moved = b.first - a.first to b.second - a.second }; if (d > .65) still = max(still, hypot(b.first - a.first, b.second - a.second)); assertEquals("brightness stays", split(at(src, x, y))[0], split(at(o, x, y))[0], 1e-4) }
        assertEquals(.1, moved.first, .012); assertEquals(-.05, moved.second, .008); assertEquals("far away nothing moves", 0.0, still, 1e-3)
        // A stroke pulls its color to the end of the stroke, and a color that is held stays.
        val s = with(More(strokes = listOf(Stroke(.3f, .2f, .5f, .2f, .15f), Stroke(-.3f, 0f, -.3f, 0f)))); best = 9.0
        for (y in 4 until 60) for (x in 4 until 60) { val a = chroma(at(src, x, y)); val b = chroma(at(s, x, y)); val d = hypot(a.first - .3, a.second - .2); if (d < best) { best = d; moved = b.first - a.first to b.second - a.second }; if (hypot(a.first + .3, a.second) < .1) assertEquals(0.0, hypot(b.first - a.first, b.second - a.second), 2e-3) }
        assertEquals(.2, moved.first, .015); assertEquals(0.0, moved.second, .01)
        // All points of the net moved alike move every color alike, the center too.
        same("whole net", with(More(warpHue = List(More.STILL_HUE.size) { if (it % 2 == 0) .06f else -.03f })), src, .2) { c -> val k = split(c); if (hypot(k[1], k[2]) > .33) DoubleArray(3) { 1.0 } else join(doubleArrayOf(k[0], k[1] + .02, k[2] - .01)) }
        same("brightness net", with(More(warpLight = List(More.STILL_LIGHT.size) { if (it % 2 == 0) .1f else .05f }, warpAxis = .25f)), src, .2) { c -> val k = split(c); join(doubleArrayOf(k[0] + .05, k[1], k[2] + .1 / 1.5)) }
    }

    @Test fun blurSharpenMistAndDetail() {
        paint { x, _ -> Triple(if (x < 32) .3f else .6f, .5f, .5f) }; val src = codes(emptyList()); fun g(o: FloatArray, x: Int) = at(o, x, 32)[1]
        // Against the exact integral of a soft edge. The sizes make the blur run at full size and four times smaller.
        fun edge(x: Int, s: Double) = (0 until 4000).map { -5 + it / 400.0 }.sumOf { exp(-it * it / 2) * (if ((x + it * s).roundToInt() < 32) .3 else .6) } / (0 until 4000).sumOf { val t = -5 + it / 400.0; exp(-t * t / 2) }
        for (b in listOf(.9f)) for (n in listOf(64)) { val o = with(More(blur = b)); val s = b * b * .05 * n; for (x in 12 until 52) assertEquals("$x", edge(x, s), g(o, x), .006) }
        paint(256) { x, _ -> Triple(if (x < 128) .3f else .6f, .5f, .5f) }; val wide = draw(256, 256) { r.grade(Recipe(serial(Grade(more = More(blur = 1f))), out = Output(Look.LOG)), 0f, false) }; val s = .05 * 256
        for (x in 64 until 192) { val t = (x + .5 - 128) / s; val z = (0 until 2000).sumOf { val u = -6 + it / 2000.0 * (t + 6); exp(-u * u / 2) } * (t + 6) / 2000 / sqrt(2 * PI); assertEquals("wide $x", .3 + .3 * z, at(wide, x, 100, 256)[1], .006) }
        paint { x, _ -> Triple(if (x < 32) .3f else .6f, .5f, .5f) }
        val sharp = with(More(sharpen = 1f, sharpenSize = .8f)); assertTrue(g(sharp, 31) < g(src, 31) - .01); assertTrue(g(sharp, 32) > g(src, 32) + .01); assertEquals("flat parts stay", g(src, 5), g(sharp, 5), 1e-4)
        val mist = with(More(mist = 1f, mistSize = 1f)); assertTrue("light spreads into the dark", g(mist, 30) > g(src, 30) + .05); assertTrue(g(mist, 60) > .58)
        val d = with(More(detail = 1f)); assertTrue(g(d, 32) > g(src, 32)); assertTrue(g(d, 31) < g(src, 31)); assertEquals(g(src, 3), g(d, 3), 1e-3)
        for (o in listOf(sharp, mist, d)) for (x in 0 until 64) assertEquals("grey stays grey", 0.0, at(o, x, 9).let { it.max() - it.min() }, 3e-4)
        // Blur keeps to the masks when the node does.
        val m = codes(listOf(Node("1", Grade(more = More(blur = 1f), layers = listOf(Layer(cy = .25f, rx = 2f, ry = .15f, feather = 0f, shape = Shape.RECT))), limit = true))); assertEquals(at(src, 31, 50)[1], at(m, 31, 50)[1], 1e-5); assertTrue(at(m, 31, 16)[1] > .35)
        // The proxy and the export blur the same share of the picture.
        assertTrue(More(blur = .1f).spatial); assertFalse(More(blur = .1f).flat().spatial)
    }

    private fun mask(l: Layer, src: () -> Unit = {}): FloatArray { src(); val a = codes(emptyList()); val b = codes(serial(Grade(layers = listOf(l.copy(push = Wheel(master = 1 / 3f)))))); return FloatArray(4096) { (b[it * 4 + 1] - a[it * 4 + 1]) * 10 } }

    @Test fun freeShapes() {
        paint { _, _ -> Triple(.4f, .5f, .5f) }
        // A polygon with four corners is a box.
        val c = listOf(Corner(-1f, -1f), Corner(1f, -1f), Corner(1f, 1f), Corner(-1f, 1f)); val box = Layer(shape = Shape.RECT, rx = .3f, ry = .2f, feather = 0f)
        val a = mask(box); val b = mask(box.copy(shape = Shape.POLYGON, corners = c)); val off = a.indices.count { abs(a[it] - b[it]) > .3f }; println("polygon and box differ in $off of 4096"); assertTrue("$off", off <= 130); assertEquals(a.sum(), b.sum(), 100f)
        // One that is not convex, and a turned one.
        val v = mask(box.copy(shape = Shape.POLYGON, rx = .4f, ry = .4f, corners = listOf(Corner(-1f, -1f), Corner(0f, .5f), Corner(1f, -1f), Corner(0f, 1f)))); assertEquals(0f, v[20 * 64 + 32], .01f); assertEquals(1f, v[52 * 64 + 32], .02f)
        val turned = mask(box.copy(shape = Shape.POLYGON, corners = c, angle = .25f)); assertEquals(1f, turned[(32 - 17) * 64 + 32], .02f); assertEquals(0f, turned[32 * 64 + 32 + 17], .01f)
        // Soft inside only, then outside only.
        val inner = mask(box.copy(shape = Shape.POLYGON, corners = c, feather = .5f)); val outer = mask(box.copy(shape = Shape.POLYGON, corners = c, outer = .5f)); assertTrue(inner.sum() < b.sum() - 50 && outer.sum() > b.sum() + 50); assertEquals(1f, outer[32 * 64 + 48], .02f)
        // The curve that a shape starts with is round, and a new corner hardly changes it.
        val round = box.copy(rx = .3f, ry = .3f).shaped(Shape.CURVE); assertEquals(6, round.corners.size); val o = round.outline().map { hypot(it.first, it.second) }; assertTrue("${o.min()} ${o.max()}", o.min() > .9f && o.max() < 1.05f)
        val more = round.split(2); assertEquals(7, more.corners.size); assertEquals(mask(round).sum(), mask(more).sum(), 25f); assertEquals(6, more.cut(3).corners.size)
        assertEquals(round.split(1), Layer.of(round.split(1).numbers()))
        // A close-up shows the same shape.
        val l = listOf(Node("1", Grade(layers = listOf(round.copy(exposure = 2f, feather = .2f, outer = .2f))))); val whole = codes(l); val part = draw(64, 64) { r.grade(Recipe(l, out = Output(Look.LOG)), 0f, false, crop = listOf(.5f, .25f, .5f, .5f)) }
        for (y in 0 until 32) for (x in 0 until 32) assertEquals("$x $y", at(whole, 32 + x, 16 + y)[1], (0..1).flatMap { j -> (0..1).map { i -> at(part, x * 2 + i, y * 2 + j)[1] } }.average(), .012)
    }

    @Test fun keysAndTheirCleaning() {
        // Red on the left, green on the right, with specks of green in the red.
        val pic = { x: Int, y: Int -> val green = x >= 32 || x % 9 == 4 && y % 9 == 4; if (green) Triple(.5f, .42f, .4f) else Triple(.4f, .45f, .62f) }
        paint(f = pic); val src = codes(emptyList()); val red = at(src, 10, 10); val green = at(src, 50, 10)
        fun share(m: FloatArray, left: Boolean) = (0 until 4096).filter { (it % 64 < 30) == left && (it % 64 < 30 || it % 64 > 34) }.map { m[it] }.average()
        val any = Layer(key = true, shape = Shape.NONE, soft = .1f); fun around(c: DoubleArray) = c.flatMap { listOf(it.toFloat() - .05f, it.toFloat() + .05f) }
        val rgb = any.copy(kind = KeyKind.RGB, rgb = around(green)); val k = mask(rgb); assertEquals(1.0, share(k, false), .01); assertEquals("the specks", 40 / 1920.0, share(k, true), .012)
        fun tap(c: DoubleArray, take: Boolean = true) = split(c).let { Tapped(it[0].toFloat(), it[1].toFloat() * 3, it[2].toFloat() * 3, take) }
        val t = any.copy(kind = KeyKind.COLORS, reach = .2f, colors = listOf(tap(green))); assertEquals(1.0, share(mask(t), false), .01); assertTrue(share(mask(t), true) < .04)
        assertEquals("both taken", 1.0, share(mask(t.copy(colors = listOf(tap(green), tap(red)))), true), .02); assertEquals("one left out", 0.0, share(mask(t.copy(reach = 1f, colors = listOf(tap(green), tap(red, false)))), true), .04)
        // Cleaning.
        val calm = mask(rgb.copy(denoise = 1f)); assertEquals("specks are gone", 0.0, share(calm, true), .004); assertEquals(1.0, share(calm, false), .01)
        val big = mask(rgb.copy(denoise = 1f, grow = 1f)); assertTrue("grown to the left", big[10 * 64 + 31] > calm[10 * 64 + 31] + .25f); val small = mask(rgb.copy(denoise = 1f, grow = -1f)); assertTrue("shrunk", small[10 * 64 + 32] < calm[10 * 64 + 32] - .25f)
        val soft = mask(rgb.copy(denoise = 1f, blur = 1f)); assertTrue(soft[10 * 64 + 31] in .2f.. .6f && soft[10 * 64 + 60] > .95f)
        assertEquals("nearly nothing becomes nothing", 0.0, share(mask(rgb.copy(cleanBlack = .9f, soft = 1f)), true) - 40 / 1920.0, .012)
        // Together with a shape, and turned inside out, the cleaned key still counts.
        val both = mask(rgb.copy(denoise = 1f, shape = Shape.RECT, cy = .25f, ry = .25f, rx = 2f, feather = 0f)); assertEquals(1f, both[8 * 64 + 50], .02f); assertEquals(0f, both[50 * 64 + 50], .01f); assertEquals(1f, mask(rgb.copy(denoise = 1f, invert = true))[10 * 64 + 4], .02f)
        // The mask that is shown is the cleaned one.
        val g = listOf(Node("1", Grade(layers = listOf(rgb.copy(denoise = 1f))))); val shown = shot(Recipe(g), matte = "1" to 0); assertTrue(at(shown, 4, 4)[1] < at(shown, 50, 4)[1] * .7)
        load()
    }

    @Test fun areasFromOtherNodes() {
        paint { _, _ -> Triple(.4f, .5f, .5f) }; fun box(cx: Float) = Grade(layers = listOf(Layer(shape = Shape.RECT, cx = cx, rx = .25f, ry = .4f, feather = 0f)))
        val up = Grade(offset = Wheel(master = 1 / 3f))
        fun go(vararg b: Borrow) = codes(listOf(Node("1", box(.35f)), Node("2", box(.65f), listOf("1"), on = false), Node("3", up, listOf("2"), areas = b.toList()))).let { o -> listOf(12, 32, 52, 2).map { x -> ((at(o, x, 32)[1] - .4) * 10).roundToInt() } }
        assertEquals(listOf(1, 1, 0, 0), go(Borrow("1"))); assertEquals(listOf(1, 1, 1, 0), go(Borrow("1"), Borrow("2"))); assertEquals(listOf(1, 0, 0, 0), go(Borrow("1"), Borrow("2", Join.CUT))); assertEquals(listOf(0, 1, 0, 0), go(Borrow("1"), Borrow("2", Join.BOTH))); assertEquals(listOf(0, 0, 1, 1), go(Borrow("1", Join.CUT)))
        load()
    }

    /** What the plan asks to run at 30 fps: a color key, two shapes and the warper in one node. */
    @Test fun heavyNodesDrawOnlyWhatChanged() {
        load(); val l = listOf(Layer(key = true, denoise = .5f, blur = .3f, shape = Shape.NONE), Layer().shaped(Shape.CURVE), Layer(shape = Shape.RECT)); val g = Grade(layers = l, more = More(blur = .3f, strokes = listOf(Stroke(.2f, .1f, .3f, .1f))))
        val e = Renderer(r); val t = Target(64, 64, G.GL_RGBA32F); fun passes(x: Grade) = e.drawn.let { t.bind(); e.grade(Recipe(serial(x)), 0f, false); e.drawn - it }
        val y = java.nio.ByteBuffer.allocateDirect(64 * 64 * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN); val p = Planes(64, 64, 10, 1, 1, arrayOf<java.nio.ByteBuffer>(y, y, y), IntArray(3) { 128 }, 0); e.load(p, PROXY_YUV)
        val first = passes(g); assertEquals(1, passes(g)); e.load(p, PROXY_YUV); val next = passes(g); println("a heavy node takes $first passes, $next for the next frame"); assertTrue(next < first); assertEquals(0, G.glGetError())
        // How much more work it is than plain nodes, at the size of a proxy. This computer has no graphics chip, so only the ratio says something.
        val big = Target(1920, 1080, G.GL_RGBA32F); val z = java.nio.ByteBuffer.allocateDirect(1920 * 1080 * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN); val f = Planes(1920, 1080, 10, 1, 1, arrayOf<java.nio.ByteBuffer>(z, z, z), IntArray(3) { 3840 }, 0)
        fun ms(l: List<Grade>): Double { var sum = 0.0; for (k in 0..3) { e.load(f, PROXY_YUV); big.bind(); G.glFinish(); val t0 = System.nanoTime(); e.grade(Recipe(serial(*l.toTypedArray()), out = Output(Look.LOG)), 0f, false); G.glFinish(); if (k > 0) sum += (System.nanoTime() - t0) / 1e6 }; return sum / 3 }
        val rest = ms(emptyList()); val one = (ms(List(5) { Grade(exposure = .1f * (it + 1)) }) - rest) / 5
        val asked = g.copy(more = More(strokes = g.more.strokes), layers = listOf(l[0].copy(denoise = 0f, blur = 0f), l[1], l[2]))
        for ((n, x) in listOf("only a tool" to Grade(more = More(boost = .1f)), "key, two shapes and warper" to asked, "the same with a cleaned key" to asked.copy(layers = l), "with blur too" to g)) println("$n: %.1f times a plain node".format((ms(listOf(x)) - rest) / one))
        big.release(); e.release(); assertEquals(0, G.glGetError()); t.release()
    }

    /** The mask model gets the frame with its normal look: upright, rows from the top, red first. */
    @Test fun maskModelSeesTheFrame() {
        val f = File(System.getProperty("clips") ?: "/tmp/clips", "counter.mp4")
        val src = app.frame.media.FfmpegSource(f.path)
        val m = app.frame.Media("m", "", "counter.mp4", src.info.copy(rotation = 0), log = Log.REC709)
        app.frame.media.Frames(src, m, {}).use { x ->
            assertTrue(x.goTo(400_000)); val a = x.cut(app.frame.ai.Area.WHOLE).clone(); assertEquals(512 * 512 * 3, a.size)
            for (p in listOf(100, 200_000, 700_000)) assertEquals("grey at $p", a[p - p % 3], a[p - p % 3 + 2], 1.01f)
            val before = a.average(); assertTrue(x.next()); assertTrue("the next frame is a little brighter", x.cut(app.frame.ai.Area.WHOLE).average() - before in .2..4.0)
        }
    }
}
