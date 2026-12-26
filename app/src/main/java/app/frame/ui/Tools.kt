package app.frame.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import app.frame.color.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** A wheel as four bars: all channels together, red, green and blue. [ratio] is how much of a channel the wheel's color moves for each unit of its master. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class BarsView(c: Context, private val name: String, private val ratio: Float, private val onChange: (Wheel, Boolean) -> Unit) : Control(c) {
    var value = Wheel()
        set(v) { field = v; contentDescription = "$name bars, ${bars(v).drop(1).joinToString { "%.2f".format(it) }}"; invalidate() }
    private var held = -1
    private var from = Wheel()
    private var downY = 0f
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { val i = at(e.x); value = moved(value, i, -bars(value)[i]); from = value; onChange(value, true); return true }
    })

    init { value = Wheel() }

    private fun bars(w: Wheel) = listOf(w.master) + w.rgb(ratio, 1f).toList()
    /** One channel moves alone: a third of it is the master, and the rest is color. */
    private fun moved(w: Wheel, i: Int, by: Float): Wheel {
        if (i == 0) return w.copy(master = (w.master + by).coerceIn(-1f, 1f))
        val a = (100 + 120 * (i - 1)) * PI / 180; val k = by * 2 / 3 / ratio
        return Wheel(w.x + k * cos(a).toFloat(), w.y + k * sin(a).toFloat(), w.master + by / 3)
    }
    private fun at(x: Float) = (x / width * 4).toInt().coerceIn(0, 3)
    private val top get() = 24 * d
    private val bottom get() = height - 8 * d

    override fun onDraw(c: Canvas) {
        label(c, name, 10 * d, 14 * d, Ui.TEXT)
        val b = bars(value); val mid = (top + bottom) / 2; val h = (bottom - top) / 2
        for (i in 0..3) {
            val x = width * (i + .5f) / 4; val w = min(width / 12f, 9 * d)
            fill.color = Ui.RAISED; c.drawRoundRect(x - w, top, x + w, bottom, 4 * d, 4 * d, fill)
            fill.color = Ui.CHANNELS[i]; val y = mid - b[i].coerceIn(-1f, 1f) * h
            c.drawRect(x - w, min(y, mid), x + w, maxOf(y, mid), fill)
            c.drawRoundRect(x - w - 2 * d, y - 2 * d, x + w + 2 * d, y + 2 * d, 2 * d, 2 * d, fill)
        }
        line.color = Ui.LINE; line.strokeWidth = d; c.drawLine(6 * d, mid, width - 6 * d, mid, line)
        if (held >= 0) label(c, "%+.2f".format(b[held]), width - 10 * d, 14 * d, Ui.ACCENT, Paint.Align.RIGHT)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); held = at(e.x); from = value; downY = e.y; invalidate() }
            MotionEvent.ACTION_MOVE -> if (abs(e.y - downY) > slop / 2) { val v = bars(from)[held]; value = moved(from, held, (v - (e.y - downY) / (bottom - top)).coerceIn(-1f, 1f) - v); onChange(value, false) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held = -1; if (value != from) onChange(value, true); invalidate() }
        }
        taps.onTouchEvent(e)
        return true
    }
}

/** The color warper: a net over the color circle, a net of color and brightness, or strokes from one color to another. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class WarpView(c: Context, private val onChange: (More, Boolean) -> Unit) : Control(c) {
    enum class Kind(val label: String) { HUE("Colors"), LIGHT("Light"), STROKES("Strokes") }
    var kind = Kind.HUE
        set(v) { field = v; held = -1; invalidate(); describe() }
    var value = More.NONE
        set(v) { field = v; invalidate(); describe() }
    /** A color from the picture: its place on the circle and its brightness. */
    var mark: Tapped? = null
        set(v) { field = v; invalidate() }
    /** How far a new stroke reaches. */
    var reach = .15f
    private var held = -1
    private var from = More.NONE
    private var downX = 0f; private var downY = 0f
    private var fresh = false
    private var cx = 0f; private var cy = 0f; private var r = 1f
    private val box = RectF()
    private val path = Path()
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG); private val fog = Paint(Paint.ANTI_ALIAS_FLAG)
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val i = near(e.x, e.y); if (i < 0) return true
            value = when (kind) { Kind.STROKES -> value.copy(strokes = value.strokes.filterIndexed { k, _ -> k != i / 2 }); Kind.HUE -> value.copy(warpHue = value.warpHue.put(i, 0f, 0f)); Kind.LIGHT -> value.copy(warpLight = value.warpLight.put(i, 0f, 0f)) }
            from = value; held = -1; onChange(value, true)
            return true
        }
    })

    init { describe() }
    private fun describe() { contentDescription = "Color warper, ${kind.label.lowercase()}" + if (kind == Kind.STROKES) ", ${value.strokes.size} strokes" else "" }

    private fun List<Float>.put(i: Int, x: Float, y: Float) = mapIndexed { k, v -> if (k == i * 2) x else if (k == i * 2 + 1) y else v }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        cx = w / 2f; cy = h / 2f; r = (min(w, h) / 2f - 10 * d).coerceAtLeast(1f); box.set(cx - r, cy - r, cx + r, cy + r)
        disc.shader = SweepGradient(cx, cy, IntArray(25) { Color.HSVToColor(floatArrayOf(hsvHue((1 - it / 24f) % 1f), .75f, .6f)) }, null)
        fog.shader = RadialGradient(cx, cy, r, Color.argb(255, 90, 90, 94), Color.argb(40, 90, 90, 94), Shader.TileMode.CLAMP)
    }

    /** Places of all points that can be dragged, in this view. */
    private fun points(m: More = value): List<Pair<Float, Float>> = when (kind) {
        Kind.HUE -> List(m.warpHue.size / 2) { i -> Warp.hue(i).let { (x, y) -> cx + (x + m.warpHue[i * 2]) * r to cy - (y + m.warpHue[i * 2 + 1]) * r } }
        Kind.LIGHT -> List(m.warpLight.size / 2) { i -> Warp.light(i).let { (x, y) -> box.left + (x + m.warpLight[i * 2]) * 2 * r to box.bottom - (y + m.warpLight[i * 2 + 1]) * 2 * r } }
        Kind.STROKES -> m.strokes.flatMap { listOf(cx + it.x * r to cy - it.y * r, cx + it.toX * r to cy - it.toY * r) }
    }
    private fun near(x: Float, y: Float): Int { val p = points(); fun far(i: Int) = hypot(p[i].first - x, p[i].second - y)
        // The end of a stroke lies on top of its start.
        return p.indices.reversed().minByOrNull(::far)?.takeIf { far(it) < 24 * d } ?: -1 }

    override fun onDraw(c: Canvas) {
        val p = points()
        fun wire(i: Int, j: Int) = c.drawLine(p[i].first, p[i].second, p[j].first, p[j].second, line)
        line.strokeWidth = d; line.color = Color.argb(150, 230, 230, 235)
        if (kind == Kind.LIGHT) {
            val a = value.warpAxis
            fun shade(h: Float, v: Float) = Color.HSVToColor(floatArrayOf(hsvHue(h % 1f), .7f, v))
            fill.shader = android.graphics.LinearGradient(box.left, 0f, box.right, 0f, intArrayOf(shade(a + .5f, .55f), Color.rgb(100, 100, 104), shade(a, .55f)), null, Shader.TileMode.CLAMP); c.drawRect(box, fill)
            fill.shader = android.graphics.LinearGradient(0f, box.top, 0f, box.bottom, Color.argb(60, 255, 255, 255), Color.argb(190, 0, 0, 0), Shader.TileMode.CLAMP); c.drawRect(box, fill); fill.shader = null
            val s = More.SIDE
            for (i in p.indices) { if (i % s < s - 1) wire(i, i + 1); if (i / s < s - 1) wire(i, i + s) }
        } else {
            c.drawCircle(cx, cy, r, disc); c.drawCircle(cx, cy, r, fog)
            if (kind == Kind.HUE) for (i in 1 until p.size) { val ring = (i - 1) / More.HUES; val h = (i - 1) % More.HUES; wire(i, 1 + ring * More.HUES + (h + 1) % More.HUES); wire(i, if (ring == 0) 0 else i - More.HUES) }
            else value.strokes.forEachIndexed { i, s ->
                val (x0, y0) = p[i * 2]; val (x1, y1) = p[i * 2 + 1]
                line.color = Color.argb(110, 230, 230, 235); c.drawCircle(x0, y0, s.reach * r, line)
                line.color = Ui.TEXT; line.strokeWidth = 2 * d; c.drawLine(x0, y0, x1, y1, line); line.strokeWidth = d
                val l = hypot(x1 - x0, y1 - y0)
                if (l > 10 * d) { val ux = (x1 - x0) / l; val uy = (y1 - y0) / l; path.reset(); path.moveTo(x1, y1); path.lineTo(x1 - 10 * d * ux - 5 * d * uy, y1 - 10 * d * uy + 5 * d * ux); path.lineTo(x1 - 10 * d * ux + 5 * d * uy, y1 - 10 * d * uy - 5 * d * ux); path.close(); fill.color = Ui.TEXT; c.drawPath(path, fill) }
            }
        }
        val n = if (kind == Kind.HUE) value.warpHue else value.warpLight
        p.forEachIndexed { i, (x, y) ->
            val moved = kind != Kind.STROKES && (n[i * 2] != 0f || n[i * 2 + 1] != 0f)
            fill.color = if (i == held || moved) Ui.ACCENT else Ui.TEXT; c.drawCircle(x, y, (if (i == held) 7 else if (kind == Kind.STROKES && i % 2 == 0) 5 else 3) * d, fill)
        }
        mark?.let { m -> val u = m.x * cos(value.warpAxis * 2 * PI).toFloat() + m.y * sin(value.warpAxis * 2 * PI).toFloat()
            val x = if (kind == Kind.LIGHT) cx + u * r else cx + m.x * r; val y = if (kind == Kind.LIGHT) box.bottom - m.light * 2 * r else cy - m.y * r
            line.strokeWidth = 2 * d; line.color = Color.BLACK; c.drawCircle(x, y, 9 * d, line); line.color = Ui.ACCENT; c.drawCircle(x, y, 8 * d, line); line.strokeWidth = d }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = (e.x - cx) / r; val y = (cy - e.y) / r
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held = near(e.x, e.y); from = value; downX = e.x; downY = e.y; fresh = held < 0 && kind == Kind.STROKES && value.strokes.size < MOST && hypot(x, y) <= 1f
                invalidate()
                if (held < 0 && !fresh) return false
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (hypot(e.x - downX, e.y - downY) > slop / 2 && (held >= 0 || fresh)) {
                val dx = (e.x - downX) / r; val dy = (downY - e.y) / r
                if (fresh) { val sx = (downX - cx) / r; val sy = (cy - downY) / r; value = from.copy(strokes = from.strokes + Stroke(sx, sy, x, y, reach)) }
                else value = when (kind) {
                    Kind.HUE -> from.copy(warpHue = from.warpHue.put(held, from.warpHue[held * 2] + dx, from.warpHue[held * 2 + 1] + dy))
                    Kind.LIGHT -> from.copy(warpLight = from.warpLight.put(held, from.warpLight[held * 2] + dx / 2, from.warpLight[held * 2 + 1] + dy / 2))
                    Kind.STROKES -> from.copy(strokes = from.strokes.mapIndexed { i, s -> if (i != held / 2) s else if (held % 2 == 1) s.copy(toX = s.toX + dx, toY = s.toY + dy) else s.copy(x = s.x + dx, y = s.y + dy) })
                }
                onChange(value, false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held = -1; fresh = false; if (value != from) onChange(value, true); invalidate() }
        }
        taps.onTouchEvent(e)
        return true
    }

    companion object { const val MOST = 12 }
}

/** The controls for the tools of version 0.7 on the Color page. */
internal class Tools(private val a: MainActivity) {
    private val dp = a::dp
    private val grade get() = a.grade
    private val more get() = a.grade.more
    private fun change(m: More, end: Boolean) = a.change(grade.copy(more = m), end)
    private fun <T> List<T>.put(i: Int, v: T) = mapIndexed { k, x -> if (k == i) v else x }
    private val percent = { v: Float -> "%.0f%%".format(v * 100) }
    private val stops = { v: Float -> "%+.1f stops".format(v) }
    private val code = { v: Float -> "%.0f".format(v * 1023) }

    private fun slider(n: String, lo: Float, hi: Float, rest: Float, show: (Float) -> String, get: (More) -> Float, set: More.(Float) -> More) = Slider(a, n, lo, hi, rest, show) { v, end -> change(more.set(v), end) } to get
    private fun column(vararg v: View) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; v.forEach { if (it.layoutParams == null) addView(it, MATCH_PARENT, WRAP_CONTENT) else addView(it) } }
    private fun wide(v: android.widget.TextView, h: Int = 40) = v.apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(h)).apply { setMargins(dp(4), dp(3), dp(10), dp(3)) } }
    /** A big control on the left and what belongs to it on the right. */
    private fun beside(left: View, right: View) = LinearLayout(a).apply { addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)); addView(ScrollView(a).apply { addView(right) }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)) }

    // ---- Wheels ----

    enum class Way(val label: String) { WHEELS("Wheels"), BARS("Bars"), LOG("Log"), ZONES("HDR") }
    var way = Way.WHEELS
        private set
    private var zone = 2
    private var tone = 0
    private val tones = listOf("Shadows", "Midtones", "Highlights")

    /** Chooses between the kinds of wheels. It sits in the bar with the node's name, because the wheels need all the height there is. */
    val wayButton = a.button("Wheels  ▾") { AlertDialog.Builder(a).setTitle("Show").setSingleChoiceItems(arrayOf("Wheels: lift, gamma, gain, offset", "Bars: the same, channel by channel", "Log wheels: shadows, midtones, highlights", "HDR wheels: six zones of brightness and all"), way.ordinal) { d, i -> way = Way.entries[i]; d.dismiss(); a.show() }.setNegativeButton("Cancel", null).show() }
        .apply { textSize = 12.5f; setPadding(0, 0, 0, 0); contentDescription = "Kind of wheels" }

    private val bars = listOf("Lift" to .5f, "Gamma" to .4f, "Gain" to .3f, "Offset" to 1 / 3f).mapIndexed { i, (n, k) -> BarsView(a, n, k) { w, end -> a.change(when (i) { 0 -> grade.copy(lift = w); 1 -> grade.copy(gamma = w); 2 -> grade.copy(gain = w); else -> grade.copy(offset = w) }, end) } }
    private val logWheel = WheelView(a, "Log") { w, end -> change(more.copy(logs = more.logs.put(tone, w)), end) }
    private val logRange = listOf(slider("Shadows end", .1f, .6f, .3f, code, { it.logLow }) { copy(logLow = it) }, slider("Highlights begin", .3f, .9f, .55f, code, { it.logHigh }) { copy(logHigh = it) })
    private val toneButton = wide(a.button("") { choose("Log wheel", tones, tone) { tone = it } })
    private val zoneWheel = WheelView(a, "Zone") { w, end -> z(end) { it.copy(wheel = w) } }.apply { show = { stops(it * Zone.REACH) } }
    private fun z(end: Boolean, f: (Zone) -> Zone) = change(more.copy(zones = more.zones.put(zone, f(more.zones[zone]))), end)
    private val zoneSliders = listOf(
        Slider(a, "Saturation", 0f, 2f, 1f, { "%.2f".format(it) }) { v, end -> z(end) { it.copy(saturation = v) } } to { x: Zone -> x.saturation },
        Slider(a, "Edge", -6f, 6f, 0f, stops) { v, end -> z(end) { it.copy(edge = v) } } to { x: Zone -> x.edge },
        Slider(a, "Softness", .1f, 4f, 1f, { "%.1f stops".format(it) }) { v, end -> z(end) { it.copy(fall = v) } } to { x: Zone -> x.fall })
    private val zoneButton = wide(a.button("") { choose("HDR zone", Zone.NAMES.mapIndexed { i, n -> val e = more.zones[i].edge; if (i < 3) "$n, below ${stops(e)}" else if (i < 6) "$n, above ${stops(e)}" else "$n, everything" }, zone) { zone = it } })
    private fun choose(title: String, all: List<String>, now: Int, f: (Int) -> Unit) = AlertDialog.Builder(a).setTitle(title).setSingleChoiceItems(all.toTypedArray(), now) { d, i -> f(i); d.dismiss(); a.show() }.setNegativeButton("Cancel", null).show().let { }

    fun wheels(first: View): View = android.widget.FrameLayout(a).apply {
        addView(first)
        addView(WheelGrid(a).apply { bars.forEach { addView(it) } })
        addView(beside(logWheel, column(toneButton, *logRange.map { it.first }.toTypedArray())))
        addView(beside(zoneWheel, column(zoneButton, *zoneSliders.map { it.first }.toTypedArray())))
    }.also { wheelPages = it }
    private lateinit var wheelPages: android.widget.FrameLayout

    // ---- Mixer and effects ----

    private var row = 0
    private val rows = listOf("Red", "Green", "Blue")
    private val rowButtons = rows.mapIndexed { i, n -> a.button("$n from") { row = i; a.show() }.apply { textSize = 13f; setPadding(0, 0, 0, 0) } }
    private val mixer = rows.mapIndexed { i, n -> Slider(a, n, -2f, 2f, 0f, percent) { v, end -> change(more.copy(mixer = more.mixer.put(row * 3 + i, v)), end) } }
    private val keepLight = a.button("Keep the light") { change(more.copy(keepLight = !more.keepLight), true) }
    private val resetMixer = a.button("Reset") { change(more.copy(mixer = More.MIXER, keepLight = false), true) }
    private val boost = slider("Color boost", -1f, 1f, 0f, { "%+.0f".format(it * 100) }, { it.boost }) { copy(boost = it) }
    private fun line(vararg v: View) = LinearLayout(a).apply { setPadding(dp(13), dp(2), dp(13), dp(2)); v.forEach { addView(it, LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(3), 0, dp(3), 0) }) } }
    /** Goes under the sliders of the Adjust tab. */
    val adjust = column(boost.first, a.words("RGB mixer: what each new channel is made of", 12f, Ui.DIM).apply { setPadding(dp(16), dp(12), dp(16), dp(6)) }, line(*rowButtons.toTypedArray()), *mixer.toTypedArray(), line(keepLight, resetMixer)).apply { setPadding(0, 0, 0, dp(16)) }

    private val effects = listOf(
        slider("Blur", 0f, 1f, 0f, percent, { it.blur }) { copy(blur = it) }, slider("Sharpen", 0f, 1f, 0f, percent, { it.sharpen }) { copy(sharpen = it) }, slider("Sharpen size", 0f, 1f, .3f, percent, { it.sharpenSize }) { copy(sharpenSize = it) },
        slider("Midtone detail", -1f, 1f, 0f, { "%+.0f".format(it * 100) }, { it.detail }) { copy(detail = it) },
        slider("Mist", 0f, 1f, 0f, percent, { it.mist }) { copy(mist = it) }, slider("Mist size", 0f, 1f, .4f, percent, { it.mistSize }) { copy(mistSize = it) })
    val effectsPage = column(wide(a.button("Add an effect from the library…") { a.addEffect() }), *effects.map { it.first }.toTypedArray(), a.words("These work on the whole picture. To soften only a face, add a mask and turn on “Only in its masks” on the Nodes tab.", 12f, Ui.DIM).apply { setPadding(dp(16), dp(8), dp(16), dp(16)) })

    // ---- Warper ----

    private val warp = WarpView(a) { m, end -> change(m, end) }
    private val kinds = WarpView.Kind.entries.map { k -> a.button(k.label) { warp.kind = k; a.show() }.apply { textSize = 12.5f; setPadding(0, 0, 0, 0); maxLines = 1 } }
    private val axis = slider("Color on the right", 0f, 1f, .33f, { "%.0f°".format(it * 360) }, { it.warpAxis }) { copy(warpAxis = it) }
    private val reach = Slider(a, "Reach", .03f, .6f, .15f, percent) { v, end -> warp.reach = v; val l = more.strokes; if (l.isNotEmpty()) change(more.copy(strokes = l.dropLast(1) + l.last().copy(reach = v)), end) }
    private val pickButton = wide(a.button("Find a color") { a.pickForWarper() })
    private val clear = wide(a.button("Reset") { warp.mark = null; change(when (warp.kind) { WarpView.Kind.HUE -> more.copy(warpHue = More.STILL_HUE); WarpView.Kind.LIGHT -> more.copy(warpLight = More.STILL_LIGHT); else -> more.copy(strokes = emptyList()) }, true) })
    private val hint = a.words("", 12f, Ui.DIM).apply { setPadding(dp(6), dp(6), dp(12), dp(12)) }
    val warpPage = beside(warp, column(LinearLayout(a).apply { setPadding(0, dp(3), dp(6), 0); kinds.forEach { addView(it, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(4) }) } }, pickButton, axis.first, reach, clear, hint))

    /** A color that was tapped in the picture. In the strokes it becomes one that can be pulled away. */
    fun found(hue: Float, sat: Float, light: Float) {
        val x = sat * cos(hue * 2 * PI).toFloat(); val y = sat * sin(hue * 2 * PI).toFloat()
        warp.mark = Tapped(light, x, y)
        if (warp.kind == WarpView.Kind.STROKES && more.strokes.size < WarpView.MOST) change(more.copy(strokes = more.strokes + Stroke(x, y, x, y, warp.reach)), true) else a.show()
    }

    /** Sets all controls to the grade. */
    fun fill(tab: Int, wheelsTab: Int) {
        val g = grade; val m = g.more
        fun set(s: Slider, v: Float) { if (s.value != v) s.value = v }
        wayButton.visibility = if (tab == wheelsTab) View.VISIBLE else View.GONE
        (way.label + "  ▾").let { if (wayButton.text.toString() != it) wayButton.text = it }
        for (i in 0 until wheelPages.childCount) wheelPages.getChildAt(i).visibility = if (i == way.ordinal) View.VISIBLE else View.GONE
        listOf(g.lift, g.gamma, g.gain, g.offset).forEachIndexed { i, w -> if (bars[i].value != w) bars[i].value = w }
        if (logWheel.name != tones[tone]) { logWheel.name = tones[tone]; toneButton.text = "${tones[tone]}  ▾" }
        if (logWheel.value != m.logs[tone]) logWheel.value = m.logs[tone]
        val z = m.zones[zone]
        if (zoneWheel.name != Zone.NAMES[zone]) { zoneWheel.name = Zone.NAMES[zone]; zoneButton.text = "${Zone.NAMES[zone]}  ▾" }
        if (zoneWheel.value != z.wheel) zoneWheel.value = z.wheel
        zoneSliders.forEachIndexed { i, (s, get) -> set(s, get(z)); s.visibility = if (i > 0 && zone == 6) View.GONE else View.VISIBLE }
        zoneSliders[1].first.rest = Zone.ALL[zone].edge
        (effects + logRange + boost + axis).forEach { (s, get) -> set(s, get(m)) }
        mixer.forEachIndexed { i, s -> s.rest = if (i == row) 1f else 0f; set(s, m.mixer[row * 3 + i]) }
        rowButtons.forEachIndexed { i, b -> a.mark(b, i == row) }; a.mark(keepLight, m.keepLight)
        if (warp.value != m) warp.value = m
        kinds.forEachIndexed { i, b -> a.mark(b, warp.kind.ordinal == i) }
        val k = warp.kind
        axis.first.visibility = if (k == WarpView.Kind.LIGHT) View.VISIBLE else View.GONE; reach.visibility = if (k == WarpView.Kind.STROKES) View.VISIBLE else View.GONE
        m.strokes.lastOrNull()?.let { warp.reach = it.reach; set(reach, it.reach) }
        val t = when (k) { WarpView.Kind.HUE -> "Drag a point to move that color. Outward is stronger, around changes the hue. Double-tap puts a point back."; WarpView.Kind.LIGHT -> "Across is color, up is brightness. Drag a point to make that color stronger or brighter."
            else -> "Drag from one color to another. A stroke without a length holds its color. Double-tap a stroke to remove it." }
        if (hint.text.toString() != t) hint.text = t
        a.mark(pickButton, a.warping); (if (a.warping) "Tap the picture…" else "Find a color").let { if (pickButton.text.toString() != it) pickButton.text = it }
    }
}
