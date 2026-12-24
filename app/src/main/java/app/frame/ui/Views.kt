package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import android.view.GestureDetector
import android.view.MotionEvent
import android.graphics.LinearGradient
import android.graphics.Shader
import android.view.ScaleGestureDetector
import app.frame.Segment
import app.frame.at
import app.frame.color.Layer
import app.frame.color.Shape
import app.frame.color.sampleAround
import app.frame.starts
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import app.frame.color.Curve
import app.frame.color.Wheel
import app.frame.color.near
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

object Ui {
    val BG = Color.parseColor("#101012")
    val PANEL = Color.parseColor("#1A1A1E")
    val RAISED = Color.parseColor("#2A2A30")
    val LINE = Color.parseColor("#3A3A42")
    val TEXT = Color.parseColor("#ECECEF")
    val DIM = Color.parseColor("#A4A4AE")
    val ACCENT = Color.parseColor("#F2A33A")
    val CHANNELS = intArrayOf(Color.parseColor("#ECECEF"), Color.parseColor("#FF6B5E"), Color.parseColor("#5FD07A"), Color.parseColor("#6BA8FF"))
}

/** Vectorscope angle (0..1) to an ordinary colour-wheel hue in degrees. */
fun hsvHue(v: Float) = ((v * 360 - 103) % 360 + 360) % 360

@SuppressLint("ViewConstructor")
abstract class Control(c: Context) : View(c) {
    protected val d = c.resources.displayMetrics.density
    protected val slop = ViewConfiguration.get(c).scaledTouchSlop
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d }
    protected val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * c.resources.displayMetrics.scaledDensity; color = Ui.TEXT }
    protected fun label(c: Canvas, s: String, x: Float, y: Float, color: Int = Ui.DIM, align: Paint.Align = Paint.Align.LEFT) {
        text.color = color; text.textAlign = align; c.drawText(s, x, y, text)
    }
}

/** Colour wheel with a master slider under it. Drags are relative, so a touch never makes the picture jump. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class WheelView(c: Context, private val name: String, private val onChange: (Wheel, Boolean) -> Unit) : Control(c) {
    var value = Wheel()
        set(v) { field = v; contentDescription = "$name wheel, master ${"%.2f".format(v.master)}"; invalidate() }
    private var cx = 0f; private var cy = 0f; private var r = 0f; private var barY = 0f
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5 * d }
    private var onBar = false
    private var from = Wheel()
    private var downX = 0f; private var downY = 0f
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            from = if (e.y > barY - 14 * d) value.copy(master = 0f) else value.copy(x = 0f, y = 0f)
            value = from
            onChange(value, true)
            return true
        }
    })

    init { value = Wheel() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val top = 20 * d; val bottom = 30 * d
        r = (min(w - 24 * d, h - top - bottom) / 2 - 3 * d).coerceAtLeast(1f)
        cx = w / 2f; cy = top + (h - top - bottom) / 2; barY = h - 14 * d
        // Android sweeps clockwise from 3 o'clock; hue rises anticlockwise with red at 100 degrees.
        ring.shader = SweepGradient(cx, cy, IntArray(13) { Color.HSVToColor(floatArrayOf(((-it * 30f - 100f) % 360 + 360) % 360, .75f, .9f)) }, null)
    }

    override fun onDraw(c: Canvas) {
        label(c, name, 10 * d, 14 * d, Ui.TEXT)
        if (!near(value.master, 0f)) label(c, "%+.2f".format(value.master), width - 10 * d, 14 * d, Ui.ACCENT, Paint.Align.RIGHT)
        c.drawCircle(cx, cy, r, ring)
        line.color = Ui.LINE
        c.drawLine(cx - r * .85f, cy, cx + r * .85f, cy, line); c.drawLine(cx, cy - r * .85f, cx, cy + r * .85f, line)
        val k = r - 8 * d
        fill.color = if (near(value.x, 0f) && near(value.y, 0f)) Ui.DIM else Ui.TEXT
        c.drawCircle(cx + value.x * k, cy - value.y * k, 6 * d, fill)
        fill.color = Ui.BG
        c.drawCircle(cx + value.x * k, cy - value.y * k, 3 * d, fill)
        val half = width / 2f - 14 * d
        line.color = Ui.LINE; line.strokeWidth = 3 * d
        c.drawLine(cx - half, barY, cx + half, barY, line)
        line.color = Ui.ACCENT
        c.drawLine(cx, barY, cx + half * value.master, barY, line)
        line.strokeWidth = d
        fill.color = Ui.TEXT
        c.drawCircle(cx + half * value.master, barY, 6 * d, fill)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downY = e.y; from = value; onBar = e.y > barY - 14 * d
            }
            MotionEvent.ACTION_MOVE -> if (hypot(e.x - downX, e.y - downY) > slop / 2) {
                value = if (onBar) from.copy(master = (from.master + (e.x - downX) / width).coerceIn(-1f, 1f)) else {
                    val x = from.x + (e.x - downX) / r * .5f
                    val y = from.y - (e.y - downY) / r * .5f
                    val l = hypot(x, y).coerceAtLeast(1f)
                    from.copy(x = x / l, y = y / l)
                }
                onChange(value, false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (value != from) onChange(value, true)
        }
        taps.onTouchEvent(e)
        return true
    }
}

/** Four wheels, side by side when there is width for it and two by two when there is not. */
class WheelGrid(c: Context) : ViewGroup(c) {
    override fun onMeasure(w: Int, h: Int) {
        val ww = MeasureSpec.getSize(w); val hh = MeasureSpec.getSize(h)
        setMeasuredDimension(ww, hh)
        val cols = if (ww > hh * 1.5) 4 else 2
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(ww / cols, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hh / (4 / cols), MeasureSpec.EXACTLY))
    }

    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).let { v ->
            val cols = (width / v.measuredWidth.coerceAtLeast(1)).coerceIn(1, 4)
            val x = i % cols * v.measuredWidth; val y = i / cols * v.measuredHeight
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
    }
}

/** A labelled slider. Double-tap puts it back to its starting value. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Slider(
    c: Context, private val name: String, private val lo: Float, private val hi: Float, private val rest: Float,
    private val show: (Float) -> String, private val onChange: (Float, Boolean) -> Unit,
) : Control(c) {
    var value = rest
        set(v) { field = v; contentDescription = "$name ${show(v)}"; invalidate() }
    private var from = rest
    private var downX = 0f; private var downY = 0f
    private var dragging = false
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { value = rest; from = rest; onChange(rest, true); return true }
    })

    init { value = rest }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (52 * d).toInt())

    private fun x(v: Float) = 16 * d + (width - 32 * d) * (v - lo) / (hi - lo)

    override fun onDraw(c: Canvas) {
        label(c, name, 16 * d, 20 * d, Ui.TEXT)
        label(c, show(value), width - 16 * d, 20 * d, if (near(value, rest)) Ui.DIM else Ui.ACCENT, Paint.Align.RIGHT)
        val y = 36 * d
        line.strokeWidth = 3 * d; line.color = Ui.LINE
        c.drawLine(x(lo), y, x(hi), y, line)
        line.color = Ui.ACCENT
        c.drawLine(x(rest), y, x(value), y, line)
        fill.color = Ui.TEXT
        c.drawCircle(x(value), y, 7 * d, fill)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; from = value; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY)) {
                    dragging = true; downX = e.x
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) { value = (from + (e.x - downX) / (width - 32 * d) * (hi - lo)).coerceIn(lo, hi); onChange(value, false) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) { dragging = false; onChange(value, true) }
        }
        taps.onTouchEvent(e)
        return true
    }
}

/** Curve editor: tap to add a point, drag to move it, double-tap a point to remove it. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class CurveView(c: Context, private val onChange: (Curve, Boolean) -> Unit) : Control(c) {
    var value = Curve()
        set(v) { field = v; invalidate() }
    var tint = Ui.TEXT
        set(v) { field = v; invalidate() }
    /** A curve around the colour circle, where the middle line means no change. */
    var around = false
        set(v) { field = v; invalidate() }
    private var held = -1
    private val area = RectF()
    private val path = Path()
    private val hues = IntArray(13) { Color.HSVToColor(floatArrayOf(hsvHue(it / 12f), .7f, .85f)) }
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val i = hit(e.x, e.y)
            if (if (around) i >= 0 && value.points.size > 3 else i > 0 && i < value.points.size - 1) { held = -1; value = Curve(value.points.filterIndexed { k, _ -> k != i }); onChange(value, true) }
            return true
        }
    })

    init { contentDescription = "Curve editor" }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { area.set(16 * d, 10 * d, w - 16 * d, h - 12 * d) }
    private fun px(x: Float) = area.left + x * area.width()
    private fun py(y: Float) = area.bottom - y * area.height()
    private fun hit(x: Float, y: Float) = value.points.indices.minByOrNull { hypot(px(value.points[it].first) - x, py(value.points[it].second) - y) }
        ?.takeIf { hypot(px(value.points[it].first) - x, py(value.points[it].second) - y) < 28 * d } ?: -1

    override fun onDraw(c: Canvas) {
        line.strokeWidth = d; line.color = Ui.RAISED
        for (i in 0..4) { c.drawLine(px(i / 4f), area.top, px(i / 4f), area.bottom, line); c.drawLine(area.left, py(i / 4f), area.right, py(i / 4f), line) }
        line.color = Ui.LINE
        if (around) {
            c.drawLine(px(0f), py(.5f), px(1f), py(.5f), line)
            fill.shader = LinearGradient(area.left, 0f, area.right, 0f, hues, null, Shader.TileMode.CLAMP)
            c.drawRect(area.left, area.bottom + 3 * d, area.right, area.bottom + 9 * d, fill)
            fill.shader = null
        } else c.drawLine(px(0f), py(0f), px(1f), py(1f), line)
        val s = if (around) value.sampleAround(128).let { it + it[0] } else value.sample(129)
        path.reset()
        s.forEachIndexed { i, v -> val x = px(i / 128f); val y = py(v.coerceIn(0f, 1f)); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        line.color = tint; line.strokeWidth = 2 * d
        c.drawPath(path, line)
        value.points.forEachIndexed { i, (x, y) -> fill.color = if (i == held) Ui.ACCENT else tint; c.drawCircle(px(x), py(y), 6 * d, fill) }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = ((e.x - area.left) / area.width()).coerceIn(0f, 1f)
        val y = ((area.bottom - e.y) / area.height()).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                held = hit(e.x, e.y)
                val p = value.points
                if (held < 0 && p.size < 12 && p.none { abs(it.first - x) < .03f } && (around || x > p.first().first && x < p.last().first)) {
                    val now = if (around) value.sampleAround(1024)[(x * 1023).toInt()] else value.sample(1025)[(x * 1024).toInt()]
                    value = Curve((p + (x to now)).sortedBy { it.first })
                    held = value.points.indexOfFirst { it.first == x }
                }
            }
            MotionEvent.ACTION_MOVE -> if (held >= 0) {
                val p = value.points.toMutableList()
                val a = if (held == 0) 0f else p[held - 1].first + .02f
                val b = if (held == p.size - 1) 1f else p[held + 1].first - .02f
                p[held] = x.coerceIn(a, b) to y
                value = Curve(p)
                onChange(value, false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (held >= 0) { held = -1; onChange(value, true); invalidate() }
        }
        taps.onTouchEvent(e)
        return true
    }
}

/** Scopes of the graded picture. Tap to step through [modes]. */
@SuppressLint("ViewConstructor")
class ScopeView(c: Context, private vararg val modes: String) : Control(c) {
    private var mode = 0
    private val w = 258
    private val h = 128
    private val counts = IntArray(w * h * 3)
    private val pixels = IntArray(w * h)
    private val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val area = RectF()
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private var last: Triple<ByteArray, Int, Int>? = null

    init {
        contentDescription = "Scope: ${modes[0]}"
        if (modes.size > 1) setOnClickListener {
            mode = (mode + 1) % modes.size
            contentDescription = "Scope: ${modes[mode]}"
            last?.let { (p, a, b) -> update(p, a, b) } ?: invalidate()
        }
    }

    /** RGBA bytes of the graded frame. Safe to call from the GL thread. */
    fun update(rgba: ByteArray, iw: Int, ih: Int) {
        synchronized(bmp) {
            last = Triple(rgba, iw, ih)
            counts.fill(0)
            val n = iw * ih
            fun add(x: Int, y: Int, ch: Int, v: Int) { counts[((h - 1 - y.coerceIn(0, h - 1)) * w + x.coerceIn(0, w - 1)) * 3 + ch] += v }
            when (modes[mode]) {
                "Histogram" -> {
                    val bins = Array(3) { IntArray(w) }
                    for (i in 0 until n) for (k in 0..2) bins[k][(rgba[i * 4 + k].toInt() and 255) * (w - 1) / 255]++
                    val top = bins.maxOf { b -> b.copyOfRange(2, w - 2).max() }.coerceAtLeast(1)
                    for (k in 0..2) for (x in 0 until w) for (y in 0 until min(h, bins[k][x] * (h - 4) / top)) add(x, y, k, 5)
                }
                "Vectorscope" -> for (i in 0 until n) {
                    val r = (rgba[i * 4].toInt() and 255) / 255f; val g = (rgba[i * 4 + 1].toInt() and 255) / 255f; val b = (rgba[i * 4 + 2].toInt() and 255) / 255f
                    val y = .2126f * r + .7152f * g + .0722f * b
                    val x = w / 2 + ((b - y) / 1.8556f * h).toInt()
                    val v = h / 2 + ((r - y) / 1.5748f * h).toInt()
                    for (k in 0..2) add(x, v, k, 3)
                }
                else -> for (i in 0 until n) {
                    val x = i % iw
                    if (modes[mode] == "Parade") for (k in 0..2) add(k * (w / 3) + x * (w / 3 - 3) / iw, (rgba[i * 4 + k].toInt() and 255) / 2, k, 5)
                    else {
                        val y = .2126f * (rgba[i * 4].toInt() and 255) + .7152f * (rgba[i * 4 + 1].toInt() and 255) + .0722f * (rgba[i * 4 + 2].toInt() and 255)
                        for (k in 0..2) add(x * w / iw, (y / 2).toInt(), k, 3)
                    }
                }
            }
            for (i in pixels.indices) {
                // Soft knee: faint traces stay visible while dense ones do not burn out.
                fun v(k: Int) = counts[i * 3 + k].let { 255 * it / (it + 12) }
                val r = v(0); val g = v(1); val b = v(2)
                pixels[i] = Color.rgb(r.coerceAtLeast((g + b) / 6), g.coerceAtLeast((r + b) / 6), b.coerceAtLeast((r + g) / 5))
            }
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        }
        postInvalidate()
    }

    fun clear() { synchronized(bmp) { last = null; bmp.eraseColor(Color.TRANSPARENT) }; postInvalidate() }

    override fun onDraw(c: Canvas) {
        val vector = modes[mode] == "Vectorscope"
        area.set(4 * d, 18 * d, width - 4 * d, height - 4 * d)
        fill.color = Color.BLACK
        c.drawRect(area, fill)
        if (vector) { // keep it round
            val s = area.height(); val cx = area.centerX()
            area.set(cx - s * w / h / 2, area.top, cx + s * w / h / 2, area.bottom)
        }
        c.save()
        c.clipRect(4 * d, 18 * d, width - 4 * d, height - 4 * d)
        synchronized(bmp) { c.drawBitmap(bmp, null, area, smooth) }
        line.strokeWidth = d; line.color = Color.argb(110, 130, 130, 140)
        if (vector) {
            val s = area.height()
            c.drawCircle(area.centerX(), area.centerY(), s / 2 - d, line)
            // Skin tone line, 123 degrees.
            c.drawLine(area.centerX(), area.centerY(), area.centerX() - s * .272f, area.centerY() - s * .419f, line)
            for ((n, r, g, b) in TARGETS) {
                val y = .2126f * r + .7152f * g + .0722f * b
                val x = area.centerX() + (b - y) / 1.8556f * .75f * s; val v = area.centerY() - (r - y) / 1.5748f * .75f * s
                c.drawRect(x - 3 * d, v - 3 * d, x + 3 * d, v + 3 * d, line)
                label(c, n, x + 5 * d, v + 4 * d)
            }
        } else if (modes[mode] != "Histogram") for (i in 1..3) c.drawLine(area.left, area.top + area.height() * i / 4, area.right, area.top + area.height() * i / 4, line)
        c.restore()
        label(c, modes[mode] + if (modes.size > 1) "  ▾" else "", 6 * d, 13 * d)
    }

    private data class T(val n: String, val r: Float, val g: Float, val b: Float)
    private companion object {
        val TARGETS = listOf(T("R", 1f, 0f, 0f), T("Y", 1f, 1f, 0f), T("G", 0f, 1f, 0f), T("C", 0f, 1f, 1f), T("B", 0f, 0f, 1f), T("M", 1f, 0f, 1f))
    }
}

fun timecode(us: Long, fps: Double): String {
    val s = us / 1_000_000
    return "%02d:%02d:%02d".format(s / 60, s % 60, ((us % 1_000_000) * fps / 1e6 + .01).toInt())
}

/**
 * The timeline. The playhead stays in the middle and the clips slide under it. The clip under the playhead is the
 * selected one, and its edges can be dragged to trim it.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Track(
    c: Context, private val thumb: (Segment) -> Bitmap?, private val name: (Segment) -> String,
    private val onSeek: (Long) -> Unit,
    /** Which piece, whether its start edge moved, by how much from where the drag began, and whether it is over. */
    private val onTrim: (String, Boolean, Long, Boolean) -> Unit,
) : Control(c) {
    var pieces: List<Segment> = emptyList()
        set(v) { field = v; starts = v.starts(); invalidate() }
    var timeUs = 0L
        set(v) { field = v; contentDescription = "Timeline at ${timecode(v, 25.0)}"; invalidate() }
    private var starts: List<Long> = emptyList()
    private var perSecond = 60 * d
    private var mode = 0 // 1 scroll, 2 trim start, 3 trim end, 4 pinch
    private var downX = 0f
    private var fromUs = 0L
    private var held = ""
    private var moved = false
    private val box = RectF()
    private val clip = Path()
    private val photo = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean { perSecond = (perSecond * g.scaleFactor).coerceIn(4 * d, 600 * d); invalidate(); return true }
    })

    private val total get() = if (pieces.isEmpty()) 0L else starts.last() + pieces.last().lengthUs
    private fun x(us: Long) = width / 2f + (us - timeUs) / 1e6f * perSecond
    private fun us(px: Float) = (px / perSecond * 1e6f).toLong()

    override fun onDraw(c: Canvas) {
        val top = 6 * d; val bottom = height - 6 * d
        val now = pieces.at(timeUs)
        pieces.forEachIndexed { i, s ->
            box.set(x(starts[i]) + d, top, x(starts[i] + s.lengthUs) - d, bottom)
            if (box.right < 0 || box.left > width || box.width() < 1) return@forEachIndexed
            fill.color = Ui.RAISED
            c.drawRoundRect(box, 6 * d, 6 * d, fill)
            thumb(s)?.let { b ->
                c.save()
                clip.reset(); clip.addRoundRect(box, 6 * d, 6 * d, Path.Direction.CW); c.clipPath(clip)
                val w = (bottom - top) * b.width / b.height
                var at = box.left + maxOf(0f, kotlin.math.floor(-box.left / w)) * w
                while (at < minOf(box.right, width.toFloat())) { c.drawBitmap(b, null, RectF(at, top, at + w, bottom), photo); at += w }
                fill.color = Color.argb(if (i == now) 20 else 110, 0, 0, 0)
                c.drawRect(box, fill)
                c.restore()
            }
            if (i == now) {
                line.strokeWidth = 2 * d; line.color = Ui.ACCENT
                c.drawRoundRect(box, 6 * d, 6 * d, line)
                fill.color = Ui.ACCENT
                for (e in floatArrayOf(box.left, box.right - 7 * d)) c.drawRoundRect(e, top, e + 7 * d, bottom, 3 * d, 3 * d, fill)
            }
        }
        line.strokeWidth = 2 * d; line.color = Ui.TEXT
        c.drawLine(width / 2f, 0f, width / 2f, height.toFloat(), line)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (pieces.isEmpty()) return false
        parent.requestDisallowInterceptTouchEvent(true)
        pinch.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; fromUs = timeUs; moved = false
                val i = pieces.at(timeUs)
                val a = x(starts[i]); val b = x(starts[i] + pieces[i].lengthUs)
                held = pieces[i].id
                val reach = minOf(22 * d, maxOf(8 * d, (b - a) / 3))
                mode = if (abs(e.x - a) < reach) 2 else if (abs(e.x - b) < reach) 3 else 1
            }
            MotionEvent.ACTION_POINTER_DOWN -> { if (mode == 2 || mode == 3) onTrim(held, mode == 2, us(e.x - downX), true); mode = 4 }
            MotionEvent.ACTION_MOVE -> if (moved || abs(e.x - downX) > slop) {
                moved = true
                when (mode) {
                    1 -> { timeUs = (fromUs - us(e.x - downX)).coerceIn(0, total); onSeek(timeUs) }
                    2, 3 -> onTrim(held, mode == 2, us(e.x - downX), false)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (moved && (mode == 2 || mode == 3)) onTrim(held, mode == 2, us(e.x - downX), true)
                else if (!moved && mode != 4 && e.actionMasked == MotionEvent.ACTION_UP) {
                    timeUs = (timeUs + us(e.x - width / 2f)).coerceIn(0, total); onSeek(timeUs)
                }
                mode = 0
            }
        }
        return true
    }
}

/** Holds the picture. Two fingers zoom and move it, one finger moves it while it is enlarged, and a double tap zooms in or out. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Viewer(
    c: Context, private val onTap: () -> Unit, private val onDoubleTap: (Float, Float) -> Unit,
    /** Factor, the point it is around, and the movement in pixels. */
    private val onZoom: (Float, Float, Float, Float, Float) -> Unit,
) : FrameLayout(c) {
    private var lastX = 0f; private var lastY = 0f
    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(g: ScaleGestureDetector): Boolean { lastX = g.focusX; lastY = g.focusY; return true }
        override fun onScale(g: ScaleGestureDetector): Boolean {
            onZoom(g.scaleFactor, lastX, lastY, g.focusX - lastX, g.focusY - lastY)
            lastX = g.focusX; lastY = g.focusY
            return true
        }
    }).apply { isQuickScaleEnabled = false }
    private val touch = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { onDoubleTap(e.x, e.y); return true }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            if (b.pointerCount == 1 && !pinch.isInProgress) onZoom(1f, b.x, b.y, -dx, -dy)
            return true
        }
    })

    override fun dispatchTouchEvent(e: MotionEvent): Boolean { pinch.onTouchEvent(e); return super.dispatchTouchEvent(e) }
    override fun onInterceptTouchEvent(e: MotionEvent) = e.pointerCount > 1
    override fun onTouchEvent(e: MotionEvent) = touch.onTouchEvent(e) || true
}

/** Draws a mask's shape over the picture. Drag inside to move it, or drag a dot to resize it. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ShapeView(c: Context, private val onChange: (Layer, Boolean) -> Unit, private val onPick: (Float, Float) -> Unit) : Control(c) {
    var layer: Layer? = null
        set(v) { field = v; invalidate() }
    /** Where the picture is inside this view. */
    var picture = RectF()
        set(v) { field = v; invalidate() }
    var picking = false
        set(v) { field = v; invalidate() }
    private var grab = 0
    private var from = Layer()
    private var downX = 0f; private var downY = 0f

    init { contentDescription = "Mask shape" }

    private fun place(l: Layer, x: Float, y: Float): Pair<Float, Float> { // shape units to view
        val h = picture.height(); val s = sin(l.angle * 2 * PI.toFloat()); val k = cos(l.angle * 2 * PI.toFloat())
        return picture.left + l.cx * picture.width() + (k * x - s * y) * h to picture.top + l.cy * h + (s * x + k * y) * h
    }

    override fun onDraw(c: Canvas) {
        if (picking) {
            label(c, "Tap a color in the picture", width / 2f, 22 * d, Ui.ACCENT, Paint.Align.CENTER)
            return
        }
        val l = layer ?: return
        if (l.shape == Shape.NONE || picture.isEmpty) return
        c.save(); c.clipRect(0, 0, width, height)
        val (x, y) = place(l, 0f, 0f)
        line.color = Ui.ACCENT; line.strokeWidth = 1.5f * d
        c.save(); c.rotate(l.angle * 360, x, y)
        val h = picture.height()
        when (l.shape) {
            Shape.ELLIPSE -> c.drawOval(x - l.rx * h, y - l.ry * h, x + l.rx * h, y + l.ry * h, line)
            Shape.RECT -> c.drawRect(x - l.rx * h, y - l.ry * h, x + l.rx * h, y + l.ry * h, line)
            else -> for (k in -1..1) { line.alpha = if (k == 0) 255 else 120; c.drawLine(x - 2 * h, y + k * l.ry * h, x + 2 * h, y + k * l.ry * h, line) }
        }
        c.restore()
        fill.color = Ui.ACCENT
        c.drawCircle(x, y, 4 * d, fill)
        for ((hx, hy) in handles(l)) { val (a, b) = place(l, hx, hy); fill.color = Ui.TEXT; c.drawCircle(a, b, 7 * d, fill) }
        c.restore()
    }

    private fun handles(l: Layer) = if (l.shape == Shape.GRADIENT) listOf(0f to l.ry) else listOf(l.rx to 0f, 0f to l.ry)

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (picking) {
            if (e.actionMasked == MotionEvent.ACTION_UP && picture.contains(e.x, e.y)) onPick((e.x - picture.left) / picture.width(), (e.y - picture.top) / picture.height())
            return true
        }
        val l = layer ?: return false
        if (l.shape == Shape.NONE || picture.isEmpty) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; from = l
                val hs = handles(l)
                val i = hs.indices.minByOrNull { k -> place(l, hs[k].first, hs[k].second).let { hypot(it.first - e.x, it.second - e.y) } }!!
                val near = place(l, hs[i].first, hs[i].second).let { hypot(it.first - e.x, it.second - e.y) } < 26 * d
                grab = if (!near) 1 else if (hs[i].first != 0f) 2 else 3
            }
            // A second finger arrived to zoom: take back what the first one moved.
            MotionEvent.ACTION_CANCEL -> { layer = from; onChange(from, true) }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val h = picture.height()
                val dx = (e.x - downX) / h; val dy = (e.y - downY) / h
                val s = sin(from.angle * 2 * PI.toFloat()); val k = cos(from.angle * 2 * PI.toFloat())
                val n = when (grab) {
                    1 -> from.copy(cx = (from.cx + dx * h / picture.width()).coerceIn(-.2f, 1.2f), cy = (from.cy + dy).coerceIn(-.2f, 1.2f))
                    2 -> from.copy(rx = (from.rx + k * dx + s * dy).coerceIn(.02f, 2f))
                    else -> from.copy(ry = (from.ry - s * dx + k * dy).coerceIn(.02f, 2f))
                }
                layer = n
                onChange(n, e.actionMasked != MotionEvent.ACTION_MOVE)
            }
        }
        return true
    }
}
