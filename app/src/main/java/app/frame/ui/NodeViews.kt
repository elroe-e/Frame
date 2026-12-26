package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.MotionEvent
import app.frame.color.Ease
import app.frame.color.Look
import app.frame.color.Management
import app.frame.color.Master
import app.frame.color.Node
import app.frame.color.Output
import app.frame.color.Tool
import app.frame.color.places
import kotlin.math.hypot

/** What a node is called: its label, or what it does. */
fun Node.title() = label.ifEmpty { when (tool) { Tool.SPACE -> to.label; Tool.GRADE -> if (outside != null) "Outside" else ""; Tool.EFFECT -> use?.type?.let { app.frame.color.Effects[it]?.label ?: it.removePrefix(app.frame.color.Effects.OWN) } ?: tool.label; else -> tool.label } }
/** Mixers have no number. */
fun List<Node>.number(id: String) = filter { !it.mixer }.indexOfFirst { it.id == id } + 1

/** What an output is called. */
/** In a few words, the kind of video that a timeline makes. */
fun Management.made() = if (master == Master.HDR10) "HDR10, up to $peak nits" else if (master == Master.HLG) "HLG" else "normal video"
fun Output.title() = when (look) { Look.SCREEN -> "Rec.709"; Look.REC709 -> "Rec.709, before 0.9.5"; Look.FILMIC -> "Rec.709, before 0.5.2"; Look.LOG -> "No conversion"; Look.LUT -> lut }

/** The graph of a grade. The picture runs from left to right. Tap a node to choose it, tap it twice to switch it on or off, and hold it for more. The color space transform at the end switches with one tap. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class GraphView(c: Context, private val onChoose: (String) -> Unit, private val onSwitch: (String) -> Unit, private val onOutput: () -> Unit, private val onHold: (String) -> Unit) : Control(c) {
    var nodes: List<Node> = emptyList()
        set(v) { if (field == v) return; field = v; at = v.places(); requestLayout(); invalidate(); describe() }
    /** Whether Frame's own output converts the picture after the last node. */
    var output = true
        set(v) { if (field == v) return; field = v; invalidate(); describe() }
    var chosen = ""
        set(v) { field = v; invalidate(); describe() }
    private var at: Map<String, Pair<Int, Int>> = emptyMap()
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val box = RectF()
    private val dashes = DashPathEffect(floatArrayOf(4 * d, 4 * d), 0f)
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { val n = hit(e); if (n != null) onChoose(n.id) else if (end().apply { inset(-6 * d, -5 * d) }.contains(e.x, e.y)) onOutput(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { hit(e)?.takeIf { !it.mixer }?.let { onSwitch(it.id) }; return true }
        override fun onLongPress(e: MotionEvent) { hit(e)?.let { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onHold(it.id) } }
    })

    private fun describe() { contentDescription = "Node graph, ${nodes.count { !it.mixer }} nodes, node ${nodes.number(chosen)} chosen, transform ${if (output) "on" else "off"}" }
    override fun onMeasure(w: Int, h: Int) {
        val wide = (EDGE * 2 + ((at.values.maxOfOrNull { it.first } ?: 0) + 1) * STEP + OUT) * d; val high = (((at.values.maxOfOrNull { it.second } ?: 0) + 1) * ROW + 12) * d
        setMeasuredDimension(maxOf(wide.toInt(), MeasureSpec.getSize(w)), high.toInt())
    }

    /** Where a node is drawn. */
    fun place(id: String): RectF? = at[id]?.let { (c, r) -> val n = nodes.first { it.id == id }
        val x = (EDGE + c * STEP) * d; val y = (6 + r * ROW) * d
        if (n.mixer) RectF(x + 18 * d, y + 8 * d, x + 46 * d, y + 36 * d) else RectF(x, y, x + 64 * d, y + 44 * d) }
    /** Where the output is drawn, behind the last node. */
    fun end(): RectF { val b = nodes.lastOrNull()?.let { place(it.id) } ?: RectF(0f, 6 * d, EDGE * d, 50 * d); return RectF(b.right + 24 * d, b.centerY() - 22 * d, b.right + (24 + OUT) * d, b.centerY() + 22 * d) }
    private fun hit(e: MotionEvent) = nodes.firstOrNull { n -> place(n.id)!!.apply { inset(-8 * d, -5 * d) }.contains(e.x, e.y) }

    private fun wire(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float) {
        path.reset(); path.moveTo(x0, y0)
        val k = minOf(14 * d, (x1 - x0) / 2)
        // Along the row of the branch, and up or down only beside the node where rows meet.
        if (y1 > y0) { path.cubicTo(x0 + k, y0, x0, y1, x0 + k, y1); path.lineTo(x1, y1) } else { path.lineTo(x1 - k, y0); path.cubicTo(x1, y0, x1 - k, y1, x1, y1) }
        c.drawPath(path, line)
    }

    override fun onDraw(c: Canvas) {
        line.strokeWidth = 1.5f * d; line.color = Ui.DIM
        val middle = 28 * d
        for (n in nodes) {
            val to = place(n.id)!!
            for (i in n.inputs) { val from = place(i); wire(c, from?.right ?: (10 * d), from?.centerY() ?: middle, to.left, to.centerY()) }
            n.needs.forEach { o -> place(o)?.let { from ->
                line.pathEffect = dashes; line.color = Ui.ACCENT
                path.reset(); path.moveTo(from.centerX(), from.bottom); path.cubicTo(from.centerX(), from.bottom + 8 * d, to.centerX(), to.bottom + 8 * d, to.centerX(), to.bottom); c.drawPath(path, line)
                line.pathEffect = null; line.color = Ui.DIM } }
        }
        fill.color = Ui.DIM; c.drawCircle(8 * d, middle, 4 * d, fill)
        nodes.lastOrNull()?.let { place(it.id)!!.let { b -> c.drawLine(b.right, b.centerY(), b.right + 24 * d, b.centerY(), line) } }
        end().let { b ->
            fill.color = if (output) 0xFF23364A.toInt() else Ui.RAISED; c.drawRoundRect(b, 6 * d, 6 * d, fill); line.color = Ui.LINE; line.strokeWidth = d; c.drawRoundRect(b, 6 * d, 6 * d, line)
            ink.isStrikeThruText = false; ink.color = if (output) Ui.TEXT else Ui.DIM
            text(c, "Transform", b.centerX(), b.centerY() - 1 * d, b.width(), 10.5f, Paint.Align.CENTER); text(c, if (output) "On" else "Off", b.centerX(), b.centerY() + 12 * d, b.width(), 10.5f, Paint.Align.CENTER)
        }
        for (n in nodes) {
            box.set(place(n.id)!!)
            val now = n.id == chosen
            fill.color = if (n.tool == Tool.SPACE) 0xFF23364A.toInt() else if (n.tool == Tool.EFFECT) 0xFF3A2D4A.toInt() else Ui.RAISED
            c.drawRoundRect(box, 6 * d, 6 * d, fill)
            line.color = if (now) Ui.ACCENT else Ui.LINE; line.strokeWidth = (if (now) 2 else 1) * d
            c.drawRoundRect(box, 6 * d, 6 * d, line)
            ink.color = if (n.on) Ui.TEXT else Ui.DIM; ink.isStrikeThruText = !n.on
            if (n.mixer) { text(c, if (n.tool == Tool.PARALLEL) "+" else "≡", box.centerX(), box.centerY() + 6 * d, box.width(), 17f, Paint.Align.CENTER); continue }
            val t = n.title()
            text(c, nodes.number(n.id).toString(), box.left + 7 * d, box.top + 17 * d, box.width(), 13f)
            if (t.isNotEmpty()) text(c, t, box.left + 7 * d, box.top + 34 * d, box.width() - 12 * d, 10.5f)
            ink.isStrikeThruText = false
            // Small signs for what else the node has.
            var x = box.right - 9 * d
            fun sign(s: String, color: Int) { ink.color = color; text(c, s, x, box.top + 16 * d, 20 * d, 10f, Paint.Align.CENTER); x -= 11 * d }
            if (n.keys.isNotEmpty()) sign("◆", Ui.ACCENT)
            if (n.grade.layers.isNotEmpty()) sign("◯", Ui.DIM)
        }
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, room: Float, size: Float, align: Paint.Align = Paint.Align.LEFT) {
        ink.textSize = size * resources.displayMetrics.scaledDensity; ink.textAlign = align
        c.drawText(TextUtils.ellipsize(s, ink, room, TextUtils.TruncateAt.END).toString(), x, y, ink)
    }

    override fun onTouchEvent(e: MotionEvent) = taps.onTouchEvent(e)
    private companion object { const val EDGE = 22; const val STEP = 88; const val ROW = 58; const val OUT = 66 }
}

/** The way from one key to the next as a curve with two handles to drag. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class EaseView(c: Context, var value: Ease) : Control(c) {
    private var held = 0
    private val path = Path()
    init { contentDescription = "Curve between two keyframes" }
    private fun x(v: Float) = 24 * d + v * (width - 48 * d)
    private fun y(v: Float) = height - 40 * d - v * (height - 80 * d)

    override fun onDraw(c: Canvas) {
        line.strokeWidth = d; line.color = Ui.LINE
        c.drawRect(x(0f), y(1f), x(1f), y(0f), line)
        val v = value
        c.drawLine(x(0f), y(0f), x(v.x1), y(v.y1), line); c.drawLine(x(1f), y(1f), x(v.x2), y(v.y2), line)
        path.reset(); path.moveTo(x(0f), y(0f)); path.cubicTo(x(v.x1), y(v.y1), x(v.x2), y(v.y2), x(1f), y(1f))
        line.color = Ui.ACCENT; line.strokeWidth = 2 * d; c.drawPath(path, line)
        fill.color = Ui.TEXT; c.drawCircle(x(v.x1), y(v.y1), 8 * d, fill); c.drawCircle(x(v.x2), y(v.y2), 8 * d, fill)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { parent.requestDisallowInterceptTouchEvent(true); held = if (hypot(e.x - x(value.x1), e.y - y(value.y1)) < hypot(e.x - x(value.x2), e.y - y(value.y2))) 1 else 2 }
        val a = ((e.x - x(0f)) / (x(1f) - x(0f))).coerceIn(0f, 1f); val b = ((e.y - y(0f)) / (y(1f) - y(0f))).coerceIn(-.25f, 1.25f)
        value = if (held == 1) value.copy(x1 = a, y1 = b) else value.copy(x2 = a, y2 = b)
        invalidate()
        return true
    }
}
