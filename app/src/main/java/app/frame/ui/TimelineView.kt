package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import app.frame.Kind
import app.frame.Lane
import app.frame.Marker
import app.frame.Segment
import app.frame.Timeline
import app.frame.made
import app.frame.nameOf
import app.frame.titled
import app.frame.tops
import kotlin.math.abs

/**
 * The timeline. The playhead stays in the middle and the pieces slide under it. On the Edit page every track has a row, and
 * pieces can be chosen, moved and trimmed. In the [slim] form for the other pages one row shows what is on top.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class TimelineView(c: Context, private val slim: Boolean, private val thumb: (Segment) -> Bitmap?, private val name: (Segment) -> String, private val hands: Hands) : Control(c) {
    interface Hands {
        fun seek(us: Long)
        /** Null when an empty place was tapped. [more] adds to what is chosen already. */
        fun choose(id: String?, more: Boolean) {}
        /** Moves an edge by a time from where the drag began. */
        fun trim(id: String, start: Boolean, byUs: Long, done: Boolean) {}
        /** Moves by a time and a number of tracks from where the drag began. */
        fun move(id: String, byUs: Long, up: Int, done: Boolean) {}
        /** Drags a chosen piece itself, see [whole]. */
        fun shift(id: String, byUs: Long, done: Boolean) {}
        fun lane(l: Lane, x: Float, y: Float) {}
        fun marker(m: Marker) {}
        fun met(t: Timeline, l: Lane): List<app.frame.Met> = emptyList()
        fun gap(l: Lane, us: Long) {}
        /** How loud a piece's file is, and how much later the same moment is there, once that is known. */
        fun wave(s: Segment): Pair<app.frame.media.Waves, Long>? = null
        /** The transition at the start or the end of a piece was tapped. */
        fun pass(id: String, start: Boolean) {}
    }

    var shown: Timeline = Timeline.empty("", "")
        set(v) { if (field === v) return; field = v; tops = if (slim) v.tops() else emptyList(); scroll(0f); invalidate() }
    var chosen: Set<String> = emptySet()
        set(v) { field = v; invalidate() }
    var timeUs = 0L
        set(v) { field = v; contentDescription = "Timeline at ${timecode(v, shown.rate.fps)}"; invalidate() }
    /** Whether a finger on a chosen piece drags what is inside of it at once, and its edges do nothing. */
    var whole = false
    /** Keyframes to show in the slim form. */
    var marks: List<Long> = emptyList()
        set(v) { if (field == v) return; field = v; invalidate() }
    private var tops: List<Triple<Segment, Long, Long>> = emptyList()
    /** Time in the picture for one second, in pixels. */
    var perSecond = 60 * d
        private set

    private val head = if (slim) 0f else 38 * d
    private val ruler = if (slim) 0f else 22 * d
    private var down = 0f // how far the tracks are scrolled
    private var mode = Mode.NONE
    private var downX = 0f; private var downY = 0f
    private var fromUs = 0L; private var fromDown = 0f
    private var held: Segment? = null
    private var heldRows: List<Row> = emptyList()
    private var moved = false
    private enum class Mode { NONE, SCROLL, START, END, PINCH, MOVE, SHIFT }

    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val photo = Paint(Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private val round = Path()
    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean { perSecond = (perSecond * g.scaleFactor).coerceIn(2 * d, 1200 * d); invalidate(); return true }
    })

    private class Row(val lane: Lane, val top: Float, val bottom: Float)
    private fun height(l: Lane) = (if (l.caps != null) 30 else if (l.kind == Kind.VIDEO) 46 else 48) * d
    /** The topmost video track comes first, then the audio tracks. */
    private fun rows(): List<Row> { var y = ruler - down; return (shown.video.reversed() + shown.audio).map { l -> Row(l, y, y + height(l)).also { y = it.bottom } } }
    private fun scroll(by: Float) { down = (down + by).coerceIn(0f, maxOf(0f, shown.lanes.map(::height).sum() + ruler - height)) }
    override fun onSizeChanged(w: Int, h: Int, x: Int, y: Int) { super.onSizeChanged(w, h, x, y); scroll(0f) }

    private val middle get() = (head + width) / 2
    private fun x(us: Long) = middle + (us - timeUs) / 1e6f * perSecond
    private fun us(px: Float) = (px / perSecond * 1e6f).toLong()
    /** How close counts as the same place, for snapping. */
    val reachUs get() = us(9 * d)

    private fun write(c: Canvas, s: String, x: Float, y: Float, room: Float, size: Float, color: Int, bold: Boolean = false) {
        if (room < 12 * d) return
        ink.textSize = size * resources.displayMetrics.scaledDensity; ink.color = color; ink.isFakeBoldText = bold
        c.drawText(TextUtils.ellipsize(s, ink, room, TextUtils.TruncateAt.END).toString(), x, y, ink)
    }

    private fun piece(c: Canvas, s: Segment, a: Long, b: Long, top: Float, bottom: Float, kind: Kind, on: Boolean, now: Boolean) {
        box.set(x(a) + d / 2, top, x(b) - d / 2, bottom)
        if (box.right < head || box.left > width) return
        if (box.width() < d) box.right = box.left + d
        val r = minOf(5 * d, box.width() / 2)
        fill.color = if (kind != Kind.VIDEO) SOUND else if (s.titled) TITLE else if (s.made) MADE else VIDEO
        c.drawRoundRect(box, r, r, fill)
        val from = maxOf(box.left, head)
        if (kind == Kind.VIDEO) thumb(s)?.let { t ->
            c.save()
            round.reset(); round.addRoundRect(box, r, r, Path.Direction.CW); c.clipPath(round)
            val w = (bottom - top) * t.width / t.height
            var at = box.left + maxOf(0f, kotlin.math.floor((from - box.left) / w)) * w
            while (at < minOf(box.right, width.toFloat())) { c.drawBitmap(t, null, RectF(at, top, at + w, bottom), photo); at += w }
            fill.color = Color.argb(if (slim) (if (now) 20 else 110) else 70, 0, 0, 0)
            c.drawRect(box, fill)
            c.restore()
        }
        if (!slim && kind == Kind.AUDIO) hands.wave(s)?.let { (w, later) ->
            // Around the middle of the lower part, under the name.
            val mid = (top + 17 * d + bottom) / 2; val high = (bottom - top - 17 * d) / 2; val step = 2 * d; line.strokeWidth = 1.4f * d; line.color = 0xFF8CCBB0.toInt()
            var px = kotlin.math.floor(from / step) * step + step / 2; val end = minOf(box.right, width.toFloat())
            while (px < end) {
                val p = s.mediaTime(timeUs + us(px - step / 2 - middle)) + later; val q = s.mediaTime(timeUs + us(px + step / 2 - middle)) + later
                val v = (w.peak(minOf(p, q), maxOf(p, q)) * kotlin.math.sqrt(s.volume)).coerceAtMost(1f) * high
                c.drawLine(px, mid - maxOf(v, d / 2), px, mid + maxOf(v, d / 2), line); px += step
            }
        }
        if (!slim) write(c, name(s), from + (if (s.id in chosen) 12 else 6) * d, top + 14 * d, box.right - from - (if (s.id in chosen) 24 else 10) * d, 11f, Ui.TEXT)
        if (!slim && s.id in chosen) for (t in s.pose.keys.values.flatMap { it.keys }.map { it.us - s.inUs + s.startUs }.distinct()) if (t in s.startUs..s.endUs) {
            val x = x(t); val y = bottom - 7 * d; fill.color = Ui.ACCENT; round.reset(); round.moveTo(x, y - 4 * d); round.lineTo(x + 4 * d, y); round.lineTo(x, y + 4 * d); round.lineTo(x - 4 * d, y); round.close(); c.drawPath(round, fill)
        }
        if (!on || !s.on) { fill.color = Color.argb(150, 16, 16, 18); c.drawRoundRect(box, r, r, fill) }
        val picked = if (slim) now else s.id in chosen
        if (picked) {
            pen(2f, Ui.ACCENT)
            box.inset(d, d); c.drawRoundRect(box, r, r, line)
            if (!slim) { fill.color = Ui.ACCENT; for (e in floatArrayOf(box.left, box.right - 6 * d)) c.drawRoundRect(e, box.top, e + 6 * d, box.bottom, 2 * d, 2 * d, fill) }
        }
    }
    private fun pen(w: Float, color: Int) { line.strokeWidth = w * d; line.color = color }

    override fun onDraw(c: Canvas) {
        if (slim) {
            for ((s, a, b) in tops) piece(c, s, a, b, 6 * d, height - 6 * d, Kind.VIDEO, true, timeUs >= a && (timeUs < b || (b == shown.endUs && timeUs >= b)))
            fill.color = Ui.ACCENT
            for (t in marks) { val x = x(t); val y = height - 12 * d; round.reset(); round.moveTo(x, y - 5 * d); round.lineTo(x + 5 * d, y); round.lineTo(x, y + 5 * d); round.lineTo(x - 5 * d, y); round.close(); c.drawPath(round, fill) }
        } else {
            val rows = rows()
            for (r in rows) {
                if (r.bottom < ruler || r.top > height) continue
                fill.color = if (r.lane.kind == Kind.VIDEO) Ui.BG else 0xFF131316.toInt()
                c.drawRect(0f, r.top, width.toFloat(), r.bottom - d, fill)
                val heard = if (r.lane.kind == Kind.VIDEO) r.lane.on else shown.heard.any { it.id == r.lane.id }
                for (s in r.lane.items) piece(c, s, s.startUs, s.endUs, r.top + d, r.bottom - 2 * d, r.lane.kind, heard, false)
                for (p in passes(r.lane)) {
                    box.set(x(p.fromUs), r.bottom - 17 * d, x(p.toUs), r.bottom - 4 * d); if (box.width() < 14 * d) { val m = box.centerX(); box.left = m - 7 * d; box.right = m + 7 * d }
                    if (box.right < head || box.left > width) continue
                    fill.color = if (p.id in chosen) Ui.ACCENT else 0xD0E8E8EE.toInt(); c.drawRoundRect(box, 3 * d, 3 * d, fill)
                    // Two pictures that cross.
                    pen(1.2f, 0xFF202024.toInt()); c.drawLine(box.left + 3 * d, box.bottom - 3 * d, box.right - 3 * d, box.top + 3 * d, line); if (p.both) c.drawLine(box.left + 3 * d, box.top + 3 * d, box.right - 3 * d, box.bottom - 3 * d, line)
                }
                if (r.lane.locked) { fill.color = Color.argb(90, 58, 58, 66); c.drawRect(head, r.top, width.toFloat(), r.bottom - d, fill) }
            }
            for (r in rows) if (r.bottom >= ruler && r.top <= height) {
                fill.color = Ui.PANEL; c.drawRect(0f, r.top, head, r.bottom - d, fill)
                if (r.lane.target) { fill.color = Ui.ACCENT; c.drawRect(0f, r.top, 3 * d, r.bottom - d, fill) }
                val mid = (r.top + r.bottom) / 2
                write(c, shown.nameOf(r.lane), 9 * d, mid - d, head, 12f, if (r.lane.target) Ui.TEXT else Ui.DIM, true)
                val state = listOfNotNull("off".takeIf { !r.lane.on && r.lane.kind == Kind.VIDEO }, "mute".takeIf { !r.lane.on && r.lane.kind == Kind.AUDIO }, "solo".takeIf { r.lane.solo }, "lock".takeIf { r.lane.locked }).joinToString(" ")
                if (state.isNotEmpty()) write(c, state, 5 * d, mid + 12 * d, head - 4 * d, 9f, Ui.ACCENT)
            }
            ruler(c)
        }
        pen(2f, Ui.TEXT)
        c.drawLine(middle, 0f, middle, height.toFloat(), line)
    }

    /** Where a transition lies, by the piece that it belongs to. */
    private class Pass(val id: String, val start: Boolean, val fromUs: Long, val toUs: Long, val both: Boolean)
    private var passed: Pair<Timeline, Map<String, List<Pass>>>? = null
    private fun passes(l: Lane): List<Pass> {
        val all = passed?.takeIf { it.first === shown }?.second ?: shown.lanes.filter { x -> x.items.any { it.intro != null || it.outro != null } }.associate { x ->
            x.id to hands.met(shown, x).flatMap { m -> listOfNotNull(m.intro?.let { Pass(m.s.id, true, it.fromUs, it.toUs, it.partner != null) }, m.outro?.takeIf { it.partner == null }?.let { Pass(m.s.id, false, it.fromUs, it.toUs, false) }) }
        }.also { passed = shown to it }
        return all[l.id] ?: emptyList()
    }

    private fun ruler(c: Canvas) {
        fill.color = Ui.PANEL; c.drawRect(0f, 0f, width.toFloat(), ruler, fill)
        // Marks far enough apart to write a time next to each.
        val step = STEPS.firstOrNull { it / 1e6f * perSecond >= 64 * d } ?: STEPS.last()
        var t = maxOf(0L, timeUs + us(head - middle)) / step * step
        while (x(t) < width) {
            val at = x(t)
            if (at >= head) { fill.color = Ui.LINE; c.drawRect(at, 0f, at + d, ruler, fill); write(c, timecode(t, shown.rate.fps), at + 4 * d, 14 * d, 80 * d, 10f, Ui.DIM) }
            t += step
        }
        for (m in shown.markers) {
            val at = x(m.us)
            if (at < head || at > width) continue
            fill.color = MARKS[m.color % MARKS.size]
            c.drawRoundRect(at - 4 * d, 9 * d, at + 4 * d, 21 * d, 2 * d, 2 * d, fill)
            c.drawRect(at - d / 2, ruler, at + d / 2, height.toFloat(), fill)
        }
        fill.color = Ui.PANEL; c.drawRect(0f, 0f, head, ruler, fill)
    }

    private fun rowAt(y: Float) = rows().firstOrNull { y >= it.top && y < it.bottom }
    private fun pieceAt(r: Row?, x: Float) = (timeUs + us(x - middle)).let { t -> r?.lane?.items?.firstOrNull { t >= it.startUs && t < it.endUs } }

    /** Which edge of a chosen piece a finger is on. The grip lies mostly inside the piece, but never fills it. */
    private fun edgeAt(x: Float, y: Float): Pair<Segment, Boolean>? {
        val r = rowAt(y) ?: return null
        return r.lane.items.filter { it.id in chosen }.flatMap { s ->
            val a = x(s.startUs); val b = x(s.endUs); val inside = minOf(22 * d, (b - a) / 3)
            listOfNotNull((s to true).takeIf { x > a - 12 * d && x < a + inside }?.let { it to abs(x - a) }, (s to false).takeIf { x > b - inside && x < b + 12 * d }?.let { it to abs(x - b) })
        }.minByOrNull { it.second }?.first
    }

    private val longPress = Runnable {
        val s = held ?: return@Runnable
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (s.id !in chosen) hands.choose(s.id, chosen.isNotEmpty())
        heldRows = rows()
        mode = Mode.MOVE
    }

    /** Tracks between where the piece lay and the finger, counted upwards. Above the top track is a new one. */
    private fun up(y: Float): Int {
        val from = heldRows.indexOfFirst { r -> r.lane.items.any { it.id == held!!.id } }
        val kind = heldRows[from].lane.kind
        val same = heldRows.filter { it.lane.kind == kind }
        val to = heldRows.indexOfFirst { y >= it.top && y < it.bottom && it.lane.kind == kind }
        return if (to >= 0) from - to else if (y < same.first().top) heldRows.indexOf(same.first()).let { from - it + (if (kind == Kind.VIDEO) 1 else 0) }
        else from - heldRows.indexOf(same.last()) - (if (kind == Kind.AUDIO) 1 else 0)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (shown.items.isEmpty() && slim) return false
        parent.requestDisallowInterceptTouchEvent(true)
        pinch.onTouchEvent(e)
        val by = us(e.x - downX)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; fromUs = timeUs; fromDown = down; moved = false; mode = Mode.SCROLL
                held = null
                if (!slim && e.y >= ruler && e.x >= head) {
                    val edge = if (whole) null else edgeAt(e.x, e.y)
                    if (edge != null) { held = edge.first; mode = if (edge.second) Mode.START else Mode.END }
                    else pieceAt(rowAt(e.y), e.x)?.let { held = it; if (whole && it.id in chosen) mode = Mode.SHIFT else postDelayed(longPress, 350) }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> { removeCallbacks(longPress); finish(by, e.y); mode = Mode.PINCH }
            MotionEvent.ACTION_MOVE -> if (moved || abs(e.x - downX) > slop || abs(e.y - downY) > slop) {
                removeCallbacks(longPress)
                moved = true
                when (mode) {
                    Mode.SCROLL -> {
                        val t = (fromUs - by).coerceIn(0, shown.endUs)
                        if (t != timeUs) { timeUs = t; hands.seek(t) }
                        scroll(fromDown + downY - e.y - down); invalidate()
                    }
                    Mode.START, Mode.END -> hands.trim(held!!.id, mode == Mode.START, by, false)
                    Mode.MOVE -> hands.move(held!!.id, by, up(e.y), false)
                    Mode.SHIFT -> hands.shift(held!!.id, by, false)
                    else -> {}
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (moved) finish(by, e.y) else if (e.actionMasked == MotionEvent.ACTION_UP && (mode == Mode.SCROLL || mode == Mode.SHIFT)) tap(e.x, e.y)
                mode = Mode.NONE
            }
        }
        return true
    }

    private fun finish(by: Long, y: Float) {
        if (!moved) return
        if (mode == Mode.START || mode == Mode.END) hands.trim(held!!.id, mode == Mode.START, by, true)
        if (mode == Mode.MOVE) hands.move(held!!.id, by, up(y), true)
        if (mode == Mode.SHIFT) hands.shift(held!!.id, by, true)
        moved = false
    }

    private fun tap(x: Float, y: Float) {
        val t = (timeUs + us(x - middle)).coerceIn(0, shown.endUs)
        if (slim) { timeUs = t; hands.seek(t); return }
        if (y < ruler) {
            shown.markers.firstOrNull { abs(x(it.us) - x) < 14 * d }?.let { hands.marker(it); return }
            timeUs = t; hands.seek(t)
            return
        }
        val r = rowAt(y)
        if (x < head) { r?.let { hands.lane(it.lane, x, y) }; return }
        if (r != null && y > r.bottom - 22 * d) passes(r.lane).firstOrNull { x > minOf(x(it.fromUs), x((it.fromUs + it.toUs) / 2) - 9 * d) && x < maxOf(x(it.toUs), x((it.fromUs + it.toUs) / 2) + 9 * d) }?.let { hands.pass(it.id, it.start); return }
        val s = pieceAt(r, x)
        if (s == null && r != null && r.lane.items.any { it.startUs > t }) hands.gap(r.lane, t) else hands.choose(s?.id, false)
    }

    companion object {
        private val VIDEO = Color.parseColor("#34506B")
        private val MADE = Color.parseColor("#5A4A78")
        private val TITLE = Color.parseColor("#6E4B52")
        private val SOUND = Color.parseColor("#2F5E4E")
        val MARKS = listOf("#5B8DEF", "#5FD07A", "#F2A33A", "#FF6B5E", "#B58CFF", "#FF8AC4").map(Color::parseColor)
        val MARK_NAMES = listOf("Blue", "Green", "Orange", "Red", "Purple", "Pink")
        private val STEPS = listOf(40_000L, 200_000L, 1_000_000L, 2_000_000L, 5_000_000L, 10_000_000L, 30_000_000L, 60_000_000L, 300_000_000L, 600_000_000L)
    }
}
