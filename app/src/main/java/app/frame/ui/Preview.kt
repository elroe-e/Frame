package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.Surface
import app.frame.Blend
import app.frame.Paint
import app.frame.Posed
import app.frame.color.Master
import app.frame.color.Recipe
import app.frame.color.YuvToCode
import app.frame.comp.Composer
import app.frame.gl.Renderer as Engine
import app.frame.gl.Box
import app.frame.gl.Compositor
import app.frame.gl.Meter
import app.frame.gl.Meters
import app.frame.gl.Picture
import app.frame.gl.Target
import app.frame.gl.Watch
import app.frame.gl.newTexture
import app.frame.media.Planes
import app.frame.media.Player
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import javax.microedition.khronos.opengles.GL10

/**
 * How to draw one piece of the timeline. [recipe] gives its colors at a time of the timeline, for the frame at a time of the file, and [timeOf] says which time a
 * moment of its file stands for.
 */
class PieceView(
    val id: String, val width: Int, val height: Int, val yuv: YuvToCode, val videoRange: Boolean, val rotation: Int,
    val fill: Boolean,
    /** How strongly it shows and where it was put, at a time of the timeline. */
    val opacity: (Long) -> Float, val pose: (Long) -> Posed?,
    /** Whether one frame can stand for many moments, because the speed was changed. The clock says which one it is then. */
    val clocked: Boolean,
    /** Whether something changes from one moment to the next. */
    val moves: Boolean, val startUs: Long, val lastUs: Long,
    val blend: Blend, val timeOf: (Long) -> Long,
    /** Where a subject is in the frame at a time of the file. */
    val matte: (Int, Long) -> app.frame.ai.Mattes.Three?,
    /** What belongs to a subject around a spot, by the number of the spot's movement. */
    val spot: (Int, Long) -> app.frame.ai.Mattes.Three?,
    /** How the frame at a time of the file is steadied. */
    val warp: (Long) -> app.frame.motion.Warp?,
    /** What kind of piece without a file it is, if it is one, see [app.frame.Made]. */
    val paint: Paint?, val adjusts: Boolean, val inside: List<PieceView>?,
    /** Whether it hides everything under it at a time of the timeline. */
    val hides: (Long) -> Boolean, val recipe: (Long, Long) -> Recipe,
    /** Its text, if it shows one, and the transition that it is in at a time. */
    val letters: app.frame.text.Letters? = null, val turning: (Long) -> app.frame.Turning? = { null },
    /** What is made of it before its grade, at a time of the timeline, by the engine that belongs to it. */
    val scene: ((Long, Composer) -> app.frame.comp.Scene)? = null, val row: Int = 0, val media: String = "",
) {
    val made get() = paint != null || adjusts || inside != null || letters != null
    fun all(): List<PieceView> = listOf(this) + (inside?.flatMap { it.all() } ?: emptyList())
    fun at(us: Long) = us in startUs..lastUs
}

fun android.view.Display.showsHdr() = isHdr && android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 in mode.supportedHdrTypes

enum class Wipe(val label: String) { SIDE("Wipe sideways"), DOWN("Wipe down"), SPLIT("Side by side") }

/** A still to look at together with the live picture: in front of the line at [at], or beside it. */
data class Compare(val still: Bitmap, val how: Wipe = Wipe.SIDE, val at: Float = .5f)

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
    /** What a scope found, by its place in [meters]. The memory is only there during the call, which comes on the drawing thread. */
    private val onScope: (Int, Meter, Master, ByteBuffer) -> Unit,
) : GLSurfaceView(c), GLSurfaceView.Renderer {
    private class Slot { var tex = 0; var st: SurfaceTexture? = null; @Volatile var fresh = false; @Volatile var piece: String? = null
        /** The color engine of this slot, and whether it holds a frame, read in full or at 1080p. */
        var r: Engine? = null; var has = false; @Volatile var loaded = false; var fine = false
        /** The moment of the file that this frame shows. */
        @Volatile var mediaUs = 0L }

    /** Keeps the compiled programs for the slots. */
    private var r: Engine? = null
    private var mixer: Compositor? = null
    private val slots = List(Player.DECKS) { Slot() }
    private var small: Target? = null
    private var counter: Meters? = null
    private var blind = false
    /** The view on its way through [watch]. */
    private var aside: Target? = null
    private var picker: Target? = null
    private val matrix = FloatArray(16)
    private var viewW = 1
    private var viewH = 1
    /** Slots in view, from the lowest up. */
    @Volatile private var shown: List<Int> = emptyList()
    /** The timeline's width and height. */
    @Volatile private var canvas = 16 to 9
    @Volatile private var pieces: Map<String, PieceView> = emptyMap()
    /** The same from the lowest up, with those inside of others in there, and those without a file by themselves. */
    @Volatile private var tree: List<PieceView> = emptyList()
    @Volatile private var made: List<PieceView> = emptyList()
    /** Color engines for pieces without a file. Only for the drawing thread. */
    private val engines = HashMap<String, Engine>()
    private val composers = HashMap<String, Composer>()
    private fun PieceView.scene(us: Long) = scene?.invoke(us, composers.getOrPut(id) { Composer(r!!) })
    @Volatile var zoom = Zoom()
        set(v) { field = v; requestRender() }
    @Volatile var compare: Compare? = null
        set(v) { field = v; choose(); requestRender() }
    /** The scopes in view. */
    @Volatile var meters: List<Meter> = emptyList()
        set(v) { if (field != v) { field = v; requestRender() } }
    @Volatile var watch = Watch()
        set(v) { if (field != v) { field = v; requestRender() } }

    // ---- HDR ----

    /** The kind of video that the timeline makes. */
    var master = Master.SDR
        set(v) { if (field != v) { field = v; choose(); requestRender() } }
    /** Whether this screen can show HDR. False once more when making the picture for it failed. */
    private var able: Boolean? = null
    val canHdr: Boolean get() { able?.let { return it }; val d = display ?: return false; return d.showsHdr().also { able = it } }
    /** What the next surface should be, and what the present one is. */
    @Volatile private var wanted = false
    @Volatile private var bright = false
    private var running = false

    /** HDR needs a surface of its own kind. A still was kept as normal video, so the picture beside it is shown as that too. */
    private fun choose() {
        val want = master.hdr && compare == null && canHdr
        if (want == wanted) return
        wanted = want
        // Leaving and coming back makes a new surface. The programs and pictures stay.
        if (running) { super.onPause(); super.onResume() }
    }
    override fun onResume() { running = true; super.onResume() }
    override fun onPause() { running = false; super.onPause() }

    private val surfaces = object : EGLWindowSurfaceFactory {
        override fun createWindowSurface(egl: EGL10, d: EGLDisplay, c: EGLConfig, window: Any): EGLSurface? {
            bright = false
            if (wanted && egl.eglQueryString(d, EGL10.EGL_EXTENSIONS)?.contains("EGL_EXT_gl_colorspace_bt2020_pq") == true) {
                val s = runCatching { egl.eglCreateWindowSurface(d, c, window, intArrayOf(COLORSPACE, BT2020_PQ, EGL10.EGL_NONE)) }.getOrNull()
                if (s != null && s != EGL10.EGL_NO_SURFACE) { bright = true; return s }
            }
            if (wanted) post { able = false; wanted = false; onHdr() }
            return runCatching { egl.eglCreateWindowSurface(d, c, window, null) }.getOrNull()
        }
        override fun destroySurface(egl: EGL10, d: EGLDisplay, s: EGLSurface) { egl.eglDestroySurface(d, s) }
    }
    /** Called on the main thread when this phone turned out not to show HDR after all. */
    var onHdr: () -> Unit = {}

    // ---- Another screen ----

    private class Outside(val surface: android.opengl.EGLSurface, val w: Int, val h: Int, val hdr: Boolean)
    private var outside: Outside? = null

    /** Shows the picture alone on another screen as well. */
    fun showOutside(s: Surface, w: Int, h: Int, hdr: Boolean) { queueEvent {
        endOutside()
        val d = EGL14.eglGetCurrentDisplay(); val id = IntArray(1); val c = arrayOfNulls<android.opengl.EGLConfig>(1)
        if (d == EGL14.EGL_NO_DISPLAY || !s.isValid || !EGL14.eglQueryContext(d, EGL14.eglGetCurrentContext(), EGL14.EGL_CONFIG_ID, id, 0) || !EGL14.eglChooseConfig(d, intArrayOf(EGL14.EGL_CONFIG_ID, id[0], EGL14.EGL_NONE), 0, c, 0, 1, IntArray(1), 0)) return@queueEvent
        val pq = hdr && EGL14.eglQueryString(d, EGL14.EGL_EXTENSIONS)?.contains("EGL_EXT_gl_colorspace_bt2020_pq") == true
        fun make(vararg a: Int) = runCatching { EGL14.eglCreateWindowSurface(d, c[0], s, a, 0) }.getOrNull()?.takeIf { it != EGL14.EGL_NO_SURFACE }
        val one = if (pq) make(COLORSPACE, BT2020_PQ, EGL14.EGL_NONE) else null
        outside = (one ?: make(EGL14.EGL_NONE))?.let { Outside(it, w, h, one != null) }
    }; requestRender() }

    /** Lets the other screen go, and waits for it, because its surface is about to disappear. */
    fun hideOutside() {
        val done = java.util.concurrent.CountDownLatch(1)
        queueEvent { endOutside(); done.countDown() }
        done.await(1, java.util.concurrent.TimeUnit.SECONDS)
    }
    private fun endOutside() { outside?.let { EGL14.eglDestroySurface(EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY), it.surface) }; outside = null }

    private fun drawOutside(l: List<Picture>, canvas: Pair<Int, Int>) {
        val x = outside ?: return
        val d = EGL14.eglGetCurrentDisplay(); val c = EGL14.eglGetCurrentContext(); val here = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        if (EGL14.eglMakeCurrent(d, x.surface, x.surface, c)) {
            EGL14.eglSwapInterval(d, 0) // the phone's own screen sets the pace
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, x.w, x.h); GLES30.glClearColor(0f, 0f, 0f, 1f); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            val f = Zoom().place(x.w, x.h, canvas)
            mixer!!.draw(l.map { it.seenOn(x.hdr) }, canvas, Box(f.left, f.top, f.width(), f.height()), 1f / 1023, toSurface = true, chain = 2)
            EGL14.eglSwapBuffers(d, x.surface)
        }
        EGL14.eglMakeCurrent(d, here, here, c)
    }
    private var stillTexture = 0
    private var stillOf: Bitmap? = null
    /** The piece whose mask to show, the node it belongs to, and which mask. */
    @Volatile private var matte: Triple<String, String, Int>? = null
    /** The playhead while it stands still, or -1. A frame of the camera may start a little before it, and settings with keys should show what they are at the playhead. */
    @Volatile var stillAt = -1L
        set(v) { if (field != v) { field = v; requestRender() } }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(10, 10, 10, 2, 0, 0)
        holder.setFormat(PixelFormat.RGBA_1010102)
        preserveEGLContextOnPause = true
        setEGLWindowSurfaceFactory(surfaces)
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setPieces(p: List<PieceView>, canvas: Pair<Int, Int>, matte: Triple<String, String, Int>?) {
        val all = p.flatMap { it.all() }
        pieces = all.associateBy { it.id }; made = all.filter { it.made }; tree = p; this.canvas = canvas; this.matte = matte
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
        s.loaded = true; s.fine = true; s.piece = piece; s.mediaUs = f.timeUs; landed()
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

    private var side: Engine? = null
    private var sideInto: Target? = null
    /** Makes a small finished picture of a frame, as normal video. Waits like [frame]. */
    fun develop(f: Planes, yuv: YuvToCode, recipe: Recipe, rotation: Int, w: Int, h: Int): Bitmap? {
        var out: Bitmap? = null
        lend { r ->
            val e = side ?: Engine(r).also { side = it }
            e.load(f, yuv, maxOf(1, minOf(f.width, f.height) / 540))
            val t = sideInto?.takeIf { it.width == w && it.height == h } ?: Target(w, h, GLES30.GL_RGBA8).also { sideInto?.release(); sideInto = it }
            t.bind()
            e.grade(recipe.seenOn(false), 0f, false, rotation)
            val b = ByteBuffer.allocateDirect(w * h * 4)
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(b) }
        }
        return out
    }

    /** Shows a frame read from the original file in place of the proxy's, until the next frame plays. Waits like [frame]. */
    fun still(piece: String, f: Planes, yuv: YuvToCode): Boolean = lend { slotOf(piece)?.takeIf { !it.fresh }?.let { it.r!!.load(f, yuv); requestRender() } }

    /** Called on the main thread once another frame is on the screen, which can be a while after a jump. */
    var onFrame: () -> Unit = {}
    private val tell = Runnable { onFrame() }
    private fun landed() { removeCallbacks(tell); post(tell) }

    /** The moment of the file whose frame is on the screen for a piece. */
    fun shownUs(piece: String): Long? = slotOf(piece)?.mediaUs

    /** The start of the timeline's frame while it plays. Pieces with keyframes and another speed change with it. */
    @Volatile var playAt = 0L
        set(v) { if (field == v) return; val was = field; field = v; if (shown.any { i -> pieces[slots[i].piece]?.let { it.clocked && it.moves } == true } || made.any { it.at(v) != it.at(was) || it.at(v) && it.moves } || pieces.values.any { it.turning(v) != null || it.turning(was) != null }) requestRender() }

    /** The moment of the timeline that a piece's picture is drawn for. */
    private val now get() = if (stillAt >= 0) stillAt else playAt
    private fun PieceView.at(s: Slot) = if (stillAt >= 0) stillAt else if (clocked) playAt.coerceIn(startUs, lastUs) else timeOf(s.mediaUs)
    private fun PieceView.now(s: Slot) = recipe(at(s), s.mediaUs)

    /** Has the graphics chip make the shaders of an effect, and says what it does not like about them, or null. */
    internal fun tryOut(t: app.frame.color.EffectType, done: (String?) -> Unit) = queueEvent {
        val e = pieces.keys.firstNotNullOfOrNull { engines[it] ?: slotOf(it)?.r } ?: app.frame.gl.Renderer()
        val s = e.tryOut(t); post { done(s) }
    }

    /** Hue, saturation and brightness at a point of a piece's picture (0..1 from the top left), as the masks of a node see them. [plain] gives the codes that reach the node instead, or with no node those of the camera. */
    fun pick(piece: String, node: String, x: Float, y: Float, plain: Boolean = false, warper: Boolean = false, done: (FloatArray) -> Unit) = queueEvent {
        val p = pieces[piece] ?: return@queueEvent
        val s = if (p.made) null else slotOf(piece) ?: return@queueEvent
        val comp = if (p.scene == null || node == app.frame.color.Node.START) null else composers[piece]
        val e = comp?.after ?: if (p.made) engines[piece] ?: return@queueEvent else s!!.r!!
        val recipe = (if (s == null) p.recipe(now, now) else p.now(s)).let { if (comp == null) it else it.copy(footage = it.footage.copy(levels = app.frame.color.Levels.AS_IS)) }
        val rotation = if (comp == null) p.rotation else 0
        val raw = node == app.frame.color.Node.START
        if (!raw && recipe.nodes.none { it.id == node }) return@queueEvent
        val t = picker ?: Target(SW, SH, GLES30.GL_RGBA16F).also { picker = it }
        t.bind()
        if (raw) e.raw(rotation) else e.pick(recipe, node, rotation, plain, warper)
        val n = 3
        val b = ByteBuffer.allocateDirect(n * n * 16).order(java.nio.ByteOrder.nativeOrder())
        GLES30.glReadPixels((x * SW).toInt().coerceIn(1, SW - 2) - 1, (y * SH).toInt().coerceIn(1, SH - 2) - 1, n, n, GLES30.GL_RGBA, GLES30.GL_FLOAT, b)
        val f = FloatArray(n * n * 4).also { b.asFloatBuffer().get(it) }
        if (plain) { val mean = FloatArray(3) { c -> (0 until n * n).map { f[it * 4 + c] }.average().toFloat() }; post { done(mean) }; return@queueEvent }
        // The middle sample's hue, because hues cannot simply be averaged; the rest is averaged against noise.
        val out = floatArrayOf(f[4 * 4], (0 until n * n).map { f[it * 4 + 1] }.average().toFloat(), (0 until n * n).map { f[it * 4 + 2] }.average().toFloat())
        post { done(out) }
    }

    /** The color that leaves a tile of a piece's composite at a place, as S-Log3 codes, or null where nothing is. */
    fun look(piece: String, tile: String, x: Float, y: Float, done: (FloatArray?) -> Unit) = queueEvent { val v = composers[piece]?.look(tile, x, y); post { done(v) } }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            r = Engine(); engines.clear(); composers.clear()
            mixer = Compositor()
            small = null; aside = null; side = null; sideInto = null; counter = null; outside = null
            picker = null; stillTexture = 0; stillOf = null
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
            s.mediaUs = s.st!!.timestamp / 1000; landed()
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

    /** Hands over the picture in view as it is finished, without masks, or null when there is none. */
    fun grab(done: (Bitmap?) -> Unit) = queueEvent {
        val l = if (r == null) emptyList() else pictures(false, null)
        if (l.isEmpty()) { post { done(null) }; return@queueEvent }
        val (cw, ch) = canvas
        val k = minOf(1f, 1280f / maxOf(cw, ch))
        val w = (cw * k).toInt(); val h = (ch * k).toInt()
        val t = Target(w, h, GLES30.GL_RGBA8)
        t.bind()
        mixer!!.draw(l.map { it.seenOn(false) }, cw to ch, Box(0f, 0f, w.toFloat(), h.toFloat()), 0f, toSurface = false, chain = 1)
        val b = ByteBuffer.allocateDirect(w * h * 4)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
        t.release()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(b) }
        requestRender()
        post { done(out) }
    }

    /** Works out a recipe as a table for other apps. */
    fun table(recipe: Recipe, size: Int, done: (app.frame.color.Cube?) -> Unit) = queueEvent {
        val cube = r?.let { e -> Engine(e).run { table(recipe, size).also { release() } } }
        post { done(cube) }
    }

    private fun pictures(close: Boolean, matte: Triple<String, String, Int>?): List<Picture> { val slots = shown.map { slots[it] }.associateBy { it.piece }; return pictures(tree, slots, now, close, matte) }

    private fun pictures(l: List<PieceView>, slots: Map<String?, Slot>, us: Long, close: Boolean, matte: Triple<String, String, Int>?): List<Picture> {
        val all = l.mapNotNull { p -> (if (p.made) made(p, slots, us, close, matte) else picture(p, slots[p.id], close, matte))?.let { p to it } }
        return all.drop(maxOf(0, all.indexOfLast { (p, _) -> p.made && p.hides(us) })).map { it.second }
    }

    private fun made(p: PieceView, slots: Map<String?, Slot>, us: Long, close: Boolean, matte: Triple<String, String, Int>?): Picture? {
        // The decoders can be a frame ahead or behind. What they show inside of a piece is not cut off for that.
        val inside = p.inside?.let { pictures(it, slots, us, close, matte).ifEmpty { return null } }
        if (inside == null && !p.at(us)) return null
        val e = engines.getOrPut(p.id) { Engine(r) }; val t = us.coerceIn(p.startUs, p.lastUs)
        p.paint?.let { e.load(it, p.width, p.height) }
        return Picture(e, p.recipe(t, t), 0, p.width, p.height, p.fill, p.opacity(t), p.blend, if (matte?.first == p.id) matte.second to matte.third else null, null, p.pose(t), p.adjusts, inside, p.letters, t, p.turning(t), p.scene(t), p.row)
    }

    private fun picture(p: PieceView, s: Slot?, close: Boolean, matte: Triple<String, String, Int>?): Picture? {
        if (s == null) return null
        if (!take(s, p, close)) return null
        s.r!!.mattes = { p.matte(it, s.mediaUs) }; s.r!!.spots = { p.spot(it, s.mediaUs) }
        val turned = p.rotation % 180 != 0
        return Picture(s.r!!, p.now(s), p.rotation, if (turned) p.height else p.width, if (turned) p.width else p.height, p.fill, p.opacity(p.at(s)), p.blend, if (matte != null && matte.first == s.piece) matte.second to matte.third else null, p.warp(s.mediaUs), p.pose(p.at(s)), us = now, turning = p.turning(now), scene = p.scene(p.at(s)), row = p.row, of = p.media to s.mediaUs)
    }

    /** The two halves of a view for comparing side by side: whichever way shows larger pictures. */
    private fun halves(w: Int, h: Int, c: Pair<Int, Int>): List<android.graphics.Rect> {
        val across = minOf(w / 2f / c.first, h.toFloat() / c.second) >= minOf(w.toFloat() / c.first, h / 2f / c.second)
        return if (across) listOf(android.graphics.Rect(0, 0, w / 2, h), android.graphics.Rect(w / 2, 0, w, h)) else listOf(android.graphics.Rect(0, 0, w, h / 2), android.graphics.Rect(0, h / 2, w, h))
    }

    private fun texture(b: Bitmap): Int {
        if (stillOf === b) return stillTexture
        if (stillTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(stillTexture), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        stillTexture = newTexture(GLES30.GL_TEXTURE_2D, GLES30.GL_LINEAR); stillOf = b
        val p = ByteBuffer.allocateDirect(b.width * b.height * 4); b.copyPixelsToBuffer(p); p.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, b.width, b.height)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, b.width, b.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, p)
        return stillTexture
    }

    /** Aims at the part of [cell] that the enlarged picture covers. Gives the picture's place in there, or null if it is empty. */
    private fun aim(z: Zoom, canvas: Pair<Int, Int>, cell: android.graphics.Rect): Box? {
        val q = z.place(cell.width(), cell.height(), canvas).apply { offset(cell.left.toFloat(), cell.top.toFloat()) }
        // Only the part in view is drawn, so looking closely costs no more than looking at the whole.
        val left = maxOf(cell.left, q.left.toInt()); val top = maxOf(cell.top, q.top.toInt())
        val right = minOf(cell.right, q.right.toInt()); val bottom = minOf(cell.bottom, q.bottom.toInt())
        if (right <= left || bottom <= top) return null
        GLES30.glViewport(left, viewH - bottom, right - left, bottom - top)
        return if (z.scale == 1f) Box(0f, 0f, (right - left).toFloat(), (bottom - top).toFloat()) else Box(q.left - left, q.top - top, q.width(), q.height())
    }

    override fun onDrawFrame(gl: GL10?) {
        if (r == null) return
        val z = zoom
        val canvas = canvas
        val matte = matte
        val made = pictures(z.scale > 1.2f, matte)
        engines.keys.filter { id -> pieces[id]?.at(now) != true && this.made.none { it.id == id && it.at(now + 2_000_000) } }.forEach { engines.remove(it)!!.release() }
        composers.keys.filter { id -> pieces[id]?.let { it.scene != null && it.startUs <= now + 2_000_000 && now <= it.lastUs + 1_000_000 } != true }.forEach { composers.remove(it)!!.release() }
        // This screen may need another kind of picture than the one that is being made.
        val l = made.map { it.seenOn(bright) }
        val watch = watch.takeIf { it.on }
        val view = if (watch == null) { aside?.release(); aside = null; null } else aside?.takeIf { it.width == viewW && it.height == viewH } ?: run { aside?.release(); Target(viewW, viewH, GLES30.GL_RGBA16F).also { aside = it } }
        if (view != null) view.bind() else GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (l.isEmpty()) return
        val c = compare
        val whole = z.scale == 1f
        val cells = if (c?.how == Wipe.SPLIT) halves(viewW, viewH, canvas) else listOf(android.graphics.Rect(0, 0, viewW, viewH))
        val at = aim(z, canvas, cells.last()) ?: return
        val part = IntArray(4).also { GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, it, 0) }
        mixer!!.draw(l, canvas, at, 1f / 1023, toSurface = true)
        if (c != null) {
            val t = texture(c.still)
            // A still of another shape sits in the frame the way a clip would.
            fun place(b: Box) = Compositor.place(c.still.width to c.still.height, canvas, false).let { Box(b.x + it.x * b.w, b.y + it.y * b.h, it.w * b.w, it.h * b.h) }
            if (c.how == Wipe.SPLIT) aim(z, canvas, cells[0])?.let { b -> mixer!!.still(t, place(b), Box(0f, 0f, viewW.toFloat(), viewH.toFloat())) }
            else mixer!!.still(t, place(at), if (c.how == Wipe.SIDE) Box(at.x, at.y, at.w * c.at, at.h) else Box(at.x, at.y, at.w, at.h * c.at))
        }
        if (view != null) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); GLES30.glViewport(0, 0, viewW, viewH)
            mixer!!.watch(view, watch!!, if (bright) Master.HDR10 else Master.SDR, listOf(part[0], part[1], part[0] + part[2], part[1] + part[3]).map { it.toFloat() })
        }
        val meters = meters
        if (meters.isNotEmpty() && !blind) {
            // A graphics chip that refuses the scopes must not take the picture down with it.
            val c = counter ?: runCatching { Meters() }.getOrElse {
                this.meters = emptyList(); blind = true
                onError("This phone's graphics chip could not start the scopes: ${it.message}")
                return drawOutside(made, canvas)
            }.also { counter = it }
            if (c.waiting) c.fetch(20, onScope)
            val t = small ?: Target(SW, SH, GLES30.GL_RGBA16F).also { small = it }
            t.bind()
            // The scopes always measure the whole picture, as it will be exported.
            if (whole && (l == made || made.size == 1 && made[0].let { !it.made && it.warp == null && it.pose == null && it.opacity == 1f && it.blend == Blend.NORMAL })) mixer!!.again(made, toSurface = false)
            else mixer!!.draw(made, canvas, Box(0f, 0f, SW.toFloat(), SH.toFloat()), 0f, toSurface = false, chain = 1)
            c.start(t, meters, made[0].recipe.master)
            postDelayed(collect, 5)
        }
        drawOutside(made, canvas)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }
    private val collect: Runnable = Runnable { queueEvent { if (counter?.fetch(0, onScope) == false) postDelayed(collect, 5) } }

    private companion object { const val SW = 960; const val SH = 540; const val TEXTURE_EXTERNAL = 0x8D65; const val COLORSPACE = 0x309D; const val BT2020_PQ = 0x3340 }
}
