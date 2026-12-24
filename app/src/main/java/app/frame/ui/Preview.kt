package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.Surface
import app.frame.color.Cube
import app.frame.color.Footage
import app.frame.color.Grade
import app.frame.color.YuvToCode
import app.frame.gl.Renderer as Engine
import app.frame.gl.Target
import app.frame.gl.newTexture
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** How to draw one piece of the timeline. */
class PieceView(
    val width: Int, val height: Int, val yuv: YuvToCode, val videoRange: Boolean, val rotation: Int,
    val footage: Footage, val nodes: List<Grade>, val cube: Cube?,
)

/** Where a picture sits: centred in the canvas, which is centred in the view. */
fun fit(viewW: Int, viewH: Int, canvas: Pair<Int, Int>, picture: Pair<Int, Int>): RectF {
    val k = minOf(viewW.toFloat() / canvas.first, viewH.toFloat() / canvas.second)
    val w = canvas.first * k; val h = canvas.second * k
    val z = minOf(w / picture.first, h / picture.second)
    val pw = picture.first * z; val ph = picture.second * z
    return RectF((viewW - pw) / 2, (viewH - ph) / 2, (viewW + pw) / 2, (viewH + ph) / 2)
}

/** The live picture. Two decoders feed it in turn; every grade change redraws the current frame. */
@SuppressLint("ViewConstructor")
class Preview(
    c: Context, private val onSurfaces: (List<Surface>) -> Unit, private val onError: (String) -> Unit,
    private val onScope: (ByteArray, Int, Int) -> Unit,
) : GLSurfaceView(c), GLSurfaceView.Renderer {
    private class Slot { var tex = 0; var st: SurfaceTexture? = null; @Volatile var fresh = false; @Volatile var piece: String? = null; var has = false }

    private var r: Engine? = null
    private val slots = List(2) { Slot() }
    private var small: Target? = null
    private var picker: Target? = null
    private val matrix = FloatArray(16)
    private val pixels = ByteBuffer.allocateDirect(SW * SH * 4)
    private var viewW = 1
    private var viewH = 1
    private var drawn = -1
    @Volatile private var active = -1
    @Volatile private var pieces: Map<String, PieceView> = emptyMap()
    @Volatile private var canvas: Pair<Int, Int>? = null
    @Volatile private var matte = -1

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(10, 10, 10, 2, 0, 0)
        holder.setFormat(PixelFormat.RGBA_1010102)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** Without a [canvas] every piece fills the view by itself. */
    fun setPieces(p: Map<String, PieceView>, canvas: Pair<Int, Int>?, matte: Int) {
        pieces = p; this.canvas = canvas; this.matte = matte
        requestRender()
    }

    /** Says which piece the next frames on a decoder belong to. Any thread. */
    fun setSlot(slot: Int, piece: String) { slots[slot].piece = piece; if (slot == active) requestRender() }
    fun setActive(slot: Int) { active = slot; requestRender() }

    /** Hue, saturation and brightness at a point of the picture (0..1 from the top left), as the masks see them. */
    fun pick(x: Float, y: Float, done: (FloatArray) -> Unit) = queueEvent {
        val p = pieces[slots.getOrNull(active)?.piece] ?: return@queueEvent
        val r = r ?: return@queueEvent
        val t = picker ?: Target(SW, SH, GLES30.GL_RGBA16F).also { picker = it }
        t.bind()
        r.pick(p.nodes, 0, p.footage, p.rotation)
        val n = 3
        val b = ByteBuffer.allocateDirect(n * n * 16).order(java.nio.ByteOrder.nativeOrder())
        GLES30.glReadPixels((x * SW).toInt().coerceIn(1, SW - 2) - 1, (y * SH).toInt().coerceIn(1, SH - 2) - 1, n, n, GLES30.GL_RGBA, GLES30.GL_FLOAT, b)
        val f = FloatArray(n * n * 4).also { b.asFloatBuffer().get(it) }
        // The middle sample's hue, because hues cannot simply be averaged; the rest is averaged against noise.
        val out = floatArrayOf(f[4 * 4], (0 until n * n).map { f[it * 4 + 1] }.average().toFloat(), (0 until n * n).map { f[it * 4 + 2] }.average().toFloat())
        post { done(out) }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            r = Engine()
            small = Target(SW, SH, GLES30.GL_RGBA8)
            picker = null
        } catch (e: IllegalStateException) {
            r = null
            onError("This phone's graphics chip could not start the color engine: ${e.message}")
            return
        }
        drawn = -1
        active = -1
        for (s in slots) {
            s.has = false; s.fresh = false; s.piece = null
            s.tex = newTexture(TEXTURE_EXTERNAL, GLES30.GL_LINEAR)
            s.st?.release()
            s.st = SurfaceTexture(s.tex).also { it.setOnFrameAvailableListener { s.fresh = true; requestRender() } }
        }
        onSurfaces(slots.map { Surface(it.st) })
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { viewW = w; viewH = h }

    override fun onDrawFrame(gl: GL10?) {
        val r = r ?: return
        val i = active
        val slot = slots.getOrNull(i)
        val p = pieces[slot?.piece]
        if (slot != null && p != null) {
            val fresh = slot.fresh
            if (fresh) {
                slot.fresh = false
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                slot.st!!.updateTexImage()
                slot.has = true
            }
            if (slot.has && (fresh || drawn != i)) {
                slot.st!!.getTransformMatrix(matrix)
                // Larger previews than 1080p only cost battery on a phone screen.
                val k = minOf(1f, 1080f / minOf(p.width, p.height))
                r.loadExternal(slot.tex, matrix, (p.width * k).toInt(), (p.height * k).toInt(), p.yuv, p.videoRange)
                drawn = i
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (p == null || drawn != i) return
        val shape = if (p.rotation % 180 != 0) p.height to p.width else p.width to p.height
        val q = fit(viewW, viewH, canvas ?: shape, shape)
        GLES30.glViewport(q.left.toInt(), q.top.toInt(), q.width().toInt(), q.height().toInt())
        r.grade(p.nodes, p.footage, p.cube, 1f / 1023, toSurface = true, rotation = p.rotation, matte = matte)
        small!!.bind()
        r.again(p.nodes, p.footage, p.cube, 0f, toSurface = false)
        pixels.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, SW, SH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        onScope(ByteArray(SW * SH * 4).also { pixels.get(it) }, SW, SH)
    }

    private companion object { const val SW = 256; const val SH = 144; const val TEXTURE_EXTERNAL = 0x8D65 }
}
