import app.frame.*
import app.frame.color.*
import app.frame.gl.*
import app.frame.media.*
import app.frame.motion.*
import app.frame.sound.RATE
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.javacpp.BytePointer
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.*

/** Files as they come out, read back by FFmpeg, and the pictures drawn for them. */
class DeliverTest {
    private val clips = PipelineTest.clips
    private val dir = File("/tmp/deliver-test").apply { mkdirs() }
    private fun <T> written(name: String, f: (Int) -> T): File { val o = File(dir, name).apply { delete() }; RandomAccessFile(o, "rw").use { r -> f(java.io.FileDescriptor::class.java.getDeclaredField("fd").also { it.isAccessible = true }.getInt(r.fd)) }; return o }
    private fun run(vararg c: String): ByteArray { val p = ProcessBuilder(*c).redirectError(ProcessBuilder.Redirect.INHERIT).start(); return p.inputStream.readBytes().also { assertEquals(c.joinToString(" "), 0, p.waitFor()) } }
    private fun probe(f: File, what: String) = String(run("ffprobe", "-v", "error", "-show_entries", what, "-of", "default=nw=1", f.path)).trim()

    /** Bars of colors, given as ten-bit red, green and blue, and one that moves with time. */
    private val bars = listOf(listOf(940, 940, 940), listOf(1023, 0, 0), listOf(0, 1023, 0), listOf(0, 0, 1023), listOf(400, 300, 200), listOf(64, 64, 64), listOf(0, 0, 0), listOf(1023, 1023, 1023))
    private val W = 320; private val H = 180
    private fun picture(p: BytePointer, n: Int) { val b = p.asByteBuffer().order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer(); for (y in 0 until H) for (x in 0 until W) { val (r, g, l) = if (y < 40) List(3) { 100 + n * 18 } else bars[x / 40]; b.put(y * W + x, r or (g shl 10) or (l shl 20)) } }
    private fun tone(n: Int, from: Int) = FloatArray(n * 2) { (.4 * sin(2 * PI * (if (it % 2 == 0) 500 else 1000) * (from + it / 2) / RATE)).toFloat() }

    private fun moving(name: String, box: String, m: Moving, s: Sounding?, frames: Int = 50) = written(name) { fd -> FfmpegOut(fd, box, m, s).use { o ->
        val p = BytePointer(W * H * 4L); var heard = 0
        for (n in 0 until frames) { picture(p, n); o.picture(p); if (s != null) while (heard < (n + 1) * RATE / 25) { val k = min(700, (n + 1) * RATE / 25 - heard); o.sound(tone(k, heard), k); heard += k } }
        o.finish(); p.deallocate()
    } }

    @Test fun videoFilesKeepColorsLengthAndSound() {
        for ((name, by) in listOf("prores_ks" to 6, "libsvtav1" to 14)) for (kind in listOf(Master.SDR, Master.HDR10)) {
            val pro = name == "prores_ks"
            val f = moving("$name-$kind.${if (pro) "mov" else "mp4"}", if (pro) "mov" else "mp4", if (pro) Moving(name, W, H, Rate(25), AV_PIX_FMT_YUV422P10LE, kind, profile = 3) else Moving(name, W, H, Rate(25), AV_PIX_FMT_YUV420P10LE, kind, 4_000_000, options = av1(W, H, 8_000_000_000)), Sounding(if (pro) "pcm_s24le" else "aac", if (pro) 0 else 320_000))
            val says = probe(f, "stream=codec_name,pix_fmt,color_primaries,color_transfer,color_space,color_range,nb_frames,duration"); assertTrue(says, "nb_frames=50" in says)
            assertTrue(says, (if (kind.hdr) listOf("color_space=bt2020nc", "color_transfer=smpte2084", "color_primaries=bt2020") else listOf("color_space=bt709", "color_transfer=bt709", "color_primaries=bt709")).all { it in says })
            Regex("duration=([0-9.]+)").findAll(says).forEach { assertEquals(2.0, it.groupValues[1].toDouble(), .03) }
            // Back to red, green and blue by FFmpeg's own command, which reads the tags.
            val o = run("ffmpeg", "-v", "error", "-i", f.path, "-vf", "scale=in_color_matrix=${if (kind.hdr) "bt2020" else "bt709"}:in_range=tv:out_range=pc:flags=accurate_rnd+full_chroma_int,format=gbrp10le", "-f", "rawvideo", "-")
            fun at(n: Int, x: Int, y: Int) = List(3) { c -> val i = ((n * 3 + c) * W * H + y * W + x) * 2; (o[i].toInt() and 255) or (o[i + 1].toInt() shl 8) }.let { (g, b, r) -> listOf(r, g, b) }
            assertEquals(50 * W * H * 6, o.size); for (n in listOf(0, 24, 49)) { bars.forEachIndexed { i, c -> at(n, i * 40 + 20, 120).zip(c).forEach { (a, b) -> assertEquals("$name $kind frame $n, bar $i", b.toDouble(), a.toDouble(), by.toDouble()) } }; at(n, 100, 20).forEach { assertEquals("$name frame $n", 100.0 + n * 18, it.toDouble(), by.toDouble()) } }
            heard(f, if (pro) 0 else 1024 * 0, if (pro) 1e-5 else .02)
        }
    }
    private fun heard(f: File, late: Int, by: Double, sec: Int = 2) {
        val b = java.nio.ByteBuffer.wrap(run("ffmpeg", "-v", "error", "-i", f.path, "-f", "f32le", "-ac", "2", "-ar", "48000", "-")).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer(); val n = b.remaining() / 2
        assertEquals("$f", (sec * RATE).toDouble(), n.toDouble(), 1100.0); val t = tone(n, 0); var far = 0f; for (i in 4000 until (sec * RATE - 4000) * 2) far = max(far, abs(b[i + late * 2] - t[i])); assertTrue("$f is off by $far", far < by)
    }
    /** The encoder's own settings need 3.7 GB for this, which no phone gives an app for long. */
    @Test fun av1In4KFitsIntoMemory() {
        fun held() = File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }.filter { it.isDigit() }.toLong() / 1000
        val w = 3840; val h = 2160; val p = BytePointer(w * h * 4L); val b = p.asByteBuffer().asIntBuffer(); val r = java.util.Random(1); val before = held(); var most = 0L
        written("large.mp4") { fd -> FfmpegOut(fd, "mp4", Moving("libsvtav1", w, h, Rate(24), AV_PIX_FMT_YUV420P10LE, Master.SDR, 60_000_000, options = av1(w, h, 4_000_000_000)), null).use { o ->
            repeat(50) { n -> for (y in 0 until h step 2) { val k = r.nextInt(4096); for (x in 0 until w step 64) b.put(y * w + x, (x + n * 8 + k) and 0x3fffffff) }; o.picture(p); most = max(most, held()) }; o.finish(); most = max(most, held()) } }
        p.deallocate(); assertTrue("AV1 took ${most - before} MB", most - before < 1900)
    }
    @Test fun soundFiles() {
        for ((codec, box, by) in listOf(Triple("flac", "flac", 1e-6), Triple("aac", "ipod", .02))) heard(written("sound.$box") { fd -> FfmpegOut(fd, box, null, Sounding(codec, if (codec == "aac") 320_000 else 0)).use { o -> var at = 0; while (at < 2 * RATE) { val k = min(1000, 2 * RATE - at); o.sound(tone(k, at), k); at += k }; o.finish() } }, 0, by)
    }
    @Test fun stopsHalfway() { for (box in listOf("mov")) written("half.$box") { fd -> FfmpegOut(fd, box, Moving("prores_ks", W, H, Rate(25), AV_PIX_FMT_YUV422P10LE, Master.SDR), null).use { val p = BytePointer(W * H * 4L); picture(p, 0); it.picture(p); p.deallocate() } } }

    @Test fun singlePictures() {
        val v = floatArrayOf(0f, .1f, .25f, .5f, .75f, 1f)
        for (k in listOf(Format.PNG, Format.TIFF, Format.EXR)) for (m in listOf(Master.SDR, Master.HDR10)) {
            val f = File(dir, "one-$m.${k.ext}"); Pictures(k, 64, 36, m, 1000).use { p -> repeat(2) { f.writeBytes(p.make { y, r -> for (x in 0 until 64) { val a = v[x / 11]; r[x * 4] = a; r[x * 4 + 1] = a * y / 35; r[x * 4 + 2] = 1 - a; r[x * 4 + 3] = 1f } }) } }
            val o = java.nio.ByteBuffer.wrap(run("ffmpeg", "-v", "error", "-i", f.path, "-f", "rawvideo", "-pix_fmt", if (k == Format.EXR) "gbrpf32le" else "rgb48le", "-")).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            for (y in listOf(0, 17, 35)) for (x in 5 until 64 step 11) for (c in 0..2) { val a = v[x / 11]; val want = listOf(a, a * y / 35, 1 - a)[c]
                if (k == Format.EXR) { val got = o.getFloat((intArrayOf(2, 0, 1)[c] * 64 * 36 + y * 64 + x) * 4); val w = Pictures.linear(want, m, 1000); assertEquals("$m $x $y $c", w, got, w * .002f + 1e-5f) }
                else assertEquals("$k $x $y $c", want, (o.getShort((y * 64 + x) * 6 + c * 2).toInt() and 0xffff) / 65535f, 1.1f / 65535) }
        }
        assertEquals(1f, Pictures.linear(.5807f, Master.HDR10, 1000), .005f); assertEquals(1f, Pictures.linear(.75f, Master.HLG, 1000), .001f)
    }

    // ---- The pictures that go into them ----

    private val info = FfmpegSource(File(clips, "counter.mp4").path).use { it.info }
    private val m = Media("a", "u", "Counter.mp4", info)
    private val store = object : Sources { override fun open(m: Media) = FfmpegSource(File(clips, "counter.mp4").path); override fun cube(name: String) = null; override fun motion(id: Int) = null; override fun steadied(s: Segment, m: Media) = null; override fun masks(r: Renderer, m: Media, shown: () -> Long) {} }
    private val doc = Document(listOf(m)).let { d -> d.withTimeline(d.timeline.append(m)) }
    private fun shots(o: Order, times: List<Long>, d: Document = doc): List<FloatArray> { val (w, h) = o.size(d.timeline); return Drawing(store, d, o, w, h).use { x -> val t = Target(w, h, org.lwjgl.opengles.GLES30.GL_RGBA32F); times.map { us -> x.draw(us, 0f, false) { t.bind() }; t.bind(); PipelineTest.read(w, h) }.also { t.release() } } }
    private fun FloatArray.mean(w: Int, x: IntRange, y: IntRange) = y.sumOf { j -> x.sumOf { i -> this[(j * w + i) * 4 + 1].toDouble() } } / x.count() / y.count()

    @Test fun sizesShapesAndRates() {
        PipelineTest.gl(); val all = shots(Order(), List(50) { it * 40_000L }); val level = all.map { it.mean(640, 0..639, 100..200) }; assertTrue(level.zipWithNext().all { (a, b) -> b > a })
        // Another rate shows the frame that is nearest in time.
        val r = Rate(30); val o = Order(rate = r, side = 180); assertEquals(320 to 180, o.size(doc.timeline))
        shots(o, List(60) { r.us(it.toLong()) }).forEachIndexed { n, s -> val at = s.mean(320, 0..319, 50..100); val near = level.indices.minBy { abs(level[it] - at) }; assertEquals("frame $n", r.us(n.toLong()) / 40_000.0, near.toDouble(), .55) }
        // Taller: cut to it, or all of it with bars.
        val tall = Order(shape = 9 to 16, side = 180); assertEquals(180 to 320, tall.size(doc.timeline)); val cut = shots(tall, listOf(400_000L))[0]; assertEquals(level[10], cut.mean(180, 0..179, 0..319), .002)
        val bar = shots(tall.copy(fill = false), listOf(400_000L))[0]; assertEquals(0.0, bar.mean(180, 0..179, 0..100), 1e-4); assertEquals(level[10], bar.mean(180, 0..179, 115..205), .002); assertEquals(0.0, bar.mean(180, 0..179, 215..319), 1e-4)
        assertEquals(1080 to 1920, Order(shape = 9 to 16, side = 1080).size(doc.timeline)); assertEquals(1920 to 1080, Order(side = 1080).size(doc.timeline))
    }

    @Test fun ordersAndTheQueue() {
        val o = Order(Format.PRORES, 1080, 9 to 16, false, Rate(30000, 1001), false, 45, 2, Master.HLG, false, true, true, 1_000_000, 1_800_000, true, true, "x", true)
        for (x in Order.PRESETS.map { it.second } + o) assertEquals(x, Order.fromJson(JSONObject(x.toJson().toString())))
        assertEquals("01:01:01:12", frameTime(3_661_000_000 + 12 * 40_000, Rate(25)))
        val f = File(dir, "queue.json").apply { delete() }; val q = Orders(f); q.add(Task("1", "One", "1", o, doc).also { it.state = Task.State.DONE; it.files = listOf("content://1"); it.says = "ok" }); q.add(Task("2", "Two", "1", Order(), doc)); q.keep("Mine", o)
        val z = Orders(f); assertEquals(listOf(Task.State.DONE, Task.State.STOPPED), z.tasks.map { it.state }); assertEquals(o, z.tasks[0].order); assertEquals(listOf("content://1"), z.tasks[0].files); assertEquals(listOf("Mine" to o), z.own); z.drop("1"); z.forget("Mine"); assertEquals(1, Orders(f).tasks.size)
        val t = doc.timeline; val two = doc.withTimeline(t.append(m)); assertEquals(0L to 2_000_000L, Order().span(t)); assertEquals(1_000_000L to 1_800_000L, o.span(t)); assertEquals(0L to 2_000_000L, Order(fromUs = 5_000_000, toUs = 6_000_000).span(t))
        assertEquals(listOf(Triple("01 Counter", 1_000_000L, 2_000_000L), Triple("02 Counter", 2_000_000L, 3_000_000L)), Order(each = true, fromUs = 1_000_000, toUs = 3_000_000).parts(two))
    }
}
