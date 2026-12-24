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
import app.frame.media.Planes
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** How to draw one piece of the timeline. */
class PieceView(
    val width: Int, val height: Int, val yuv: YuvToCode, val videoRange: Boolean, val rotation: Int,
    val footage: Footage, val nodes: List<Grade>, val cube: Cube?,
)

/** How far the picture is enlarged, and which point of it (0..1) sits in the middle. */
data class Zoom(val scale: Float = 1f, val x: Float = .5f, val y: Float = .5f) {
    /** Where a picture of this shape sits in the view: as large as it fits, then enlarged. It never leaves a gap it need not. */
    fun place(viewW: Int, viewH: Int, shape: Pair<Int, Int>): RectF {
        val k = minOf(viewW.toFloat() / shape.first, viewH.toFloat() / shape.second) * scale
        fun start(view: Int, size: Float, at: Float) = if (size <= view) (view - size) / 2 else (view / 2f - at * size).coerceIn(view - size, 0f)
        val w = shape.first * k; val h = shape.second * k
        val l = start(viewW, w, x); val t = start(viewH, h, y)
        return RectF(l, t, l + w, t + h)
    }

    /** Enlarges by [by] around a point of the view and moves by [dx], [dy] pixels, stopping at the picture's edges. */
    fun change(by: Float, atX: Float, atY: Float, dx: Float, dy: Float, viewW: Int, viewH: Int, shape: Pair<Int, Int>): Zoom {
        val r = place(viewW, viewH, shape)
        val s = (scale * by).coerceIn(1f, MAX)
        if (s == 1f) return Zoom()
        val u = (atX - r.left) / r.width(); val v = (atY - r.top) / r.height()
        val w = r.width() * s / scale; val h = r.height() * s / scale
        val q = Zoom(s, u + (viewW / 2f - atX - dx) / w, v + (viewH / 2f - atY - dy) / h)
        return q.place(viewW, viewH, shape).let { p -> q.copy(x = (viewW / 2f - p.left) / w, y = (viewH / 2f - p.top) / h) }
    }

    companion object { const val MAX = 16f }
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
    @Volatile var zoom = Zoom()
        set(v) { field = v; requestRender() }
    /** Whether [Slot] frames were loaded in full rather than at 1080p. */
    private var fine = false
    @Volatile private var matte = -1

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(10, 10, 10, 2, 0, 0)
        holder.setFormat(PixelFormat.RGBA_1010102)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setPieces(p: Map<String, PieceView>, matte: Int) {
        pieces = p; this.matte = matte
        requestRender()
    }

    /** Says which piece the next frames on a decoder belong to. Any thread. */
    fun setSlot(slot: Int, piece: String) { slots[slot].piece = piece; if (slot == active) requestRender() }
    fun setActive(slot: Int) { active = slot; requestRender() }

    /** Shows a frame read from the original file in place of the proxy's, until the next frame plays. [done] runs in any case. */
    fun still(piece: String, f: Planes, yuv: YuvToCode, done: () -> Unit) = queueEvent {
        val s = slots.getOrNull(active)
        if (s?.piece == piece && !s.fresh && drawn == active) { r?.load(f, yuv); requestRender() }
        done()
    }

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
            val z = zoom.scale > 1.2f
            if (slot.has && (fresh || drawn != i || (z && !fine))) {
                fine = z
                slot.st!!.getTransformMatrix(matrix)
                // Larger previews than 1080p only cost battery on a phone screen, until someone looks closely.
                val k = if (z) 1f else minOf(1f, 1080f / minOf(p.width, p.height))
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
        val z = zoom
        val q = z.place(viewW, viewH, shape)
        // Only the part in view is drawn, so looking closely costs no more than looking at the whole.
        val left = maxOf(0, q.left.toInt()); val top = maxOf(0, q.top.toInt())
        val right = minOf(viewW, q.right.toInt()); val bottom = minOf(viewH, q.bottom.toInt())
        if (right <= left || bottom <= top) return
        val crop = if (z.scale == 1f) Engine.WHOLE else listOf((left - q.left) / q.width(), (top - q.top) / q.height(), (right - left) / q.width(), (bottom - top) / q.height())
        GLES30.glViewport(left, viewH - bottom, right - left, bottom - top)
        r.grade(p.nodes, p.footage, p.cube, 1f / 1023, toSurface = true, rotation = p.rotation, matte = matte, crop = crop)
        small!!.bind()
        // The scopes always measure the whole picture.
        if (z.scale == 1f) r.again(p.nodes, p.footage, p.cube, 0f, toSurface = false)
        else r.grade(p.nodes, p.footage, p.cube, 0f, toSurface = false, rotation = p.rotation, chain = 1)
        pixels.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, SW, SH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        onScope(ByteArray(SW * SH * 4).also { pixels.get(it) }, SW, SH)
    }

    private companion object { const val SW = 256; const val SH = 144; const val TEXTURE_EXTERNAL = 0x8D65 }
}
