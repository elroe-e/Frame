package app.frame.gl

import android.opengl.GLES30 as GL
import app.frame.ai.Mattes
import app.frame.ai.Tracker
import app.frame.color.Cube
import app.frame.color.EffectType
import app.frame.color.Effects
import app.frame.color.Footage
import app.frame.color.Gamut
import app.frame.color.Grade
import app.frame.color.GradeParams
import app.frame.color.Hdr
import app.frame.color.Layer
import app.frame.color.Log
import app.frame.color.Look
import app.frame.color.Master
import app.frame.color.MoreParams
import app.frame.color.Node
import app.frame.color.Recipe
import app.frame.color.Shape
import app.frame.color.Tool
import app.frame.color.forTable
import app.frame.color.sourceOf
import app.frame.color.YuvToCode
import app.frame.media.Planes
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TEXTURE_EXTERNAL = 0x8D65

class Program(vararg stages: Pair<Int, String>) {
    constructor(fragment: String) : this(GL.GL_VERTEX_SHADER to Shaders.VERTEX, GL.GL_FRAGMENT_SHADER to fragment)
    val id = GL.glCreateProgram()
    private val at = HashMap<String, Int>()

    init {
        for ((type, src) in stages) {
            val s = GL.glCreateShader(type)
            GL.glShaderSource(s, src)
            GL.glCompileShader(s)
            val ok = IntArray(1)
            GL.glGetShaderiv(s, GL.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GL.glGetShaderInfoLog(s) }
            GL.glAttachShader(id, s)
            GL.glDeleteShader(s)
        }
        GL.glLinkProgram(id)
        val ok = IntArray(1)
        GL.glGetProgramiv(id, GL.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Program: " + GL.glGetProgramInfoLog(id) }
    }

    operator fun get(n: String) = at.getOrPut(n) { GL.glGetUniformLocation(id, n) }
    fun set(n: String, vararg v: Float) = when (v.size) {
        1 -> GL.glUniform1f(this[n], v[0])
        2 -> GL.glUniform2f(this[n], v[0], v[1])
        else -> GL.glUniform3f(this[n], v[0], v[1], v[2])
    }
    fun set(n: String, v: Int) = GL.glUniform1i(this[n], v)
    fun mat(n: String, v: FloatArray) = GL.glUniformMatrix3fv(this[n], 1, false, v, 0)
}

/** An off-screen image that can be drawn into and then read as a texture. */
class Target(val width: Int, val height: Int, format: Int, /** Also holds smaller copies of the picture, see [shrink]. */ small: Boolean = false) {
    /** Graphics chips need not blend between the pixels of 32-bit textures. */
    val texture = newTexture(GL.GL_TEXTURE_2D, if (format == GL.GL_RGBA32F) GL.GL_NEAREST else GL.GL_LINEAR)
    private val fbo = IntArray(1)

    init {
        GL.glTexStorage2D(GL.GL_TEXTURE_2D, if (small) 32 - Integer.numberOfLeadingZeros(maxOf(width, height)) else 1, format, width, height)
        if (small) GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR_MIPMAP_LINEAR)
        GL.glGenFramebuffers(1, fbo, 0)
        bind()
        GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, texture, 0)
        check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE) { "This phone's GPU cannot render ${width}x$height in the needed precision." }
    }

    fun bind() {
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, fbo[0])
        GL.glViewport(0, 0, width, height)
    }

    /** Makes the smaller copies from what was drawn. */
    fun shrink() { GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, texture); GL.glGenerateMipmap(GL.GL_TEXTURE_2D) }

    fun release() {
        GL.glDeleteFramebuffers(1, fbo, 0)
        GL.glDeleteTextures(1, intArrayOf(texture), 0)
    }
}

fun newTexture(target: Int, filter: Int): Int {
    val t = IntArray(1)
    GL.glGenTextures(1, t, 0)
    GL.glBindTexture(target, t[0])
    GL.glTexParameteri(target, GL.GL_TEXTURE_MIN_FILTER, filter)
    GL.glTexParameteri(target, GL.GL_TEXTURE_MAG_FILTER, filter)
    for (w in intArrayOf(GL.GL_TEXTURE_WRAP_S, GL.GL_TEXTURE_WRAP_T, GL.GL_TEXTURE_WRAP_R))
        if (w != GL.GL_TEXTURE_WRAP_R || target == GL.GL_TEXTURE_3D) GL.glTexParameteri(target, w, GL.GL_CLAMP_TO_EDGE)
    return t[0]
}

fun FloatArray.direct(): java.nio.FloatBuffer =
    ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().also { it.put(this); it.position(0) }

/**
 * The whole picture path, a graph of passes: a frame becomes the camera's code values in [source], then the input transform,
 * then a pass or more for each node of the grade, then the output, which draws to the screen, an encoder or an off-screen target.
 * A pass runs only when something before it changed and its picture is needed. Lives on one GL thread.
 * The pictures between passes are 32-bit: rounding to half float after every node adds up to several 10-bit codes.
 */
class Renderer(with: Renderer? = null) {
    /** The compiled programs, which renderers of one graphics context can share. */
    private class Programs {
        val space by lazy { Program(Shaders.SPACE) }
        val same by lazy { Program(Shaders.SAME) }
        val parallel by lazy { Program(Shaders.PARALLEL) }
        val layer by lazy { Program(Shaders.LAYER) }
        val node by lazy { Program(Shaders.node(false)) }
        val nodeMore by lazy { Program(Shaders.node(true)) }
        val small by lazy { Program(Shaders.SMALL) }
        val blur by lazy { Program(Shaders.BLUR) }
        val clean by lazy { Program(Shaders.CLEAN) }
        val grow by lazy { Program(Shaders.GROW) }
        val distance by lazy { Program(Shaders.DISTANCE) }
        val areas by lazy { Program(Shaders.AREAS) }
        val found by lazy { Program(Shaders.FOUND) }
        val guide by lazy { Program(Shaders.GUIDE) }
        val edge by lazy { Program(Shaders.EDGE) }
        val subjects by lazy { Program(Shaders.SUBJECTS) }
        val output = Program(Shaders.OUTPUT)
        val copy by lazy { Program(Shaders.COPY) }
        val planar by lazy { Program(Shaders.PLANAR) }
        val paint by lazy { Program(Shaders.PAINT) }
        val bare by lazy { Program(Shaders.BARE) }
        val put by lazy { Program(Fx.PUT) }
        /** The shaders of effects by their text. Null for one that this phone could not make. */
        val fx = HashMap<String, Program?>()
        val own = HashMap<String, Program>()
    }
    private val shared: Programs = with?.shared ?: Programs()
    /** A program for the pictures of others, kept with the rest. */
    internal fun own(source: String): Program = shared.own.getOrPut(source) { Program(source) }
    /** Changes with every picture that is loaded. */
    val stamp get() = frame
    var source: Target? = null
        private set
    private val output get() = shared.output
    private val copy get() = shared.copy
    private val planar get() = shared.planar
    private val hasYuvTarget = GL.glGetString(GL.GL_EXTENSIONS)?.contains("GL_EXT_YUV_target") == true
    private val external by lazy { Program(if (hasYuvTarget) Shaders.EXTERNAL_YUV else Shaders.EXTERNAL_RGB) }
    private var lut = 0
    private var lutCube: Cube? = null
    private var planes = IntArray(0)
    private var planesKey = ""
    /** A pass that is remembered from frame to frame: what it was made from last time, and its picture while that is kept. */
    private class Step {
        var from: List<Any?>? = null
        /** Changes whenever the picture would. */
        var stamp = 0
        var picture: Target? = null
        var made = -1
        var curves = 0
        /** The warper's nets, the outlines of free shapes, or the mattes of a subject. */
        var nets = IntArray(0)
        /** What an effect made of the frame before this one, and of this one: the moment and the picture. */
        var past: Pair<Long, Target>? = null
        var present: Pair<Long, Target>? = null
        fun free() { past?.second?.release(); present?.second?.release(); past = null; present = null; if (curves != 0) GL.glDeleteTextures(1, intArrayOf(curves), 0); GL.glDeleteTextures(nets.size, nets, 0) }
        var loaded: Grade? = null
    }

    /** Three sets of passes, so that a small picture for the scopes or one for another screen does not throw away the big one's. */
    private class Passes { val steps = HashMap<String, Step>(); val spare = ArrayList<Target>() }
    private val chains = List(3) { Passes() }
    private var stamps = 0
    /**
     * How many pictures between passes to hold on to besides those in use. Large graphs could fill the graphics memory: one
     * picture of a 4K frame takes 133 MB. What the next change needs is kept whatever this says.
     */
    var keep = 3

    /** Where the subject with a number is in the frame loaded now, or null if nobody followed it there. */
    var mattes: (Int) -> Mattes.Three? = { null }
    /** What belongs to the subject around a spot, by the number of the spot's movement. */
    var spots: (Int) -> Mattes.Three? = { null }

    /** Counts the frames loaded, so that passes can tell a new one. */
    private var frame = 0
    /** Passes drawn so far, for the tests. */
    var drawn = 0
        private set
    private val tables = HashMap<Log, Int>()

    init {
        GL.glBindVertexArray(IntArray(1).also { GL.glGenVertexArrays(1, it, 0) }[0])
        GL.glDisable(GL.GL_DITHER)
    }

    /** The frame loaded last without what [mix] put over it. */
    private var pure: Target? = null
    private var isPure = false

    /** Lays the frame that comes next over the one that was loaded, by [share]. Again for the same two frames when another share is needed. */
    fun mix(f: Planes, y: YuvToCode, share: Float) {
        val s = source ?: return
        val p = pure?.takeIf { it.width == s.width && it.height == s.height } ?: Target(s.width, s.height, GL.GL_RGBA16F).also { pure?.release(); pure = it; isPure = false }
        fun put(from: Target, to: Target) {
            to.bind(); GL.glUseProgram(copy.id); texture(0, GL.GL_TEXTURE_2D, from.texture)
            copy.set("uTex", 0); copy.set("uDither", 0f); draw(copy, floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
        }
        if (!isPure) put(s, p) else put(p, s)
        GL.glBlendColor(0f, 0f, 0f, share); GL.glBlendFunc(CONSTANT_ALPHA, ONE_MINUS_CONSTANT_ALPHA)
        over = true
        try { load(f, y) } finally { over = false; GL.glDisable(BLEND); isPure = true }
    }
    private var over = false

    private fun sourceOf(w: Int, h: Int): Target {
        frame++; isPure = false; painted = null
        source?.let { if (it.width == w && it.height == h) return it; it.release() }
        return Target(w, h, GL.GL_RGBA16F).also { source = it }
    }

    /** The source of another size that was used before, because views of two sizes can take turns in every frame. */
    private var spare: Target? = null

    /** Load a finished picture, one that was put together from others. */
    fun load(t: Target) {
        source?.let { if (it.width != t.width || it.height != t.height) { val old = spare; spare = it; source = old?.takeIf { o -> o.width == t.width && o.height == t.height }; if (source == null) old?.release() } }
        sourceOf(t.width, t.height).bind()
        GL.glUseProgram(shared.same.id); shared.same.set("uTex", 0)
        texture(0, GL.GL_TEXTURE_2D, t.texture)
        draw(shared.same, floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
    }

    private var lettered: Pair<Any, Target>? = null
    private var bits = 0
    /** Text with how much of each place it covers. It is drawn and handed over only when [key] is another one than last time. */
    fun letters(key: Any, w: Int, h: Int, draw: () -> android.graphics.Bitmap): Target {
        lettered?.let { (k, t) -> if (k == key) return t }
        val b = draw()
        val t = lettered?.second?.takeIf { it.width == w && it.height == h } ?: run { lettered?.second?.release(); if (bits != 0) GL.glDeleteTextures(1, intArrayOf(bits), 0); bits = 0; Target(w, h, GL.GL_RGBA16F) }
        val p = java.nio.ByteBuffer.allocateDirect(w * h * 4); b.copyPixelsToBuffer(p); p.position(0)
        GL.glActiveTexture(GL.GL_TEXTURE0)
        if (bits == 0) { bits = newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST); GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_RGBA8, w, h) }
        GL.glBindTexture(GL.GL_TEXTURE_2D, bits); GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4); GL.glPixelStorei(GL.GL_UNPACK_ROW_LENGTH, 0)
        GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, w, h, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, p)
        t.bind(); GL.glUseProgram(shared.bare.id); texture(0, GL.GL_TEXTURE_2D, bits); shared.bare.set("uTex", 0)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
        lettered = key to t
        return t
    }

    private var painted: Triple<app.frame.Paint, Int, Int>? = null

    /** Draw a picture that Frame makes itself, unless it is there already. */
    fun load(p: app.frame.Paint, w: Int, h: Int) {
        if (painted == Triple(p, w, h) && source != null) return
        sourceOf(w, h).bind()
        val s = shared.paint
        GL.glUseProgram(s.id)
        fun color(c: Int) = FloatArray(3) { (c shr (16 - 8 * it) and 255) / 255f }
        val turn = Math.toRadians(p.angle.toDouble()); val x = Math.cos(turn); val y = Math.sin(turn); val aspect = w.toDouble() / h
        // From one corner of the frame to the one across, whichever way it runs.
        val far = Math.abs(x) * aspect + Math.abs(y)
        s.set("uKind", p.fill.ordinal); s.set("uA", *color(p.a)); s.set("uB", *color(p.b)); s.set("uWay", (x / far).toFloat(), (y / far).toFloat()); s.set("uAspect", aspect.toFloat())
        draw(s, floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
        painted = Triple(p, w, h)
    }

    private val view = IntArray(4)

    private fun draw(p: Program, uv: FloatArray? = null) {
        if (uv != null) {
            GL.glGetIntegerv(GL.GL_VIEWPORT, view, 0)
            p.mat("uUv", uv)
            GL.glUniform4f(p["uView"], view[0].toFloat(), view[1].toFloat(), 1f / view[2], 1f / view[3])
        }
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }

    private fun texture(unit: Int, target: Int, id: Int) {
        GL.glActiveTexture(GL.GL_TEXTURE0 + unit)
        GL.glBindTexture(target, id)
    }

    private fun yuv(p: Program, y: YuvToCode) {
        p.mat("uYuv", y.matrix.gl())
        p.set("uYuvOffset", y.offset[0].toFloat(), y.offset[1].toFloat(), y.offset[2].toFloat())
        p.set("uYuvAdd", y.add.toFloat())
    }

    /** Load a frame decoded by FFmpeg, at its full size or [step] times smaller. */
    fun load(f: Planes, y: YuvToCode, step: Int = 1) {
        val wide = f.depth > 8
        // Made first: creating a target binds its texture, which must not displace the planes bound below.
        val into = sourceOf(f.width / step, f.height / step)
        val key = "${f.width}x${f.height}/${f.subX}${f.subY}/$wide"
        GL.glActiveTexture(GL.GL_TEXTURE0)
        fun w(i: Int) = if (i == 0) f.width else (f.width + f.subX - 1) / f.subX
        fun h(i: Int) = if (i == 0) f.height else (f.height + f.subY - 1) / f.subY
        if (key != planesKey) {
            GL.glDeleteTextures(planes.size, planes, 0)
            planes = IntArray(3) {
                newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST).also { _ ->
                    GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, if (wide) GL.GL_R16UI else GL.GL_R8UI, w(it), h(it))
                }
            }
            planesKey = key
        }
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 1)
        for (i in 0..2) {
            texture(i, GL.GL_TEXTURE_2D, planes[i])
            GL.glPixelStorei(GL.GL_UNPACK_ROW_LENGTH, if (wide) f.strides[i] / 2 else f.strides[i])
            GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, w(i), h(i), GL.GL_RED_INTEGER,
                if (wide) GL.GL_UNSIGNED_SHORT else GL.GL_UNSIGNED_BYTE, f.data[i])
        }
        GL.glPixelStorei(GL.GL_UNPACK_ROW_LENGTH, 0)
        into.bind()
        GL.glUseProgram(planar.id)
        planar.set("uY", 0); planar.set("uU", 1); planar.set("uV", 2); planar.set("uStep", step)
        planar.set("uScale", 1f / ((1 shl f.depth) - 1))
        GL.glUniform2i(planar["uSub"], f.subX, f.subY)
        yuv(planar, y)
        if (over) GL.glEnable(BLEND)
        draw(planar)
    }

    /** Load the current frame of a SurfaceTexture. [st] is its 4x4 transform. */
    fun loadExternal(tex: Int, st: FloatArray, w: Int, h: Int, y: YuvToCode, videoRangeCodes: Boolean) {
        sourceOf(w, h).bind()
        GL.glUseProgram(external.id)
        texture(0, TEXTURE_EXTERNAL, tex)
        external.set("uTex", 0)
        // SurfaceTexture puts v = 0 at the bottom; our images start at the top.
        val uv = floatArrayOf(st[0], st[1], 0f, -st[4], -st[5], 0f, st[12] + st[4], st[13] + st[5], 1f)
        if (hasYuvTarget) yuv(external, y)
        else if (videoRangeCodes) external.set("uRgb", 876f / 1023f, 64f / 1023f) else external.set("uRgb", 1f, 0f)
        draw(external, uv)
    }

    /** Picture coordinates for drawing: off-screen keeps the top row first, surfaces need it flipped. [crop] is the part to show. */
    private fun uv(toSurface: Boolean, rotation: Int, crop: List<Float> = WHOLE): FloatArray {
        // Where the output point (x, y from the top) lies in the stored picture, for a clockwise display rotation.
        fun at(x: Float, y: Float): Pair<Float, Float> {
            val u = crop[0] + x * crop[2]
            val v = crop[1] + (if (toSurface) 1 - y else y) * crop[3]
            return when ((rotation % 360 + 360) % 360) { 90 -> v to 1 - u; 180 -> 1 - u to 1 - v; 270 -> 1 - v to u; else -> u to v }
        }
        val o = at(0f, 0f); val x = at(1f, 0f); val y = at(0f, 1f)
        return floatArrayOf(x.first - o.first, x.second - o.second, 0f, y.first - o.first, y.second - o.second, 0f, o.first, o.second, 1f)
    }

    private fun transfer(l: Log, unit: Int) {
        tables[l]?.let { texture(unit, GL.GL_TEXTURE_2D, it); return }
        GL.glActiveTexture(GL.GL_TEXTURE0 + unit)
        tables[l] = newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST)
        GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_R32F, Log.TABLE, 2)
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
        GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, Log.TABLE, 2, GL.GL_RED, GL.GL_FLOAT, (l.decodeTable + l.encodeTable).direct())
    }

    private fun lut(cube: Cube?, unit: Int) {
        texture(unit, GL.GL_TEXTURE_3D, lut)
        if (cube === lutCube && lut != 0) return
        lutCube = cube
        if (lut != 0) GL.glDeleteTextures(1, intArrayOf(lut), 0)
        lut = newTexture(GL.GL_TEXTURE_3D, GL.GL_NEAREST)
        val n = cube?.size ?: 2
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
        GL.glTexImage3D(GL.GL_TEXTURE_3D, 0, GL.GL_RGB32F, n, n, n, 0, GL.GL_RGB, GL.GL_FLOAT, (cube?.rgb ?: FloatArray(24)).direct())
    }

    /**
     * A picture part way through the graph. [rotation] and [crop] are still to be applied when the loaded frame itself is
     * drawn, which is the stage without a [step].
     */
    private class Stage(val step: Step?, val stamp: Int, val inputs: List<Stage>, val fresh: Boolean, val rotation: Int = 0, val crop: List<Float> = WHOLE,
        /** How many times smaller than the target its picture is. */
        val div: Int = 1, val draw: (Step) -> Unit = {}) { var uses = 0 }

    /** Pictures that a node's shader reads besides the one it changes. */
    private class Extra(val around: List<Stage?>, val keys: List<Stage?>, val shapes: Stage?, val areas: Stage?, val subjects: Stage? = null, /** The spots that go by color, one bit each. */ val taped: Int = 0) { val all get() = around + keys + shapes + areas + subjects }

    private val Stage.texture get() = step?.picture?.texture ?: source!!.texture

    /** Works out what the graph needs at one size, before anything is drawn. */
    private inner class Plan(val recipe: Recipe, val w: Int, val h: Int, val rotation: Int, val crop: List<Float>, chain: Int) {
        val passes = chains[chain]
        /** What this plan uses of the remembered passes. */
        private val used = HashMap<String, Stage?>()
        private val stages = HashMap<String, Stage>()

        private fun pass(name: String, inputs: List<Stage>, what: List<Any?>, div: Int = 1, draw: (Step) -> Unit): Stage {
            used[name]?.let { return it }
            val s = passes.steps.getOrPut(name, ::Step)
            val from = listOf(inputs.map { it.stamp }, what, w, h, div)
            val same = s.from == from
            if (!same) { s.from = from; s.stamp = ++stamps }
            return Stage(s, s.stamp, inputs, same, div = div, draw = draw).also { used[name] = it }
        }

        private fun uv(s: Stage) = uv(false, s.rotation, s.crop)

        private val begin: Stage = run {
            val s = passes.steps.getOrPut("source", ::Step)
            used["source"] = null
            val from = listOf(frame, rotation, crop)
            val same = s.from == from
            if (!same) { s.from = from; s.stamp = ++stamps }
            val first = Stage(null, s.stamp, emptyList(), same, rotation, crop)
            val f = recipe.seen
            convert("input", first, f.log, recipe.start, if (f.expanded) 1023f / 876f else 1f, if (f.expanded) -64f / 876f else 0f)
        }

        /** From one color space to another. */
        private fun convert(name: String, b: Stage, from: Log, to: Log, scale: Float = 1f, add: Float = 0f): Stage {
            val home = Log.SLOG3_CINE
            if (from == to && scale == 1f) return b
            return pass(name, listOf(b), listOf(from, to, scale, from == Log.PQ && recipe.master.hdr)) {
                val p = shared.space
                GL.glUseProgram(p.id)
                transfer(from, 3); transfer(to, 1); texture(0, GL.GL_TEXTURE_2D, b.texture)
                p.set("uTex", 0); p.set("uTransfer", 3); p.set("uInto", 1); p.set("uCode", scale, add)
                val out = if (from == to || to == home) 0 else if (to == Log.REC709_DISPLAY) 2 else if (to == Log.REC709_SCREEN) 3 else 1
                p.set("uFrom", if (from == to) (if (to == home) 1 else 0) else if (from == Log.REC709_SCREEN) 3 else if (from == Log.PQ && recipe.master.hdr) 4 else if (from != home) 1 else if (out == 1) 2 else 0); p.set("uTo", out)
                p.mat("uLin", (if (from == Log.REC709_SCREEN) home.gamut else from.gamut).to(if (out == 1) to.gamut else home.gamut).gl())
                draw(p, uv(b))
            }
        }

        /** A stage that has the target's size, for passes that read several pictures. */
        private fun flat(s: Stage) = if (s.step != null) s else pass("flat", listOf(s), emptyList()) {
            GL.glUseProgram(shared.same.id); texture(0, GL.GL_TEXTURE_2D, s.texture); shared.same.set("uTex", 0); draw(shared.same, uv(s))
        }

        /** A picture softened by [sigma] pixels. A wide blur is made from a smaller picture, which costs little and looks the same. */
        private fun soft(name: String, from: Stage, sigma: Float): Stage {
            val own = flat(from).div; var div = own; while (sigma / div > 4 && div < 64) div *= 2
            val s = if (div == own) flat(from) else pass("$name small", listOf(flat(from)), emptyList(), div) { val p = shared.small; GL.glUseProgram(p.id); texture(0, GL.GL_TEXTURE_2D, flat(from).texture); p.set("uTex", 0); p.set("uStep", div / own); draw(p) }
            return ways("$name blur", s, div, listOf(sigma)) { x -> shared.blur.also { p -> GL.glUseProgram(p.id); p.set("uSigma", x / div) } }
        }
        /** The same pass across and then down. */
        private fun ways(name: String, from: Stage, div: Int, what: List<Float>, program: (Float) -> Program): Stage = (0..1).fold(from) { s, k -> pass("$name $k", listOf(s), what, div) {
            val p = program(what[0]); texture(0, GL.GL_TEXTURE_2D, s.texture); p.set("uTex", 0); GL.glUniform2i(p["uWay"], 1 - k, k); draw(p) } }

        /** The height of the whole picture in pixels of this drawing. Sizes of blurs count in it, so that a proxy looks like the export. */
        private val tall = h / crop[3]

        /** The areas that a node borrows from others, as one. */
        private fun joined(n: Node): Stage? {
            val l = n.areas.take(4).mapNotNull { b -> recipe.nodes.firstOrNull { it.id == b.id }?.let { k -> area(k)?.let { it to b.how } } }
            if (l.isEmpty()) return null
            return pass("areas ${n.id}", l.map { it.first }, l.map { it.second }) {
                val p = shared.areas; GL.glUseProgram(p.id)
                for (i in 0..3) { texture(i, GL.GL_TEXTURE_2D, l.getOrElse(i) { l[0] }.first.texture); p.set("uArea$i", i) }
                GL.glUniform4i(p["uHow"], l[0].second.ordinal, l.getOrNull(1)?.second?.ordinal ?: -1, l.getOrNull(2)?.second?.ordinal ?: -1, l.getOrNull(3)?.second?.ordinal ?: -1)
                draw(p)
            }
        }
        /** The picture whose alpha says where a node works, also while the node is off. Null without any mask. */
        private fun area(k: Node): Stage? = if (k.grade.layers.isEmpty() && !k.masked) null else if (k.tool == Tool.EFFECT) grade(k.copy(tool = Tool.GRADE, limit = true, strength = 1f), before(k.inputs[0]), name = "key ${k.id}") else grade(k, before(k.inputs[0]), name = "key ${k.id}".takeIf { !k.on || k.strength == 0f } ?: k.id)

        /** The mask of a subject at the size of the picture, or some times smaller when it is soft. */
        private fun subject(l: Layer, m: Mattes.Three): Stage {
            val name = if (l.spot != 0) "spot ${l.track}" else "subject ${l.subject}"
            val now = listOf(l.steady, l.refine, l.swell, l.soften, l.hair, l.more)
            // How large one pixel of the model is here, and how much smaller a picture may be to look that far around each place.
            val one = m.now.area.w * (w / crop[2]) / Tracker.MASK
            fun Float.div(): Int { var d = 1; while (this / d > 1.6f && d < 64) d *= 2; return d }
            val whole = flat(begin)
            fun little(d: Int): Stage = if (d == 1) whole else little(d / 2).let { l -> pass("$name little $d", listOf(l), emptyList(), d) { val p = shared.small; GL.glUseProgram(p.id); texture(0, GL.GL_TEXTURE_2D, l.texture); p.set("uTex", 0); p.set("uStep", 2); draw(p) } }
            // Loose hair is found by looking further, which also lets more of the background in.
            val reach = Math.pow(2.0, l.hair * 2 - .5).toFloat()
            val first = minOf(one, one * LOOKS[0] * reach).div() // fine enough to hold what the model is sure of
            val found = pass("$name found $now", emptyList(), listOf(m.before.takeIf { l.steady > 0 }, m.now, m.after.takeIf { l.steady > 0 }, l.steady, crop), first) { st -> found(st, m, l, first, w, h, crop) }
            // From far to near: each look starts from the edge that the one before found, and finds it more finely.
            var s = found; var div = first
            val looks = LOOKS.map { it * reach }.filter { it > 1 || one * it > .6f } // nothing is finer than the picture
            looks.forEachIndexed { k, far ->
                val sigma = maxOf(one * far / div, .8f); val from = s; val pic = little(div); val now = "$k $now"
                val guide = pass("$name guide $now", listOf(pic, from), listOf(sigma), div) { val p = shared.guide; GL.glUseProgram(p.id); texture(0, GL.GL_TEXTURE_2D, pic.texture); texture(1, GL.GL_TEXTURE_2D, from.texture); p.set("uTex", 0); p.set("uMask", 1); p.set("uSigma", sigma); draw(p) }
                val calm = ways("$name calm $now", guide, div, listOf(sigma)) { x -> shared.blur.also { p -> GL.glUseProgram(p.id); p.set("uSigma", x) } }
                val end = k == looks.lastIndex; val next = if (end) 1 else (one * looks[k + 1]).div(); val sharp = little(next); val step = div.toFloat() / next
                s = pass("$name edge $now", listOf(sharp, found, calm), listOf(l.refine.takeIf { end }), next) {
                    val p = shared.edge; GL.glUseProgram(p.id)
                    texture(0, GL.GL_TEXTURE_2D, sharp.texture); texture(1, GL.GL_TEXTURE_2D, found.texture); texture(2, GL.GL_TEXTURE_2D, calm.texture)
                    p.set("uTex", 0); p.set("uMask", 1); p.set("uGuide", 2); p.set("uDiv", step); p.set("uFirst", first.toFloat() / next); p.set("uRefine", if (end) l.refine else 1f); p.set("uCut", if (end) .15f - .1f * l.hair else .08f); draw(p)
                }
                div = next
            }
            if (l.swell != 0f) s = ways("$name swell $now", s, 1, listOf(l.swell * .02f * tall)) { x -> shared.grow.also { p -> GL.glUseProgram(p.id); p.set("uSize", x) } }
            if (l.soften > 0) s = soft("$name soft $now", s, maxOf(l.soften * l.soften * .04f * tall, .3f))
            return s
        }

        private fun spot(l: Layer) = if (l.byColor && l.track != 0) spots(l.track) else null

        private fun subjects(n: Node, layers: List<Layer>): Stage? {
            if (layers.none { it.shape == Shape.SUBJECT }) return null
            val l = layers.map { x -> if (x.shape == Shape.SUBJECT) mattes(x.subject)?.let { subject(x, it) } else spot(x)?.let { subject(x, it) } }
            return pass("subjects ${n.id}", l.filterNotNull(), l.map { it != null }) {
                val p = shared.subjects; GL.glUseProgram(p.id)
                for (i in 0..3) { l.getOrNull(i)?.let { texture(i, GL.GL_TEXTURE_2D, it.texture) }; p.set("uMask$i", i) }
                fun step(i: Int) = l.getOrNull(i)?.div?.toFloat() ?: 0f
                GL.glUniform4f(p["uSteps"], step(0), step(1), step(2), step(3))
                draw(p)
            }
        }

        private fun extra(n: Node, b: Stage, params: GradeParams): Extra {
            val m = n.grade.more; val layers = n.grade.layers.take(Layer.MAX)
            val around = listOf(m.blur * m.blur * .05f, .0006f + m.sharpenSize * m.sharpenSize * .01f, .008f + m.mistSize * .05f, .02f).zip(listOf(m.blur > 0, m.sharpen > 0, m.mist > 0, m.detail != 0f))
                .mapIndexed { i, (size, on) -> if (on) soft("around$i ${n.id}", b, maxOf(size * tall, .3f)) else null }
            val keys = arrayOfNulls<Stage>(4)
            var shapes: Stage? = null
            if (layers.any { it.shape.free }) shapes = pass("shapes ${n.id}", emptyList(), layers.map { if (it.shape.free) listOf(it.shape, it.corners, it.cx, it.cy, it.rx, it.ry, it.angle) else null } + crop, 2) { st -> distance(st, layers, w / crop[2] / tall, crop) }
            if (layers.any { it.finesse }) {
                val raw = pass("keys ${n.id}", listOfNotNull(b) + around.filterNotNull(), listOf(n.grade, params.space, crop)) { st -> node(st, b.texture, n, params, w / crop[2] / tall, crop, -1, uv(b), 4, Extra(around, keys.toList(), shapes, null)) }
                layers.forEachIndexed { i, l -> if (l.finesse) {
                    var s = pass("clean$i ${n.id}", listOf(raw), listOf(l.cleanBlack, l.cleanWhite, l.denoise)) { val p = shared.clean; GL.glUseProgram(p.id); texture(0, GL.GL_TEXTURE_2D, raw.texture); p.set("uTex", 0); p.set("uWhich", i); p.set("uClean", l.cleanBlack, l.cleanWhite, l.denoise); draw(p) }
                    if (l.grow != 0f) s = ways("grow$i ${n.id}", s, 1, listOf(l.grow * .02f * tall)) { x -> shared.grow.also { p -> GL.glUseProgram(p.id); p.set("uSize", x) } }
                    if (l.blur > 0) s = soft("soft$i ${n.id}", s, maxOf(l.blur * l.blur * .04f * tall, .3f))
                    keys[i] = s
                } }
            }
            return Extra(around, keys.toList(), shapes, null, subjects(n, layers), layers.withIndex().sumOf { (i, x) -> if (spot(x) != null) 1 shl i else 0 })
        }

        private val before get() = { id: String -> stages[id] ?: begin }

        fun grade(n: Node, b: Stage, matte: Int = -1, stage: Int = 0, name: String = n.id): Stage {
            val key = n.outside?.let { o -> area(recipe.nodes.first { it.id == o }) }
            // Without any mask there is nothing outside it either.
            if (n.outside != null && key == null) return b
            val space = recipe.spaces.getValue(n.id)
            val params = params(n.grade, space)
            val x = (if (params.more != null) extra(n, b, params) else Extra(emptyList(), emptyList(), null, null)).let { if (n.areas.isEmpty()) it else Extra(it.around, it.keys, it.shapes, joined(n), it.subjects, it.taped) }
            return pass(name, listOfNotNull(b, key) + x.all.filterNotNull(), listOf(n.grade, n.limit, n.strength, space, matte, stage, crop, key == null, x.areas == null)) { st -> node(st, b.texture, n, params, w / crop[2] / tall, crop, matte, uv(b), stage, x, key?.texture ?: 0) }
        }

        private fun mix(n: Node): Stage {
            val source = splits.getValue(n.id)
            val on = n.inputs.filterIndexed { i, id -> i == 0 || n.on && id != source && recipe.nodes.first { it.id == id }.let { it.on && !(it.tool == Tool.GRADE && it.grade.neutral) } }
            var at = before(on[0])
            for ((i, id) in on.withIndex()) {
                if (i == 0) continue
                val under = flat(at); val top = flat(before(id))
                if (n.tool == Tool.PARALLEL) {
                    val base = flat(before(source))
                    if (top === base) continue
                    at = if (under === base) top else pass("${n.id}/$i", listOf(under, top, base), listOf(n.tool)) {
                        val p = shared.parallel
                        GL.glUseProgram(p.id)
                        texture(0, GL.GL_TEXTURE_2D, top.texture); texture(1, GL.GL_TEXTURE_2D, under.texture); texture(2, GL.GL_TEXTURE_2D, base.texture)
                        p.set("uTex", 0); p.set("uUnder", 1); p.set("uBase", 2)
                        draw(p)
                    }
                } else {
                    val masked = recipe.nodes.first { it.id == id }.masked
                    at = pass("${n.id}/$i", listOf(under, top), listOf(n.tool, masked, n.blend)) {
                        val p = shared.layer
                        GL.glUseProgram(p.id)
                        texture(0, GL.GL_TEXTURE_2D, top.texture); texture(1, GL.GL_TEXTURE_2D, under.texture)
                        p.set("uTex", 0); p.set("uUnder", 1); p.set("uMasked", if (masked) 1 else 0); p.set("uMode", n.blend.ordinal)
                        draw(p)
                    }
                }
            }
            return at
        }

        /** What an effect makes of [b], where the masks of its node are. */
        private fun effect(n: Node, b: Stage): Stage {
            val u = n.use ?: return b; val t = Effects[u.type] ?: return b
            val key = n.outside?.let { o -> area(recipe.nodes.first { it.id == o }) }
            if (n.outside != null && key == null) return b
            if (t.parts.any { it is EffectType.Pass && program(t, it) == null }) return b
            val space = recipe.spaces.getValue(n.id); val id = "fx ${n.id}"
            // A node after a mask of its own takes the picture that the mask was made from as it is.
            val start = flat(convert("$id in", b, space, Log.SLOG3_CINE))
            val values = t.knobs.associateWith { k -> t.values(u.v, k) }; val single = values.filterKeys { it.kind.size == 1 }.entries.associate { (k, v) -> k.name to v[0] }
            val made = hashMapOf("image" to start); val moment = if (t.moves) u.us else 0L
            for (p in t.parts) made[p.name] = when (p) {
                is EffectType.Soft -> (p.sigma(single) * tall).let { s -> if (s.isNaN() || s < .3f) made.getValue(p.of) else soft("$id ${p.name}", made.getValue(p.of), s.coerceAtMost(tall)) }
                is EffectType.Pass -> { val names = Fx.inputs(t, p); val from = names.filter { it != "last" }.map { it to made.getValue(it) }
                    // The part that is remembered has the memory. Others only look at it, so it has to know the moment first.
                    val keeper = t.remember?.let { r -> passes.steps.getOrPut("$id $r", ::Step) }; val less = t.remember?.let { r -> (t.parts.first { it.name == r } as EffectType.Pass).div } ?: 1
                    pass("$id ${p.name}", from.map { it.second }, listOf(t.source, values.values.toList(), moment), p.div) { st ->
                        keeper?.let { k -> k.present?.let { x -> if (x.first != moment) { val old = k.past?.second; k.past = x.takeIf { kotlin.math.abs(moment - x.first) <= LAST && x.second.width == wide(less) && x.second.height == high(less) }
                            if (k.past == null) x.second.release(); old?.release(); k.present = null } } }
                        val s = program(t, p)!!; GL.glUseProgram(s.id)
                        from.forEachIndexed { i, (name, x) -> texture(i, GL.GL_TEXTURE_2D, x.texture); s.set("t_$name", i); s.set("d_$name", x.div.toFloat()) }
                        val past = keeper?.past
                        if ("last" in names) { val i = from.size; texture(i, GL.GL_TEXTURE_2D, past?.second?.texture ?: start.texture); s.set("t_last", i); s.set("d_last", if (past == null) start.div.toFloat() else less.toFloat()) }
                        s.set("known", if (past != null) 1 else 0); s.set("uSize", wide(p.div).toFloat(), high(p.div).toFloat()); s.set("uWhole", w.toFloat(), h.toFloat()); s.set("aspect", w / crop[2] / tall)
                        s.set("time", moment % 600_000_000 / 1e6f); s.set("seed", (moment / 1000 % 100_003).toFloat())
                        for ((k, v) in values) s.set(k.name, *v.toFloatArray())
                        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
                        if (p.name == t.remember) st.present = moment to keep(st.present?.second, st.picture!!)
                    } }
            }
            val end = made.getValue(EffectType.PICTURE); val masked = n.grade.layers.isNotEmpty() || n.masked
            if (!masked && n.strength == 1f) return convert("$id out", end, Log.SLOG3_CINE, space)
            val area = if (masked) grade(n.copy(tool = Tool.GRADE, limit = true, strength = 1f), b, name = "key ${n.id}") else null
            val put = pass(id, listOfNotNull(end, start, area), listOf(n.strength, masked)) {
                val p = shared.put; GL.glUseProgram(p.id); texture(0, GL.GL_TEXTURE_2D, end.texture); texture(1, GL.GL_TEXTURE_2D, start.texture); area?.let { texture(2, GL.GL_TEXTURE_2D, it.texture) }
                p.set("uTex", 0); p.set("uUnder", 1); p.set("uArea", 2); p.set("uStrength", n.strength); p.set("uMasked", if (masked) 1 else 0); GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
            }
            return convert("$id out", put, Log.SLOG3_CINE, space)
        }
        /** A copy of what a part made, for the next frame. */
        private fun keep(old: Target?, from: Target): Target {
            val to = old ?: Target(from.width, from.height, GL.GL_RGBA16F); to.bind()
            GL.glUseProgram(shared.same.id); shared.same.set("uTex", 0); texture(0, GL.GL_TEXTURE_2D, from.texture); draw(shared.same, floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
            from.bind(); return to
        }

        private val splits by lazy { recipe.nodes.sourceOf() }

        /** The picture that reaches the node [until], or the one that leaves the graph. */
        fun run(until: String? = null): Stage {
            for (n in recipe.nodes) {
                val b = before(n.inputs[0])
                if (n.id == until) return b
                stages[n.id] = when {
                    n.mixer -> mix(n)
                    !n.on || n.strength == 0f -> b
                    n.tool == Tool.SPACE -> convert(n.id, b, n.from, n.to)
                    n.tool == Tool.EFFECT -> effect(n, b)
                    n.grade.neutral -> b
                    else -> grade(n, b)
                }
            }
            return recipe.nodes.lastOrNull()?.let { stages[it.id] } ?: begin
        }

        /** The result in the space that the output starts from. */
        fun finished(): Stage = run().let { if (recipe.look == Look.LOG) it else convert("out", it, recipe.end, Log.SLOG3_CINE) }

        /** Where the mask [layer] of a node works. For a spot it is the mask that it belongs to. */
        fun matte(id: String, layer: Int): Stage? = recipe.nodes.firstOrNull { it.id == id }?.let { n -> val l = n.grade.layers; val i = l.getOrNull(layer)?.takeIf { it.spot != 0 }?.let { s -> l.indexOfFirst { it.has(s) } }?.takeIf { it >= 0 } ?: layer
            grade(n, before(n.inputs[0]), i, 3, "matte") }

        /** Draws what [ends] need, and lets go of pictures that nothing needs any more. */
        fun draw(ends: List<Stage>) {
            // The loaded frame is read at another size or 1:1. That is the same for every pass here.
            val s = source!!
            smooth(s, crop != WHOLE || if (rotation % 180 == 0) s.width != w || s.height != h else s.width != h || s.height != w)
            passes.spare.removeAll { t -> (!mine(t) || used.values.none { it != null && wide(it.div) == t.width && high(it.div) == t.height }).also { if (it) t.release() } }
            val order = ArrayList<Stage>(); val seen = HashSet<Stage>(); val kept = HashSet<Step>()
            fun visit(x: Stage) {
                val step = x.step ?: return
                x.uses++
                if (!seen.add(x)) return
                if (step.made == x.stamp && step.picture != null) return
                x.inputs.forEach(::visit)
                // What did not change but feeds something that did is what the next move of the same control starts from.
                if (!x.fresh) x.inputs.forEach { i -> if (i.fresh && i.step != null) kept += i.step }
                order += x
            }
            ends.forEach(::visit)
            passes.steps.entries.removeAll { (n, step) -> (n !in used).also { gone -> if (gone) { give(step); step.free() } } }
            // Out of date pictures go first, then those that no pass left to draw will read.
            for (step in passes.steps.values) if (step.picture != null && step.made != step.stamp) give(step)
            val still = used.values.filter { it != null && it.inputs.isEmpty() }.mapTo(HashSet()) { it!!.step }
            for (x in order) {
                val step = x.step!!
                val t = passes.spare.indexOfLast { it.width == wide(x.div) && it.height == high(x.div) }.let { if (it < 0) null else passes.spare.removeAt(it) } ?: Target(wide(x.div), high(x.div), GL.GL_RGBA32F)
                t.bind()
                step.picture = t
                x.draw(step)
                drawn++
                step.made = x.stamp
                x.inputs.forEach { it.uses-- }
                val busy = seen.filter { it.uses > 0 }.mapTo(HashSet()) { it.step }
                // What no frame changes, such as the outlines of shapes, is worth keeping while it is used.
                passes.steps.values.filter { it.picture != null && it !in still && it !in busy && it !in kept && it !== step }.sortedBy { it.made }.dropLast(keep).forEach(::give)
            }
        }

        /** Frees a pass's picture for the next one. Their number stays small, because every pass takes a free one first. */
        private fun give(s: Step) { val t = s.picture ?: return; s.picture = null; if (mine(t)) passes.spare += t else t.release() }
        private fun wide(div: Int) = (w + div - 1) / div
        private fun high(div: Int) = (h + div - 1) / div
        private fun mine(t: Target) = generateSequence(1) { it * 2 }.takeWhile { it <= 64 }.any { wide(it) == t.width && high(it) == t.height }
    }

    /** Null when the phone refuses it, so that a mistake in someone's own effect does not take the picture away. */
    private fun program(t: EffectType, p: EffectType.Pass): Program? = shared.fx.getOrPut("${p.name}\n${t.source}") { runCatching { Program(Fx.shader(t, p)) }.onFailure { broken.putIfAbsent(t.source, it.message ?: "") }.getOrNull() }
    /** Tries every shader of an effect and says what is wrong, or null. */
    fun tryOut(t: EffectType): String? { for (p in t.parts) if (p is EffectType.Pass && program(t, p) == null) return broken[t.source]; return null }

    /** Blends between pixels only when the size changes. At 1:1 even a tiny weight would let neighbours leak in. */
    private fun smooth(t: Target, on: Boolean) {
        texture(0, GL.GL_TEXTURE_2D, t.texture)
        for (k in intArrayOf(GL.GL_TEXTURE_MIN_FILTER, GL.GL_TEXTURE_MAG_FILTER)) GL.glTexParameteri(GL.GL_TEXTURE_2D, k, if (on) GL.GL_LINEAR else GL.GL_NEAREST)
    }

    /** Settings worked out for the shader, for as long as they are in use. Making their tables takes longer than finding them here. */
    private val ready = object : LinkedHashMap<Pair<Grade, Log>, GradeParams>(32, .75f, true) { override fun removeEldestEntry(e: Map.Entry<Pair<Grade, Log>, GradeParams>) = size > 48 }
    private fun params(g: Grade, space: Log) = ready.getOrPut(g to space) { GradeParams(g, space) }

    private fun net(id: Int, unit: Int, w: Int, h: Int, v: FloatArray): Int {
        GL.glActiveTexture(GL.GL_TEXTURE0 + unit)
        val t = if (id != 0) id.also { GL.glBindTexture(GL.GL_TEXTURE_2D, it) } else newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST).also { GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_RG32F, w, h) }
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
        GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, w, h, GL.GL_RG, GL.GL_FLOAT, v.direct())
        return t
    }

    /** Draws what the model found for the frames around this one, [div] times smaller than the picture of [w] by [h]. */
    private fun found(st: Step, m: Mattes.Three, l: Layer, div: Int, w: Int, h: Int, crop: List<Float>) {
        val steady = l.steady
        val all = listOf(m.before ?: m.now, m.now, m.after ?: m.now)
        val n = Tracker.MASK
        if (st.nets.isEmpty()) st.nets = IntArray(3) { GL.glActiveTexture(GL.GL_TEXTURE0 + it); newTexture(GL.GL_TEXTURE_2D, GL.GL_LINEAR).also { GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_R8, n, n) } }
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 1)
        all.forEachIndexed { i, x -> if (i == 1 || steady > 0) { texture(i, GL.GL_TEXTURE_2D, st.nets[i]); GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, n, n, GL.GL_RED, GL.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(n * n).put(x.mask).apply { position(0) }) } }
        val p = shared.found
        GL.glUseProgram(p.id)
        p.set("uBefore", 0); p.set("uNow", 1); p.set("uAfter", 2); p.set("uSteady", steady); p.set("uWide", 1 + 2 * l.hair); p.set("uMore", l.more * 4); p.set("uDiv", div.toFloat()); p.set("uSize", w.toFloat(), h.toFloat())
        GL.glUniform4fv(p["uAreas"], 3, all.flatMap { listOf(it.area.x, it.area.y, it.area.w, it.area.h) }.toFloatArray(), 0)
        GL.glUniform4f(p["uCrop"], crop[0], crop[1], crop[2], crop[3])
        draw(p)
    }

    /** Draws how far each pixel is from the outlines of the free shapes in [layers]. */
    private fun distance(st: Step, layers: List<Layer>, aspect: Float, crop: List<Float>) {
        val most = Layer.CORNERS * Layer.BEND
        val v = FloatArray(most * 4 * 2); val count = IntArray(4)
        layers.forEachIndexed { k, l -> if (l.shape.free) {
            val s = kotlin.math.sin(l.angle * 2 * Math.PI).toFloat(); val c = kotlin.math.cos(l.angle * 2 * Math.PI).toFloat()
            val o = l.outline(); count[k] = o.size
            o.forEachIndexed { i, (x, y) -> val a = x * l.rx; val b = y * l.ry; v[(k * most + i) * 2] = l.cx * aspect + c * a - s * b; v[(k * most + i) * 2 + 1] = l.cy + s * a + c * b }
        } }
        st.nets = intArrayOf(net(st.nets.firstOrNull() ?: 0, 0, most, 4, v))
        val p = shared.distance
        GL.glGetIntegerv(GL.GL_VIEWPORT, view, 0)
        GL.glUseProgram(p.id); p.set("uLines", 0); GL.glUniform4i(p["uCount"], count[0], count[1], count[2], count[3]); GL.glUniform4f(p["uCrop"], crop[0], crop[1], crop[2], crop[3])
        p.set("uSize", view[2].toFloat(), view[3].toFloat()); p.set("uAspect", aspect)
        draw(p)
    }

    private fun node(st: Step, from: Int, n: Node, p: GradeParams, aspect: Float, crop: List<Float>, matte: Int, uv: FloatArray, stage: Int, x: Extra? = null, key: Int = 0) {
        val g = n.grade; val space = p.space; val m = p.more
        if (st.curves == 0) {
            GL.glActiveTexture(GL.GL_TEXTURE1)
            st.curves = newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST)
            GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_RGBA32F, GradeParams.CURVE_SIZE, 3)
        }
        texture(1, GL.GL_TEXTURE_2D, st.curves)
        val old = st.loaded
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
        fun row(y: Int, n: Int, v: FloatArray) = GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, y, GradeParams.CURVE_SIZE, n, GL.GL_RGBA, GL.GL_FLOAT, v.direct())
        if (old == null || old.curves != g.curves || old.hueCurves != g.hueCurves) row(0, 2, p.curves + p.hue)
        if (m != null && m.satOn && (old == null || old.more.satCurves != g.more.satCurves)) row(2, 1, m.sat)
        if (m != null && (m.hueOn || m.lightOn)) {
            if (st.nets.isEmpty()) st.nets = IntArray(2)
            if (m.hueOn && (st.nets[0] == 0 || old == null || old.more.warpHue != g.more.warpHue || old.more.strokes != g.more.strokes)) st.nets[0] = net(st.nets[0], 13, MoreParams.AROUND, MoreParams.OUT, m.hue)
            if (m.lightOn && (st.nets[1] == 0 || old == null || old.more.warpLight != g.more.warpLight)) st.nets[1] = net(st.nets[1], 14, MoreParams.FINE, MoreParams.FINE, m.lights)
        }
        st.loaded = g
        texture(0, GL.GL_TEXTURE_2D, from)
        val own = space != Log.SLOG3_CINE
        (x?.areas?.texture ?: key).let { if (it != 0) texture(2, GL.GL_TEXTURE_2D, it) }
        if (own) transfer(space, 3)
        val node = if (m == null) shared.node else shared.nodeMore
        GL.glUseProgram(node.id)
        with(node) {
            set("uTex", 0); set("uCurves", 1); set("uKey", 2); set("uTransfer", 3)
            set("uOwn", if (own) 1 else 0); set("uBlack", p.black); set("uStrength", n.strength); set("uLimit", if (n.limit) 1 else 0); set("uOutside", if (key != 0) 1 else 0); set("uAreas", if (x?.areas != null) 1 else 0)
            mat("uLin", p.lin.gl()); set("uBalance", if (p.linOn || m?.zonesOn == true) 1 else 0)
            set("uLift", *p.lift); set("uGamma", *p.gamma); set("uGain", *p.gain); set("uOffset", *p.offset)
            set("uContrast", p.contrast); set("uPivot", p.pivot); set("uSaturation", p.saturation)
            set("uShadows", p.shadows); set("uHighlights", p.highlights)
            set("uHue", if (p.hueOn) 1 else 0); set("uLayers", p.layers); set("uMatte", matte); set("uStage", stage)
            set("uAspect", aspect); GL.glUniform4f(this["uCrop"], crop[0], crop[1], crop[2], crop[3])
            // Keys that are only now being made cannot have been cleaned yet.
            val shapeC = if (stage == 0 || stage == 3) p.shapeC else p.shapeC.copyOf().also { for (i in 0..3) it[i * 4 + 1] = 0f }
            for ((n, v) in listOf("uKeyA" to p.keyA, "uKeyB" to p.keyB, "uShapeA" to p.shapeA, "uShapeB" to p.shapeB, "uShapeC" to shapeC, "uAdjustA" to p.adjustA, "uAdjustB" to p.adjustB))
                GL.glUniform4fv(this[n], Layer.MAX, v, 0)
            if (m != null) more(this, st, p, m, g.more, x)
        }
        draw(node, uv)
    }

    /** What only the shader with every tool has. */
    private fun more(to: Program, st: Step, p: GradeParams, m: MoreParams, g: app.frame.color.More, x: Extra?) = with(to) {
        // Every sampler needs a unit of its own kind, used or not.
        fun read(name: String, unit: Int, s: Stage?) { set(name, unit); if (s != null) texture(unit, GL.GL_TEXTURE_2D, s.texture) }
        listOf("uBlurred", "uSharp", "uMist", "uWide").forEachIndexed { i, n -> read(n, 4 + i, x?.around?.getOrNull(i)) }
        for (i in 0..3) read("uClean$i", 8 + i, x?.keys?.getOrNull(i))
        read("uShapes", 12, x?.shapes); set("uWarp", 13); set("uWarpLight", 14); read("uSubjects", 15, x?.subjects); set("uTaped", x?.taped ?: 0)
        if (m.hueOn) texture(13, GL.GL_TEXTURE_2D, st.nets[0])
        if (m.lightOn) texture(14, GL.GL_TEXTURE_2D, st.nets[1])
        fun four(n: String, v: List<Float>) = GL.glUniform4f(this[n], v[0], v[1], v[2], v[3])
        fun Stage?.on(v: Float) = if (this == null) 0f else v
        val a = List(4) { x?.around?.getOrNull(it) }
        four("uAround", listOf(a[0].on(1f), a[1].on(g.sharpen * 3), a[2].on(g.mist), a[3].on(g.detail)))
        four("uSteps", a.map { it?.div?.toFloat() ?: 1f }); four("uCleanSteps", List(4) { x?.keys?.getOrNull(it)?.div?.toFloat() ?: 1f })
        set("uZonesOn", if (m.zonesOn) 1 else 0); set("uLogOn", if (m.logOn) 1 else 0); set("uMixerOn", if (m.mixerOn) 1 else 0); set("uSatOn", if (m.satOn) 1 else 0); set("uWarpOn", if (m.hueOn) 1 else 0); set("uWarpLightOn", if (m.lightOn) 1 else 0)
        GL.glUniform4fv(this["uZone"], 7, m.zones, 0); GL.glUniform4fv(this["uZoneEdge"], 7, m.edges, 0); GL.glUniform3fv(this["uLogs"], 3, m.logs, 0)
        set("uLight", *m.light); set("uLogRange", m.logLow, m.logHigh); set("uAxis", *m.axis); mat("uMixer", m.mixer); set("uBoost", m.boost)
        GL.glUniform4fv(this["uRgbLo"], 4, p.rgbLo, 0); GL.glUniform4fv(this["uRgbHi"], 4, p.rgbHi, 0); GL.glUniform4fv(this["uColors"], 32, p.colors, 0)
    }

    private val box = IntArray(4)
    private val bound = IntArray(1)

    /** Runs [f] with the size of the target bound now, and binds that target again. */
    private fun <T> keepingTarget(f: (Int, Int) -> T): T {
        GL.glGetIntegerv(GL.GL_VIEWPORT, box, 0)
        GL.glGetIntegerv(GL.GL_FRAMEBUFFER_BINDING, bound, 0)
        val (x, y, w, h) = box
        val to = bound[0]
        return f(w, h).also { GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, to); GL.glViewport(x, y, w, h) }
    }

    /** The graded picture last drawn, waiting for its output, and the mask to show with it. */
    private var graded: Stage? = null
    private var masked: Stage? = null

    /** Draw the loaded frame through a recipe into the bound target. The passes run at that target's size. */
    fun grade(
        recipe: Recipe, dither: Float, toSurface: Boolean = true, rotation: Int = 0,
        /** A node and which of its masks to show, by dimming everything outside it. */
        matte: Pair<String, Int>? = null,
        /** The part of the picture to show, as left, top, width and height between 0 and 1. */
        crop: List<Float> = WHOLE,
        /** 1 for a second picture of the same frame, such as the scopes' while zoomed in, and 2 for one on another screen. */
        chain: Int = 0,
    ) {
        if (source == null) return
        keepingTarget { w, h -> with(Plan(recipe, w, h, rotation, crop, chain)) {
            graded = finished(); masked = matte?.let { (n, l) -> matte(n, l) }
            draw(listOfNotNull(graded, masked))
        } }
        again(recipe, dither, toSurface)
    }

    /** Draws the loaded frame through the nodes of a recipe and leaves out its output, so that nothing is cut off at black and white. */
    internal fun codes(recipe: Recipe, rotation: Int = 0) {
        if (source == null) return
        val s = keepingTarget { w, h -> with(Plan(recipe, w, h, rotation, WHOLE, 0)) { run().also { draw(listOf(it)) } } }
        GL.glUseProgram(shared.same.id); shared.same.set("uTex", 0); texture(0, GL.GL_TEXTURE_2D, s.texture)
        draw(shared.same, uv(false, s.rotation, s.crop))
    }

    /** Draw the picture that [grade] just made into another target, such as the scopes'. Only the output runs again. */
    fun again(recipe: Recipe, dither: Float, toSurface: Boolean) {
        val s = graded ?: return
        val out = recipe.out; val cube = recipe.cube; val log = recipe.seen.log
        val look = if (recipe.look == Look.LUT && cube == null) Look.SCREEN else recipe.look
        transfer(log, 3); lut(cube, 2); texture(0, GL.GL_TEXTURE_2D, s.texture)
        masked?.let { texture(1, GL.GL_TEXTURE_2D, it.texture) }
        GL.glUseProgram(output.id)
        with(output) {
            set("uTex", 0); set("uMatteTex", 1); set("uLut", 2); set("uTransfer", 3)
            set("uLutMin", *(cube?.min ?: FloatArray(3))); set("uLutMax", *(cube?.max ?: floatArrayOf(1f, 1f, 1f)))
            mat("uToLut", Gamut.S_GAMUT3_CINE.to(log.gamut).gl()); set("uLutOwn", if (out.lutSLog3) 0 else 1)
            set("uLutMix", out.lutMix); set("uDither", dither); set("uLook", look.ordinal); set("uMatte", if (masked != null) 1 else 0)
            set("uMaster", recipe.master.ordinal); set("uRise", recipe.rise); set("uReach", Hdr.reach(recipe.footage.log).toFloat()); set("uRoom", if (recipe.master == Master.HLG) 1f else Hdr.room(recipe.peak).toFloat())
        }
        draw(output, uv(toSurface, s.rotation, s.crop))
        drawn++
    }

    private val picker = Step()

    /** Draw hue, saturation and brightness as the masks of the node [id] see them, for picking a colour. [plain] gives the codes that reach the node instead, and [warper] the color as the node's warper gets it. */
    fun pick(recipe: Recipe, id: String, rotation: Int, plain: Boolean = false, warper: Boolean = false) {
        if (source == null) return
        val n = recipe.nodes.first { it.id == id }
        val (w, h) = keepingTarget { w, h -> w to h }
        val before = keepingTarget { _, _ -> with(Plan(recipe, w, h, rotation, WHOLE, 1)) { run(id).also { draw(listOf(it)) } } }
        node(picker, before.texture, n, params(n.grade, recipe.spaces.getValue(id)), w.toFloat() / h, WHOLE, -1, uv(false, before.rotation), if (plain) 2 else if (warper) 5 else 1)
    }

    /** Draw the camera's own codes, turned the way the picture is seen. */
    fun raw(rotation: Int) {
        val s = source ?: return
        smooth(s, true)
        GL.glUseProgram(shared.same.id); shared.same.set("uTex", 0)
        draw(shared.same, uv(false, rotation))
    }

    /**
     * What a recipe does to every color, as a table of [n] steps a side for other apps. It takes the codes of the
     * recipe's own recording type and gives the finished picture. Areas are left out: see [forTable].
     */
    fun table(recipe: Recipe, n: Int): Cube {
        sourceOf(n * n, n)
        val f = FloatArray(n * n * n * 4) { val i = it / 4; when (it % 4) { 0 -> i % (n * n) % n; 1 -> i / (n * n); 2 -> i % (n * n) / n; else -> n - 1 }.toFloat() / (n - 1) }
        texture(0, GL.GL_TEXTURE_2D, source!!.texture)
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
        GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, n * n, n, GL.GL_RGBA, GL.GL_FLOAT, f.direct())
        val t = Target(n * n, n, GL.GL_RGBA32F)
        t.bind()
        grade(recipe.forTable(), 0f, toSurface = false)
        val out = ByteBuffer.allocateDirect(f.size * 4).order(ByteOrder.nativeOrder())
        GL.glReadPixels(0, 0, n * n, n, GL.GL_RGBA, GL.GL_FLOAT, out)
        t.release()
        out.asFloatBuffer().get(f)
        // Green runs down the picture and blue across its tiles.
        return Cube(n, FloatArray(3), FloatArray(3) { 1f }, FloatArray(n * n * n * 3) { val i = it / 3; f[((i / n % n) * n * n + i / (n * n) * n + i % n) * 4 + it % 3] })
    }

    /** Lets the graphics memory go. */
    fun release() {
        source?.release(); source = null; spare?.release(); spare = null; painted = null; graded = null; masked = null
        for (c in chains) { c.steps.values.forEach { it.picture?.release(); it.free() }; c.spare.forEach { it.release() }; c.steps.clear(); c.spare.clear() }
        picker.free()
        GL.glDeleteTextures(planes.size + tables.size + 1, planes + tables.values + lut, 0)
        planes = IntArray(0); planesKey = ""; tables.clear(); lut = 0
    }

    /** Draw the loaded frame untouched (S-Log3 code values), used for proxies. */
    fun copy(toSurface: Boolean = true) {
        val s = source ?: return
        GL.glUseProgram(copy.id)
        GL.glGetIntegerv(GL.GL_VIEWPORT, box, 0)
        smooth(s, s.width != box[2] || s.height != box[3])
        copy.set("uTex", 0); copy.set("uDither", 0f)
        draw(copy, uv(toSurface, 0))
    }

    companion object {
        val WHOLE = listOf(0f, 0f, 1f, 1f)
        /** How long ago a frame may be to count as the one before. */
        private const val LAST = 210_000L
        /** What was wrong with the text of effects that no shader could be made from. */
        private val broken = java.util.concurrent.ConcurrentHashMap<String, String>()
        private const val BLEND = 0x0BE2; private const val CONSTANT_ALPHA = 0x8003; private const val ONE_MINUS_CONSTANT_ALPHA = 0x8004
        /** How far the looks for the edge of a subject reach, in pixels of the model's mask. Looking further finds more hair, but on moving clips it dropped parts of people and lit walls of a similar color. */
        private val LOOKS = floatArrayOf(1f, .5f, .25f)
    }
}
