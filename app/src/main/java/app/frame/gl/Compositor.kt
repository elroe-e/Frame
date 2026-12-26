package app.frame.gl

import android.opengl.GLES30 as GL
import app.frame.Blend
import app.frame.Posed
import app.frame.Turning
import app.frame.Way
import app.frame.color.Footage
import app.frame.color.Hdr
import app.frame.color.Levels
import app.frame.color.Log
import app.frame.comp.Feed
import app.frame.comp.Scene
import app.frame.text.Letters
import app.frame.color.Recipe
import app.frame.motion.Warp

/** A rectangle by its left top corner and size. */
data class Box(val x: Float, val y: Float, val w: Float, val h: Float)

/** One track's frame, loaded in its own [renderer], and how to show it. [width] and [height] are those of the upright picture. */
class Picture(
    val renderer: Renderer, val recipe: Recipe, val rotation: Int,
    val width: Int, val height: Int, val fill: Boolean = false, val opacity: Float = 1f, val blend: Blend = Blend.NORMAL, val matte: Pair<String, Int>? = null,
    /** Where in the graded picture each place of the one that is shown comes from, in heights of the picture. */
    val warp: Warp? = null,
    /** Where it was put in the frame, if it was moved. */
    val pose: Posed? = null,
    /** Has nothing of its own in the renderer: it is what lies below it, graded once more. */
    val adjusts: Boolean = false,
    /** Has nothing of its own in the renderer: it is made of these, in a frame of [width] by [height]. */
    val inside: List<Picture>? = null,
    /** Has nothing of its own in the renderer: it is text, laid out by these and drawn for a moment of the timeline. */
    val letters: Letters? = null, val us: Long = 0,
    /** The transition that it is in at that moment. */
    val turning: Turning? = null,
    /** What is made of it before it is graded, see [app.frame.comp.Comp]. */
    val scene: Scene? = null,
    /** The track that it is on, and its file with the moment of it that is shown, for the composite around it. */
    val row: Int = 0, val of: Pair<String, Long>? = null,
) {
    private fun with(r: Recipe, i: List<Picture>?) = if (r == recipe && i === inside) this else Picture(renderer, r, rotation, width, height, fill, opacity, blend, matte, warp, pose, adjusts, i, letters, us, turning, scene, row, of)
    fun graded(r: Recipe) = with(r, inside)
    /** The same picture once the composite was made and is loaded in its own engine. */
    fun composed(): Picture { val c = scene!!.composer
        c.after.mattes = renderer.mattes; c.after.spots = renderer.spots
        return Picture(c.after, recipe.copy(footage = Footage(recipe.footage.log, Levels.AS_IS)), 0, width, height, fill, opacity, blend, matte, warp, pose, adjusts, null, null, us, turning, null, row, of) }
    /** The same picture on a screen that shows HDR, or one that does not. */
    fun seenOn(hdr: Boolean): Picture = with(recipe.seenOn(hdr), inside?.let { l -> l.map { it.seenOn(hdr) }.let { n -> if (n.indices.all { n[it] === l[it] }) l else n } })
    val shadow get() = (pose?.decor?.shadow ?: 0f) > 0
    /** Whether it needs the others before it can be drawn. */
    val made get() = scene != null || shadow || adjusts || inside != null || letters != null || turning != null
}

/** What helps to judge a picture while working on it: [bands] of [Exposure] in place of its colors, and stripes from the level [zebra] on. */
data class Watch(val bands: List<Exposure.Band> = emptyList(), val zebra: Float = 0f) { val on get() = bands.isNotEmpty() || zebra > 0 }

/** Stacks the tracks' pictures into one frame. The preview and the exporter share it, so both look the same. */
class Compositor {
    private val blend by lazy { Program(Shaders.BLEND) }
    private val copy by lazy { Program(Shaders.COPY) }
    private val watch by lazy { Program(Shaders.WATCH) }
    private val bend by lazy { Program(Shaders.BEND) }
    private var top: Target? = null
    /** A whole graded picture that is still to be warped. */
    private var flat: Target? = null
    /** The last few of those, because pictures of several sizes take turns in every frame. */
    private val flats = ArrayList<Pair<Target, Boolean>>()
    private fun flat(w: Int, h: Int, small: Boolean): Target {
        val t = flats.firstOrNull { it.first.width == w && it.first.height == h && it.second == small } ?: (Target(w, h, GL.GL_RGBA16F, small) to small)
        flats.remove(t); flats += t
        while (flats.size > 3) flats.removeAt(0).first.release()
        return t.first.also { flat = it }
    }
    private val veil by lazy { Program(Shaders.VEIL) }
    private val pass by lazy { Program(Shaders.PASS) }
    private val shade by lazy { Program(Shaders.SHADE) }
    private val misty = arrayOfNulls<Target>(2)
    /** Targets that are free, for putting pictures together before they are used. */
    private val free = ArrayList<Target>()
    private fun take(w: Int, h: Int) = free.indexOfLast { it.width == w && it.height == h }.let { if (it < 0) null else free.removeAt(it) } ?: Target(w, h, GL.GL_RGBA16F)
    private fun give(t: Target) { free += t; while (free.size > 7) free.removeAt(0).release() }
    /** The whole frame, when some of its pictures are made of others. */
    private var all: Target? = null
    private val sums = arrayOfNulls<Target>(2)
    private var sum = -1

    private fun target(old: Target?, w: Int, h: Int, format: Int = GL.GL_RGBA16F) = old?.takeIf { it.width == w && it.height == h } ?: run { old?.release(); Target(w, h, format) }

    private val box = IntArray(4)
    private val bound = IntArray(1)

    /**
     * Draws into the viewport set now. [frame] says where the whole timeline frame lies there, in pixels: larger than the
     * viewport when zoomed in. [chain] is 1 for a second picture of the same frame.
     */
    fun draw(l: List<Picture>, canvas: Pair<Int, Int>, frame: Box, dither: Float, toSurface: Boolean, chain: Int = 0) {
        GL.glGetIntegerv(GL.GL_VIEWPORT, box, 0)
        GL.glGetIntegerv(GL.GL_FRAMEBUFFER_BINDING, bound, 0)
        val (x, y, w, h) = box
        val to = bound[0]
        sum = -1; all?.let(::give); all = null
        fun back() { GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, to); GL.glViewport(x, y, w, h) }
        fun clear() { GL.glEnable(GL.GL_SCISSOR_TEST); GL.glScissor(x, y, w, h); GL.glClearColor(0f, 0f, 0f, 1f); GL.glClear(GL.GL_COLOR_BUFFER_BIT); GL.glDisable(GL.GL_SCISSOR_TEST) }
        if (l.any { it.made }) {
            // What lies below is needed in full, also outside of the view.
            val k = minOf(1f, maxOf(w.toFloat(), frame.w) / canvas.first)
            val exact = frame.x == 0f && frame.y == 0f && Math.round(frame.w) == w && Math.round(frame.h) == h
            val t = if (exact) stack(l, canvas, w, h, 1f, chain) else stack(l, canvas, maxOf(2, Math.round(canvas.first * k)), maxOf(2, Math.round(canvas.second * k)), 1f, chain)
            all = t
            back(); clear()
            if (exact) show(toSurface, dither, t) else still(t.texture, frame, frame, toSurface, dither)
            back()
            return
        }
        val one = l.singleOrNull()?.takeIf { it.opacity == 1f && it.blend == Blend.NORMAL && it.pose == null }
        if (one != null || l.isEmpty()) {
            clear()
            if (one != null) part(one, canvas, frame, x, y, w, h, toSurface) { crop -> paint(one, dither, toSurface, crop, chain) }
            back()
            return
        }
        for (i in 0..1) sums[i] = target(sums[i], w, h)
        top = target(top, w, h)
        var at = 0
        sums[at]!!.bind(); GL.glClearColor(0f, 0f, 0f, 1f); GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        for (p in l) {
            if (p.opacity <= 0f) continue
            top!!.bind(); GL.glClearColor(0f, 0f, 0f, 0f); GL.glClear(GL.GL_COLOR_BUFFER_BIT)
            part(p, canvas, frame, 0, 0, w, h, false) { crop -> paint(p, 0f, false, crop, chain, canvas, false) }
            lay(top!!, sums[at]!!, sums[1 - at]!!, p)
            at = 1 - at
        }
        sum = at
        back()
        show(toSurface, dither)
    }

    /** Puts the picture in [t] over [under], into [to]. */
    private fun lay(t: Target, under: Target, to: Target, p: Picture, opacity: Float = p.opacity) {
        to.bind()
        GL.glUseProgram(blend.id)
        for ((i, x) in listOf(t, under).withIndex()) { GL.glActiveTexture(GL.GL_TEXTURE0 + i); GL.glBindTexture(GL.GL_TEXTURE_2D, x.texture) }
        blend.set("uTex", 0); blend.set("uUnder", 1); blend.set("uMode", p.blend.ordinal); blend.set("uOpacity", opacity); blend.set("uAtop", if (p.adjusts) 1 else 0)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }

    /** Draws the frame of a timeline off screen, on a ground that is there by [ground]. Whoever gets it gives it back. */
    private fun stack(l: List<Picture>, canvas: Pair<Int, Int>, w: Int, h: Int, ground: Float, chain: Int): Target {
        var under = take(w, h)
        under.bind(); GL.glClearColor(0f, 0f, 0f, ground); GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        var i = 0
        while (i < l.size) {
            val p = l[i++]; val t = p.turning; val n = l.getOrNull(i)
            // Of two pictures in one transition the later one follows. While that is not there yet, the first shows as it is.
            val pair = n?.takeIf { t != null && t.leaves && t.partner != null && n.turning?.let { !it.leaves && it.fromUs == t.fromUs && it.partner != null } == true }
            val top = take(w, h)
            draw(p, top, under, canvas, chain)
            val next = take(w, h)
            if (pair != null) {
                i++
                val to = take(w, h); draw(pair, to, under, canvas, chain)
                val both = take(w, h); pass(t!!, t.at(pair.us), top, to, both, false, p)
                lay(both, under, next, if (t.at(pair.us) < .5f) p else pair, 1f)
                give(to); give(both)
            } else if (t != null && t.partner == null) {
                val none = take(w, h); none.bind(); GL.glClearColor(0f, 0f, 0f, 0f); GL.glClear(GL.GL_COLOR_BUFFER_BIT)
                val both = take(w, h); pass(t, t.at(p.us), if (t.leaves) top else none, if (t.leaves) none else top, both, true, p)
                lay(both, under, next, p, 1f)
                give(none); give(both)
            } else lay(top, under, next, p)
            give(top); give(under); under = next
        }
        return under
    }

    /** Draws one picture by itself into [top], where nothing else is. In a transition its opacity counts already. */
    private fun draw(p: Picture, top: Target, under: Target, canvas: Pair<Int, Int>, chain: Int) {
        val w = top.width; val h = top.height
        top.bind(); GL.glClearColor(0f, 0f, 0f, 0f); GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        if (p.opacity <= 0f) return
        // How much of each place is there, when it is made of others.
        var there: Target? = null; var mine = true
        if (p.scene != null) return composed(p, top, under, canvas, chain)
        if (p.adjusts) p.renderer.load(under)
        else if (p.inside != null || p.letters != null) {
            // About as large as it will be seen, in steps, and never larger than it is. Text can be as large as it likes, up to what chips can hold.
            val wide = w * place(p.width to p.height, canvas, p.fill).w * (p.pose?.zoom ?: 1f)
            val k = (kotlin.math.ceil(wide / p.width * 8 - .05) / 8).coerceIn(.125, if (p.letters != null) maxOf(1.0, minOf(4.0, 4096.0 / maxOf(p.width, p.height))) else 1.0)
            val tw = maxOf(2, Math.round(p.width * k).toInt()); val th = maxOf(2, Math.round(p.height * k).toInt())
            val t = if (p.letters != null) p.renderer.letters(p.letters.key(p.us, tw, th), tw, th) { p.letters.draw(p.us, tw, th) }.also { mine = false } else stack(p.inside!!, p.width to p.height, tw, th, 0f, chain)
            p.renderer.load(t); there = t
        }
        put(p, top, under, canvas, chain, there)
        if (mine) there?.let(::give)
    }

    /** Grades a picture into the frame [top]. */
    private fun put(p: Picture, top: Target, under: Target, canvas: Pair<Int, Int>, chain: Int, there: Target?) {
        val w = top.width; val h = top.height
        top.bind()
        part(p, canvas, Box(0f, 0f, w.toFloat(), h.toFloat()), 0, 0, w, h, false) { crop -> paint(p, 0f, false, crop, chain, canvas, false, there) }
        if (p.shadow) shade(top, p)
        if (p.turning != null && p.opacity < 1) {
            top.bind()
            GL.glEnable(BLENDS); GL.glBlendColor(0f, 0f, 0f, p.opacity); GL.glBlendFuncSeparate(GL.GL_ZERO, GL.GL_ONE, GL.GL_ZERO, CONSTANT)
            GL.glUseProgram(veil.id); GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, under.texture); veil.set("uTex", 0)
            GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3); GL.glDisable(BLENDS)
        }
    }

    /** Makes the composite of a picture and grades what comes out of it. */
    private fun composed(p: Picture, top: Target, under: Target, canvas: Pair<Int, Int>, chain: Int) {
        val c = p.scene!!; val x = c.composer; val size = p.width to p.height; val seen = p.recipe.seen
        val wide = top.width * place(size, canvas, p.fill).w * (p.pose?.zoom ?: 1f)
        val k = (kotlin.math.ceil(wide / p.width * 8 - .05) / 8).coerceIn(.125, 1.0); val w = maxOf(2, Math.round(p.width * k).toInt()); val h = maxOf(2, Math.round(p.height * k).toInt())
        val shape = p.width / p.height.toDouble()
        val feeds = if (p.inside == null) listOfNotNull(p.of?.let { (m, us) -> Feed(-1, m, us, shape) }) else p.inside.mapNotNull { i -> i.of?.let { (m, us) ->
            Feed(i.row, m, us, i.width / i.height.toDouble(), lies(i.width to i.height, size, i.fill, i.pose)) } }
        val t = x.run(c, w, h, feeds) { row ->
            // The picture of a file only changes with its frame. The others are made again every time.
            if (p.inside == null && p.letters == null && !p.adjusts) listOf(p.renderer, p.renderer.stamp, seen) to { to: Target -> x.home(p.renderer, seen, p.rotation, to) }
            else (if (p.letters != null) p.letters.key(p.us, w, h) else Any()) to { to: Target ->
                if (p.adjusts) x.home(under, seen.log, to)
                else if (p.letters != null) x.home(p.renderer.letters(p.letters.key(p.us, w, h), w, h) { p.letters.draw(p.us, w, h) }, Log.REC709_SCREEN, to)
                else { val s = stack(p.inside!!.filter { row < 0 || it.row == row }, size, w, h, 0f, chain); x.home(s, seen.log, to); give(s) }
            }
        }
        if (c.alpha) { x.after.load(t); return put(p.composed().graded(Recipe(emptyList(), Footage(Log.SLOG3_CINE, Levels.AS_IS), app.frame.color.Output(app.frame.color.Look.LOG))), top, under, canvas, chain, t) }
        val out = x.away(t, seen.log); x.after.load(out)
        put(p.composed(), top, under, canvas, chain, out); x.back(out)
    }

    /** Puts a shadow behind the picture in [top]. */
    private fun shade(top: Target, p: Picture) {
        val d = p.pose!!.decor!!; val w = top.width; val h = top.height
        val m = misty[0]?.takeIf { it.width == w && it.height == h } ?: run { misty[0]?.release(); Target(w, h, GL.GL_RGBA16F, true).also { misty[0] = it } }
        copyTo(top, m); m.shrink(); top.bind()
        GL.glUseProgram(shade.id); GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, m.texture)
        val a = Math.toRadians(d.angle.toDouble())
        shade.set("uTex", 0); shade.set("uSize", w.toFloat(), h.toFloat()); shade.set("uGo", (Math.cos(a) * d.away * h).toFloat(), (Math.sin(a) * d.away * h).toFloat()); shade.set("uSoft", d.soft * h); shade.set("uStrength", d.shadow)
        shade.set("uColor", *Hdr.signal(p.recipe.master, 0))
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }

    private fun pass(t: Turning, part: Float, from: Target, to: Target, into: Target, lone: Boolean, p: Picture) {
        var a = from; var b = to
        // Blurring wants smaller copies, which only some targets hold.
        if (t.how.way == Way.BLUR) for (i in 0..1) {
            val m = misty[i]?.takeIf { it.width == from.width && it.height == from.height } ?: run { misty[i]?.release(); Target(from.width, from.height, GL.GL_RGBA16F, true).also { misty[i] = it } }
            copyTo(if (i == 0) from else to, m); m.shrink(); if (i == 0) a = m else b = m
        }
        into.bind()
        GL.glUseProgram(pass.id)
        for ((i, x) in listOf(a, b).withIndex()) { GL.glActiveTexture(GL.GL_TEXTURE0 + i); GL.glBindTexture(GL.GL_TEXTURE_2D, x.texture) }
        pass.set("uFrom", 0); pass.set("uTo", 1); pass.set("uWay", t.how.way.ordinal); pass.set("uPart", part); pass.set("uAspect", into.width.toFloat() / into.height); pass.set("uSoft", t.how.soft)
        val r = Math.toRadians(t.how.angle.toDouble()); pass.set("uGo", Math.round(Math.cos(r) * 1e4) / 1e4f, Math.round(Math.sin(r) * 1e4) / 1e4f); pass.set("uSize", into.width.toFloat(), into.height.toFloat())
        pass.set("uColor", *Hdr.signal(p.recipe.master, t.how.color)); pass.set("uLone", if (lone) 1 else 0)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }

    private fun copyTo(from: Target, to: Target) {
        val f = IntArray(1); from.bind(); GL.glGetIntegerv(GL.GL_FRAMEBUFFER_BINDING, f, 0); to.bind()
        GL.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, f[0]); GL.glBlitFramebuffer(0, 0, from.width, from.height, 0, 0, to.width, to.height, GL.GL_COLOR_BUFFER_BIT, GL.GL_NEAREST)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0); to.bind()
    }

    /** Grades the part [crop] of a picture into the viewport. [there] says how much is there of one made of others. */
    private fun paint(p: Picture, dither: Float, flip: Boolean, crop: List<Float>, chain: Int, canvas: Pair<Int, Int> = 1 to 1, alone: Boolean = true, there: Target? = null) {
        if (p.warp == null && p.pose == null && there == null && !p.recipe.whole) return p.renderer.grade(p.recipe, dither, flip, p.rotation, p.matte, crop, chain)
        val b = IntArray(4); val f = IntArray(1)
        GL.glGetIntegerv(GL.GL_VIEWPORT, b, 0); GL.glGetIntegerv(GL.GL_FRAMEBUFFER_BINDING, f, 0)
        // Masks and blurs belong to the camera's picture, so the warp comes last. It needs about as many pixels as will be seen, in steps so that zooming does not make a new texture for each frame.
        val near = p.warp?.scaleAt(p.width / 2.0 / p.height, .5) ?: 1.0
        val wide = b[2] / crop[2] * (p.pose?.let { place(p.width to p.height, canvas, p.fill).w * it.zoom } ?: 1f)
        val need = wide / p.width / near
        // Far smaller than the camera's picture, some of its pixels would be left out. So it is made at half its size at least, and shrunk after that.
        val k = if (there != null) there.width / p.width.toDouble() else (kotlin.math.ceil(need * 8 - .05) / 8).coerceIn(if (p.pose != null) .5 else .125, 1.0)
        val less = if (p.pose != null && need < .43) kotlin.math.log2(k / need).toFloat() else 0f
        flat(there?.width ?: maxOf(2, Math.round(p.width * k).toInt()), there?.height ?: maxOf(2, Math.round(p.height * k).toInt()), less > 0).bind()
        p.renderer.grade(p.recipe, 0f, false, p.rotation, p.matte, Renderer.WHOLE, chain)
        if (there != null) {
            GL.glEnable(BLENDS); GL.glBlendFunc(GL.GL_ZERO, SOURCE_ALPHA)
            GL.glUseProgram(veil.id); GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, there.texture); veil.set("uTex", 0)
            GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
            GL.glDisable(BLENDS)
        }
        if (less > 0) flat!!.shrink()
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, f[0]); GL.glViewport(b[0], b[1], b[2], b[3])
        bent(p, dither, flip, crop, canvas, alone, less, there != null)
    }

    private fun bent(p: Picture, dither: Float, flip: Boolean, crop: List<Float>, canvas: Pair<Int, Int> = 1 to 1, alone: Boolean = true, less: Float = 0f, veiled: Boolean = false) {
        GL.glGetIntegerv(GL.GL_VIEWPORT, box, 0)
        GL.glUseProgram(bend.id)
        GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, flat!!.texture)
        bend.set("uTex", 0); bend.set("uDither", dither)
        val (x, y, w, h) = crop
        bend.mat("uUv", if (flip) floatArrayOf(w, 0f, 0f, 0f, -h, 0f, x, y + h, 1f) else floatArrayOf(w, 0f, 0f, 0f, h, 0f, x, y, 1f))
        GL.glUniform4f(bend["uView"], box[0].toFloat(), box[1].toFloat(), 1f / box[2], 1f / box[3])
        bend.mat("uWarp", (p.warp ?: Warp.NONE).shares(p.width / p.height.toDouble()))
        bend.set("uLess", less); bend.set("uVeil", if (veiled) 1 else 0); bend.set("uAlone", if (alone) 1 else 0); bend.set("uPosed", if (p.pose != null) 1 else 0)
        p.pose?.let { q ->
            bend.mat("uPose", q.forth(place(p.width to p.height, canvas, p.fill), canvas).inverse().shares(1.0))
            GL.glUniform4f(bend["uCrop"], q.left, q.top, q.right, q.bottom)
            val side = minOf(p.width, p.height).toFloat(); bend.set("uSoft", q.soft * side / p.width, q.soft * side / p.height)
            val d = q.decor; val tall = place(p.width to p.height, canvas, p.fill).h * q.zoom
            bend.set("uDecor", if (d != null) 1 else 0)
            if (d != null) { bend.set("uAspect", p.width / p.height.toFloat()); bend.set("uRound", d.round); bend.set("uBorder", d.border / tall); bend.set("uEdge", *Hdr.signal(p.recipe.master, d.color)) }
        }
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }

    /** Draws the frame made last into another viewport, such as the scopes', where [draw] was given the whole frame. */
    fun again(l: List<Picture>, toSurface: Boolean) {
        val one = l.singleOrNull()
        val whole = all
        if (whole != null) show(toSurface, 0f, whole) else if (sum >= 0) show(toSurface, 0f) else if (one?.warp != null || one?.recipe?.whole == true) bent(one, 0f, toSurface, Renderer.WHOLE) else one?.renderer?.again(one.recipe, 0f, toSurface)
    }

    /** Draws a view that was made off screen, with the help of [w]. The picture itself lies in [part]: left, bottom, right and top. */
    fun watch(view: Target, w: Watch, master: app.frame.color.Master, part: List<Float>) {
        GL.glUseProgram(watch.id)
        GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, view.texture)
        watch.set("uTex", 0); watch.set("uMaster", master.ordinal); watch.set("uZebra", w.zebra); watch.set("uBands", w.bands.size)
        GL.glUniform4f(watch["uPart"], part[0], part[1], part[2], part[3])
        w.bands.forEachIndexed { i, b -> val c = b.color
            if (c == null) GL.glUniform4f(watch["uBand[$i]"], -1f, 0f, 0f, b.to) else GL.glUniform4f(watch["uBand[$i]"], (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f, b.to) }
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }

    private fun show(flip: Boolean, dither: Float, t: Target = sums[sum]!!) {
        GL.glGetIntegerv(GL.GL_VIEWPORT, box, 0)
        GL.glUseProgram(copy.id)
        GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, t.texture)
        copy.set("uTex", 0); copy.set("uDither", dither)
        copy.mat("uUv", if (flip) floatArrayOf(1f, 0f, 0f, 0f, -1f, 0f, 0f, 1f, 1f) else floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
        GL.glUniform4f(copy["uView"], box[0].toFloat(), box[1].toFloat(), 1f / box[2], 1f / box[3])
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }

    /** Draws a kept picture over [part] of the viewport, both in pixels from its left top corner. [frame] is where the whole of it would lie. */
    fun still(texture: Int, frame: Box, part: Box, flip: Boolean = true, dither: Float = 0f) {
        GL.glGetIntegerv(GL.GL_VIEWPORT, box, 0)
        val (x, y, w, h) = box
        GL.glEnable(GL.GL_SCISSOR_TEST)
        GL.glScissor(x + part.x.toInt(), if (flip) y + h - (part.y + part.h).toInt() else y + part.y.toInt(), part.w.toInt().coerceAtLeast(0), part.h.toInt().coerceAtLeast(0))
        GL.glUseProgram(copy.id)
        GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
        copy.set("uTex", 0); copy.set("uDither", dither)
        copy.mat("uUv", if (flip) floatArrayOf(w / frame.w, 0f, 0f, 0f, -h / frame.h, 0f, -frame.x / frame.w, (h - frame.y) / frame.h, 1f) else floatArrayOf(w / frame.w, 0f, 0f, 0f, h / frame.h, 0f, -frame.x / frame.w, -frame.y / frame.h, 1f))
        GL.glUniform4f(copy["uView"], x.toFloat(), y.toFloat(), 1f / w, 1f / h)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
        GL.glDisable(GL.GL_SCISSOR_TEST)
    }

    /** Aims at the pixels one picture covers and says which part of it falls there. */
    private inline fun part(p: Picture, canvas: Pair<Int, Int>, frame: Box, x: Int, y: Int, w: Int, h: Int, flip: Boolean, draw: (List<Float>) -> Unit) {
        // One that was moved can be anywhere, so it is drawn from the whole frame.
        val r = if (p.pose != null) Box(0f, 0f, 1f, 1f) else place(p.width to p.height, canvas, p.fill)
        val left = frame.x + r.x * frame.w; val up = frame.y + r.y * frame.h
        val wide = r.w * frame.w; val high = r.h * frame.h
        // Never outside the timeline's frame, and always whole pixels.
        val a = maxOf(0, Math.round(maxOf(left, frame.x))); val b = minOf(w, Math.round(minOf(left + wide, frame.x + frame.w)))
        val c = maxOf(0, Math.round(maxOf(up, frame.y))); val d = minOf(h, Math.round(minOf(up + high, frame.y + frame.h)))
        if (b <= a || d <= c) return
        val crop = listOf((a - left) / wide, (c - up) / high, (b - a) / wide, (d - c) / high)
        GL.glViewport(x + a, if (flip) y + h - d else y + c, b - a, d - c)
        // Less than a pixel off is rounding: the whole picture is drawn pixel for pixel then.
        val whole = kotlin.math.abs(crop[0]) * wide < .6f && kotlin.math.abs(crop[1]) * high < .6f && kotlin.math.abs(1 - crop[2]) * wide < 1.1f && kotlin.math.abs(1 - crop[3]) * high < 1.1f
        draw(if (whole) Renderer.WHOLE else crop)
    }

    companion object {
        private const val BLENDS = 0x0BE2; private const val SOURCE_ALPHA = 0x0302; private const val CONSTANT = 0x8003
        /** From heights of a [picture] inside of a frame to heights of that frame. */
        fun lies(picture: Pair<Int, Int>, frame: Pair<Int, Int>, fill: Boolean, pose: Posed?): Warp {
            fun wide(a: Double) = Warp(doubleArrayOf(a, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
            return wide(frame.first / frame.second.toDouble()) * (pose ?: Posed.REST).forth(place(picture, frame, fill), frame) * wide(picture.first / picture.second.toDouble()).inverse()
        }
        /** Where a picture lies in the timeline's frame, both from 0 to 1: as large as it fits, or with [fill] as small as it covers. */
        fun place(picture: Pair<Int, Int>, canvas: Pair<Int, Int>, fill: Boolean): Box {
            val kx = canvas.first.toFloat() / picture.first; val ky = canvas.second.toFloat() / picture.second
            val k = if (fill) maxOf(kx, ky) else minOf(kx, ky)
            val w = picture.first * k / canvas.first; val h = picture.second * k / canvas.second
            return Box((1 - w) / 2, (1 - h) / 2, w, h)
        }
    }
}
