package app.frame.ui

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.opengl.GLES30
import android.os.Build
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import app.frame.Media
import app.frame.Segment
import app.frame.ai.Chip
import app.frame.ai.Lite
import app.frame.ai.LiteNet
import app.frame.ai.Model
import app.frame.ai.Seen
import app.frame.ai.Tap
import app.frame.ai.Tracker
import app.frame.ai.soc
import app.frame.ai.tracker
import app.frame.color.Recipe
import app.frame.gl.GlContext
import app.frame.gl.Renderer
import app.frame.gl.Target
import app.frame.media.FfmpegSource
import app.frame.media.PROXY_YUV
import app.frame.media.cameraYuv
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer

/** A clip's frames with their normal look, from one time on. Stays on the thread that made it. */
class Frames(private val src: FfmpegSource, private val m: Media, fromUs: Long, private val gl: Closeable = GlContext(null, false)) : Closeable {
    init { src.seek(fromUs) }
    private val yuv = if (m.proxy) PROXY_YUV else cameraYuv(src.info)
    private val r = Renderer()
    private val small = Target(Tracker.SIZE, Tracker.SIZE, GLES30.GL_RGBA8)
    private val bytes = ByteBuffer.allocateDirect(Tracker.SIZE * Tracker.SIZE * 4)
    private val raw = ByteArray(bytes.capacity())
    private val rgb = FloatArray(Tracker.SIZE * Tracker.SIZE * 3)
    private val big = m.shape.let { (w, h) -> val k = 960f / maxOf(w, h); Target((w * k).toInt(), (h * k).toInt(), GLES30.GL_RGBA8) }

    fun next(): Boolean { val f = src.next() ?: return false; (gl as? GlContext)?.take(); r.load(f, yuv); return true }

    private fun draw(t: Target, b: ByteBuffer, chain: Int) {
        (gl as? GlContext)?.take()
        t.bind()
        r.grade(Recipe(footage = m.footage), 0f, toSurface = false, rotation = m.info!!.rotation, chain = chain)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        b.rewind()
        GLES30.glReadPixels(0, 0, t.width, t.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
    }

    /** What the model sees: the whole frame, squeezed into a square. */
    fun pixels(): FloatArray {
        draw(small, bytes, 0)
        bytes.rewind(); bytes.get(raw)
        var i = 0; var o = 0
        while (i < raw.size) { rgb[o] = (raw[i].toInt() and 255).toFloat(); rgb[o + 1] = (raw[i + 1].toInt() and 255).toFloat(); rgb[o + 2] = (raw[i + 2].toInt() and 255).toFloat(); i += 4; o += 3 }
        return rgb
    }

    fun picture(): Bitmap {
        val b = ByteBuffer.allocateDirect(big.width * big.height * 4)
        draw(big, b, 1)
        return Bitmap.createBitmap(big.width, big.height, Bitmap.Config.ARGB_8888).apply { b.rewind(); copyPixelsFromBuffer(b) }
    }

    override fun close() { src.close(); (gl as? GlContext)?.take(); small.release(); big.release(); r.release(); gl.close() }
}

private fun <T> frames(open: () -> ParcelFileDescriptor, m: Media, fromUs: Long, f: (Frames) -> T): T =
    open().use { fd -> FfmpegSource("", fd.fd).let { s -> try { Frames(s, m, fromUs) } catch (e: Throwable) { s.close(); throw e } }.use(f) }

/** One way of running the model over the clip. */
private class Run(val name: String, val chip: Chip, val frames: Int, val masks: ArrayList<BooleanArray> = ArrayList())

/**
 * Measures how fast this phone can follow a subject, on its AI chip, graphics chip and processor, with a tap on the first
 * frame. The report also tells how well the three agree, which shows whether a chip does its sums right.
 */
class MaskSpeed(private val c: Context, private val m: Media, private val open: () -> ParcelFileDescriptor, private val fromUs: Long, private val tap: Tap,
    private val show: (String, Bitmap?, Seen?) -> Unit) {
    @Volatile var stopped = false
    /** Kept on disk line by line, so that it is known how far the test came if a chip's library ends the app. */
    private val log = file(c)
    private val text = StringBuilder()
    private fun line(s: String) { text.append(s).append('\n'); log.appendText(s + "\n") }

    fun run(): String {
        log.parentFile!!.mkdirs(); log.writeText("")
        line("${Build.MANUFACTURER} ${Build.MODEL}, $soc, Android ${Build.VERSION.RELEASE}")
        line("${m.info!!.width}×${m.info.height} at ${"%.2f".format(m.info.fps)} fps, ${if (m.proxy) "proxy" else "camera file"}, tap ${"%.2f %.2f".format(tap.x, tap.y)}")
        val npu = Model.npu
        val models = listOfNotNull(npu, Model.ANY).filter { !it.ready(c) }
        val all = models.sumOf { it.bytes }
        var before = 0L
        for (x in models) {
            // One model that does not arrive leaves the others to test.
            try { x.fetch(c) { n -> show("Downloading, ${(before + n) / 1_000_000} of ${all / 1_000_000} MB", null, null); !stopped } } catch (e: Exception) { if (stopped) throw e; line("\n${x.name} did not load: ${e.javaClass.simpleName} ${e.message?.take(300)}") }
            before += x.bytes
        }
        val runs = (if (npu != null) listOf(Run("AI chip, first run", Chip.NPU, FRAMES), Run("AI chip, second run", Chip.NPU, FRAMES)) else emptyList()) +
            Run("Graphics chip", Chip.GPU, FRAMES) + Run("Processor", Chip.CPU, 30)
        if (npu == null) line("\nThere is no model for this phone's AI chip.")
        for (r in runs) {
            if (stopped) break
            if (!(if (r.chip == Chip.NPU) npu!! else Model.ANY).ready(c)) continue
            line("\n${r.name}")
            try { one(r, if (r.chip == Chip.NPU) npu!! else Model.ANY, runs) }
            catch (e: Throwable) { if (e is VirtualMachineError) throw e; line("  failed: ${e.javaClass.simpleName} ${e.message?.take(400)}") }
        }
        if (stopped) line("\nStopped early.") else line("\nFinished.")
        return text.toString()
    }

    private fun one(r: Run, model: Model, runs: List<Run>) {
        show("${r.name}: getting ready", null, null)
        try { track(r, model, true) } catch (e: Exception) {
            // Some chips cannot read each other's memory directly. Then the numbers are copied from one part to the next.
            if (r.masks.isNotEmpty()) throw e
            line("  without copies: ${e.message?.take(200)}")
            track(r, model, false)
        }
        val base = runs.firstOrNull { it !== r && it.masks.isNotEmpty() } ?: return
        val same = r.masks.indices.filter { it < base.masks.size }.map { likeness(r.masks[it], base.masks[it]) }
        line("  same mask as \"${base.name}\": ${"%.1f".format(same.average() * 100)}% on average, ${"%.1f".format(same.min() * 100)}% at worst")
    }

    private fun track(r: Run, model: Model, share: Boolean) {
        val began = System.nanoTime()
        Lite(c, r.chip).use { lite ->
            lite.share = share
            val nets = ArrayList<LiteNet>()
            val t = tracker(c, model, lite, nets)
            line("  ready in ${(System.nanoTime() - began) / 1_000_000} ms, whole model on the chip: ${if (nets.dropLast(1).all { it.whole }) "yes" else "no"}")
            frames(open, m, fromUs) { f ->
                val took = Array(5) { ArrayList<Long>() } // read, draw, see, follow, remember
                val scores = ArrayList<Float>()
                val heat = ArrayList<Int>()
                var busy = 0L
                while (r.masks.size < r.frames && !stopped) {
                    val a = System.nanoTime()
                    if (!f.next()) break
                    val b = System.nanoTime()
                    val px = f.pixels()
                    val d = System.nanoTime()
                    val n = r.masks.size
                    val s = t.step(px, if (n == 0) listOf(tap) else null)
                    // The first frame also warms things up, so it does not count.
                    if (n > 0) { busy += System.nanoTime() - a; took[0] += b - a; took[1] += d - b; for (i in 0..2) if (i < 2 || n % 2 == 0) took[2 + i] += t.took[i] }
                    r.masks += BooleanArray(s.mask.size) { s.mask[it] > 0 }
                    scores += s.score
                    if (n % 30 == 0) heat += c.getSystemService(PowerManager::class.java).currentThermalStatus
                    if (n % 8 == 0) show("${r.name}: frame ${n + 1} of ${r.frames}", f.picture(), s)
                }
                val n = took[0].size
                if (n == 0) return@frames line("  no frames")
                fun mid(l: List<Long>) = if (l.isEmpty()) "–" else "%.1f".format(l.sorted()[l.size / 2] / 1e6)
                line("  ${"%.1f".format(n * 1e9 / busy)} frames per second over ${n + 1} frames")
                line("  ms: read ${mid(took[0])}, draw ${mid(took[1])}, see ${mid(took[2])}, find ${mid(took[3])}, remember ${mid(took[4])}")
                line("  slowest frame ${"%.0f".format((0 until n).maxOf { took[0][it] + took[1][it] + took[2][it] + took[3][it] } / 1e6)} ms, subject lost in ${scores.count { it < 0 }} frames, lowest score ${"%.1f".format(scores.min())}")
                line("  heat ${heat.joinToString(" ")}, memory ${Debug.getPss() / 1024} MB")
            }
        }
    }

    companion object {
        const val FRAMES = 240
        /** Where the test starts in the clip's file: at the playhead, or earlier if too little would be left of the clip. */
        fun from(s: Segment, playheadUs: Long, fps: Double): Long = minOf(s.inUs + playheadUs - s.startUs, s.outUs - ((FRAMES + 5) * 1e6 / fps).toLong()).coerceAtLeast(s.inUs)
        fun file(c: Context) = File(c.filesDir, "mask-test.txt")
        /** How much two masks cover the same place, from 0 to 1. */
        fun likeness(a: BooleanArray, b: BooleanArray): Double { var both = 0; var any = 0; for (i in a.indices) { if (a[i] && b[i]) both++; if (a[i] || b[i]) any++ }; return if (any == 0) 1.0 else both.toDouble() / any }
    }
}

/** A frame with the tap or the mask on it. */
class MaskPicture(c: Context, val onTap: (Tap) -> Unit) : View(c) {
    private var frame: Bitmap? = null
    private var mask: Bitmap? = null
    var tap: Tap? = null; set(v) { field = v; invalidate() }
    var ready = true
    private val at = RectF()
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    init { contentDescription = "Picture to tap" }

    fun set(f: Bitmap, s: Seen?) {
        frame = f
        mask = s?.let { x -> val n = Tracker.MASK; Bitmap.createBitmap(IntArray(n * n) { val v = 1 / (1 + kotlin.math.exp(-x.mask[it])); Color.argb((v * 150).toInt(), 0xF2, 0xA3, 0x3A) }, n, n, Bitmap.Config.ARGB_8888) }
        invalidate()
    }

    private fun place(f: Bitmap) {
        val k = minOf(width.toFloat() / f.width, height.toFloat() / f.height)
        at.set(0f, 0f, f.width * k, f.height * k); at.offset((width - at.width()) / 2, (height - at.height()) / 2)
    }

    override fun onDraw(c: Canvas) {
        val f = frame ?: return
        place(f)
        c.drawBitmap(f, null, at, smooth)
        mask?.let { c.drawBitmap(it, null, at, smooth) } ?: tap?.let {
            val x = at.left + it.x * at.width(); val y = at.top + it.y * at.height(); val d = resources.displayMetrics.density
            smooth.style = Paint.Style.STROKE
            smooth.color = Color.BLACK; smooth.strokeWidth = 5 * d; c.drawCircle(x, y, 13 * d, smooth)
            smooth.color = Ui.ACCENT; smooth.strokeWidth = 3 * d; c.drawCircle(x, y, 13 * d, smooth)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!ready) return false
        place(frame ?: return false)
        if (e.actionMasked == MotionEvent.ACTION_UP && at.contains(e.x, e.y)) { tap = Tap((e.x - at.left) / at.width(), (e.y - at.top) / at.height()); onTap(tap!!) }
        return true
    }
}

/** The screen around the speed test. */
class MaskTest(private val a: MainActivity, m: Media, open: () -> ParcelFileDescriptor, internal val fromUs: Long) : Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
    private var test: MaskSpeed? = null
    private var report = ""
    private val note = a.words("Opening the clip…", 14f)
    private val picture = MaskPicture(a) { start.alpha = 1f }
    private val body = ScrollView(a).apply { addView(note) }
    private val start = a.button("Start", true) { begin(m, open, fromUs) }.apply { alpha = .4f }
    private val share = a.button("Share the report") {
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), null))
    }.apply { visibility = View.GONE }

    init {
        val d = { v: Int -> (v * a.resources.displayMetrics.density).toInt() }
        setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
            setPadding(d(14), d(14), d(14), d(14))
            addView(a.words("Subject mask speed test", 18f), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = d(12) })
            addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = d(12) })
            for (b in listOf(start, share, a.button("Close") { dismiss() })) addView(b.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH_PARENT, d(46)).apply { topMargin = d(8) })
        })
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setOnDismissListener { test?.stopped = true }
        val last = MaskSpeed.file(a).let { if (it.exists()) it.readText() else "" }
        Thread {
            val r = runCatching { frames(open, m, fromUs) { f -> check(f.next()) { "no frame at ${fromUs / 1000} ms of ${m.info!!.durationUs / 1000}, ${if (m.proxy) "proxy" else "camera file"}, ${m.info.summary}" }; f.picture() } }
            a.runOnUiThread {
                r.onSuccess {
                    picture.set(it, null)
                    val size = listOfNotNull(Model.npu, Model.ANY).filter { x -> !x.ready(a) }.sumOf { x -> x.bytes } / 1_000_000
                    note.text = "Tap a person or thing in the picture, then press Start. Frame follows it for 10 seconds, several times over." +
                        (if (size > 0) "\n\nThe first time, Frame downloads the $size MB model from Hugging Face. Your clips stay on the phone." else "") +
                        if (last.isNotEmpty() && "Finished." !in last && "Stopped early." !in last) "\n\nThe last test ended by itself. It came this far:\n\n$last".also { report = last; share.visibility = View.VISIBLE } else ""
                }.onFailure { note.text = "The clip could not be opened: ${it.message}" }
            }
        }.start()
    }

    private fun begin(m: Media, open: () -> ParcelFileDescriptor, fromUs: Long) {
        val tap = picture.tap ?: return a.toast("Tap the person or thing first.")
        if (test != null) return
        picture.ready = false
        start.visibility = View.GONE; share.visibility = View.GONE
        val t = MaskSpeed(a, m, open, fromUs, tap) { s, b, seen -> a.runOnUiThread { note.text = s; if (b != null) picture.set(b, seen) } }
        test = t
        Thread {
            val r = runCatching { t.run() }.getOrElse { e -> if (t.stopped) "Stopped." else "The test failed: ${e.message}\n\n" + MaskSpeed.file(a).readText() }
            a.runOnUiThread {
                report = r; note.text = r; share.visibility = View.VISIBLE
                (body.layoutParams as LinearLayout.LayoutParams).weight = 2f; body.requestLayout()
            }
        }.start()
    }
}
