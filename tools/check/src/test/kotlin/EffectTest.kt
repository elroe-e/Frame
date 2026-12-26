import app.frame.color.*
import app.frame.gl.*
import app.frame.media.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.lwjgl.opengles.GLES30 as G
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*

/** Every effect against a picture that was looked at once and kept, and what each of the important ones promises. */
class EffectTest {
    companion object {
        @BeforeClass @JvmStatic fun gl() = PipelineTest.gl()
        private const val W = 320; private const val H = 180
        private val shots = File("/tmp/shots/fx").apply { mkdirs() }
    }
    private val r get() = PipelineTest.r
    private val rec709 = Footage(Log.REC709, Levels.AS_IS)

    /** A small scene: sky, a sun, a house with fine lines, skin, dark ground, colored lamps. In codes of ordinary video. */
    private fun scene(x: Double, y: Double): DoubleArray {
        fun d(cx: Double, cy: Double) = hypot((x - cx) * 16 / 9, y - cy)
        var c = doubleArrayOf(.25 + .35 * y, .42 + .3 * y, .72 + .15 * y)
        if (y > .66) c = doubleArrayOf(.16 + .1 * sin(x * 60) * sin(y * 90), .2, .12)
        if (x in .55.. .92 && y in .28.. .75) c = if (((x * 40).toInt() + (y * 24).toInt()) % 2 == 0) doubleArrayOf(.72, .62, .48) else doubleArrayOf(.3, .22, .18)
        if (d(.3, .5) < .16) c = doubleArrayOf(.80, .58, .46).map { it - .1 * (y - .5) / .16 + .03 * sin(x * 190) * sin(y * 170) }.toDoubleArray()
        if (d(.12, .15) < .05) c = doubleArrayOf(1.0, 1.0, .96)
        for (i in 0..3) if (d(.1 + i * .06, .85) < .012) c = listOf(doubleArrayOf(1.0, .3, .2), doubleArrayOf(.3, 1.0, .3), doubleArrayOf(.3, .5, 1.0), doubleArrayOf(1.0, 1.0, 1.0))[i]
        return c
    }
    /** Ten-bit planes of a picture given in codes of red, green and blue. */
    private fun planes(w: Int, h: Int, us: Long = 0, f: (Double, Double) -> DoubleArray): Planes {
        val b = List(3) { java.nio.ByteBuffer.allocateDirect(w * h * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN) }
        for (y in 0 until h) for (x in 0 until w) { val c = f((x + .5) / w, (y + .5) / h); val l = .2126 * c[0] + .7152 * c[1] + .0722 * c[2]
            listOf(l, (c[2] - l) / 1.8556 + 512 / 1023.0, (c[0] - l) / 1.5748 + 512 / 1023.0).forEachIndexed { i, v -> b[i].putShort((y * w + x) * 2, (v * 1023).roundToInt().coerceIn(0, 1023).toShort()) } }
        return Planes(w, h, 10, 1, 1, Array(3) { b[it] }, IntArray(3) { w * 2 }, us)
    }
    private val yuv = YuvToCode(true, false, 10, false)
    private fun node(type: String, vararg v: Pair<String, List<Float>>, us: Long = 0) = Node("1", tool = Tool.EFFECT, use = Use(type, v.toMap())).at(us)
    private fun shot(n: Node, w: Int = W, h: Int = H, e: Renderer = r) = PipelineTest.draw(w, h) { e.grade(Recipe(listOf(n), rec709, Output()), 0f, false) }
    private fun FloatArray.at(x: Int, y: Int, w: Int = W) = List(3) { this[(y * w + x) * 4 + it] }
    private fun png(o: FloatArray, w: Int, h: Int, f: File) = ImageIO.write(BufferedImage(w, h, 1).also { b -> for (y in 0 until h) for (x in 0 until w) { val c = o.at(x, y, w).map { (it.coerceIn(0f, 1f) * 255).roundToInt() }; b.setRGB(x, y, (c[0] shl 16) or (c[1] shl 8) or c[2]) } }, "png", f)

    /** A new picture is written to /tmp/shots/fx to look at. The kept ones are in resources/effects. */
    @Test fun looksAsItDid() {
        r.load(planes(W, H, f = ::scene), yuv); val plain = shot(Node("1")); png(plain, W, H, File(shots, "0 plain.png")); val bad = ArrayList<String>()
        for (t in Effects.built) {
            val o = shot(if (t.id == "Sharpen edges") node(t.id, "size" to listOf(1f)) else node(t.id, us = 1_240_000)); png(o, W, H, File(shots, "${t.id}.png")); val e = r.tryOut(t); if (e != null) { bad += "${t.id}: $e"; continue }
            val quiet = t.remember != null || t.id == "Dead pixels" // these need something to mend
            val far = plain.indices.maxOf { abs(o[it] - plain[it]) }; if (quiet != (far < .01)) bad += "${t.id} changes the picture by $far"
            val kept = javaClass.getResourceAsStream("/effects/${t.id}.png")?.use(ImageIO::read); if (kept == null) { bad += "${t.id} has no picture to compare with"; continue }
            var sum = 0.0; for (y in 0 until H) for (x in 0 until W) { val c = kept.getRGB(x, y); for (k in 0..2) sum += abs((c shr (16 - 8 * k) and 255) / 255.0 - o.at(x, y)[k].coerceIn(0f, 1f)) }
            (sum / W / H / 3).let { if (it > .004) bad += "${t.id} differs from its kept picture by ${"%.4f".format(it)}" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** How long each takes for a frame of 1080p here, beside a plain node. */
    @Test fun speed() {
        r.load(planes(1920, 1080, f = ::scene), yuv); val t = Target(1920, 1080, G.GL_RGBA16F)
        fun ms(f: (Int) -> Node): Double { t.bind(); val all = (0..2).map { i -> val t0 = System.nanoTime(); r.grade(Recipe(listOf(f(i)), rec709, Output()), 0f, false); G.glFinish(); (System.nanoTime() - t0) / 1e6 }; return all.drop(1).min() }
        val one = ms { Node("1", Grade(exposure = it * .1f + .1f)) }; val l = Effects.built.map { e -> e.id to ms { i -> node(e.id, *(e.knobs.firstOrNull { it.kind == Knob.Kind.NUMBER }?.let { k -> arrayOf(k.name to listOf(k.start[0] + (k.to - k.from) * .001f * (i + 1))) } ?: emptyArray()), us = i * 40_000L) } }
        println("1080p, plain node ${one.roundToInt()} ms: " + l.sortedByDescending { it.second }.joinToString { (n, v) -> "$n %.1f".format(v / one) }); t.release()
    }

    @Test fun noiseOverTimeGoes() {
        val q = java.util.Random(3); val e = Renderer(r); val o = ArrayList<FloatArray>()
        // The scene stands still with a box going through it, under strong noise that is new in every frame.
        fun frame(i: Int, dx: Double) = planes(W, H, i * 40_000L) { x, y -> val c = if (abs(x - .1 - i * .02) < .05 && abs(y - .8) < .1) doubleArrayOf(.9, .9, .2) else scene(x + dx, y); DoubleArray(3) { (c[it] + q.nextGaussian() * .03).coerceIn(0.0, 1.0) } }
        fun noise(a: FloatArray, dx: Double = 0.0): Double { val clean = run { e.load(planes(W, H) { x, y -> scene(x + dx, y) }, yuv); shot(Node("1"), e = e) }; var s = 0.0; var n = 0; for (y in 20 until 110) for (x in 60 until 160) { s += (a.at(x, y)[1] - clean.at(x, y)[1]).toDouble().pow(2); n++ }; return sqrt(s / n) }
        for ((name, dx) in listOf("still" to 0.0, "pan" to 2.0 / W)) {
            val x = Renderer(r); var last = FloatArray(0); var raw = FloatArray(0)
            for (i in 0 until 14) { x.load(frame(i, dx * i), yuv); last = shot(node("Less noise over time", "amount" to listOf(1f), us = i * 40_000L), e = x); if (i == 13) raw = shot(Node("1"), e = x) }
            val a = noise(raw, dx * 13); val b = noise(last, dx * 13); println("noise $name: %.4f to %.4f".format(a, b)); png(last, W, H, File(shots, "time $name.png")); png(raw, W, H, File(shots, "time $name raw.png")); assertTrue("$name $a $b", b < a * (if (dx == 0.0) .4 else .6))
            // The box is where it belongs, without a trail.
            val at = ((.1 + 13 * .02) * W).toInt(); assertTrue(last.at(at, 144).toString(), last.at(at, 144)[2] < .5f && last.at(at, 144)[0] > .75f); val trail = last.at(at - 30, 138); val was = raw.at(at - 30, 138); assertTrue("$trail $was", trail[0] < .45f)
        }
    }

    @Test fun flickerAndSinglePoints() {
        val e = Renderer(r); val e2 = Renderer(r); val out = ArrayList<Float>(); val was = ArrayList<Float>()
        for (i in 0 until 40) { val f = planes(64, 36) { x, y -> scene(x, y).map { it * (1 + .08 * sin(i * 2.1)) }.toDoubleArray() }; e.load(f, yuv); e2.load(f, yuv); val o = shot(node("Less flicker", us = i * 40_000L), 64, 36, e); val p = shot(Node("1"), 64, 36, e2); if (i >= 25) { out += o.at(20, 6, 64)[1]; was += p.at(20, 6, 64)[1] } }
        assertTrue("${out.max() - out.min()} of ${was.max() - was.min()}", out.max() - out.min() < (was.max() - was.min()) * .2f)
        r.load(planes(64, 36) { x, y -> if ((x * 64).toInt() == 30 && (y * 36).toInt() == 10) doubleArrayOf(1.0, .1, .1) else doubleArrayOf(.4, .5, .6) }, yuv); val o = shot(node("Dead pixels"), 64, 36); assertEquals(o.at(10, 10, 64)[0], o.at(30, 10, 64)[0], .004f)
    }

    /** Masks, strength, other color spaces and a part of the picture. */
    @Test fun worksLikeAnyNode() {
        r.load(planes(W, H, f = ::scene), yuv); val plain = shot(Node("1")); val all = shot(node("Mosaic"))
        fun far(a: FloatArray, b: FloatArray, x: IntRange) = x.maxOf { i -> (40..140).maxOf { j -> (0..2).maxOf { abs(a.at(i, j)[it] - b.at(i, j)[it]) } } }
        val half = Layer(shape = Shape.RECT, cx = .25f, cy = .5f, rx = .25f * 16 / 9, ry = .6f, feather = 0f)
        val m = shot(node("Mosaic").copy(grade = Grade(layers = listOf(half)))); assertEquals(0f, far(m, all, 5..150), .002f); assertEquals(0f, far(m, plain, 170..310), .002f)
        val s = shot(node("Mosaic").copy(strength = .5f)); assertTrue(far(s, all, 200..280) > .05f && far(s, plain, 200..280) > .05f)
        // At work in another space, the same light comes out.
        val space = listOf(Node("0", tool = Tool.SPACE, from = Log.SLOG3_CINE, to = Log.LOGC3), node("Blur").copy(inputs = listOf("0")), Node("2", inputs = listOf("1"), tool = Tool.SPACE, from = Log.LOGC3, to = Log.SLOG3_CINE))
        val a = PipelineTest.draw(W, H) { r.grade(Recipe(space, rec709, Output()), 0f, false) }; assertEquals(0f, far(a, shot(node("Blur")), 10..300), .004f)
        // Enlarged, a part of the picture is the same as in the whole.
        val mixer = Compositor(); val n = node("Mirror", "how" to listOf(4f)); fun view(f: Box) = PipelineTest.draw(W, H) { mixer.draw(listOf(Picture(r, Recipe(listOf(n), rec709, Output()), 0, W, H)), W to H, f, 0f, false) }
        val whole = view(Box(0f, 0f, W * 1f, H * 1f)); val large = view(Box(-W * 1f, -H * 1f, W * 3f, H * 3f)); assertEquals(whole.at(160, 100)[0], large.at(160, 120)[0], .06f)
        assertEquals(0f, far(whole, shot(n), 5..310), .002f)
    }

    /** Round corners, a border and a shadow around a small picture over a grey one. */
    @Test fun cornersBorderAndShadow() {
        val e = Renderer(r); e.load(planes(W, H, f = ::scene), yuv); val g = Renderer(r); g.load(planes(W, H) { _, _ -> doubleArrayOf(.6, .6, .6) }, yuv); val out = Recipe(emptyList(), rec709, Output())
        val p = app.frame.Posed.REST.copy(zoom = .5f, decor = app.frame.Decor(.4f, .02f, 0xff2020, .8f, .06f, .05f, 45f)); val m = Compositor()
        fun of(p: app.frame.Posed) = PipelineTest.draw(W, H) { m.draw(listOf(Picture(g, out, 0, W, H), Picture(e, out, 0, W, H, pose = p)), W to H, Box(0f, 0f, W * 1f, H * 1f), 0f, false) }
        val o = of(p); png(o, W, H, File("/tmp/shots/decor.png")); val grey = o.at(5, 5)[0]
        assertEquals("the corner is cut", grey, o.at(82, 47)[0], .02f); assertTrue("border ${o.at(160, 47)}", o.at(160, 47)[0] > .9f && o.at(160, 47)[1] < .3f); assertTrue("shadow ${o.at(160, 142)}", o.at(160, 142)[0] < grey - .15f); assertEquals("none on the other side", grey, o.at(160, 38)[0], .03f)
        val q = of(p.copy(decor = null)); assertEquals("the middle stays", q.at(120, 100)[1], o.at(120, 100)[1], .01f)
    }

    @Test fun readsTheLanguage() {
        val t = EffectType.read("effect \"My tint\" Own\nsays \"x\"\nnumber a \"A\" 0 1 .5\ncolor c \"C\" 1 0 0\n// note { \nsoft b = (a + 1) * .01 / 2 - 0\npass d 4 { return b(uv); }\npicture {\n  if (a > .2) { return d(uv)*c; }\n  return image(uv);\n}")
        assertEquals(listOf("b", "d", "picture"), t.parts.map { it.name }); assertEquals(.0075f, (t.parts[0] as EffectType.Soft).sigma(mapOf("a" to .5f)), 1e-6f); assertNull(r.tryOut(t)); assertFalse(t.moves)
        fun wrong(s: String) = assertThrows(EffectType.Companion.Wrong::class.java) { EffectType.read(s) }.message!!
        assertTrue("Line 2" in wrong("effect \"x\"\nnumbr a")); assertTrue("closed" in wrong("effect \"x\"\npicture {\nreturn vec3(0);")); assertTrue("taken" in wrong("effect \"x\"\nnumber time \"T\" 0 1 0")); assertTrue(wrong("effect \"x\"\nsoft b = q*2\npicture { return b(uv); }").contains("\"q\""))
        assertNull("the one in EFFECTS.md", r.tryOut(EffectType.read(File("../../EFFECTS.md").readText().substringAfter("    effect ").substringBefore("\n\n## ").let { "effect " + it.replace("\n    ", "\n") })))
        assertNotNull(r.tryOut(EffectType.read("effect \"x\"\npicture { return nothing(uv); }")))
        val dir = File("/tmp/fx-test").apply { deleteRecursively() }; val o = Effects.add(dir, t.source); assertEquals("own:My tint", o.id); assertEquals(o, Effects["own:My tint"]); Effects.remove(dir, o.id); assertNull(Effects["own:My tint"])
        // Someone's effect that is not on this phone leaves the picture as it is.
        r.load(planes(W, H, f = ::scene), yuv); assertArrayEquals(shot(Node("1")), shot(node("own:gone")), .002f)
        // Keys.
        val n = node("Blur").used("size", listOf(.2f), 0, true).used("size", listOf(.6f), 1_000_000); assertEquals(.4f, n.useAt(500_000).v["size"]!![0], 1e-4f); assertEquals(n, Node.fromJson(JSONObject(n.toJson().toString()))); assertEquals(.4f, n.at(500_000).use!!.v["size"]!![0], 1e-4f); assertTrue(n.at(500_000).keys.isEmpty())
        assertEquals(listOf(0L), n.unkeyed(1_000_000).times); assertEquals(.2f, n.unkeyed(1_000_000).unkeyed(0).useAt(7).v["size"]!![0], 1e-4f); assertEquals(3, n.keyed(500_000).times.size)
        assertEquals("every one is there once", Effects.built.size, Effects.built.map { it.id }.toSet().size); assertTrue(Effects.built.all { it.says.isNotEmpty() })
    }
}
