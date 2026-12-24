package app.frame.gl

import android.opengl.GLES30 as GL
import app.frame.color.Cube
import app.frame.color.Footage
import app.frame.color.Log
import app.frame.color.Grade
import app.frame.color.GradeParams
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
    val texture = newTexture(GL.GL_TEXTURE_2D, GL.GL_LINEAR)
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
 * The whole picture path. A frame first becomes S-Log3 code values in [source] (half float), then [grade] or [copy]
 * draws it to the screen, an encoder or an off-screen target. Lives on one GL thread.
 */
class Renderer {
    var source: Target? = null
        private set
    private val grade = Program(Shaders.GRADE)
    private val copy by lazy { Program(Shaders.COPY) }
    private val planar by lazy { Program(Shaders.PLANAR) }
    private val hasYuvTarget = GL.glGetString(GL.GL_EXTENSIONS)?.contains("GL_EXT_YUV_target") == true
    private val external by lazy { Program(if (hasYuvTarget) Shaders.EXTERNAL_YUV else Shaders.EXTERNAL_RGB) }
    private val curves = newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST)
    private var lut = 0
    private var lutCube: Cube? = null
    private var planes = IntArray(0)
    private var planesKey = ""
    private var params: GradeParams? = null
    private var gradeIn: Pair<Grade, Footage>? = null
    private val transfer = newTexture(GL.GL_TEXTURE_2D, GL.GL_NEAREST)
    private var log: Log? = null

    init {
        GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_R32F, Log.TABLE, 2)
        GL.glBindTexture(GL.GL_TEXTURE_2D, curves)
        GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_RGBA32F, GradeParams.CURVE_SIZE, 2)
        GL.glBindVertexArray(IntArray(1).also { GL.glGenVertexArrays(1, it, 0) }[0])
        GL.glDisable(GL.GL_DITHER)
    }

    private fun sourceOf(w: Int, h: Int): Target {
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

    /** Load a frame decoded by FFmpeg at its full size. */
    fun load(f: Planes, y: YuvToCode) {
        val wide = f.depth > 8
        // Made first: creating a target binds its texture, which must not displace the planes bound below.
        val into = sourceOf(f.width, f.height)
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
        planar.set("uY", 0); planar.set("uU", 1); planar.set("uV", 2)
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

    /** Picture coordinates for drawing: off-screen keeps the top row first, surfaces need it flipped. */
    private fun uv(toSurface: Boolean, rotation: Int): FloatArray {
        // Maps output (x, y from top) back to the stored picture for a clockwise display rotation.
        val (a, b, c, d) = when ((rotation % 360 + 360) % 360) {
            90 -> listOf(0f, 1f, -1f, 0f)
            180 -> listOf(-1f, 0f, 0f, -1f)
            270 -> listOf(0f, -1f, 1f, 0f)
            else -> listOf(1f, 0f, 0f, 1f)
        }
        // u = a*x + b*y + e, v = c*x + d*y + f, chosen so that 0..1 maps onto 0..1.
        val e = -minOf(0f, a) - minOf(0f, b)
        val f = -minOf(0f, c) - minOf(0f, d)
        return if (toSurface) floatArrayOf(a, c, 0f, -b, -d, 0f, b + e, d + f, 1f) else floatArrayOf(a, c, 0f, b, d, 0f, e, f, 1f)
    }

    /** Draw the loaded frame through the grade into the bound target. */
    fun grade(
        g: Grade, footage: Footage, cube: Cube?, dither: Float, toSurface: Boolean = true, rotation: Int = 0,
        /** Layer whose mask to show by dimming everything outside it, or -1. */
        matte: Int = -1,
        /** Write hue, saturation and brightness as the masks see them, for picking a colour. */
        pick: Boolean = false,
    ) {
        val s = source ?: return
        if (g to footage != gradeIn) {
            gradeIn = g to footage
            params = GradeParams(g, footage).also {
                texture(1, GL.GL_TEXTURE_2D, curves)
                GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, GradeParams.CURVE_SIZE, 2, GL.GL_RGBA, GL.GL_FLOAT, (it.curves + it.hue).direct())
            }
        }
        if (log != footage.log) {
            log = footage.log
            texture(3, GL.GL_TEXTURE_2D, transfer)
            GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
            GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, Log.TABLE, 2, GL.GL_RED, GL.GL_FLOAT, (footage.log.decodeTable + footage.log.encodeTable).direct())
        }
        if (cube !== lutCube || lut == 0) {
            lutCube = cube
            if (lut != 0) GL.glDeleteTextures(1, intArrayOf(lut), 0)
            GL.glActiveTexture(GL.GL_TEXTURE2)
            lut = newTexture(GL.GL_TEXTURE_3D, GL.GL_NEAREST)
            val n = cube?.size ?: 2
            val rgb = cube?.rgb ?: FloatArray(24)
            GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4)
            GL.glTexImage3D(GL.GL_TEXTURE_3D, 0, GL.GL_RGB32F, n, n, n, 0, GL.GL_RGB, GL.GL_FLOAT, rgb.direct())
        }
        val p = params!!
        val look = if (g.look == Look.LUT && cube == null) Look.REC709 else g.look
        GL.glUseProgram(grade.id)
        texture(0, GL.GL_TEXTURE_2D, s.texture); texture(1, GL.GL_TEXTURE_2D, curves); texture(2, GL.GL_TEXTURE_3D, lut); texture(3, GL.GL_TEXTURE_2D, transfer)
        val turned = rotation % 180 != 0
        with(grade) {
            set("uTex", 0); set("uCurves", 1); set("uLut", 2)
            mat("uLin", p.lin.gl())
            set("uLift", *p.lift); set("uGamma", *p.gamma); set("uGain", *p.gain); set("uOffset", *p.offset)
            set("uCode", p.codeScale, p.codeAdd)
            set("uContrast", p.contrast); set("uPivot", p.pivot); set("uSaturation", p.saturation)
            set("uShadows", p.shadows); set("uHighlights", p.highlights)
            set("uLutMin", *(cube?.min ?: FloatArray(3))); set("uLutMax", *(cube?.max ?: floatArrayOf(1f, 1f, 1f)))
            set("uTransfer", 3); mat("uToLut", p.toLut.gl()); set("uLutOwn", if (g.lutSLog3) 0 else 1)
            set("uHue", if (p.hueOn) 1 else 0); set("uLayers", p.layers); set("uMatte", matte); set("uStage", if (pick) 1 else 0)
            set("uAspect", if (turned) s.height.toFloat() / s.width else s.width.toFloat() / s.height); set("uFlip", if (toSurface) 1f else 0f)
            for ((n, v) in listOf("uKeyA" to p.keyA, "uKeyB" to p.keyB, "uShapeA" to p.shapeA, "uShapeB" to p.shapeB, "uAdjustA" to p.adjustA, "uAdjustB" to p.adjustB))
                GL.glUniform4fv(this[n], app.frame.color.Layer.MAX, v, 0)
            set("uLutMix", g.lutMix); set("uDither", dither); set("uLook", look.ordinal)
        }
        draw(grade, uv(toSurface, rotation))
    }

    /** Draw the loaded frame untouched (S-Log3 code values), used for proxies. */
    fun copy(toSurface: Boolean = true) {
        GL.glUseProgram(copy.id)
        texture(0, GL.GL_TEXTURE_2D, (source ?: return).texture)
        copy.set("uTex", 0)
        draw(copy, uv(toSurface, 0))
    }
}
