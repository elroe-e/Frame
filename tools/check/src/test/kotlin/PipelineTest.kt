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
    private fun reference(g: Grade, code: DoubleArray): DoubleArray {
        val p = GradeParams(g); val b = 95 / 1023.0; val w = doubleArrayOf(.2126, .7152, .0722)
        var c = (p.lin * DoubleArray(3) { SLog3.decode(code[it] * p.codeScale + p.codeAdd) }).map { SLog3.encode(it) }.toDoubleArray()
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
        if (g.look == Look.REC709) {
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
            val o = draw(w, h) { r.grade(Grade(look = Look.LOG), null, 0f, toSurface = false) }
            var e = 0f
            // The top half is a grey ramp: luma code = x % 1024.
            for (x in 0 until w) if (x % 1024 in 2..1021) for (k in 0..2) e = max(e, abs(o[(10 * w + x) * 4 + k] - x % 1024 / 1023f))
            draw(w, h) { r.copy(false) }.let { c -> println(listOf(100, 420, 900, 1000).map { c[(10 * w + it) * 4] * 1023 to o[(10 * w + it) * 4] * 1023 }) }; println(GradeParams(Grade()).curves.let { listOf(it[400], it[2000], it[4092]) }); println("$name grey ramp error ${e * 1023} codes"); assertTrue(e * 1023 < .6)
            var n = 1; var last = 0L; while (true) { val q = s.next() ?: break; assertTrue(q.timeUs > last); last = q.timeUs; n++ }
            assertEquals(12, n)
        }
    }

    @Test fun shaderMatchesReference() {
        val w = 64; val h = 64; val rnd = Random(3)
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
                listOf(c, Curve(), c, Curve()), if (n % 3 == 0) Gamut.S_GAMUT3 else Gamut.S_GAMUT3_CINE, n % 5 == 0, if (n % 2 == 0) Look.REC709 else Look.LOG)
            val o = draw(w, h) { r.grade(g, null, 0f, toSurface = false) }
            var e = 0.0; var where = 0
            for (i in 0 until w * h) { val q = reference(g, DoubleArray(3) { src[i * 4 + it].toDouble() }); for (k in 0..2) { // Close to black the display curve is so steep that only the linear difference is meaningful.
                val v = o[i * 4 + k].toDouble(); val x = if (g.look == Look.REC709 && abs(q[k].pow(2.4) - v.pow(2.4)) < 1e-4) 0.0 else abs(q[k] - v); if (x > e) { e = x; where = i } } }
            assertTrue("grade $n off by ${e * 1023} codes at ${src.slice(where * 4..where * 4 + 2)} $g", e < 1.5 / 1023)
        }
    }

    @Test fun rec709LookIsSensible() {
        fun grey(stops: Double) = reference(Grade(), DoubleArray(3) { SLog3.encode(.18 * 2.0.pow(stops)) })[0]
        println((-6..7).joinToString { "$it:%.3f".format(grey(it.toDouble())) })
        assertEquals(.11.pow(1 / 2.4), grey(0.0), .002)
        for (s in -6..6) assertTrue(grey(s + 1.0) >= grey(s.toDouble()))
    }

    @Test fun lutsAndLevels() {
        val n = 33
        val txt = StringBuilder("TITLE \"x\"\nLUT_3D_SIZE $n\n")
        for (b in 0 until n) for (g in 0 until n) for (q in 0 until n) txt.append("${1 - q / 32f} ${g / 32f} ${b / 64f}\n")
        val cube = Cube.parse(txt.toString().byteInputStream())
        val src = draw(64, 64) { load(); r.copy(false) }
        val o = draw(64, 64) { load(); r.grade(Grade(look = Look.LUT), cube, 0f, toSurface = false) }
        for (i in 0 until 64 * 64) { val s = FloatArray(3) { src[i * 4 + it].coerceIn(0f, 1f) }
            assertEquals(1 - s[0], o[i * 4], 1.5e-3f); assertEquals(s[1], o[i * 4 + 1], 1.5e-3f); assertEquals(s[2] / 2, o[i * 4 + 2], 1.5e-3f) }
        assertThrows(IllegalArgumentException::class.java) { Cube.parse("LUT_3D_SIZE 2\n0 0 0\n".byteInputStream()) }
        // Grey code 420 stays 420 for full- and video-flagged camera files; proxies expand back.
        fun y(full: Boolean, exp: Boolean, code: Double) = YuvToCode(full, false, 10, exp).let { m -> (m.matrix * DoubleArray(3) { (if (it == 0) code else 512.0) / 1023 - m.offset[it] })[1] + m.add }
        assertEquals(420 / 1023.0, y(true, false, 420.0), 1e-9); assertEquals(420 / 1023.0, y(false, false, 420.0), 1e-9)
        assertEquals(420 / 1023.0, y(false, true, 64 + 876 * 420 / 1023.0), 1e-9)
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
        FfmpegAudio.read(File(clips, "rotated.mp4").path, -1) { b -> n += b.size; java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { while (it.hasRemaining()) peak = max(peak, abs(it.get().toInt())) } }
        println("sound: ${n / 4} frames, peak $peak"); assertEquals(48000.0, n / 4.0, 1200.0); assertTrue(peak in 2800..3000)
        // 90 degrees: the stored bottom-left corner lands at the display's top left.
        val d = Array<java.nio.ByteBuffer>(3) { p -> java.nio.ByteBuffer.allocateDirect(8) .order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> for (i in 0..3) b.putShort(i * 2, (if (p == 0) 200 + 100 * i else 512).toShort()) } }
        r.load(Planes(2, 2, 10, 1, 1, d, IntArray(3) { 4 }, 0), YuvToCode(true, false, 10, false))
        val o = draw(2, 2) { r.grade(Grade(look = Look.LOG), null, 0f, toSurface = false, rotation = 90) }
        assertEquals(listOf(400, 200, 500, 300), (0..3).map { (o[it * 4] * 1023).roundToInt() })
        val s = draw(2, 2) { r.grade(Grade(look = Look.LOG), null, 0f, toSurface = true) }
        assertEquals("surfaces are bottom-up", listOf(400, 500, 200, 300), (0..3).map { (s[it * 4] * 1023).roundToInt() })
    }

    @Test fun readsThroughDescriptor() {
        // Same route the app uses for files picked on the phone.
        val raf = java.io.RandomAccessFile(File(clips, "hevc422.mp4"), "r")
        val fd = java.io.FileDescriptor::class.java.getDeclaredField("fd").also { it.isAccessible = true }.getInt(raf.fd)
        FfmpegSource("", fd).use { assertNotNull(it.next()) }
    }
}
