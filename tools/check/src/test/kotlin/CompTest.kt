import app.frame.color.*
import app.frame.comp.*
import app.frame.comp.Kind
import app.frame.comp.Stroke
import app.frame.gl.*
import app.frame.motion.Motion
import app.frame.motion.Warp
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.lwjgl.BufferUtils
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import org.lwjgl.opengles.GLES30 as G
import app.frame.gl.Target

/** Composites: their graph, and what each tile makes. */
class CompTest {
    companion object {
        const val W = 320; const val H = 180
        lateinit var r: Renderer
        @BeforeClass @JvmStatic fun gl() { PipelineTest.gl(); r = PipelineTest.r }

        fun picture(w: Int = W, h: Int = H, f: (Float, Float) -> FloatArray): Target {
            val b = BufferUtils.createFloatBuffer(w * h * 4); for (y in 0 until h) for (x in 0 until w) { val c = f((x + .5f) / w, (y + .5f) / h); b.put(c[0]).put(c[1]).put(c[2]).put(c.getOrElse(3) { 1f }) }; b.flip()
            val t = Target(w, h, G.GL_RGBA16F); G.glBindTexture(G.GL_TEXTURE_2D, t.texture); G.glPixelStorei(G.GL_UNPACK_ALIGNMENT, 4); G.glPixelStorei(G.GL_UNPACK_ROW_LENGTH, 0); G.glTexSubImage2D(G.GL_TEXTURE_2D, 0, 0, 0, w, h, G.GL_RGBA, G.GL_FLOAT, b); return t
        }
        fun code(v: Double) = SLog3.encode(v).toFloat()
        /** Runs a composite over pictures with alpha in S-Log3, one for each track. */
        fun run(c: Comp, vararg p: Target, us: Long = 0, x: Composer = Composer(r), motion: Motion? = null, view: String? = null, alpha: Boolean = false, frameUs: Long = 40_000, shown: Long = us): FloatArray {
            val s = Scene(c, x, us, frameUs, us, 0, 4_000_000, W to H, { if (it == 7) motion else null }, view, alpha)
            val t = x.run(s, W, H, listOf(Feed(-1, "m", shown, W / H.toDouble()))) { row -> p[max(row, 0)] to { to: Target -> blit(p[max(row, 0)], to) } }
            t.bind(); val o = PipelineTest.read(W, H); assertEquals(0, G.glGetError()); return o
        }
        fun blit(a: Target, b: Target) { a.bind(); val f = IntArray(1); G.glGetIntegerv(G.GL_FRAMEBUFFER_BINDING, f); b.bind(); G.glBindFramebuffer(G.GL_READ_FRAMEBUFFER, f[0]); G.glBlitFramebuffer(0, 0, a.width, a.height, 0, 0, b.width, b.height, G.GL_COLOR_BUFFER_BIT, G.GL_NEAREST); G.glBindFramebuffer(G.GL_FRAMEBUFFER, 0); b.bind() }
        fun FloatArray.at(x: Double, y: Double) = (((y * H).toInt() * W + (x * W).toInt()) * 4).let { i -> copyOfRange(i, i + 4) }
        fun t(id: String, k: Kind, vararg ins: String?, what: String = "", v: Map<String, List<Float>> = emptyMap()) = Tile.of(id, k, what).let { t -> t.copy(ins = List(k.slots.size) { ins.getOrNull(it) }, v = t.v + v) }
        fun one(k: Kind, vararg v: Pair<String, List<Float>>, what: String = "", f: (Tile) -> Tile = { it }) = Comp(listOf(t("1", Kind.IN), f(t("2", k, *(if (k.ins.isEmpty()) emptyArray() else arrayOf("1")), what = what, v = v.toMap())), t("3", Kind.OUT, "2")))
        fun far(a: FloatArray, b: FloatArray) = a.indices.maxOf { abs(a[it] - b[it]) }
    }

    private val scene by lazy { picture { x, y -> floatArrayOf(.2f + .5f * x, .3f + .4f * y, .35f + .1f * sin(40 * x) * sin(30 * y)) } }

    @Test fun graphsStayInOrder() {
        val c = Comp.plain(); assertEquals(listOf("1", "2"), c.order("2").map { it.id })
        val m = c.add(t("3", Kind.BLUR), "1"); assertEquals("a new tile goes in between", listOf("1", "3", "2"), m.order("2").map { it.id }); assertEquals(m.tiles.first { it.id == "2" }.ins, listOf("3"))
        assertThrows(Knot::class.java) { m.link("3", "3", 0) }; assertThrows(Knot::class.java) { m.link("2", "3", 0) }
        assertEquals("the wire closes again", listOf("1"), m.without(setOf("3"))["2"]!!.ins); assertEquals("the result stays", 2, c.without(setOf("2")).tiles.size)
        val k = m.add(t("4", Kind.MASK, what = "ELLIPSE")).link("4", "3", 1); assertEquals("4", k["3"]!!.mask); assertEquals(null, k.without(setOf("4"))["3"]!!.mask)
        val tidy = k.tidy(); assertEquals("no two tiles share a place", tidy.tiles.size, tidy.tiles.map { it.x to it.y }.toSet().size); for (x in tidy.tiles) for (i in x.ins) if (i != null) assertTrue("wires run to the right", tidy[i]!!.x < x.x)
        // Groups keep their wires, get numbers of their own and take their place in the middle.
        val p = k.part(setOf("3", "4")); val (n, ids) = Comp.plain().insert(p, "1"); assertEquals(4, n.tiles.size); assertEquals(ids + setOf("1", "2"), n.tiles.map { it.id }.toSet()); assertEquals(listOf("1", "2"), listOf(n.order("2").first { it.kind == Kind.IN }.id, n.order("2").last().id)); assertEquals(4, n.order("2").size)
        for ((name, s) in STARTS) { assertTrue(name, s.order(s.out.id).size + s.tiles.count { it.kind == Kind.TRACK } >= s.tiles.size); val j = Comp.fromJson(org.json.JSONObject(s.toJson().toString())); assertEquals(name, s, j) }
        val l = Comp.layers(listOf(0, 1, 2)); assertEquals(2, l.tiles.count { it.kind == Kind.MERGE }); assertEquals(6, l.order(l.out.id).size)
    }

    @Test fun keysAndCorners() {
        val a = t("1", Kind.MASK, what = "CURVE").keyed(Tile.SHAPE, 0).let { it.layered(it.layer(1_000_000).copy(cx = .8f), 1_000_000) }
        assertEquals(.65f, a.layer(500_000).cx, 1e-4f); val n = a.layer(0).corners.size
        val b = a.cornered(500_000) { it.split(1) }; assertEquals(n + 1, b.layer(0).corners.size); assertEquals(n + 1, b.layer(700_000).corners.size); assertEquals(.65f, b.layer(500_000).cx, 1e-4f)
        assertEquals(b, Tile.fromJson(org.json.JSONObject(b.toJson().toString())))
        assertEquals(null, a.keyed(Tile.SHAPE, 0).keyed(Tile.SHAPE, 1_000_000).keys[Tile.SHAPE])
        val c = Comp(listOf(b.copy(track = 5, along = Along("9", since = 40), strokes = listOf(Stroke(Brush.CLONE, listOf(.1f, .2f, .3f, .4f), .02f, .5f, from = 100, to = 200))), t("2", Kind.OUT, "1")))
        val x = c.template(100); assertEquals(listOf(-100L, 999_900L), x["1"]!!.keys.getValue(Tile.SHAPE).keys.map { it.us }); assertEquals(0, x["1"]!!.track); assertEquals(b.keys, x.of(100)["1"]!!.keys); assertEquals(100L, x.of(100)["1"]!!.strokes[0].from)
        assertEquals(c, Comp.fromJson(org.json.JSONObject(c.toJson().toString()))); assertEquals(listOf(5), c.tracks)
    }

    /** A composite that does nothing leaves the finished picture as it was, whatever the clip was recorded in and however it lies. */
    @Test fun leavesThePictureAlone() {
        val e = Renderer(r); e.load(picture { x, y -> floatArrayOf(.25f + .45f * x, .3f + .3f * y, .35f + .1f * sin(40 * x) * sin(30 * y)) }); val m = Compositor()
        for (log in listOf(Log.SLOG3_CINE, Log.REC709, Log.SAMSUNG, Log.HLG)) for (rot in listOf(0, 90, 180)) {
            val (w, h) = if (rot == 90) H to W else W to H
            val rec = Recipe(serial(Grade(contrast = 1.2f, saturation = 1.3f)), Footage(log), Output(Look.SCREEN))
            fun go(c: Comp?) = PipelineTest.draw(w, h) { m.draw(listOf(Picture(e, rec, rot, w, h, scene = c?.let { Scene(it, Composer(r), 0, 40_000, 0, 0, 1_000_000, w to h) })), w to h, Box(0f, 0f, w.toFloat(), h.toFloat()), 0f, false) }
            val x = go(null); val y = go(Comp.plain()); val d = far(x, y); if (d >= .008) { val i = x.indices.maxBy { abs(x[it] - y[it]) }; println("$log $rot at ${i / 4 % w} ${i / 4 / w}: ${x.toList().subList(i / 4 * 4, i / 4 * 4 + 3)} ${y.toList().subList(i / 4 * 4, i / 4 * 4 + 3)}") }; assertTrue("$log $rot: $d", d < .008)
        }
    }

    @Test fun tilesMakeWhatTheySay() {
        val base = run(Comp.plain(), scene); assertEquals(.45f, base.at(.5, .5)[0], .003f)
        // Cropping, moving and mirroring.
        val crop = run(one(Kind.CROP, "left" to listOf(.25f)), scene); assertEquals(0f, crop.at(.2, .5)[3], 0f); assertEquals(1f, crop.at(.3, .5)[3], 0f); assertEquals(1f, crop.at(.999, .5)[3], 0f)
        val move = run(one(Kind.MOVE, "place" to listOf(.75f, .5f)), scene); assertEquals(0f, move.at(.2, .5)[3], 0f); assertEquals(base.at(.25, .5)[0], move.at(.5, .5)[0], .004f)
        val flip = run(one(Kind.MOVE, "flipX" to listOf(1f)), scene); for (x in listOf(.1, .4, .9)) assertEquals(base.at(1 - x, .3)[0], flip.at(x, .3)[0], .004f)
        val turn = run(one(Kind.MOVE, "angle" to listOf(90f), "size" to listOf(.5f)), scene); assertEquals("the left side turns to the top", base.at(.05, .5)[0], turn.at(.5, .5 - .45 * .5 * W / H)[0], .02f); assertEquals(0f, turn.at(.2, .5)[3], 0f)
        assertEquals(far(run(one(Kind.MOVE), scene), base), 0f, 1e-3f)
        assertEquals("nothing moves in a corner pin at the corners", 0f, far(run(one(Kind.PIN), scene), base), 2e-3f)
        val pin = run(one(Kind.PIN, "p1" to listOf(.5f, 0f), "p4" to listOf(.5f, 1f)), scene); assertEquals(0f, pin.at(.45, .5)[3], 0f); assertEquals(base.at(.5, .5)[0], pin.at(.75, .5)[0], .004f)
        // Laying over each other, and only in a mask.
        val red = one(Kind.BACK, "a" to listOf(1f, 0f, 0f)).tiles[1]
        val over = Comp(listOf(t("1", Kind.IN), red, t("4", Kind.MASK, what = "ELLIPSE"), t("3", Kind.MERGE, "1", "2", "4"), t("9", Kind.OUT, "3"))); val o = run(over, scene)
        val solid = run(Comp(listOf(red, t("9", Kind.OUT, "2"))), scene).at(.5, .5); val s = Display.scene(doubleArrayOf(1.0, 0.0, 0.0)); for (i in 0..2) assertEquals(code(s[i]), solid[i], .003f)
        assertEquals(solid[0], o.at(.5, .5)[0], .002f); assertEquals(base.at(.1, .1)[0], o.at(.1, .1)[0], 1e-4f)
        val half = run(over.change("3") { it.copy(v = mapOf("strength" to listOf(.5f), "light" to listOf(1f))) }, scene).at(.5, .5); val u = base.at(.5, .5)
        for (i in 0..2) assertEquals(((SLog3.decode(u[i].toDouble()) + SLog3.decode(solid[i].toDouble())) / 2), SLog3.decode(half[i].toDouble()), .02)
        // Area masks have the size that they say, soft or not.
        for ((n, want) in listOf("RECT" to .25 * H / W * 2 * .5, "ELLIPSE" to Math.PI * .25 * .25 * H / W)) for (f in listOf(0f, .1f)) {
            val a = run(Comp(listOf(t("1", Kind.MASK, what = n, v = mapOf("feather" to listOf(f))), t("2", Kind.OUT, "1"))), scene); assertEquals("$n $f", want, (0 until W * H).sumOf { a[it * 4 + 3].toDouble() } / W / H, want * .03) }
        val cut = run(Comp(listOf(t("1", Kind.IN), t("2", Kind.MASK), t("3", Kind.CUT, "1", "2", v = mapOf("side" to listOf(1f))), t("4", Kind.OUT, "3"))), scene); assertEquals(0f, cut.at(.5, .5)[3], 0f); assertEquals(1f, cut.at(.05, .5)[3], 0f)
        val two = Comp(listOf(t("1", Kind.MASK), t("2", Kind.MASK, "1", v = mapOf(Tile.SHAPE to listOf(.5f, .5f, .1f, .1f, 0f), "join" to listOf(1f))), t("3", Kind.OUT, "2"))); val ring = run(two, scene); assertEquals(0f, ring.at(.5, .5)[3], 0f); assertEquals(1f, ring.at(.4, .5)[3], 0f)
        // Colors, blurs and channels.
        val up = run(one(Kind.COLOR, "exposure" to listOf(1f)), scene).at(.6, .5); assertEquals(2 * SLog3.decode(base.at(.6, .5)[0].toDouble()), SLog3.decode(up[0].toDouble()), .04)
        val fx = run(one(Kind.EFFECT, "amount" to listOf(1f), what = "Film grain"), scene); assertEquals(0, G.glGetError()); assertEquals(1f, fx.at(.5, .5)[3], 0f)
        val dot = picture { x, _ -> if (x < .5f) floatArrayOf(.6f, .6f, .6f, 1f) else floatArrayOf(0f, 0f, 0f, 0f) }; for (z in listOf(.01f, .1f)) { val b = run(one(Kind.BLUR, "size" to listOf(z)), dot); assertEquals(1f, b.at(.5, .5)[3] + b.at(.499, .5)[3], .01f); val c = b.at(.5 + z / 2, .5); assertEquals("colors do not darken at a soft edge", .6f, c[0] / c[3], .004f) }
        val ch = run(one(Kind.CHANNELS, "red" to listOf(3f), "alpha" to listOf(5f)), scene); val c = ch.at(.3, .7); assertEquals(base.at(.3, .7)[2], c[0] / c[3], .004f); assertTrue(c[3] in .05f..95f)
        val lum = run(one(Kind.LUMA, "low" to listOf(.5f), "by" to listOf(1f)), scene); assertEquals(0f, lum.at(.05, .5)[3], 0f); assertEquals(1f, lum.at(.95, .5)[3], 0f)
        // What is off lets the picture through, and one can look at a tile in the middle or at its alpha.
        assertEquals(0f, far(run(one(Kind.CROP, "left" to listOf(.5f)) { it.copy(on = false) }, scene), base), 1e-3f); assertEquals(0f, far(run(one(Kind.CROP, "left" to listOf(.5f)), scene, view = "1"), base), 1e-3f)
        val al = run(one(Kind.CROP, "left" to listOf(.5f)), scene, alpha = true); assertEquals(code(0.0), al.at(.2, .5)[0], .001f); assertEquals(1f, al.at(.8, .5)[0], .003f)
    }

    /** A person with soft edges in front of a screen that is not lit evenly, put on another background. */
    @Test fun takesAGreenScreenAway() {
        fun cover(x: Float, y: Float): Double { val d = hypot((x - .5) * W / H, y - .5); val hair = .02 * sin(Math.atan2(y - .5, x - .5) * 40); return ((.3 + hair - d) / .06 + .5).coerceIn(0.0, 1.0) }
        fun screen(x: Float) = doubleArrayOf(.05, .32, .08).map { it * (.75 + .5 * x) }
        val skin = doubleArrayOf(.45, .28, .2); val back = doubleArrayOf(.1, .12, .3)
        val shot = picture { x, y -> val a = cover(x, y); val s = screen(x); FloatArray(4) { if (it == 3) 1f else code(skin[it] * a + s[it] * (1 - a)) } }
        val green = floatArrayOf(code(.05), code(.32), code(.08)).toList()
        fun error(c: Comp, light: Boolean): Pair<Double, Double> {
            val o = run(c, shot); var alpha = 0.0; var worst = 0.0
            for (y in 0 until H) for (x in 0 until W) { val i = (y * W + x) * 4; val u = (x + .5f) / W; val v = (y + .5f) / H; val a = cover(u, v); alpha += abs(o[i + 3] - a)
                val m = o[i + 3].toDouble(); if (m > 0) for (k in 0..2) { val f = SLog3.decode(o[i + k] / m); val got = f * m + back[k] * (1 - m); val want = skin[k] * a + back[k] * (1 - a); worst = max(worst, abs(SLog3.encode(got) - SLog3.encode(want))) } }
            return alpha / W / H to worst
        }
        val key = "screen" to green; val exact = arrayOf(key, "strength" to listOf(1f), "black" to listOf(0f), "white" to listOf(0f))
        val plated = Comp(listOf(t("1", Kind.IN), t("2", Kind.PLATE, "1", v = mapOf(key, "grow" to listOf(.03f))), t("3", Kind.CHROMA, "1", "2", v = mapOf(*exact)), t("4", Kind.OUT, "3")))
        val plate = run(plated, shot, view = "2"); val near = plate.at(.1, .5); val mid = plate.at(.5, .5); assertEquals(code(screen(.1f)[1]), near[1], .01f); assertEquals("the plate fills the place of the person", code(screen(.5f)[1]), mid[1], .02f)
        val (a, w) = error(plated, true); println("key with plate: alpha off by $a, colors by $w"); assertTrue("$a", a < .01); assertTrue("$w", w < .06)
        val (b, _) = error(one(Kind.CHROMA, key), true); println("key alone: alpha off by $b"); assertTrue("$b", b < .04)
        // The garbage mask takes away what is not wanted, and the other one keeps what the key would eat.
        val g = plated.copy(tiles = plated.tiles + t("5", Kind.MASK, v = mapOf(Tile.SHAPE to listOf(.5f, .5f, .1f, .5f, 0f))) + t("6", Kind.MASK, v = mapOf(Tile.SHAPE to listOf(.05f, .5f, .05f, .1f, 0f)))).link("5", "3", 2).link("6", "3", 3); val o = run(g, shot)
        assertEquals(0f, o.at(.5, .5)[3], .01f); assertEquals(1f, o.at(.05, .5)[3], .01f)
    }

    /** Text, masks, paint and pictures go along with what a tracker found, and stand still against it. */
    @Test fun goesAlongWithATracker() {
        val times = LongArray(5) { it * 40_000L }; val m = Motion("m", times, times.mapIndexed { i, _ -> Warp.of(i * .1, i * .05) })
        val track = t("8", Kind.TRACK, "1").copy(track = 7); val along = Along("8", since = 40_000)
        fun mid(o: FloatArray): Pair<Double, Double> { var x = 0.0; var y = 0.0; var n = 0.0; for (i in 0 until W * H) { val a = o[i * 4 + 3]; x += a * (i % W + .5); y += a * (i / W + .5); n += a }; return x / n / H to y / n / H }
        val mask = Comp(listOf(t("1", Kind.IN), track, t("2", Kind.MASK, v = mapOf(Tile.SHAPE to listOf(.4f, .4f, .1f, .1f, 0f))).copy(along = along), t("3", Kind.OUT, "2")))
        for (i in 1..4) { val (x, y) = mid(run(mask, scene, us = i * 40_000L, motion = m)); assertEquals(.4 * W / H + (i - 1) * .1, x, .01); assertEquals(.4 + (i - 1) * .05, y, .01) }
        val still = one(Kind.MOVE) { it.copy(along = along.copy(still = true)) }.let { it.copy(tiles = it.tiles + track) }; val b = run(Comp.plain(), scene); val s = run(still, scene, us = 80_000, motion = m); assertEquals(b.at(.6, .6)[0], s.at(.6 - .1 * H / W, .55)[0], .01f)
        val paint = Comp(listOf(t("1", Kind.IN), track, t("2", Kind.PAINT).copy(along = along, strokes = listOf(Stroke(Brush.COLOR, listOf(.4f, .4f), .05f, .1f))), t("3", Kind.OUT, "2"))); val (px, _) = mid(run(paint, scene, us = 120_000, motion = m)); assertEquals(.4 * W / H + .2, px, .01)
        // Motion blur is as long as the way that something goes while the shutter is open.
        val fast = t("2", Kind.MASK, v = mapOf(Tile.SHAPE to listOf(.2f, .5f, .02f, .2f, 0f), "feather" to listOf(0f), "shutter" to listOf(1f))).keyed(Tile.SHAPE, 0).let { it.layered(it.layer(0).copy(cx = 1f), 400_000) }; val o = run(Comp(listOf(fast, t("3", Kind.OUT, "2"))), scene, us = 200_000)
        val wide = (0 until W).count { o[(H / 2 * W + it) * 4 + 3] > .02f } / W.toDouble(); assertEquals(fast.layer(220_000).cx - fast.layer(180_000).cx + .04 * H / W, wide, .015)
    }

    @Test fun paintsClonesAndErases() {
        val c = one(Kind.PAINT) { it.copy(strokes = listOf(Stroke(Brush.COLOR, listOf(.2f, .5f, .4f, .5f), .05f, .2f, color = 0xFF0000), Stroke(Brush.CLONE, listOf(.7f, .5f), .06f, .1f, dx = -.4f), Stroke(Brush.ERASE, listOf(.2f, .5f), .05f, .1f), Stroke(Brush.COLOR, listOf(.9f, .9f), .05f, .1f, from = 0, to = 40_000))) }
        val b = run(Comp.plain(), scene); val o = run(c, scene); val red = Display.scene(doubleArrayOf(1.0, 0.0, 0.0)); assertEquals(code(red[0]), o.at(.35, .5)[0], .003f); assertEquals("a clone also takes what was painted", o.at(.31, .5)[0], o.at(.71, .5)[0], .003f)
        assertEquals(b.at(.2, .5)[0], o.at(.2, .5)[0], .002f); assertEquals(b.at(.5, .2)[1], o.at(.5, .2)[1], 0f); assertNotEquals(b.at(.9, .9)[0], o.at(.9, .9)[0], .05f); assertEquals("only in its frame", b.at(.9, .9)[0], run(c, scene, us = 40_000).at(.9, .9)[0], .002f)
    }

    /** Only what follows a change is made again. */
    @Test fun remembersWhatDidNotChange() {
        val c = Comp(listOf(t("1", Kind.IN), t("2", Kind.BLUR, "1"), t("3", Kind.BACK), t("4", Kind.MERGE, "2", "3"), t("5", Kind.OUT, "4"))); val x = Composer(r)
        run(c, scene, x = x); assertEquals(5, x.drawn); run(c, scene, x = x); assertEquals(5, x.drawn)
        run(c.change("3") { it.set("angle", listOf(3f), 0) }, scene, x = x); assertEquals("background, merge and result", 8, x.drawn)
        val y = Composer(r).also { it.keep = 1 }; val a = run(c, scene, x = y); assertEquals(0f, far(a, run(c, scene, x = x)), 0f); x.release(); y.release()
    }
}
