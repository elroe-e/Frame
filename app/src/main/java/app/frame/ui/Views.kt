package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import android.view.GestureDetector
import android.view.MotionEvent
import android.graphics.LinearGradient
import android.graphics.Shader
import android.view.ScaleGestureDetector
import app.frame.color.Hdr
import app.frame.color.Layer
import app.frame.color.Master
import app.frame.color.Shape
import app.frame.color.sampleAround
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
import app.frame.gl.Meter
import app.frame.gl.Meters
import app.frame.gl.Shaders
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

object Ui {
    val BG = Color.parseColor("#101012")
    val PANEL = Color.parseColor("#1A1A1E")
    val RAISED = Color.parseColor("#26262B")
    /** Behind what is chosen or on: the accent, very dark. */
    val CHOSEN = Color.parseColor("#3A2E1D")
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

/** Colour wheel with a master slider under it. Drags are relative, so a touch never makes the picture jump. Touches beside the wheel are left to the page. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class WheelView(c: Context, name: String, private val onChange: (Wheel, Boolean) -> Unit) : Control(c) {
    var name = name
        set(v) { field = v; invalidate() }
    /** How the master is written. */
    var show: (Float) -> String = { "%+.2f".format(it) }
    var value = Wheel()
        set(v) { field = v; contentDescription = "$name wheel, master ${"%.2f".format(v.master)}"; invalidate() }
    private var cx = 0f; private var cy = 0f; private var r = 0f; private var barY = 0f
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5 * d }
    private var onBar = false; private var dragging = false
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
        val top = 20 * d; val bottom = (if (h < SMALL * d) 4 else 30) * d
        ring.strokeWidth = (if (h < SMALL * d) 3 else 5) * d
        r = (min(w - 24 * d, h - top - bottom) / 2 - 3 * d).coerceAtLeast(1f)
        cx = w / 2f; cy = top + (h - top - bottom) / 2; barY = h - 14 * d
        // Android sweeps clockwise from 3 o'clock; hue rises anticlockwise with red at 100 degrees.
        ring.shader = SweepGradient(cx, cy, IntArray(13) { Color.HSVToColor(floatArrayOf(((-it * 30f - 100f) % 360 + 360) % 360, .75f, .9f)) }, null)
    }

    override fun onDraw(c: Canvas) {
        label(c, name, 10 * d, 14 * d, Ui.TEXT)
        if (!near(value.master, 0f)) label(c, show(value.master), width - 10 * d, 14 * d, Ui.ACCENT, Paint.Align.RIGHT)
        c.drawCircle(cx, cy, r, ring)
        line.color = Ui.LINE
        c.drawLine(cx - r * .85f, cy, cx + r * .85f, cy, line); c.drawLine(cx, cy - r * .85f, cx, cy + r * .85f, line)
        val k = r - 8 * d
        fill.color = if (near(value.x, 0f) && near(value.y, 0f)) Ui.DIM else Ui.TEXT
        // The bars can go further than the wheel shows.
        val o = hypot(value.x, value.y).coerceAtLeast(1f); val px = cx + value.x / o * k; val py = cy - value.y / o * k
        c.drawCircle(px, py, 6 * d, fill)
        fill.color = Ui.BG
        c.drawCircle(px, py, 3 * d, fill)
        if (height < SMALL * d) return // one that waits to be tapped only says where it stands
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
                // Around the wheel the page can be scrolled.
                onBar = e.y > barY - 14 * d; val onWheel = !onBar && hypot(e.x - cx, e.y - cy) < r + 8 * d
                if (!onBar && !onWheel) return false
                if (onWheel) parent.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downY = e.y; from = value; dragging = false
            }
            MotionEvent.ACTION_MOVE -> if (dragging || (if (onBar) abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY) else hypot(e.x - downX, e.y - downY) > slop / 2)) {
                if (!dragging) { dragging = true; parent.requestDisallowInterceptTouchEvent(true) }
                value = if (onBar) from.copy(master = (from.master + (e.x - downX) / width).coerceIn(-1f, 1f)) else {
                    val x = from.x + (e.x - downX) / r * .5f
                    val y = from.y - (e.y - downY) / r * .5f
                    val l = (hypot(x, y) / hypot(from.x, from.y).coerceAtLeast(1f)).coerceAtLeast(1f)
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

private const val SMALL = 120

/** Four wheels side by side where there is width for it. On a phone one of them is large enough for a finger, and the others wait beside it until they are tapped. */
class WheelGrid(c: Context) : ViewGroup(c) {
    private var large = 1
    private var phone = false
    private val gap = (6 * c.resources.displayMetrics.density).toInt()
    private var down = -1

    override fun onMeasure(w: Int, h: Int) {
        val ww = MeasureSpec.getSize(w); val hh = MeasureSpec.getSize(h)
        setMeasuredDimension(ww, hh)
        phone = ww < 480 * resources.displayMetrics.density
        fun exactly(v: Int) = MeasureSpec.makeMeasureSpec(v.coerceAtLeast(0), MeasureSpec.EXACTLY)
        for (i in 0 until childCount) if (!phone) getChildAt(i).measure(exactly(ww / 4), exactly(hh)) else if (i == large) getChildAt(i).measure(exactly(ww * 7 / 10), exactly(hh)) else getChildAt(i).measure(exactly(ww * 3 / 10 - gap), exactly((hh - gap * 2) / 3))
    }

    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = 0
        for (i in 0 until childCount) getChildAt(i).let { v ->
            if (!phone) v.layout(i * v.measuredWidth, 0, (i + 1) * v.measuredWidth, v.measuredHeight)
            else if (i == large) v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            else { v.layout(width - v.measuredWidth - gap / 2, y, width - gap / 2, y + v.measuredHeight); y += v.measuredHeight + gap }
        }
    }

    private fun small(e: MotionEvent) = if (!phone) -1 else (0 until childCount).firstOrNull { i -> i != large && getChildAt(i).let { e.x >= it.left && e.x < it.right && e.y >= it.top && e.y < it.bottom } } ?: -1
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN) down = small(e); return down >= 0 }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP && down >= 0 && small(e) == down) { large = down; requestLayout(); performClick() }
        return down >= 0
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}

/** A labelled slider. Double-tap puts it back to its starting value. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Slider(
    c: Context, private val name: String, private val lo: Float, private val hi: Float, rest: Float,
    private val show: (Float) -> String, private val onChange: (Float, Boolean) -> Unit,
) : Control(c) {
    var rest = rest
        set(v) { if (field != v) { field = v; invalidate() } }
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
    /** From one end to the other, where the middle line means no change. */
    var level = false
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
        if (level) c.drawLine(px(0f), py(.5f), px(1f), py(.5f), line)
        else if (around) {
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

/** A scope of the finished picture, drawn from what [Meters] counted. A tap asks which one to show. */
@SuppressLint("ViewConstructor")
class ScopeView(c: Context, private val onChoose: (View) -> Unit) : Control(c) {
    var meter = Meter.PARADE
        set(v) { if (field != v) { field = v; contentDescription = "Scope: ${v.label}"; clear() } }
    /** The kind of video that is measured. */
    private var master = Master.SDR
    private val bmp = Bitmap.createBitmap(Meters.W, Meters.H, Bitmap.Config.ARGB_8888)
    private val pixels by lazy { IntArray(Meters.W * Meters.H) }
    private val area = RectF()
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val path = Path()

    init { contentDescription = "Scope: ${meter.label}"; setOnClickListener { onChoose(this) } }

    /** What [Meters.fetch] hands over. Safe to call from the drawing thread. */
    fun update(m: Meter, kind: Master, found: ByteBuffer) {
        if (m != meter) return // chosen a moment ago
        synchronized(bmp) {
            master = kind
            if (m != Meter.HISTOGRAM) bmp.copyPixelsFromBuffer(found) else {
                val n = IntArray(Meters.W * 3).also { found.asIntBuffer().get(it) }
                val top = (0..2).maxOf { k -> (2 until Meters.W - 2).maxOf { n[k * Meters.W + it] } }.coerceAtLeast(1)
                val high = IntArray(n.size) { min(Meters.H.toLong(), n[it].toLong() * (Meters.H - 8) / top).toInt() }
                for (y in 0 until Meters.H) for (x in 0 until Meters.W) { val h = Meters.H - y
                    fun v(k: Int) = if (high[k * Meters.W + x] >= h) 200 else 24
                    pixels[y * Meters.W + x] = if (high[x] < h && high[Meters.W + x] < h && high[2 * Meters.W + x] < h) Color.BLACK else Color.rgb(v(0), v(1), v(2)) }
                bmp.setPixels(pixels, 0, Meters.W, 0, 0, Meters.W, Meters.H)
            }
        }
        postInvalidate()
    }

    fun clear() { synchronized(bmp) { bmp.eraseColor(Color.TRANSPARENT) }; postInvalidate() }

    /** Places along the signal worth a line, from 0 to 1. */
    private fun marks(): List<Pair<Float, String>> = when (master) {
        Master.SDR -> listOf(.25f to "25", .5f to "50", .75f to "75", 1f to "100%")
        Master.HDR10 -> listOf(1, 10, 100, 203, 1000, 4000, 10000).map { Hdr.pq(it.toDouble()).toFloat() to if (it == 10000) "10000 nits" else "$it" }
        Master.HLG -> listOf(26, 203, 600, 1000).map { Hdr.hlg(it.toDouble()).toFloat() to if (it == 1000) "1000 nits" else "$it" }
    }

    override fun onDraw(c: Canvas) {
        area.set(4 * d, 18 * d, width - 4 * d, height - 4 * d)
        fill.color = Color.BLACK
        c.drawRect(area, fill)
        c.save()
        c.clipRect(area)
        if (meter.round) { val s = min(area.height(), area.width()); val x = area.centerX(); val y = area.centerY(); area.set(x - s * Meters.W / Meters.H / 2, y - s / 2, x + s * Meters.W / Meters.H / 2, y + s / 2) }
        synchronized(bmp) { c.drawBitmap(bmp, null, area, smooth) }
        line.strokeWidth = d; line.color = Color.argb(110, 130, 130, 140)
        val small = text.textSize; text.textSize = 9 * d
        when (meter) {
            Meter.VECTOR -> {
                val s = area.height(); val (kr, kg, kb) = if (master.hdr) floatArrayOf(.2627f, .678f, .0593f) else floatArrayOf(.2126f, .7152f, .0722f)
                fun at(r: Float, g: Float, b: Float): Pair<Float, Float> { val y = kr * r + kg * g + kb * b; return area.centerX() + (b - y) / (2 - 2 * kb) * s to area.centerY() - (r - y) / (2 - 2 * kr) * s }
                c.drawCircle(area.centerX(), area.centerY(), s / 2 - d, line)
                // Skin tone line, 123 degrees.
                c.drawLine(area.centerX(), area.centerY(), area.centerX() - s * .272f, area.centerY() - s * .419f, line)
                for ((n, r, g, b) in TARGETS) { val (x, v) = at(r * .75f, g * .75f, b * .75f); c.drawRect(x - 3 * d, v - 3 * d, x + 3 * d, v + 3 * d, line); label(c, n, x + 5 * d, v + 4 * d) }
            }
            Meter.CIE -> {
                val k = area.height() / Shaders.CIE.toFloat(); val zero = area.centerX() - area.height() / 2
                fun trace(l: List<Float>) { path.reset(); for (i in l.indices step 2) { val x = zero + l[i] * k; val y = area.bottom - l[i + 1] * k; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }; path.close(); c.drawPath(path, line) }
                trace(LOCUS)
                for ((i, t) in GAMUTS.withIndex()) { line.color = if (i == (if (master.hdr) 2 else 0)) Ui.ACCENT else Color.argb(170, 150, 150, 160); trace(t.second); label(c, t.first, zero + t.second[2] * k + 3 * d, area.bottom - t.second[3] * k + 3 * d) }
                c.drawCircle(zero + .3127f * k, area.bottom - .329f * k, 2.5f * d, line)
            }
            else -> {
                val across = meter == Meter.HISTOGRAM; val room = (if (across) area.width() else area.height()) > 150 * d; var last = 9f
                for ((v, n) in marks().asReversed()) {
                    val x = area.left + v * area.width(); val y = area.bottom - v * area.height()
                    if (across) c.drawLine(x, area.top, x, area.bottom, line) else c.drawLine(area.left, y, area.right, y, line)
                    // Names only where they do not run into each other.
                    if (last - v < (if (across) .1f else if (room) .06f else .13f)) continue
                    last = v
                    if (across) label(c, n, min(x + 2 * d, area.right - 2 * d - if (v > .98f) text.measureText(n) else 0f), area.top + 9 * d) else label(c, n, area.right - 2 * d, if (v > .97f) y + 9 * d else y - 2 * d, align = Paint.Align.RIGHT)
                }
            }
        }
        c.restore()
        text.textSize = small
        label(c, meter.label + "  ▾", 6 * d, 13 * d)
    }

    private data class T(val n: String, val r: Float, val g: Float, val b: Float)
    private companion object {
        val TARGETS = listOf(T("R", 1f, 0f, 0f), T("Y", 1f, 1f, 0f), T("G", 0f, 1f, 0f), T("C", 0f, 1f, 1f), T("B", 0f, 0f, 1f), T("M", 1f, 0f, 1f))
        /** Corners of what each kind of screen can show, as x and y of CIE 1931. The second is green. */
        val GAMUTS = listOf("709" to listOf(.64f, .33f, .3f, .6f, .15f, .06f), "P3" to listOf(.68f, .32f, .265f, .69f, .15f, .06f), "2020" to listOf(.708f, .292f, .17f, .797f, .131f, .046f))
        /** Every color there is lies within the pure ones, here from violet to red. */
        val LOCUS = listOf(.1741f, .005f, .1644f, .0109f, .144f, .0297f, .1241f, .0578f, .1096f, .0868f, .0913f, .1327f, .0687f, .2007f, .0454f, .295f, .0235f, .4127f, .0082f, .5384f, .0039f, .6548f, .0139f, .7502f, .0389f, .812f, .0743f, .8338f, .1142f, .8262f,
            .1547f, .8059f, .2296f, .7543f, .3016f, .6923f, .3731f, .6245f, .4441f, .5547f, .5125f, .4866f, .5752f, .4242f, .627f, .3725f, .6658f, .334f, .6915f, .3083f, .719f, .2809f, .7347f, .2653f)
    }
}

fun timecode(us: Long, fps: Double): String {
    val s = us / 1_000_000
    return "%02d:%02d:%02d".format(s / 60, s % 60, ((us % 1_000_000) * fps / 1e6 + .01).toInt())
}

/** Holds the picture. Two fingers zoom and move it, one finger moves it while it is enlarged, and a double tap zooms in or out. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Viewer(
    c: Context, private val onTap: (Float, Float) -> Unit, private val onDoubleTap: (Float, Float) -> Unit,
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
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap(e.x, e.y); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { onDoubleTap(e.x, e.y); return true }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            if (onPlace == null && b.pointerCount == 1 && !pinch.isInProgress) onZoom(1f, b.x, b.y, -dx, -dy)
            return true
        }
    })

    /**
     * Set while fingers move the picture itself. Gets how many times as large it became, the way it went in pixels, how far it
     * turned in degrees, all since the first finger came down, and whether the fingers are gone.
     */
    var onPlace: ((Float, Float, Float, Float, Boolean) -> Unit)? = null
    /** What the fingers did before one was added or taken away. */
    private var size = 1f; private var goneX = 0f; private var goneY = 0f; private var turn = 0f
    private var start: FloatArray? = null
    private var going = false
    /** The middle of the fingers, and between the first two their distance and direction. */
    private fun fingers(e: MotionEvent, without: Int = -1): FloatArray {
        val l = (0 until e.pointerCount).filter { it != without }; val x = l.map { e.getX(it) }; val y = l.map { e.getY(it) }
        return floatArrayOf(x.average().toFloat(), y.average().toFloat(), if (l.size > 1) kotlin.math.hypot(x[1] - x[0], y[1] - y[0]).coerceAtLeast(1f) else 0f, if (l.size > 1) Math.toDegrees(kotlin.math.atan2((y[1] - y[0]).toDouble(), (x[1] - x[0]).toDouble())).toFloat() else 0f)
    }
    private fun place(e: MotionEvent, f: (Float, Float, Float, Float, Boolean) -> Unit) {
        val s = start
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { size = 1f; goneX = 0f; goneY = 0f; turn = 0f; going = false; start = fingers(e) }
            MotionEvent.ACTION_POINTER_DOWN -> start = fingers(e)
            MotionEvent.ACTION_POINTER_UP -> start = fingers(e, e.actionIndex)
            MotionEvent.ACTION_MOVE -> if (s != null) {
                val n = fingers(e); val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                if (!going && e.pointerCount == 1 && kotlin.math.hypot(n[0] - s[0], n[1] - s[1]) < slop) return
                going = true
                goneX += n[0] - s[0]; goneY += n[1] - s[1]
                if (s[2] > 0 && n[2] > 0) { size *= n[2] / s[2]; turn += ((n[3] - s[3] + 540) % 360) - 180 }
                start = n
                f(size, goneX, goneY, turn, false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (going) f(size, goneX, goneY, turn, true); going = false; start = null }
        }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean { val f = onPlace; if (f != null) place(e, f) else pinch.onTouchEvent(e); return super.dispatchTouchEvent(e) }
    override fun onInterceptTouchEvent(e: MotionEvent) = e.pointerCount > 1
    override fun onTouchEvent(e: MotionEvent) = touch.onTouchEvent(e) || true
}

/** Draws a mask's shape over the picture. Drag inside to move it, or drag a dot to resize it. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ShapeView(c: Context, private val onChange: (Layer, Boolean) -> Unit, /** A change to the number of corners. */ private val onCorners: ((Layer) -> Layer) -> Unit, private val onPick: (Float, Float) -> Unit) : Control(c) {
    var layer: Layer? = null
        set(v) { field = v; invalidate() }
    /** Where the picture is inside this view. */
    var picture = RectF()
        set(v) { field = v; invalidate() }
    /** Where the camera's picture is on the screen when it is steadied, and where the window is that goes along with something. */
    private var still = Matrix(); private var along = Matrix()
    private var scale = 1f
    fun place(picture: Matrix, window: Matrix) { if (picture == still && window == along) return; still = picture; along = window; scale = along.mapRadius(1f).coerceIn(.05f, 20f); invalidate() }
    /** From the screen back to where the window was put, as it was when the finger came down. */
    private val back = Matrix()
    private fun map(m: Matrix, e: MotionEvent) = floatArrayOf(e.x, e.y).also { m.mapPoints(it) }.let { it[0] to it[1] }
    private fun inverse(m: Matrix) = Matrix().also { m.invert(it) }
    /** A length on the screen in the window's own size. */
    private val s1 get() = d / scale
    var picking = false
        set(v) { field = v; invalidate() }
    /** The taps that mark a subject in this frame, and what a new one does. It gets the place and how near a dot a finger still touches it, all in shares of the picture. */
    var dots: List<app.frame.ai.Tap> = emptyList()
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Places where the model is not sure. */
    var asked: List<app.frame.ai.Tap> = emptyList()
        set(v) { if (field != v) { field = v; invalidate() } }
    private val sign = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 14 * d; typeface = android.graphics.Typeface.DEFAULT_BOLD; color = 0xffffffff.toInt() }
    var onDot: (Float, Float, Pair<Float, Float>) -> Unit = { _, _, _ -> }
    /** What to tap while [picking]. */
    var asks = ""
    /** The next drag draws a loop around a spot, which [onLoop] gets as places in shares of the picture: 1 to add it to a subject's mask, -1 to cut it out, or 0. */
    var drawing = 0
        set(v) { if (field != v) { field = v; way.clear(); invalidate() } }
    /** The size of the brush in heights of the picture while [drawing] is 2, which paints. */
    var brush = 0f
        set(v) { field = v; if (drawing == 2) invalidate() }
    var onLoop: (List<Pair<Float, Float>>) -> Unit = {}
    private val way = ArrayList<Pair<Float, Float>>()
    private var grab = 0
    /** The corner touched last, whose handles are shown. */
    var corner = -1
        private set
    private val path = Path()
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val l = layer?.takeIf { it.shape.free } ?: return false
            val i = near(l, map(back, e).first, map(back, e).second)
            grab = 0; corner = -1
            val (ex, ey) = map(back, e)
            if (i >= 0) onCorners { it.cut(i) } else {
                // Between the two corners whose line is closest.
                val o = l.outline().map { place(l, it.first * l.rx, it.second * l.ry) }; val each = o.size / l.corners.size
                val k = o.indices.minBy { k -> val a = o[k]; val b = o[(k + 1) % o.size]; val vx = b.first - a.first; val vy = b.second - a.second; val t = (((ex - a.first) * vx + (ey - a.second) * vy) / (vx * vx + vy * vy).coerceAtLeast(1f)).coerceIn(0f, 1f); hypot(a.first + t * vx - ex, a.second + t * vy - ey) }
                onCorners { it.split(k / each) }
            }
            return true
        }
    })

    private fun spot(l: Layer, i: Int, hand: Int = 0): Pair<Float, Float> = l.corners[i].let { place(l, (it.x + hand * it.hx) * l.rx, (it.y + hand * it.hy) * l.ry) }
    private fun near(l: Layer, x: Float, y: Float): Int = l.corners.indices.minByOrNull { spot(l, it).let { p -> hypot(p.first - x, p.second - y) } }?.takeIf { spot(l, it).let { p -> hypot(p.first - x, p.second - y) } < reach(l) } ?: -1
    /** How near a corner has to be touched. A small spot stays easy to move as a whole. */
    private fun reach(l: Layer) = if (l.spot == 0) 22 * s1 else (minOf(l.rx, l.ry) * picture.height() * .5f).coerceIn(8 * s1, 22 * s1)
    private var from = Layer()
    private var downX = 0f; private var downY = 0f

    init { contentDescription = "Mask shape" }

    private fun place(l: Layer, x: Float, y: Float): Pair<Float, Float> { // shape units to view
        val h = picture.height(); val s = sin(l.angle * 2 * PI.toFloat()); val k = cos(l.angle * 2 * PI.toFloat())
        return picture.left + l.cx * picture.width() + (k * x - s * y) * h to picture.top + l.cy * h + (s * x + k * y) * h
    }

    override fun onDraw(c: Canvas) {
        if (picking) {
            label(c, asks, width / 2f, 22 * d, Ui.ACCENT, Paint.Align.CENTER)
            return
        }
        if (drawing != 0) {
            c.save(); c.concat(still); path.reset()
            way.forEachIndexed { i, (x, y) -> val a = picture.left + x * picture.width(); val b = picture.top + y * picture.height(); if (i == 0) path.moveTo(a, b) else path.lineTo(a, b) }
            if (drawing == 2) { line.color = 0x90FFFFFF.toInt(); line.strokeWidth = brush * picture.height() * 2; line.strokeCap = Paint.Cap.ROUND; line.strokeJoin = Paint.Join.ROUND; c.drawPath(path, line); line.strokeCap = Paint.Cap.BUTT; line.strokeJoin = Paint.Join.MITER; c.restore(); if (way.isEmpty()) { line.strokeWidth = 1.5f * d; line.color = Ui.ACCENT; c.drawCircle(width - 30 * d, 30 * d, minOf(brush * picture.height() * scale, 26 * d), line); label(c, "Draw in the picture", width / 2f, 22 * d, Ui.ACCENT, Paint.Align.CENTER) }; return }
            line.color = Ui.ACCENT; line.strokeWidth = 2 * d; c.drawPath(path, line); c.restore()
            label(c, if (drawing > 0) "Circle what is missing" else "Circle what should not be in the mask", width / 2f, 22 * d, Ui.ACCENT, Paint.Align.CENTER)
            return
        }
        val l = layer ?: return
        if (l.shape == Shape.NONE || picture.isEmpty) return
        c.save(); c.clipRect(0, 0, width, height)
        c.concat(if (l.shape == Shape.SUBJECT) still else along)
        val d = if (l.shape == Shape.SUBJECT) d else s1
        if (l.shape == Shape.SUBJECT) {
            for (t in asked) {
                val x = picture.left + t.x * picture.width(); val y = picture.top + t.y * picture.height()
                fill.color = 0xb0000000.toInt(); c.drawCircle(x, y, 10.5f * d, fill); c.drawText("?", x, y + 5 * d, sign)
            }
            for (t in dots) {
                val x = picture.left + t.x * picture.width(); val y = picture.top + t.y * picture.height()
                fill.color = 0xff000000.toInt(); c.drawCircle(x, y, 10.5f * d, fill)
                fill.color = if (t.on) Ui.ACCENT else 0xfff4f4f4.toInt(); c.drawCircle(x, y, 9 * d, fill)
                // A plus or a minus, so that the two can be told apart without their colors.
                fill.color = 0xff000000.toInt(); c.drawRect(x - 5 * d, y - d, x + 5 * d, y + d, fill); if (t.on) c.drawRect(x - d, y - 5 * d, x + d, y + 5 * d, fill)
            }
            c.restore()
            return
        }
        val (x, y) = place(l, 0f, 0f)
        line.color = Ui.ACCENT; line.strokeWidth = 1.5f * d
        if (l.shape.free) {
            path.reset(); l.outline().forEachIndexed { i, (u, v) -> val (a, b) = place(l, u * l.rx, v * l.ry); if (i == 0) path.moveTo(a, b) else path.lineTo(a, b) }; path.close(); c.drawPath(path, line)
            if (l.shape == Shape.CURVE && corner in l.corners.indices) for (hand in listOf(-1, 1)) { val (a, b) = spot(l, corner); val (u, v) = spot(l, corner, hand); c.drawLine(a, b, u, v, line); fill.color = Ui.ACCENT; c.drawCircle(u, v, 6 * d, fill) }
            for (i in l.corners.indices) { val (a, b) = spot(l, i); fill.color = if (i == corner) Ui.ACCENT else Ui.TEXT; c.drawCircle(a, b, (if (l.spot == 0) 6 else 3) * d, fill) }
            c.restore()
            return
        }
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
            val (x, y) = map(inverse(still), e)
            if (e.actionMasked == MotionEvent.ACTION_UP && picture.contains(x, y)) onPick((x - picture.left) / picture.width(), (y - picture.top) / picture.height())
            return true
        }
        if (drawing != 0 && !picture.isEmpty) {
            if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_CANCEL) way.clear()
            if (e.actionMasked != MotionEvent.ACTION_CANCEL) {
                val back = inverse(still)
                fun add(x: Float, y: Float) { val p = floatArrayOf(x, y).also { back.mapPoints(it) }; way += ((p[0] - picture.left) / picture.width()).coerceIn(0f, 1f) to ((p[1] - picture.top) / picture.height()).coerceIn(0f, 1f) }
                for (i in 0 until e.historySize) add(e.getHistoricalX(i), e.getHistoricalY(i)); add(e.x, e.y)
            }
            invalidate()
            if (e.actionMasked == MotionEvent.ACTION_UP) onLoop(way.toList().also { way.clear() })
            return true
        }
        val l = layer ?: return false
        if (l.shape == Shape.NONE || picture.isEmpty) return false
        if (l.shape == Shape.SUBJECT) {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }
            if (e.actionMasked == MotionEvent.ACTION_UP && hypot(e.x - downX, e.y - downY) < 14 * d) { val (x, y) = map(inverse(still), e); if (picture.contains(x, y)) onDot((x - picture.left) / picture.width(), (y - picture.top) / picture.height(), 18 * d / picture.width() to 18 * d / picture.height()) }
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) back.set(inverse(along))
        val (ex, ey) = map(back, e); val d = s1
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ex; downY = ey; from = l
                if (l.shape.free) {
                    // Handles lie on top of corners, and only one corner shows them.
                    val hand = if (l.shape == Shape.CURVE && corner in l.corners.indices) listOf(1, -1).firstOrNull { h -> spot(l, corner, h).let { p -> hypot(p.first - ex, p.second - ey) } < 20 * d } else null
                    if (hand != null) grab = 10 * hand else { val i = near(l, ex, ey); grab = if (i >= 0) 5 else 1; corner = i }
                    invalidate(); taps.onTouchEvent(e); return true
                }
                val hs = handles(l)
                val i = hs.indices.minByOrNull { k -> place(l, hs[k].first, hs[k].second).let { hypot(it.first - ex, it.second - ey) } }!!
                val near = place(l, hs[i].first, hs[i].second).let { hypot(it.first - ex, it.second - ey) } < 26 * d
                grab = if (!near) 1 else if (hs[i].first != 0f) 2 else 3
            }
            // A second finger arrived to zoom: take back what the first one moved.
            MotionEvent.ACTION_CANCEL -> { layer = from; onChange(from, true) }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (l.shape.free) { taps.onTouchEvent(e); if (grab == 0) return true }
                val h = picture.height()
                val dx = (ex - downX) / h; val dy = (ey - downY) / h
                val s = sin(from.angle * 2 * PI.toFloat()); val k = cos(from.angle * 2 * PI.toFloat())
                val n = when (grab) {
                    1 -> from.copy(cx = (from.cx + dx * h / picture.width()).coerceIn(-.2f, 1.2f), cy = (from.cy + dy).coerceIn(-.2f, 1.2f))
                    5, 10, -10 -> { val u = (k * dx + s * dy) / from.rx; val v = (-s * dx + k * dy) / from.ry; val side = grab / 10
                        from.copy(corners = from.corners.mapIndexed { i, q -> if (i != corner) q else if (side == 0) q.copy(x = q.x + u, y = q.y + v) else q.copy(hx = q.hx + side * u, hy = q.hy + side * v) }) }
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
