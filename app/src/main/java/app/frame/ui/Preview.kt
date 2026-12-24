package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.Surface
import app.frame.Blend
import app.frame.color.Cube
import app.frame.color.Footage
import app.frame.color.Grade
import app.frame.color.YuvToCode
import app.frame.gl.Renderer as Engine
import app.frame.gl.Box
import app.frame.gl.Compositor
import app.frame.gl.Picture
import app.frame.gl.Target
import app.frame.gl.newTexture
import app.frame.media.Planes
import app.frame.media.Player
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** How to draw one piece of the timeline. */
class PieceView(
    val width: Int, val height: Int, val yuv: YuvToCode, val videoRange: Boolean, val rotation: Int,
    val footage: Footage, val nodes: List<Grade>, val cube: Cube?, val fill: Boolean, val opacity: Float, val blend: Blend,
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

/** The live picture. Every deck of the player feeds a slot here, and each change of a grade redraws what is in view. */
@SuppressLint("ViewConstructor")
class Preview(
    c: Context, private val onSurfaces: (List<Surface>) -> Unit, private val onError: (String) -> Unit,
    private val onScope: (ByteArray, Int, Int) -> Unit,
) : GLSurfaceView(c), GLSurfaceView.Renderer {
    private class Slot { var tex = 0; var st: SurfaceTexture? = null; @Volatile var fresh = false; @Volatile var piece: String? = null
        /** The color engine of this slot, and whether it holds a frame, read in full or at 1080p. */
        var r: Engine? = null; var has = false; var loaded = false; var fine = false }

    /** Keeps the compiled programs for the slots. */
    private var r: Engine? = null
    private var mixer: Compositor? = null
    private val slots = List(Player.DECKS) { Slot() }
    private var small: Target? = null
    private var picker: Target? = null
    private val matrix = FloatArray(16)
    private val pixels = ByteBuffer.allocateDirect(SW * SH * 4)
    private var viewW = 1
    private var viewH = 1
    /** Slots in view, from the lowest up. */
    @Volatile private var shown: List<Int> = emptyList()
    /** The timeline's width and height. */
    @Volatile private var canvas = 16 to 9
    @Volatile private var pieces: Map<String, PieceView> = emptyMap()
    @Volatile var zoom = Zoom()
        set(v) { field = v; requestRender() }
    /** The piece whose mask to show, and which mask. */
    @Volatile private var matte: Pair<String, Int>? = null

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(10, 10, 10, 2, 0, 0)
        holder.setFormat(PixelFormat.RGBA_1010102)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setPieces(p: Map<String, PieceView>, canvas: Pair<Int, Int>, matte: Pair<String, Int>?) {
        pieces = p; this.canvas = canvas; this.matte = matte
        requestRender()
    }

    /** Says which piece the next frames on a decoder belong to. Any thread. */
    fun setSlot(slot: Int, piece: String) { slots[slot].piece = piece; if (slot in shown) requestRender() }
    fun setShown(l: List<Pair<Int, String>>) { shown = l.map { it.first }; requestRender() }

    private fun slotOf(piece: String) = shown.map { slots[it] }.firstOrNull { it.piece == piece && it.loaded }

    /**
     * Copies a frame that FFmpeg decoded into a slot and returns whether that worked. Its memory is free again then.
     * Call from any thread but the main one and the one that draws.
     */
    fun frame(slot: Int, piece: String, f: Planes, yuv: YuvToCode): Boolean = lend { r ->
        val s = slots[slot]
        // The hardware decoder's last frame must not come back over this one.
        if (s.fresh) { s.fresh = false; GLES30.glActiveTexture(GLES30.GL_TEXTURE0); s.st!!.updateTexImage() }
        s.has = false
        // Half of 4K is plenty for the screen; a paused close-up reads the frame in full.
        (s.r ?: Engine(r).also { s.r = it }).load(f, yuv, maxOf(1, minOf(f.width, f.height) / 1080))
        s.loaded = true; s.fine = true; s.piece = piece
        if (slot in shown) requestRender()
    }

    /** Runs [use] on the drawing thread and waits for it. If that takes too long it does not run at all any more. */
    private fun lend(use: (Engine) -> Unit): Boolean {
        val taken = java.util.concurrent.atomic.AtomicBoolean()
        val done = java.util.concurrent.CountDownLatch(1)
        var fine = false
        queueEvent { if (taken.compareAndSet(false, true)) try { r?.let { use(it); fine = true } } finally { done.countDown() } }
        if (!done.await(2, java.util.concurrent.TimeUnit.SECONDS) && taken.compareAndSet(false, true)) return false
        done.await()
        return fine
    }

    /** Shows a frame read from the original file in place of the proxy's, until the next frame plays. Waits like [frame]. */
    fun still(piece: String, f: Planes, yuv: YuvToCode): Boolean = lend { slotOf(piece)?.takeIf { !it.fresh }?.let { it.r!!.load(f, yuv); requestRender() } }

    /** Hue, saturation and brightness at a point of a piece's picture (0..1 from the top left), as the masks see them. [plain] gives the S-Log3 codes before the grade instead. */
    fun pick(piece: String, x: Float, y: Float, plain: Boolean = false, done: (FloatArray) -> Unit) = queueEvent {
        val p = pieces[piece] ?: return@queueEvent
        val r = slotOf(piece)?.r ?: return@queueEvent
        val t = picker ?: Target(SW, SH, GLES30.GL_RGBA16F).also { picker = it }
        t.bind()
        r.pick(p.nodes, 0, p.footage, p.rotation, plain)
        val n = 3
        val b = ByteBuffer.allocateDirect(n * n * 16).order(java.nio.ByteOrder.nativeOrder())
        GLES30.glReadPixels((x * SW).toInt().coerceIn(1, SW - 2) - 1, (y * SH).toInt().coerceIn(1, SH - 2) - 1, n, n, GLES30.GL_RGBA, GLES30.GL_FLOAT, b)
        val f = FloatArray(n * n * 4).also { b.asFloatBuffer().get(it) }
        if (plain) { val mean = FloatArray(3) { c -> (0 until n * n).map { f[it * 4 + c] }.average().toFloat() }; post { done(mean) }; return@queueEvent }
        // The middle sample's hue, because hues cannot simply be averaged; the rest is averaged against noise.
        val out = floatArrayOf(f[4 * 4], (0 until n * n).map { f[it * 4 + 1] }.average().toFloat(), (0 until n * n).map { f[it * 4 + 2] }.average().toFloat())
        post { done(out) }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            r = Engine()
            mixer = Compositor()
            small = Target(SW, SH, GLES30.GL_RGBA8)
            picker = null
        } catch (e: IllegalStateException) {
            r = null
            onError("This phone's graphics chip could not start the color engine: ${e.message}")
            return
        }
        shown = emptyList()
        for (s in slots) {
            s.has = false; s.fresh = false; s.piece = null; s.r = null; s.loaded = false
            s.tex = newTexture(TEXTURE_EXTERNAL, GLES30.GL_LINEAR)
            s.st?.release()
            s.st = SurfaceTexture(s.tex).also { it.setOnFrameAvailableListener { s.fresh = true; if (slots.indexOf(s) in shown) requestRender() } }
        }
        onSurfaces(slots.map { Surface(it.st) })
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { viewW = w; viewH = h }

    /** Brings the newest frame of a slot into its color engine. */
    private fun take(s: Slot, p: PieceView, close: Boolean): Boolean {
        val fresh = s.fresh
        if (fresh) {
            s.fresh = false
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            s.st!!.updateTexImage()
            s.has = true
        }
        if (s.has && (fresh || !s.loaded || (close && !s.fine))) {
            s.fine = close
            s.st!!.getTransformMatrix(matrix)
            // Larger previews than 1080p only cost battery on a phone screen, until someone looks closely.
            val k = if (close) 1f else minOf(1f, 1080f / minOf(p.width, p.height))
            (s.r ?: Engine(r).also { s.r = it }).loadExternal(s.tex, matrix, (p.width * k).toInt(), (p.height * k).toInt(), p.yuv, p.videoRange)
            s.loaded = true
        }
        return s.loaded
    }

    override fun onDrawFrame(gl: GL10?) {
        if (r == null) return
        val z = zoom
        val canvas = canvas
        val matte = matte
        val l = shown.mapNotNull { i ->
            val s = slots[i]
            val p = pieces[s.piece] ?: return@mapNotNull null
            if (!take(s, p, z.scale > 1.2f)) return@mapNotNull null
            val turned = p.rotation % 180 != 0
            Picture(s.r!!, p.nodes, p.footage, p.cube, p.rotation, if (turned) p.height else p.width, if (turned) p.width else p.height, p.fill, p.opacity, p.blend, if (matte != null && matte.first == s.piece) matte.second else -1)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (l.isEmpty()) return
        val q = z.place(viewW, viewH, canvas)
        // Only the part in view is drawn, so looking closely costs no more than looking at the whole.
        val left = maxOf(0, q.left.toInt()); val top = maxOf(0, q.top.toInt())
        val right = minOf(viewW, q.right.toInt()); val bottom = minOf(viewH, q.bottom.toInt())
        if (right <= left || bottom <= top) return
        GLES30.glViewport(left, viewH - bottom, right - left, bottom - top)
        val whole = z.scale == 1f
        mixer!!.draw(l, canvas, if (whole) Box(0f, 0f, (right - left).toFloat(), (bottom - top).toFloat()) else Box(q.left - left, q.top - top, q.width(), q.height()), 1f / 1023, toSurface = true)
        small!!.bind()
        // The scopes always measure the whole picture.
        if (whole) mixer!!.again(l, toSurface = false)
        else mixer!!.draw(l, canvas, Box(0f, 0f, SW.toFloat(), SH.toFloat()), 0f, toSurface = false, chain = 1)
        pixels.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, SW, SH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        onScope(ByteArray(SW * SH * 4).also { pixels.get(it) }, SW, SH)
    }

    private companion object { const val SW = 256; const val SH = 144; const val TEXTURE_EXTERNAL = 0x8D65 }
}
