package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import app.frame.comp.Comp
import app.frame.comp.Kind
import app.frame.comp.Tile
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The tiles of a composite with the wires between them. Pictures go from left to right, and masks come in from below. One finger moves a tile, draws a wire from the
 * dot on its right side or moves the board, two fingers enlarge it.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class BoardView(c: Context, private val hands: Hands) : Control(c) {
    interface Hands {
        fun choose(id: String?)
        /** Tapped twice. */
        fun flip(id: String)
        fun hold(id: String)
        fun move(id: String, x: Float, y: Float, done: Boolean)
        /** Leads [from] into an input, or nothing. With -1 it is not clear which one was meant. */
        fun link(from: String?, to: String, slot: Int)
    }

    var comp: Comp? = null
        set(v) { if (field === v) return; field = v; describe(); invalidate() }
    var chosen: String? = null
        set(v) { if (field == v) return; field = v; describe(); invalidate() }
    /** The tile whose picture is shown in place of the result. */
    var seen: String? = null
        set(v) { if (field == v) return; field = v; invalidate() }

    private var zoom = 1f; private var left = 0f; private var top = 0f
    private var fresh = true
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun describe() { contentDescription = "Tiles of the composite, ${comp?.tiles?.size ?: 0}, ${chosen?.let { comp?.get(it)?.label } ?: "none"} chosen" }

    /** Shows all tiles as large as they fit. */
    fun fit() { fresh = true; invalidate() }
    private fun fitted() {
        val l = comp?.tiles ?: return; if (l.isEmpty() || width == 0) return; fresh = false
        val x0 = l.minOf { it.x } * X * d; val x1 = l.maxOf { it.x } * X * d + W * d; val y0 = l.minOf { it.y } * Y * d; val y1 = l.maxOf { it.y * Y + high(it) } * d; val room = 22 * d
        zoom = minOf((width - 2 * room) / (x1 - x0), (height - 2 * room) / (y1 - y0)).coerceIn(.45f, 1.15f)
        left = if ((x1 - x0) * zoom > width - 2 * room) room - x0 * zoom else (width - (x1 - x0) * zoom) / 2 - x0 * zoom; top = if ((y1 - y0) * zoom > height - 2 * room) room - y0 * zoom else (height - (y1 - y0) * zoom) / 2 - y0 * zoom
    }
    /** Brings a tile into view if it is not. */
    fun reveal(id: String?) { post { val b = comp?.get(id)?.let(::box) ?: return@post; if (fresh || width == 0) return@post; val room = 12 * d
        val l = b.left * zoom + left; val r = b.right * zoom + left; val t = b.top * zoom + top; val e = b.bottom * zoom + top
        if (l < room) left += room - l else if (r > width - room) left -= r - width + room; if (t < room) top += room - t else if (e > height - room) top -= e - height + room; invalidate() } }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { fresh = true }

    /** Where a tile is on the board, before [zoom]. */
    private fun box(t: Tile) = RectF(t.x * X * d, t.y * Y * d, t.x * X * d + W * d, t.y * Y * d + high(t) * d)
    /** One with many inputs is taller, so that a finger can tell them apart. */
    private fun high(t: Tile) = if (t.kind.ins.size > 2) TALL else H
    private fun slot(t: Tile, i: Int): Pair<Float, Float> { val b = box(t); val n = t.kind.ins.size; return if (i >= n) b.centerX() to b.bottom else b.left to b.top + b.height() * (i + 1) / (n + 1) }
    private fun out(t: Tile): Pair<Float, Float>? = if (t.kind == Kind.OUT) null else box(t).let { it.right to it.centerY() }

    // ---- Drawing ----

    private fun color(t: Tile) = when (t.kind.group) { "Pictures" -> 0xFF274033.toInt(); "Put together" -> 0xFF23364A.toInt(); "Place" -> 0xFF433A22.toInt(); "Look" -> 0xFF3A2D4A.toInt(); "Keys and masks" -> 0xFF472C30.toInt(); else -> Ui.RAISED }
    private fun wire(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, up: Boolean) {
        path.reset(); path.moveTo(x0, y0); val k = maxOf(18 * d, minOf(60 * d, abs(x1 - x0) / 2))
        if (up) path.cubicTo(x0 + k, y0, x1, y1 + k * .8f, x1, y1) else path.cubicTo(x0 + k, y0, x1 - k, y1, x1, y1)
        c.drawPath(path, line)
    }

    override fun onDraw(c: Canvas) {
        if (fresh) fitted()
        c.drawColor(Ui.BG); val m = comp ?: return
        c.save(); c.translate(left, top); c.scale(zoom, zoom)
        for (t in m.tiles) for ((i, from) in t.ins.withIndex()) { val a = m[from]?.let(::out) ?: continue; if (held?.let { it.to == t.id && it.slot == i } == true) continue
            val (x, y) = slot(t, i); val mask = i >= t.kind.ins.size; line.strokeWidth = (if (from == chosen || t.id == chosen) 2.2f else 1.5f) * d; line.color = if (from == chosen || t.id == chosen) Ui.ACCENT else Ui.DIM; wire(c, a.first, a.second, x, y, mask) }
        // What goes along with a tracker.
        line.strokeWidth = d; line.color = Ui.LINE
        for (t in m.tiles) t.along?.let { m[it.tile] }?.let { k -> val a = box(k); val b = box(t); c.drawLine(a.centerX(), a.centerY(), b.centerX(), b.centerY(), line) }
        for (t in m.tiles) {
            val b = box(t); val now = t.id == chosen
            fill.color = color(t); if (!t.on) fill.alpha = 90; c.drawRoundRect(b, 7 * d, 7 * d, fill); fill.alpha = 255
            line.color = if (now) Ui.ACCENT else Ui.LINE; line.strokeWidth = (if (now) 2 else 1) * d; c.drawRoundRect(b, 7 * d, 7 * d, line)
            for (i in t.kind.slots.indices) { val (x, y) = slot(t, i); fill.color = if (t.input(i) != null) Ui.TEXT else Ui.BG; c.drawCircle(x, y, 4 * d, fill); line.color = Ui.TEXT; line.strokeWidth = d; c.drawCircle(x, y, 4 * d, line) }
            out(t)?.let { (x, y) -> fill.color = Ui.ACCENT; c.drawCircle(x, y, 5 * d, fill) }
            ink.color = if (t.on) Ui.TEXT else Ui.DIM; ink.isStrikeThruText = !t.on; ink.textSize = 11.5f * resources.displayMetrics.scaledDensity
            c.drawText(TextUtils.ellipsize(t.label, ink, b.width() - 16 * d, TextUtils.TruncateAt.END).toString(), b.left + 9 * d, b.centerY() + 4 * d, ink); ink.isStrikeThruText = false
            var x = b.right - 10 * d; ink.textSize = 9 * resources.displayMetrics.scaledDensity
            fun sign(s: String, color: Int) { ink.color = color; c.drawText(s, x - ink.measureText(s) / 2, b.top + 11 * d, ink); x -= 12 * d }
            if (t.keys.isNotEmpty()) sign("◆", Ui.ACCENT); if (t.along != null || t.track != 0) sign("⌖", Ui.TEXT)
            if (t.id == seen) { fill.color = Ui.ACCENT; c.drawRoundRect(b.left, b.bottom + 3 * d, b.right, b.bottom + 6 * d, 2 * d, 2 * d, fill) }
        }
        held?.let { h -> line.color = Ui.ACCENT; line.strokeWidth = 2 * d
            if (h.from != null) m[h.from]?.let(::out)?.let { (x, y) -> wire(c, x, y, h.x, h.y, false) } else m[h.to]?.let { t -> val (x, y) = slot(t, h.slot); wire(c, h.x, h.y, x, y, h.slot >= t.kind.ins.size) } }
        c.restore()
    }

    // ---- Fingers ----

    /** A wire on its way: from a tile to wherever it is let go, or to an input that waits for one. [had] is where it was taken from. */
    private class Held(val from: String?, val to: String?, val slot: Int, var x: Float, var y: Float, val had: Boolean = false)
    private var held: Held? = null
    private var tile: Tile? = null
    private var downX = 0f; private var downY = 0f; private var lastX = 0f; private var lastY = 0f; private var moved = false; private var two = false

    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean { val z = (zoom * g.scaleFactor).coerceIn(.3f, 2.5f); val k = z / zoom; left = g.focusX - (g.focusX - left) * k; top = g.focusY - (g.focusY - top) * k; zoom = z; invalidate(); return true }
    }).apply { isQuickScaleEnabled = false }
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { val t = at(bx(e.x), by(e.y)); if (t != null) hands.flip(t.id) else fit(); return true }
        override fun onLongPress(e: MotionEvent) { val t = tile ?: return; if (moved || two) return; tile = null; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); hands.hold(t.id) }
    })

    private fun bx(x: Float) = (x - left) / zoom
    private fun by(y: Float) = (y - top) / zoom
    /** The tile at a place of the board, the last drawn first. */
    private fun at(x: Float, y: Float, room: Float = 4 * d) = comp?.tiles?.lastOrNull { box(it).apply { inset(-room, -room) }.contains(x, y) }
    private fun near(x: Float, y: Float): Any? {
        val m = comp ?: return null; val r = 24 * d / zoom.coerceIn(.6f, 1.2f)
        val dots = m.tiles.flatMap { t -> listOfNotNull(out(t)?.let { Triple(t, -1, it) }) + t.kind.slots.indices.map { Triple(t, it, slot(t, it)) } }
        // The dots reach further out of a tile than into it, so that the tile itself stays easy to take.
        return dots.map { (t, i, p) -> val dx = x - p.first; val dy = y - p.second; val inward = if (i < 0) -dx else if (i >= t.kind.ins.size) -dy else dx; Triple(t, i, hypot(dx, dy) + if (inward > 0) inward * 1.6f else 0f) }.filter { it.third < r }.minByOrNull { it.third }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        val x = bx(e.x); val y = by(e.y)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true); two = false; moved = false; downX = e.x; downY = e.y; lastX = e.x; lastY = e.y; tile = null; held = null
                val n = near(x, y) as? Triple<*, *, *>
                if (n != null) { val t = n.first as Tile; val i = n.second as Int; val now = if (i < 0) null else t.input(i)
                    held = if (i < 0) Held(t.id, null, 0, x, y) else if (now != null) Held(now, t.id, i, x, y, true) else Held(null, t.id, i, x, y) }
                tile = if (held == null) at(x, y) else null
            }
            MotionEvent.ACTION_POINTER_DOWN -> { two = true; if (moved && tile != null) tile!!.let { hands.move(it.id, it.x, it.y, true) }; tile = null; held = null; invalidate() }
            MotionEvent.ACTION_MOVE -> if (!two) {
                if (!moved && hypot(e.x - downX, e.y - downY) > slop) moved = true
                if (moved) { val h = held; val t = tile
                    if (h != null) { h.x = x; h.y = y } else if (t != null) hands.move(t.id, t.x + (e.x - downX) / zoom / (X * d), t.y + (e.y - downY) / zoom / (Y * d), false)
                    else { left += e.x - lastX; top += e.y - lastY }
                    invalidate() }
                lastX = e.x; lastY = e.y
            } else { lastX = e.x; lastY = e.y }
            MotionEvent.ACTION_UP -> { if (!two) { val h = held; val t = tile; held = null
                if (h != null) { if (moved) dropped(h, x, y) else hands.choose((at(x, y, 20 * d)?.id) ?: h.to ?: h.from) }
                else if (t != null) { if (moved) hands.move(t.id, Math.round((t.x + (e.x - downX) / zoom / (X * d)) * 10) / 10f, Math.round((t.y + (e.y - downY) / zoom / (Y * d)) * 10) / 10f, true) else hands.choose(t.id) } }
                tile = null; invalidate() }
            MotionEvent.ACTION_CANCEL -> { if (moved && !two) tile?.let { hands.move(it.id, it.x, it.y, true) }; held = null; tile = null; invalidate() }
        }
        taps.onTouchEvent(e)
        return true
    }

    private fun dropped(h: Held, x: Float, y: Float) {
        val m = comp ?: return
        if (h.from == null) { val t = at(x, y, 22 * d) ?: return; if (t.id != h.to && t.kind != Kind.OUT) hands.link(t.id, h.to!!, h.slot); return }
        val dot = (near(x, y) as? Triple<*, *, *>)?.takeIf { (it.second as Int) >= 0 }; val t = (dot?.first as? Tile) ?: at(x, y, 18 * d)
        if (t == null || t.id == h.from) { if (h.had) hands.link(null, h.to!!, h.slot); return }
        if (t.kind.slots.isEmpty()) return
        val slot = dot?.second as? Int ?: t.kind.slots.indices.let { l -> l.firstOrNull { t.input(it) == null && (it < t.kind.ins.size || m[h.from]?.kind == Kind.MASK) } ?: l.minBy { slot(t, it).let { p -> hypot(p.first - x, p.second - y) } } }
        if (t.kind.ins.size > 2 && !(h.had && t.id == h.to)) { if (h.had) hands.link(null, h.to!!, h.slot); return hands.link(h.from, t.id, -1) }
        if (h.had && (t.id != h.to || slot != h.slot)) hands.link(null, h.to!!, h.slot)
        hands.link(h.from, t.id, slot)
    }

    private companion object { const val W = 96; const val H = 44; const val X = 126; const val Y = 78; const val TALL = 68 }
}
