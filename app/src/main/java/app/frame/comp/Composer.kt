package app.frame.comp

import android.opengl.GLES30 as GL
import app.frame.color.Corner
import app.frame.color.Effects
import app.frame.color.Footage
import app.frame.color.Knob
import app.frame.color.Layer
import app.frame.color.Levels
import app.frame.color.Log
import app.frame.color.Look
import app.frame.color.Node
import app.frame.color.Output
import app.frame.color.Param
import app.frame.color.Recipe
import app.frame.color.Shape
import app.frame.color.Tool
import app.frame.color.Use
import app.frame.color.Grade
import app.frame.gl.Program
import app.frame.gl.Renderer
import app.frame.gl.Target
import app.frame.gl.direct
import app.frame.gl.newTexture
import app.frame.motion.Motion
import app.frame.motion.Warp
import app.frame.text.Letters
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

/** Where the frames of a tracked file are in the picture of a composite. [shown] is the time in the file of the frame that is there, and [place] takes heights of the file's picture to heights of the composite's. */
class Feed(val row: Int, val media: String, val shown: Long, val aspect: Double, val place: Warp = Warp.NONE)

/** A composite at one moment. */
class Scene(
    val comp: Comp, val composer: Composer,
    /** The time that its keys count in, how long a frame is there, and the moment for effects that move by themselves. */
    val us: Long, val frameUs: Long,
    /** The timeline's time, and from when to when the clip is there, by which text comes and goes. */
    val at: Long, val from: Long, val to: Long,
    val canvas: Pair<Int, Int>, val motion: (Int) -> Motion? = { null },
    /** Shows what leaves this tile instead of the result, or how much of each place is there. */
    val view: String? = null, val alpha: Boolean = false,
)

/** Draws composites. It remembers what every tile made last, so that only what changed is made again. One for each clip, on the thread that draws. */
class Composer(private val with: Renderer) {
    private class Kept { var key: Any? = null; var stamp = 0; var pic: Target? = null; var made = -1; var fresh = false }
    private val kept = HashMap<String, Kept>()
    private var stamps = 0
    private val pool = ArrayList<Target>()
    /** Engines of the tiles that have one, for colors, effects and letters. */
    private val engines = HashMap<String, Renderer>()
    private val letters = HashMap<String, Pair<Any, Letters>>()
    /** Grades the result. */
    val after by lazy { Renderer(with) }
    private val side by lazy { Renderer(with).also { it.keep = 0 } }
    /** How many pictures that change with every frame may stay when they are not needed. */
    var keep = 8
    /** Tiles drawn so far, for the tests. */
    var drawn = 0; private set
    private var lines = 0
    private var w = 0; private var h = 0

    private fun take(w: Int = this.w, h: Int = this.h) = pool.indexOfLast { it.width == w && it.height == h }.let { if (it < 0) null else pool.removeAt(it) } ?: Target(w, h, GL.GL_RGBA16F)
    private fun give(t: Target?) { if (t == null) return; pool += t; while (pool.size > 5) pool.removeAt(0).release() }
    private fun <T> with(vararg t: Target, f: () -> T): T = try { f() } finally { t.forEach(::give) }

    fun release() {
        kept.values.forEach { it.pic?.release() }; kept.clear(); pool.forEach { it.release() }; pool.clear(); engines.values.forEach { it.release() }; engines.clear(); after.release(); side.release()
        small?.release(); small = null; if (lines != 0) GL.glDeleteTextures(1, intArrayOf(lines), 0); lines = 0
    }

    // ---- Colors ----

    /** Turns the loaded picture of an engine into S-Log3 codes with [alpha], or all of it. */
    private fun home(r: Renderer, f: Footage, rotation: Int, alpha: Target?, into: Target) {
        val raw = take(into.width, into.height); raw.bind()
        r.codes(Recipe(emptyList(), f, Output(Look.LOG)), rotation)
        pass(into, PREMULTIPLY, listOf(raw, alpha ?: raw)) { it.set("uAll", if (alpha == null) 1 else 0) }
        give(raw)
    }
    /** A picture whose alpha is on its own, in the codes of [log]. */
    fun home(t: Target, log: Log, into: Target) { side.load(t); home(side, Footage(log, Levels.AS_IS), 0, t, into) }
    /** The loaded frame of a file. */
    fun home(r: Renderer, f: Footage, rotation: Int, into: Target) = home(r, f, rotation, null, into)

    /** The other way round: into the codes of [log], with the alpha on its own. The one who gets it brings it back by [back]. */
    fun away(t: Target, log: Log): Target {
        val a = take(t.width, t.height); pass(a, BARE, listOf(t)) {}
        if (log == Log.SLOG3_CINE) return a
        side.load(a); val b = take(t.width, t.height); b.bind()
        side.codes(Recipe(listOf(Node("1", tool = Tool.SPACE, from = Log.SLOG3_CINE, to = log)), Footage(Log.SLOG3_CINE, Levels.AS_IS), Output(Look.LOG)))
        val c = take(t.width, t.height); pass(c, WITH_ALPHA, listOf(b, t)) {}
        give(a); give(b); return c
    }
    fun back(t: Target) = give(t)

    // ---- Drawing ----

    private fun pass(into: Target, code: String, from: List<Target>, set: (Program) -> Unit) {
        val p = with.own(code); into.bind(); GL.glUseProgram(p.id)
        from.forEachIndexed { i, t -> GL.glActiveTexture(GL.GL_TEXTURE0 + i); GL.glBindTexture(GL.GL_TEXTURE_2D, t.texture); p.set("t$i", i) }
        p.set("uSize", into.width.toFloat(), into.height.toFloat()); p.set("uAspect", w.toFloat() / h); set(p)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }

    private var small: Target? = null
    /** A copy with smaller ones of itself, for shrinking without losing pixels. */
    private fun shrunk(t: Target): Target {
        val s = small?.takeIf { it.width == t.width && it.height == t.height } ?: run { small?.release(); Target(t.width, t.height, GL.GL_RGBA16F, true).also { small = it } }
        pass(s, SAME, listOf(t)) {}; s.shrink(); return s
    }

    /** Softens by [sigma] pixels into a new picture. A wide blur is made from a smaller one. */
    private fun soft(t: Target, sigma: Float): Target {
        var s = t; var div = 1
        while (sigma / div > 4 && minOf(s.width, s.height) > 8) { val n = take((s.width + 1) / 2, (s.height + 1) / 2); pass(n, SAME, listOf(s)) {}; if (s !== t) give(s); s = n; div *= 2 }
        for (k in 0..1) { val n = take(s.width, s.height); val from = s; pass(n, SOFT, listOf(from)) { it.set("uSigma", sigma / div); it.set("uWay", 1f - k, k.toFloat()) }; if (s !== t) give(s); s = n }
        if (div == 1) return s
        val n = take(t.width, t.height); pass(n, SMOOTH, listOf(s)) {}; give(s); return n
    }

    /**
     * Makes the composite, [wide] by [high] pixels. [input] gives a stamp for the picture of a track, which has to be another one when the picture is, and a
     * function that draws it. The picture stays until the next time.
     */
    fun run(c: Scene, wide: Int, high: Int, feeds: List<Feed>, input: (Int) -> Pair<Any, (Target) -> Unit>): Target {
        again = { view -> run(Scene(c.comp, c.composer, c.us, c.frameUs, c.at, c.from, c.to, c.canvas, c.motion, view), wide, high, feeds, input) }
        if (wide != w || high != h) { kept.values.forEach { it.pic?.release() }; kept.clear(); pool.forEach { it.release() }; pool.clear(); w = wide; h = high }
        val end = c.comp[c.view] ?: c.comp.out; val all = c.comp.order(end.id)
        kept.keys.filter { k -> k != VIEW && all.none { it.id == k } }.forEach { give(kept.remove(it)!!.pic); engines.remove(it)?.release(); letters.remove(it) }
        // First what is new, then only what is needed for that.
        val draw = HashMap<String, (Target) -> Unit>()
        for (t in all) {
            val k = kept.getOrPut(t.id, ::Kept); val v = t.values(c.us); val move = warp(c, t, feeds, c.us)
            val from = when { t.kind == Kind.IN -> input(t.row).let { (s, d) -> draw[t.id] = d; s }
                t.kind == Kind.TEXT -> moment(c, t); t.kind == Kind.PAINT -> t.strokes.filter { c.us + NEAR >= it.from && c.us < it.to }
                else -> null }
            val clock = if (t.effect?.moves == true || t.moves && (v["shutter"]?.get(0) ?: 0f) > 0) c.us else 0L
            val key = listOf(t.kind, t.on, t.what, v, from, clock, move?.m?.toList(), t.ins.map { i -> i?.let { kept[it]?.stamp } })
            k.fresh = k.key != key; if (k.fresh) { k.key = key; k.stamp = ++stamps }
        }
        val uses = HashMap<String, Int>(); val busy = HashSet<String>()
        fun count(id: String) { val k = kept.getValue(id); uses[id] = (uses[id] ?: 0) + 1; if (k.pic != null && k.made == k.stamp || !busy.add(id)) return; c.comp[id]!!.ins.forEach { if (it != null) count(it) } }
        count(end.id)
        for (t in all) { if (t.id !in busy) continue
            val k = kept.getValue(t.id); val into = k.pic ?: take(); k.pic = into
            make(c, t, feeds, t.ins.map { i -> i?.let { kept.getValue(it).pic } }, into, draw[t.id]); k.made = k.stamp; drawn++
            for (i in t.ins) if (i != null) { uses[i] = uses.getValue(i) - 1; if (uses[i] == 0) spare(i) }
        }
        val p = kept.getValue(end.id).pic!!
        if (!c.alpha) return p
        val k = kept.getOrPut(VIEW, ::Kept); val into = k.pic ?: take(); k.pic = into; pass(into, AS_ALPHA, listOf(p)) {}
        return into
    }
    private var again: ((String) -> Target)? = null
    /** The color that leaves the tile [id] at a place of the picture, as S-Log3 codes, or null where nothing is. For the frame that was drawn last. */
    fun look(id: String, x: Float, y: Float): FloatArray? {
        val t = again?.invoke(id) ?: return null; t.bind(); val n = minOf(5, t.width, t.height); val b = java.nio.ByteBuffer.allocateDirect(n * n * 16).order(java.nio.ByteOrder.nativeOrder())
        GL.glReadPixels((x * t.width).toInt().coerceIn(n / 2, t.width - n + n / 2) - n / 2, (y * t.height).toInt().coerceIn(n / 2, t.height - n + n / 2) - n / 2, n, n, GL.GL_RGBA, GL.GL_FLOAT, b)
        val f = FloatArray(n * n * 4).also { b.asFloatBuffer().get(it) }; val s = FloatArray(4) { c -> (0 until n * n).sumOf { f[it * 4 + c].toDouble() }.toFloat() }
        return if (s[3] < .05f * n * n) null else FloatArray(3) { s[it] / s[3] }
    }
    /** Lets go of a picture that changes with every frame when there are too many of them. Those that stay the same are worth keeping. */
    private fun spare(id: String) { val k = kept.getValue(id); if (!k.fresh) return; if (kept.values.count { it.pic != null && it.fresh } > keep) { give(k.pic); k.pic = null } }

    private fun moment(c: Scene, t: Tile): Any? { val x = t.title ?: return null; val key = listOf(x, c.canvas, c.from, c.to); val l = letters[t.id]?.takeIf { it.first == key }?.second ?: Letters(c.canvas, x, c.from, c.to).also { letters[t.id] = key to it }; return l.key(c.at, w, h) }

    private fun engine(id: String) = engines.getOrPut(id) { Renderer(with).also { it.keep = 0 } }

    // ---- Movement ----

    /** Where the tracker that a tile goes along with has moved since, in heights of the picture. */
    private fun warp(c: Scene, t: Tile, feeds: List<Feed>, us: Long): Warp? = way(c.comp, t, c.motion, w.toDouble() / h) { m -> feeds.firstOrNull { it.media == m }?.let { it.shown + us - c.us to it.place } }
    private fun place(t: Tile, us: Long) = place(t, us, w.toDouble() / h)


    private fun Program.warps(n: String, l: List<Warp>) = GL.glUniformMatrix3fv(this[n], l.size, false, l.flatMap { it.shares(w.toDouble() / h).toList() }.toFloatArray(), 0)

    /** The moments within a frame that motion blur is made of. */
    private fun shutter(c: Scene, t: Tile): List<Long> { val s = t.number("shutter", c.us); return if (s <= 0 || !t.moves) listOf(c.us) else List(BLURS) { c.us + (((it + .5) / BLURS - .5) * s * c.frameUs).toLong() } }

    private fun moved(from: Target, into: Target, l: List<Warp>, edge: Int = 0, strength: Float = 1f) {
        val less = l.minOf { it.scaleAt(w / 2.0 / h, .5) }.toFloat().let { if (it.isFinite() && it > 0) it else 1f }
        val t = if (less < .6f) shrunk(from) else from
        pass(into, MOVED, listOf(t)) { p -> p.warps("uWays", l.map { it.inverse() }); p.set("uCount", l.size); p.set("uEdge", edge); p.set("uLess", if (less < .6f) -ln(less) / ln(2f) - .3f else 0f); p.set("uStrength", strength) }
    }

    // ---- Tiles ----

    private fun clear(t: Target) { t.bind(); GL.glClearColor(0f, 0f, 0f, 0f); GL.glClear(GL.GL_COLOR_BUFFER_BIT) }

    private fun make(c: Scene, t: Tile, feeds: List<Feed>, ins: List<Target?>, into: Target, draw: ((Target) -> Unit)?) {
        val us = c.us; val a = ins.getOrNull(0)
        fun n(x: String) = t.number(x, us)
        // One that is off lets its first picture through.
        if (!t.on || t.kind == Kind.OUT || t.kind == Kind.TRACK) { if (a == null || t.kind.ins.isEmpty()) clear(into) else pass(into, SAME, listOf(a)) {}; return }
        when (t.kind) {
            Kind.IN -> draw!!(into)
            Kind.BACK -> { val m = ins.getOrNull(0); val turn = Math.toRadians(n("angle").toDouble()); val x = cos(turn); val y = sin(turn); val far = Math.abs(x) * w / h + Math.abs(y)
                pass(into, BACK, listOfNotNull(m)) { p -> p.set("uKind", n("fill").toInt()); p.set("uA", *t.at("a", us).toFloatArray()); p.set("uB", *t.at("b", us).toFloatArray()); p.set("uWay", (x / far).toFloat(), (y / far).toFloat()); p.set("uStrength", n("strength")); p.set("uMasked", if (m != null) 1 else 0) } }
            Kind.TEXT -> { val l = letters[t.id]?.second ?: return clear(into); val e = engine(t.id); val x = e.letters(l.key(c.at, w, h), w, h) { l.draw(c.at, w, h) }
                val g = warp(c, t, feeds, us); val b = take(); home(x, Log.REC709_SCREEN, b)
                moved(b, into, listOf(g ?: Warp.NONE), 0, n("strength")); give(b) }
            Kind.MERGE -> { val b = ins.getOrNull(1); val m = ins.getOrNull(2); val under = a ?: take().also(::clear)
                if (b == null) pass(into, SAME, listOf(under)) {} else {
                    val way = (warp(c, t, feeds, us) ?: Warp.NONE) * place(t, us); val still = way.m.indices.all { kotlin.math.abs(way.m[it] - Warp.NONE.m[it]) < 1e-9 }
                    val top = if (still) b else take().also { moved(b, it, listOf(way)) }
                    pass(into, MERGE, listOfNotNull(under, top, m)) { p -> p.set("uMode", n("blend").toInt()); p.set("uStrength", n("strength")); p.set("uLight", if (n("light") > .5f) 1 else 0); p.set("uMasked", if (m != null) 1 else 0) }
                    if (!still) give(top)
                }
                if (a == null) give(under) }
            Kind.CUT -> { val m = ins.getOrNull(1); if (a == null) clear(into) else if (m == null) pass(into, SAME, listOf(a)) {} else pass(into, CUT, listOf(a, m)) { it.set("uOutside", if (n("side") > .5f) 1 else 0) } }
            Kind.CHANNELS -> { val x = a ?: ins.getOrNull(1) ?: return clear(into); pass(into, CHANNELS, listOf(x, ins.getOrNull(1) ?: x)) { p -> GL.glUniform4i(p["uFrom"], n("red").toInt(), n("green").toInt(), n("blue").toInt(), n("alpha").toInt()); p.set("uHow", n("how").toInt()) } }
            Kind.MOVE, Kind.PIN -> { if (a == null) return clear(into)
                val l = (if (t.kind == Kind.MOVE) shutter(c, t) else listOf(us)).map { u -> val g = warp(c, t, feeds, u) ?: Warp.NONE; g * place(t, u) }
                moved(a, into, l, if (t.kind == Kind.MOVE) n("edge").toInt() else 0) }
            Kind.CROP -> if (a == null) clear(into) else pass(into, CROP, listOf(a)) { p -> GL.glUniform4f(p["uCrop"], n("left"), n("top"), n("right"), n("bottom")); p.set("uSoft", n("soft")); p.set("uFull", if (n("full") > .5f) 1 else 0) }
            Kind.COLOR, Kind.EFFECT -> { if (a == null) return clear(into)
                val node = if (t.kind == Kind.COLOR) Node("1", t.knobs.fold(Grade()) { g, k -> val v = n(k.name); when (k.name) { "lift", "gamma", "gain" -> Param[k.name]!!.set(g, listOf(0f, 0f, v)); else -> Param[k.name]!!.set(g, listOf(v)) } })
                    else Node("1", tool = Tool.EFFECT, use = Use(t.what, t.values(us).filterKeys { it != Tile.SHAPE }, if (Effects[t.what]?.moves == true) us else 0))
                graded(t.id, a, node, ins.getOrNull(1), into) }
            Kind.BLUR -> { if (a == null) return clear(into); val b = soft(a, maxOf(.01f, n("size") * h)); masked(a, b, ins.getOrNull(1), n("what").toInt(), into); give(b) }
            Kind.CHROMA -> if (a == null) clear(into) else chroma(t, us, a, ins.getOrNull(1), ins.getOrNull(2), ins.getOrNull(3), into)
            Kind.LUMA -> if (a == null) clear(into) else pass(into, LUMA, listOf(a)) { p -> p.set("uBy", n("by").toInt()); p.set("uRange", n("low"), n("high"), maxOf(n("soft"), .002f)); p.set("uInvert", if (n("invert") > .5f) 1 else 0) }
            Kind.PLATE -> { if (a == null) return clear(into); val b = take()
                pass(b, SCREEN_ONLY, listOf(a)) { p -> screen(p, t, us); p.set("uReach", n("reach")); p.set("uAway", n("grow") * h) }
                val s = shrunk(b); pass(into, FILLED, listOf(s)) { p -> p.set("uMost", (31 - Integer.numberOfLeadingZeros(maxOf(w, h))).toFloat()) }; give(b) }
            Kind.MASK -> mask(c, t, feeds, ins.getOrNull(0), into)
            Kind.PAINT -> paint(c, t, warp(c, t, feeds, us), a, into)
            else -> clear(into)
        }
    }

    private fun screen(p: Program, t: Tile, us: Long) { val s = t.at("screen", us); p.set("uScreen", *s.toFloatArray()); p.set("uKey", s.indices.maxBy { s[it] }) }

    /** Runs the colors of a picture through a node, without their alpha. */
    private fun graded(id: String, a: Target, node: Node, mask: Target?, into: Target) {
        val e = engine(id); val bare = take(); pass(bare, BARE, listOf(a)) {}
        e.load(bare); bare.bind(); e.codes(Recipe(listOf(node), Footage(Log.SLOG3_CINE, Levels.AS_IS), Output(Look.LOG)))
        val b = take(); pass(b, PREMULTIPLY, listOf(bare, a)) { it.set("uAll", 0) }; give(bare)
        masked(a, b, mask, 0, into); give(b)
    }
    /** [b] where the mask is and [a] elsewhere. [what] leaves the alpha or the colors of [a]. */
    private fun masked(a: Target, b: Target, mask: Target?, what: Int, into: Target) = pass(into, MASKED, listOfNotNull(a, b, mask)) { it.set("uMasked", if (mask != null) 1 else 0); it.set("uWhat", what) }

    private fun chroma(t: Tile, us: Long, a: Target, plate: Target?, out: Target?, keep: Target?, into: Target) {
        fun n(x: String) = t.number(x, us)
        var m = take()
        pass(m, MATTE, listOf(a, plate ?: a, out ?: a, keep ?: a)) { p -> screen(p, t, us); p.set("uPlated", if (plate != null) 1 else 0); p.set("uOut", if (out != null) 1 else 0); p.set("uKeep", if (keep != null) 1 else 0)
            p.set("uStrength", n("strength")); p.set("uBalance", n("balance")); p.set("uClean", n("black"), 1 - n("white")) }
        val grow = n("grow") * h; if (kotlin.math.abs(grow) > .2f) for (k in 0..1) { val x = take(); pass(x, GROW, listOf(m)) { p -> p.set("uSizeOf", grow); p.set("uWay", 1f - k, k.toFloat()) }; give(m); m = x }
        val soft = n("soft") * h; if (soft > .2f) { val x = soft(m, soft); give(m); m = x }
        pass(into, KEYED, listOf(a, plate ?: a, m)) { p -> screen(p, t, us); p.set("uPlated", if (plate != null) 1 else 0); p.set("uSpill", n("spill"), n("limit"), n("restore")) }
        give(m)
    }

    /** The outline of an area in heights of the picture. */
    private fun outline(t: Tile, us: Long, move: Warp?): List<Pair<Double, Double>> {
        val l = t.layer(us); val round = if (l.shape == Shape.RECT) t.number("round", us).toDouble() * minOf(l.rx, l.ry) else 0.0
        val p: List<Pair<Double, Double>> = when {
            l.shape == Shape.ELLIPSE -> List(96) { val x = it * PI / 48; cos(x) * l.rx to sin(x) * l.ry }
            l.shape == Shape.RECT && round > 0 -> listOf(1 to 1, -1 to 1, -1 to -1, 1 to -1).flatMapIndexed { i, (x, y) -> List(13) { k -> val z = (i + k / 12.0) * PI / 2; x * (l.rx - round) + cos(z) * round to y * (l.ry - round) + sin(z) * round } }
            l.shape == Shape.RECT -> listOf(1 to 1, -1 to 1, -1 to -1, 1 to -1).map { (x, y) -> x * l.rx.toDouble() to y * l.ry.toDouble() }
            else -> l.outline().map { (x, y) -> x * l.rx.toDouble() to y * l.ry.toDouble() }
        }
        val s = sin(l.angle * 2 * PI); val k = cos(l.angle * 2 * PI); val a = w.toDouble() / h
        return p.map { (x, y) -> val u = l.cx * a + k * x - s * y; val v = l.cy + s * x + k * y; if (move == null) u to v else move.x(u, v) to move.y(u, v) }
    }

    private fun lines(p: List<Pair<Double, Double>>, unit: Int) {
        GL.glActiveTexture(GL.GL_TEXTURE0 + unit)
        if (lines == 0) { lines = newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST); GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_RG32F, LINES, 1) }
        GL.glBindTexture(GL.GL_TEXTURE_2D, lines); GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4); GL.glPixelStorei(GL.GL_UNPACK_ROW_LENGTH, 0)
        val n = minOf(p.size, LINES); GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, n, 1, GL.GL_RG, GL.GL_FLOAT, FloatArray(n * 2) { val x = p[it / 2]; (if (it % 2 == 0) x.first else x.second).toFloat() }.direct())
    }

    private fun mask(c: Scene, t: Tile, feeds: List<Feed>, before: Target?, into: Target) {
        fun n(x: String) = t.number(x, c.us)
        val times = shutter(c, t); val sum = take(); clear(sum)
        for (u in times) {
            val move = warp(c, t, feeds, u); val o = outline(t, u, move).take(LINES); if (o.size < 3) continue
            val scale = move?.let { val l = t.layer(u); it.scaleAt(l.cx * w.toDouble() / h, l.cy.toDouble()) }?.toFloat() ?: 1f
            // Far from the outline everything is the same, so only the area around it is looked at closely. Few lines can be looked at in every pixel.
            val div = if (o.size > 12) 2 else 1; val far = take((w + div - 1) / div, (h + div - 1) / div)
            lines(o, 4); pass(far, DISTANCE, emptyList()) { p -> p.set("uLines", 4); p.set("uCount", o.size); p.set("uPixel", div.toFloat() / h) }
            GL.glEnable(GL.GL_BLEND); GL.glBlendFunc(GL.GL_ONE, GL.GL_ONE)
            pass(sum, EDGE, listOf(far)) { p -> p.set("uDiv", div.toFloat()); p.set("uSoft", maxOf(n("feather") * scale, 1f / h)); p.set("uGrow", n("grow") * scale); p.set("uShare", 1f / times.size) }
            GL.glDisable(GL.GL_BLEND); give(far)
        }
        pass(into, JOINED, listOf(sum, before ?: sum)) { p -> p.set("uBefore", if (before != null) 1 else 0); p.set("uJoin", n("join").toInt()); p.set("uInvert", if (n("invert") > .5f) 1 else 0); p.set("uStrength", n("strength")) }
        give(sum)
    }

    private fun paint(c: Scene, t: Tile, move: Warp?, a: Target?, into: Target) {
        if (a == null) clear(into) else pass(into, SAME, listOf(a)) {}
        val r = w.toDouble() / h; val all = t.number("strength", c.us)
        for (s in t.strokes) {
            if (c.us + NEAR < s.from || c.us >= s.to || s.points.size < 2) continue
            fun at(x: Float, y: Float): Pair<Double, Double> { val u = x * r; val v = y.toDouble(); return if (move == null) u to v else move.x(u, v) to move.y(u, v) }
            val p = s.points.chunked(2).filter { it.size == 2 }.map { (x, y) -> at(x, y) }.take(LINES); val first = p[0]
            val size = s.size * (move?.scaleAt(first.first, first.second)?.toFloat() ?: 1f)
            val x = (p.minOf { it.first } - size) * h; val y = (p.minOf { it.second } - size) * h; val x2 = (p.maxOf { it.first } + size) * h; val y2 = (p.maxOf { it.second } + size) * h
            val l = x.toInt().coerceIn(0, w); val b = y.toInt().coerceIn(0, h); val wide = (x2.toInt() + 2).coerceIn(0, w) - l; val high = (y2.toInt() + 2).coerceIn(0, h) - b
            if (wide <= 0 || high <= 0) continue
            val from = at(s.points[0] + s.dx, s.points[1] + s.dy)
            // A clone reads what was there before this stroke, and erasing brings back what came in.
            val source = when (s.how) { Brush.COLOR -> null; Brush.ERASE -> a; Brush.CLONE -> take().also { pass(it, SAME, listOf(into)) {} } }
            lines(p, 4); into.bind(); GL.glEnable(GL.GL_SCISSOR_TEST); GL.glScissor(l, b, wide, high); GL.glEnable(GL.GL_BLEND)
            fun go(what: Int) = pass(into, STROKE, listOfNotNull(source)) { q -> q.set("uLines", 4); q.set("uCount", p.size); q.set("uBrush", size, s.soft); q.set("uStrength", s.strength * all); q.set("uWhat", what)
                q.set("uColor", *FloatArray(3) { (s.color shr (16 - 8 * it) and 255) / 255f }); q.set("uFrom", ((from.first - first.first) / r).toFloat(), (from.second - first.second).toFloat()) }
            if (s.how == Brush.COLOR) { GL.glBlendFunc(GL.GL_ONE, GL.GL_ONE_MINUS_SRC_ALPHA); go(0) }
            else { GL.glBlendFunc(GL.GL_ZERO, GL.GL_ONE_MINUS_SRC_ALPHA); go(1); if (source != null) { GL.glBlendFunc(GL.GL_ONE, GL.GL_ONE); go(2) } }
            GL.glDisable(GL.GL_BLEND); GL.glDisable(GL.GL_SCISSOR_TEST); if (s.how == Brush.CLONE) give(source)
        }
    }

    companion object {
        private const val BLURS = 16; private const val LINES = 512; private const val NEAR = 1500L; private const val VIEW = "*alpha"

        /** The movement that a tile takes from its tracker, in heights of the composite's picture [aspect] times as wide as high. [shown] gives the time in a followed file, and how its picture lies in that of the composite. */
        fun way(comp: Comp, t: Tile, motion: (Int) -> Motion?, aspect: Double, shown: (String) -> Pair<Long, Warp>?): Warp? {
            val a = t.along ?: return null; val k = comp[a.tile] ?: return null; val m = motion(k.track) ?: return null; val (us, place) = shown(m.media) ?: return null
            val s = k.at(Tile.SHAPE, 0).ifEmpty { Tile.REST }; val back = place.inverse(); val x = s[0] * aspect; val y = s[1].toDouble()
            fun at(t: Long) = m.near(t, a.use, back.x(x, y), back.y(x, y))
            val here = place * at(us) * at(a.since).inverse() * back
            return (if (a.still) here.inverse() else here).even()
        }
        /** The movement at a time, also between two frames. */
        private fun Motion.near(us: Long, use: Int, x: Double, y: Double): Warp {
            val i = frame(us); val a = at(times[i], use, x, y); val n = times.getOrNull(i + 1) ?: return a; val k = (us - times[i]).toDouble() / (n - times[i])
            return if (k <= .02) a else a.toward(at(n, use, x, y), minOf(k, 1.0))
        }

        /** From heights of the picture that comes into a tile to those of the picture that it makes, [a] times as wide as high. */
        fun place(t: Tile, us: Long, a: Double): Warp {
            fun n(x: String) = t.number(x, us).toDouble()
            if (t.kind == Kind.PIN) return square(listOf("p1", "p2", "p3", "p4").map { p -> t.at(p, us).let { it[0] * a to it[1].toDouble() } }, a)
            val p = t.at("place", us); val turn = n("angle") * PI / 180; val size = n("size")
            val q = if (t.kind == Kind.MOVE) t.at("pivot", us) else listOf(.5f, .5f)
            val sx = size * (if (t.kind == Kind.MOVE) n("wide") * (if (n("flipX") > .5) -1 else 1) else 1.0); val sy = size * (if (t.kind == Kind.MOVE && n("flipY") > .5) -1 else 1)
            // Its middle goes to its place, turned and sized around the pivot.
            return Warp.of((p[0] - .5 + q[0]) * a, p[1] - .5 + q[1], 1.0, turn) * Warp(doubleArrayOf(sx, 0.0, 0.0, 0.0, sy, 0.0, 0.0, 0.0, 1.0)) * Warp.of(-q[0] * a, -q[1].toDouble())
        }

        /** The warp that takes the corners of a picture, from the left top one clockwise, to four places. Both in heights of the picture. */
        fun square(p: List<Pair<Double, Double>>, aspect: Double): Warp {
            val (a, b, c, d) = p
            val sx = a.first - b.first + c.first - d.first; val sy = a.second - b.second + c.second - d.second
            val dx1 = b.first - c.first; val dy1 = b.second - c.second; val dx2 = d.first - c.first; val dy2 = d.second - c.second
            val k = dx1 * dy2 - dx2 * dy1; if (kotlin.math.abs(k) < 1e-9) return Warp.of(-10.0, 0.0, 1e-3)
            val g = (sx * dy2 - dx2 * sy) / k; val h = (dx1 * sy - sx * dy1) / k
            val m = Warp(doubleArrayOf(b.first - a.first + g * b.first, d.first - a.first + h * d.first, a.first, b.second - a.second + g * b.second, d.second - a.second + h * d.second, a.second, g, h, 1.0))
            return m * Warp(doubleArrayOf(1 / aspect, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
        }
    }
}
