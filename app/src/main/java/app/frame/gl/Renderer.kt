package app.frame.gl

import android.opengl.GLES30 as GL
import app.frame.color.Cube
import app.frame.color.Footage
import app.frame.color.Gamut
import app.frame.color.Log
import app.frame.color.Grade
import app.frame.color.GradeParams
import app.frame.color.InputParams
import app.frame.color.Look
import app.frame.color.YuvToCode
import app.frame.media.Planes
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TEXTURE_EXTERNAL = 0x8D65

class Program(fragment: String) {
    val id = GL.glCreateProgram()
    private val at = HashMap<String, Int>()

    init {
        for ((type, src) in listOf(GL.GL_VERTEX_SHADER to Shaders.VERTEX, GL.GL_FRAGMENT_SHADER to fragment)) {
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
class Target(val width: Int, val height: Int, format: Int) {
    /** Graphics chips need not blend between the pixels of 32-bit textures. */
    val texture = newTexture(GL.GL_TEXTURE_2D, if (format == GL.GL_RGBA32F) GL.GL_NEAREST else GL.GL_LINEAR)
    private val fbo = IntArray(1)

    init {
        GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, format, width, height)
        GL.glGenFramebuffers(1, fbo, 0)
        bind()
        GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, texture, 0)
        check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE) { "This phone's GPU cannot render ${width}x$height in the needed precision." }
    }

    fun bind() {
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, fbo[0])
        GL.glViewport(0, 0, width, height)
    }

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
 * The whole picture path, a chain of passes: a frame becomes the camera's code values in [source], then the input transform,
 * then one pass for each node of the grade, then the look, which draws to the screen, an encoder or an off-screen target.
 * Each pass keeps its picture and runs again only when something before it changed. Lives on one GL thread.
 * The pictures between passes are 32-bit: rounding to half float after every node adds up to several 10-bit codes.
 */
class Renderer(with: Renderer? = null) {
    /** The compiled programs, which renderers of one graphics context can share. */
    private class Programs {
        val input by lazy { Program(Shaders.INPUT) }
        val node by lazy { Program(Shaders.NODE) }
        val output = Program(Shaders.OUTPUT)
        val copy by lazy { Program(Shaders.COPY) }
        val planar by lazy { Program(Shaders.PLANAR) }
    }
    private val shared: Programs = with?.shared ?: Programs()
    var source: Target? = null
        private set
    private val input get() = shared.input
    private val node get() = shared.node
    private val output get() = shared.output
    private val copy get() = shared.copy
    private val planar get() = shared.planar
    private val hasYuvTarget = GL.glGetString(GL.GL_EXTENSIONS)?.contains("GL_EXT_YUV_target") == true
    private val external by lazy { Program(if (hasYuvTarget) Shaders.EXTERNAL_YUV else Shaders.EXTERNAL_RGB) }
    private var lut = 0
    private var lutCube: Cube? = null
    private var planes = IntArray(0)
    private var planesKey = ""
    /** A pass, the picture it made last, and what that was made from. */
    private class Step { var picture: Target? = null; var from: List<Any?>? = null; var curves = 0; var grade: Grade? = null; var params: GradeParams? = null }
    /** Two chains, so that a small picture for the scopes does not throw away the big one's passes. */
    private val chains = List(2) { ArrayList<Step>() }
    /** Counts the frames loaded, so that passes can tell a new one. */
    private var frame = 0
    /** Passes drawn so far, for the tests. */
    var drawn = 0
        private set
    private val transfer = newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST)
    private var log: Log? = null

    init {
        GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_R32F, Log.TABLE, 2)
        GL.glBindVertexArray(IntArray(1).also { GL.glGenVertexArrays(1, it, 0) }[0])
        GL.glDisable(GL.GL_DITHER)
    }

    private fun sourceOf(w: Int, h: Int): Target {
        frame++
        source?.let { if (it.width == w && it.height == h) return it; it.release() }
        return Target(w, h, GL.GL_RGBA16F).also { source = it }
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
        texture(unit, GL.GL_TEXTURE_2D, transfer)
        if (log == l) return
        log = l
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

    /** A picture part way along the chain. [rotation] and [crop] are still to be applied when it is drawn. */
    private class Stage(val texture: Int, val rotation: Int, val crop: List<Float>, val from: List<Any?>)

    /** The picture after pass [i], drawn again only if [what] it is made from or the picture [before] it changed. */
    private fun step(steps: ArrayList<Step>, i: Int, before: Stage, what: List<Any?>, w: Int, h: Int, draw: (Step, FloatArray) -> Unit): Stage {
        while (steps.size <= i) steps += Step()
        val s = steps[i]
        val from = listOf(before.from, what, w, h)
        if (s.from != from) {
            val t = s.picture?.takeIf { it.width == w && it.height == h } ?: run { s.picture?.release(); Target(w, h, GL.GL_RGBA32F).also { s.picture = it } }
            t.bind()
            draw(s, uv(false, before.rotation, before.crop))
            drawn++
            s.from = from
        }
        return Stage(s.picture!!.texture, 0, WHOLE, from)
    }

    /** Runs the input transform and the first [count] nodes at [w] x [h], leaving out passes that would change nothing. */
    private fun run(nodes: List<Grade>, count: Int, footage: Footage, w: Int, h: Int, rotation: Int, matte: Int, crop: List<Float> = WHOLE, chain: Int = 0): Stage {
        val steps = chains[chain]
        val s = source!!
        var at = Stage(s.texture, rotation, crop, listOf(frame, rotation, crop))
        smooth(s, crop != WHOLE || if (rotation % 180 == 0) s.width != w || s.height != h else s.width != h || s.height != w)
        val p = InputParams(footage)
        if (!p.nothing) at = at.let { b -> step(steps, 0, b, listOf(footage), w, h) { _, uv ->
            GL.glUseProgram(input.id)
            transfer(footage.log, 3); texture(0, GL.GL_TEXTURE_2D, b.texture)
            input.set("uTex", 0); input.set("uTransfer", 3)
            input.mat("uLin", p.matrix.gl()); input.set("uCode", p.codeScale, p.codeAdd)
            draw(input, uv)
        } }
        for (i in 0 until count) {
            val g = nodes[i].let { it.copy(look = Look.LOG, lut = "", lutMix = 1f, lutSLog3 = false) } // the look is not part of a node's picture
            val shown = if (i == nodes.size - 1) matte else -1
            if (!g.neutral) at = at.let { b -> step(steps, i + 1, b, listOf(g, shown, crop), w, h) { st, uv -> node(st, b, g, w / crop[2] / (h / crop[3]), crop, shown, uv, 0) } }
        }
        return at
    }

    /** Blends between pixels only when the size changes. At 1:1 even a tiny weight would let neighbours leak in. */
    private fun smooth(t: Target, on: Boolean) {
        texture(0, GL.GL_TEXTURE_2D, t.texture)
        for (k in intArrayOf(GL.GL_TEXTURE_MIN_FILTER, GL.GL_TEXTURE_MAG_FILTER)) GL.glTexParameteri(GL.GL_TEXTURE_2D, k, if (on) GL.GL_LINEAR else GL.GL_NEAREST)
    }

    private fun node(st: Step, from: Stage, g: Grade, aspect: Float, crop: List<Float>, matte: Int, uv: FloatArray, stage: Int) {
        if (st.curves == 0) {
            GL.glActiveTexture(GL.GL_TEXTURE1)
            st.curves = newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST)
            GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_RGBA32F, GradeParams.CURVE_SIZE, 2)
        }
        texture(1, GL.GL_TEXTURE_2D, st.curves)
        if (st.grade != g) {
            st.grade = g
            st.params = GradeParams(g).also {
                GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
                GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, GradeParams.CURVE_SIZE, 2, GL.GL_RGBA, GL.GL_FLOAT, (it.curves + it.hue).direct())
            }
        }
        val p = st.params!!
        texture(0, GL.GL_TEXTURE_2D, from.texture)
        GL.glUseProgram(node.id)
        with(node) {
            set("uTex", 0); set("uCurves", 1)
            mat("uLin", p.lin.gl()); set("uBalance", if (p.linOn) 1 else 0)
            set("uLift", *p.lift); set("uGamma", *p.gamma); set("uGain", *p.gain); set("uOffset", *p.offset)
            set("uContrast", p.contrast); set("uPivot", p.pivot); set("uSaturation", p.saturation)
            set("uShadows", p.shadows); set("uHighlights", p.highlights)
            set("uHue", if (p.hueOn) 1 else 0); set("uLayers", p.layers); set("uMatte", matte); set("uStage", stage)
            set("uAspect", aspect); GL.glUniform4f(this["uCrop"], crop[0], crop[1], crop[2], crop[3])
            for ((n, v) in listOf("uKeyA" to p.keyA, "uKeyB" to p.keyB, "uShapeA" to p.shapeA, "uShapeB" to p.shapeB, "uAdjustA" to p.adjustA, "uAdjustB" to p.adjustB))
                GL.glUniform4fv(this[n], app.frame.color.Layer.MAX, v, 0)
        }
        draw(node, uv)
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

    /** The graded picture last drawn, waiting for its look. */
    private var graded: Stage? = null

    /** Draw the loaded frame through the grade into the bound target. The passes run at that target's size. */
    fun grade(
        nodes: List<Grade>, footage: Footage, cube: Cube?, dither: Float, toSurface: Boolean = true, rotation: Int = 0,
        /** Layer of the last node whose mask to show by dimming everything outside it, or -1. */
        matte: Int = -1,
        /** The part of the picture to show, as left, top, width and height between 0 and 1. */
        crop: List<Float> = WHOLE,
        /** 1 for a second picture of the same frame, such as the scopes' while zoomed in. */
        chain: Int = 0,
    ) {
        if (source == null) return
        graded = keepingTarget { w, h -> run(nodes, nodes.size, footage.seenAs(nodes.last().look), w, h, rotation, matte, crop, chain) }
        again(nodes, footage, cube, dither, toSurface, matte >= 0)
    }

    fun grade(g: Grade, footage: Footage, cube: Cube?, dither: Float, toSurface: Boolean = true, rotation: Int = 0, matte: Int = -1) =
        grade(listOf(g), footage, cube, dither, toSurface, rotation, matte)

    /** Draw the picture that [grade] just made into another target, such as the scopes'. Only the look runs again. */
    fun again(nodes: List<Grade>, footage: Footage, cube: Cube?, dither: Float, toSurface: Boolean, matte: Boolean = false) {
        val s = graded ?: return
        val g = nodes.last()
        val look = if (g.look == Look.LUT && cube == null) Look.REC709 else g.look
        transfer(footage.log, 3); lut(cube, 2); texture(0, GL.GL_TEXTURE_2D, s.texture)
        GL.glUseProgram(output.id)
        with(output) {
            set("uTex", 0); set("uLut", 2); set("uTransfer", 3)
            set("uLutMin", *(cube?.min ?: FloatArray(3))); set("uLutMax", *(cube?.max ?: floatArrayOf(1f, 1f, 1f)))
            mat("uToLut", Gamut.S_GAMUT3_CINE.to(footage.log.gamut).gl()); set("uLutOwn", if (g.lutSLog3) 0 else 1)
            set("uLutMix", g.lutMix); set("uDither", dither); set("uLook", look.ordinal); set("uMatte", if (matte) 1 else 0)
        }
        draw(output, uv(toSurface, s.rotation, s.crop))
        drawn++
    }

    private val picker = Step()

    /** Draw hue, saturation and brightness as the masks of node [k] see them, for picking a colour. [plain] gives the S-Log3 codes that reach the node instead. */
    fun pick(nodes: List<Grade>, k: Int, footage: Footage, rotation: Int, plain: Boolean = false) {
        if (source == null) return
        val (w, h) = keepingTarget { w, h -> w to h }
        val before = keepingTarget { _, _ -> run(nodes, k, footage.seenAs(nodes.last().look), w, h, rotation, -1, WHOLE, 1) }
        node(picker, before, nodes[k], w.toFloat() / h, WHOLE, -1, uv(false, before.rotation), if (plain) 2 else 1)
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

    companion object { val WHOLE = listOf(0f, 0f, 1f, 1f) }
}
