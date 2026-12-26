package app.frame.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.frame.Lane
import app.frame.Timeline
import app.frame.nameOf
import app.frame.newId
import app.frame.sound.Biquad
import app.frame.sound.Bus
import app.frame.sound.Channel
import app.frame.sound.Effect
import app.frame.sound.Fx
import app.frame.sound.Setting
import app.frame.sound.Strip
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

/** The effects of a clip, a track, a submix or the whole mix. [get] is null when there is nothing to set up. */
class StripEditor(private val a: MainActivity, private val fader: Boolean, private val get: () -> Strip?, private val set: (Strip, Boolean) -> Unit) {
    val page = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, a.dp(8)) }
    /** Which effect's settings are open, and which of the equalizer's bands. */
    private var open: Fx? = null
    private var band = 2
    private var built: Any? = null
    private var rows: List<Triple<Slider, Effect, Int>> = emptyList()
    private var graph: EqView? = null
    private val level = Slider(a, "Fader", 0f, 1f, place(0f), { level(at(it)) }) { v, end -> get()?.let { set(it.copy(db = tidy(at(v))), end) } }
    private val side = Slider(a, "Left and right", -1f, 1f, 0f, ::sideName) { v, end -> get()?.let { set(it.copy(pan = if (abs(v) < .04f) 0f else v), end) } }

    private fun unit(f: Fx, done: Boolean, g: (Effect) -> Effect) { val s = get() ?: return; val u = s[f] ?: return; set(s.with(g(u)), done) }

    fun fill() {
        val s = get() ?: return
        val key = listOf(s.units.map { it.fx to it.on }, open, band, s[Fx.EQ]?.v?.filterIndexed { i, _ -> i % 4 == 0 })
        if (key != built) build(s) else for ((r, u, i) in rows) { val v = s[u.fx]!!.v[i]; val x = u.fx.settings[i].to(v); if (r.value != x) r.value = x }
        built = key
        if (fader) place(s.db).let { if (level.value != it) level.value = it }
        if (side.value != s.pan) side.value = s.pan
        s[Fx.EQ]?.let { graph?.set(it.v, band) }
    }

    private fun build(s: Strip) {
        page.removeAllViews(); val all = ArrayList<Triple<Slider, Effect, Int>>(); graph = null
        if (fader) page.addView(level)
        page.addView(side)
        val top = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), 0, a.dp(8), 0) }
        a.options(listOf(Triple("+ Effect", false) { add() }, Triple("Ready-made…", false) { ready() }), top); page.addView(top)
        for (u in s.units) {
            page.addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(2))
                addView(a.button(if (u.on) "On" else "Off") { unit(u.fx, true) { it.copy(on = !it.on) } }.apply { a.mark(this, u.on); textSize = 12f; contentDescription = "${u.fx.label} ${if (u.on) "on" else "off"}" }, LinearLayout.LayoutParams(a.dp(48), a.dp(34)))
                addView(a.words(u.fx.label + if (open == u.fx) "  ▴" else "  ▾", 14f).apply { setPadding(a.dp(12), 0, 0, 0); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { open = if (open == u.fx) null else u.fx; fill() } }, LinearLayout.LayoutParams(0, a.dp(40), 1f))
                if (open == u.fx) addView(a.button("Remove") { get()?.let { set(it.without(u.fx), true) } }.apply { textSize = 12f; contentDescription = "Remove ${u.fx.label}" }, LinearLayout.LayoutParams(a.dp(76), a.dp(34)))
            })
            if (open != u.fx) continue
            page.addView(a.words(u.fx.says, 12f, Ui.DIM).apply { setPadding(a.dp(16), a.dp(2), a.dp(16), a.dp(2)) })
            fun slider(i: Int, x: Setting, name: String = x.name) = Slider(a, name, x.to(x.lo), x.to(x.hi), x.to(x.rest), { x.show(x.from(it)) }) { v, end -> unit(u.fx, end) { it.with(i, x.from(v)) } }.also { it.value = x.to(u.v[i]); all += Triple(it, u, i); page.addView(it) }
            if (u.fx != Fx.EQ) { u.fx.settings.forEachIndexed { i, x -> slider(i, x) }; continue }
            graph = EqView(a) { b, v, end -> if (b != band) { band = b; fill() }; unit(Fx.EQ, end) { v } }.also { g -> g.onPick = { band = it; fill() }; page.addView(g, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(150)).apply { setMargins(a.dp(12), a.dp(4), a.dp(12), a.dp(4)) }) }
            val bands = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), 0, a.dp(8), 0) }
            a.options(Fx.BANDS.mapIndexed { i, n -> Triple(n, i == band) { band = i; fill() } }, bands, 3); page.addView(bands)
            val on = u.v[band * 4] >= .5f
            val turn = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), 0, a.dp(8), 0) }
            a.options(listOf(Triple(if (on) "This band is on" else "This band is off", on) { unit(Fx.EQ, true) { it.with(band * 4, if (on) 0f else 1f) } }), turn, 1); page.addView(turn)
            if (on) for (k in 1..3) if (k != 2 || band in 1..4) slider(band * 4 + k, u.fx.settings[band * 4 + k])
        }
        if (s.units.isEmpty()) page.addView(a.words("No effects yet.", 12f, Ui.DIM).apply { setPadding(a.dp(16), a.dp(6), a.dp(16), 0) })
        rows = all
    }

    private fun add() {
        val s = get() ?: return; val l = Fx.entries.filter { s[it] == null }
        if (l.isEmpty()) return a.toast("All effects are in use here already.")
        AlertDialog.Builder(a).setTitle("Add an effect").setItems(l.map { it.label }.toTypedArray()) { _, i -> open = l[i]; get()?.let { set(it.with(Effect(l[i])), true) } }.setNegativeButton("Cancel", null).show()
    }

    private fun ready() {
        val l = Strip.PRESETS
        AlertDialog.Builder(a).setTitle("Ready-made sounds").setItems((l.map { it.first } + "No effects").toTypedArray()) { _, i ->
            val s = get() ?: return@setItems; val p = l.getOrNull(i)?.second
            set(s.copy(units = p?.units ?: emptyList(), db = if (fader && p != null && p.db != 0f) p.db else s.db), true)
        }.setNegativeButton("Cancel", null).show()
    }

    companion object {
        /** Where a loudness stands on a fader, from 0 to 1. The upper part, where the ear is needed, takes most of the way. */
        fun place(db: Float) = ((db.coerceIn(Strip.LOW, Strip.HIGH) - Strip.LOW) / (Strip.HIGH - Strip.LOW)).pow(1.6f)
        fun at(x: Float) = Strip.LOW + (Strip.HIGH - Strip.LOW) * x.coerceIn(0f, 1f).pow(1 / 1.6f)
        fun tidy(db: Float) = if (abs(db) < .35f) 0f else Math.round(db * 10) / 10f
        fun level(db: Float) = if (db <= Strip.LOW + .5f) "Silent" else tidy(db).let { if (it == 0f) "0.0 dB" else "%+.1f dB".format(it) }
        fun sideName(v: Float) = if (abs(v) < .04f) "Middle" else "%.0f%% %s".format(abs(v) * 100, if (v < 0) "left" else "right")
        private fun Setting.to(v: Float) = if (doubles) log2(v) else v
        private fun Setting.from(v: Float) = (if (doubles) 2f.pow(v) else v).let { if (unit == "#") Math.round(it).toFloat() else it }.coerceIn(lo, hi)
    }
}

/** What an equalizer does to every pitch. Its bands are points that can be dragged; a tap picks one. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class EqView(c: Context, private val onChange: (Int, Effect, Boolean) -> Unit) : Control(c) {
    var onPick: (Int) -> Unit = {}
    private var v: List<Float> = emptyList()
    private var picked = 0
    private var held = -1; private var moved = false
    private var downX = 0f; private var downY = 0f
    private val path = Path()

    fun set(v: List<Float>, band: Int) { if (v == this.v && band == picked) return; this.v = v; picked = band; contentDescription = "Equalizer, ${Fx.BANDS[band]} chosen"; invalidate() }

    private fun x(hz: Float) = width * (log2(hz / 20f) / log2(1000f))
    private fun hz(x: Float) = 20f * 2f.pow(x / width * log2(1000f))
    private fun y(db: Float) = height / 2f - db / 26f * height / 2
    private fun on(b: Int) = v[b * 4] >= .5f
    private fun gain(b: Int) = if (b in 1..4) v[b * 4 + 2] else 0f

    override fun onDraw(c: Canvas) {
        if (v.isEmpty()) return
        fill.color = Ui.BG; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 6 * d, 6 * d, fill)
        line.strokeWidth = d / 2; line.color = Ui.LINE
        for (f in listOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)) { c.drawLine(x(f), 0f, x(f), height.toFloat(), line); if (f in listOf(100f, 1000f, 10000f)) label(c, if (f < 1000) "100" else "${(f / 1000).toInt()}k", x(f) + 3 * d, height - 5 * d, Ui.DIM) }
        for (g in listOf(-12f, 0f, 12f)) c.drawLine(0f, y(g), width.toFloat(), y(g), line)
        val all = Biquad.bands(v); path.reset()
        val n = 120
        for (i in 0..n) { val px = width * i / n.toFloat(); val py = y(all.sumOf { it.at(hz(px).toDouble()) }.toFloat()).coerceIn(0f, height.toFloat()); if (i == 0) path.moveTo(px, py) else path.lineTo(px, py) }
        line.strokeWidth = 2 * d; line.color = Ui.ACCENT; c.drawPath(path, line)
        for (b in 0..5) if (on(b)) { fill.color = if (b == picked) Ui.ACCENT else Ui.TEXT; c.drawCircle(x(v[b * 4 + 1]), y(gain(b)), (if (b == picked) 8 else 6) * d, fill) }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        fun put(end: Boolean) { val u = Effect(Fx.EQ, true, v).with(held * 4 + 1, hz(e.x.coerceIn(0f, width.toFloat()))).let { if (held in 1..4) it.with(held * 4 + 2, ((height / 2f - e.y) / (height / 2f) * 26f).let { g -> if (abs(g) < .6f) 0f else g }) else it }; onChange(held, u, end) }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; moved = false
                held = (0..5).filter(::on).minByOrNull { b -> (x(v[b * 4 + 1]) - e.x).pow(2) + (y(gain(b)) - e.y).pow(2) }?.takeIf { b -> abs(x(v[b * 4 + 1]) - e.x) < 32 * d && abs(y(gain(b)) - e.y) < 32 * d } ?: -1
                if (held >= 0) { parent.requestDisallowInterceptTouchEvent(true); if (held != picked) onPick(held) }
            }
            MotionEvent.ACTION_MOVE -> if (held >= 0 && (moved || abs(e.x - downX) > slop || abs(e.y - downY) > slop)) { moved = true; put(false) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (moved) put(true); held = -1 }
        }
        return true
    }
}

/** A fader beside a meter. The bar shows what comes out, the thin line its highest point a moment ago. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class FaderView(c: Context, private val name: String, private val onChange: (Float, Boolean) -> Unit) : Control(c) {
    var db = 0f
        set(v) { if (field == v) return; field = v; contentDescription = "$name fader ${StripEditor.level(v)}"; invalidate() }
    private val now = FloatArray(2); private val top = FloatArray(2); private var down = 0f; private var over = false
    private var from = 0f; private var downX = 0f; private var downY = 0f; private var held = false
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { onChange(0f, true); return true }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { over = false; invalidate(); return true }
    })
    init { contentDescription = "$name fader +0.0 dB" }

    /** Shows a moment, or silence. The bars fall slowly, so that the eye can follow. */
    fun meter(peak: FloatArray?): Boolean {
        var still = true
        for (i in 0..1) { val v = StripEditor.place(20 * kotlin.math.log10(maxOf(1e-6f, peak?.get(i) ?: 0f))); val n = maxOf(v, now[i] - .035f, 0f); if (n != now[i]) still = false; now[i] = n; top[i] = maxOf(n, top[i] - .006f); if (top[i] > n) still = false; if ((peak?.get(i) ?: 0f) > 1f) over = true }
        val x = peak?.get(2) ?: 0f; if (x != down) still = false; down = x
        if (!still) invalidate()
        return !still
    }

    private val high get() = height - 40 * d
    private fun y(p: Float) = 10 * d + high * (1 - p)
    private val box = RectF()

    override fun onDraw(c: Canvas) {
        val mid = width * .36f; val m = width * .72f; val w = 7 * d
        line.strokeWidth = 3 * d; line.color = Ui.LINE; c.drawLine(mid, y(1f), mid, y(0f), line)
        line.strokeWidth = d; for (g in listOf(12f, 6f, 0f, -6f, -12f, -20f, -30f, -40f)) { val at = y(StripEditor.place(g)); line.color = if (g == 0f) Ui.TEXT else Ui.LINE; c.drawLine(mid - 9 * d, at, mid - 5 * d, at, line); c.drawLine(mid + 5 * d, at, mid + 9 * d, at, line) }
        for (i in 0..1) {
            val x = m + (i - .5f) * (w + 2 * d); fill.color = Ui.BG; c.drawRect(x - w / 2, y(1f), x + w / 2, y(0f), fill)
            // Green, then yellow from -12 dB and red from -3 dB up.
            var at = 0f; for ((to, color) in listOf(StripEditor.place(-12f) to GREEN, StripEditor.place(-3f) to YELLOW, 1f to RED)) { val b = minOf(now[i], to); if (b > at) { fill.color = color; c.drawRect(x - w / 2, y(b), x + w / 2, y(at), fill) }; at = to }
            if (top[i] > .01f) { line.color = Ui.TEXT; line.strokeWidth = d; c.drawLine(x - w / 2, y(top[i]), x + w / 2, y(top[i]), line) }
        }
        if (down < -.2f) { fill.color = Ui.ACCENT; val x = m + w + 5 * d; c.drawRect(x, y(1f), x + 2 * d, y(1f) + high * (-down / 24f).coerceAtMost(1f), fill) }
        if (over) { fill.color = RED; c.drawRect(m - w - d, 2 * d, m + w + d, 6 * d, fill) }
        val at = y(StripEditor.place(db)); box.set(mid - 13 * d, at - 8 * d, mid + 13 * d, at + 8 * d)
        fill.color = Ui.TEXT; c.drawRoundRect(box, 3 * d, 3 * d, fill); line.color = Ui.BG; line.strokeWidth = 2 * d; c.drawLine(box.left + 3 * d, at, box.right - 3 * d, at, line)
        label(c, StripEditor.level(db).removeSuffix(" dB"), width / 2f, height - 8 * d, if (db == 0f) Ui.DIM else Ui.ACCENT, Paint.Align.CENTER)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!held) taps.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; from = StripEditor.place(db); held = false }
            MotionEvent.ACTION_MOVE -> {
                if (!held && abs(e.y - downY) > slop && abs(e.y - downY) > abs(e.x - downX)) { held = true; downY = e.y; parent.requestDisallowInterceptTouchEvent(true) }
                if (held) onChange(StripEditor.tidy(StripEditor.at(from + (downY - e.y) / high)), false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (held) onChange(db, true); held = false }
        }
        return true
    }
    private companion object { val GREEN = 0xFF4CAF6A.toInt(); val YELLOW = 0xFFE0C040.toInt(); val RED = 0xFFE5534B.toInt() }
}

/** The Audio page: a strip with a fader for every track and submix, how loud it all is, and the effects of the one that was tapped. */
class MixerPage(private val a: MainActivity) {
    /** The strip whose effects are open, named like its [Channel]. */
    private var open: String? = null
    private var built: Any? = null
    private class Row(val key: String, val fader: FaderView, val effects: TextView, val buttons: List<TextView>)
    private var strips: List<Row> = emptyList()
    private val t get() = a.line

    private val loud = a.words("", 13f)
    private val headRow = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(16), a.dp(6), a.dp(10), a.dp(6))
        addView(loud, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(a.button("Loudness…") { a.loudness() }.apply { textSize = 13f }, LinearLayout.LayoutParams(WRAP_CONTENT, a.dp(36)).apply { marginEnd = a.dp(6) })
        addView(a.button("● Record", true) { a.voice.start() }.apply { textSize = 13f; contentDescription = "Record a voice-over" }, WRAP_CONTENT, a.dp(36))
    }
    private val desk = LinearLayout(a).apply { setPadding(a.dp(6), 0, a.dp(6), a.dp(4)) }
    private val deskHolder = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(desk, WRAP_CONTENT, MATCH_PARENT) }
    private val editor = StripEditor(a, true, { open?.let(::strip) }) { s, done -> open?.let { put(it, s, done) } }
    private val heading = a.words("", 15f)
    private val where = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), 0, a.dp(8), 0) }
    private val detail = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(8), a.dp(4), a.dp(8), 0)
            addView(a.button("‹ Mixer") { open = null; fill() }.apply { textSize = 13f }, WRAP_CONTENT, a.dp(36)); addView(heading.apply { setPadding(a.dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) })
        addView(ScrollView(a).apply { addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(editor.page); addView(where) }) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
    val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(headRow, MATCH_PARENT, WRAP_CONTENT); addView(deskHolder, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)); addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)) }

    private fun strip(key: String): Strip? = if (key == Channel.MAIN) t.main else t.buses.firstOrNull { it.id == key }?.strip ?: t.audio.firstOrNull { it.id == key }?.strip
    private fun put(key: String, s: Strip, done: Boolean) = a.apply(when {
        key == Channel.MAIN -> t.copy(main = s)
        t.buses.any { it.id == key } -> t.copy(buses = t.buses.map { if (it.id == key) it.copy(strip = s) else it })
        else -> t.lanes { if (it.id == key) it.copy(strip = s) else it }
    }, done)
    private fun lane(id: String, f: (Lane) -> Lane) = a.apply(t.lanes { if (it.id == id) f(it) else it }, true)

    fun fill() {
        if (open?.let(::strip) == null) open = null
        val o = open
        headRow.visibility = if (o == null) View.VISIBLE else View.GONE; deskHolder.visibility = if (o == null) View.VISIBLE else View.GONE; detail.visibility = if (o == null) View.GONE else View.VISIBLE
        if (o != null) { heading.text = name(o); editor.fill(); fillWhere(o) }
        val key = listOf(t.audio.map { Triple(it.id, t.nameOf(it), it.bus) }, t.buses.map { it.id to it.name })
        if (key != built) { built = key; build() }
        for (r in strips) {
            val s = strip(r.key) ?: continue
            r.fader.db = s.db
            val n = s.units.count { it.on }; r.effects.text = if (n == 0) "Effects" else if (n == 1) s.units.first { it.on }.fx.label else "$n effects"; r.effects.setTextColor(if (n == 0) Ui.DIM else Ui.ACCENT)
            t.audio.firstOrNull { it.id == r.key }?.let { l -> a.mark(r.buttons[0], !l.on); a.mark(r.buttons[1], l.solo) }
        }
        beat()
    }
    private fun name(key: String) = if (key == Channel.MAIN) "Main mix" else t.buses.firstOrNull { it.id == key }?.name ?: t.nameOf(t.audio.first { it.id == key })

    private fun build() {
        desk.removeAllViews(); val all = ArrayList<Row>()
        fun strip(key: String, lane: Lane?) {
            val n = name(key)
            fun small(s: String, says: String, f: () -> Unit) = a.button(s) { f() }.apply { textSize = 12f; minimumHeight = 0; setPadding(0, 0, 0, 0); contentDescription = says }
            val fader = FaderView(a, n) { v, end -> strip(key)?.let { put(key, it.copy(db = v), end) } }
            val fx = small("Effects", "Effects of $n") { open = key; fill() }.apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            val b = if (lane == null) emptyList() else listOf(small("M", "Mute $n") { lane(key) { it.copy(on = !it.on) } }, small("S", "Solo $n") { lane(key) { it.copy(solo = !it.solo) } })
            desk.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; background = a.shape(Ui.PANEL); setPadding(a.dp(5), a.dp(5), a.dp(5), 0)
                addView(a.words(n, 13f, if (lane == null) Ui.ACCENT else Ui.TEXT).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setOnClickListener { open = key; fill() } }, MATCH_PARENT, a.dp(22))
                addView(fx, MATCH_PARENT, a.dp(30))
                addView(LinearLayout(a).apply { b.forEach { addView(it, LinearLayout.LayoutParams(0, a.dp(30), 1f).apply { setMargins(a.dp(1), a.dp(3), a.dp(1), 0) }) }
                    if (b.isEmpty()) addView(a.words(if (key == Channel.MAIN) "" else "Submix", 11f, Ui.DIM).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(30)).apply { topMargin = a.dp(3) }) }, MATCH_PARENT, a.dp(34))
                addView(fader, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            }, LinearLayout.LayoutParams(a.dp(82), MATCH_PARENT).apply { setMargins(a.dp(3), 0, a.dp(3), 0) })
            all += Row(key, fader, fx, b)
        }
        strip(Channel.MAIN, null)
        for (b in t.buses) strip(b.id, null)
        for (l in t.audio) strip(l.id, l)
        desk.addView(a.button("+") { a.ask("New submix", "Submix ${t.buses.size + 1}") { n -> a.apply(t.copy(buses = t.buses + Bus(newId(), n)), true); a.toast("Open a track and choose \"Goes to $n\".") } }.apply { textSize = 18f; gravity = Gravity.CENTER; setPadding(0, 0, 0, 0); contentDescription = "New submix"; tooltipText = "New submix" }, LinearLayout.LayoutParams(a.dp(48), a.dp(56)).apply { setMargins(a.dp(3), 0, a.dp(3), 0) })
        strips = all
    }

    private var whereShown: Any? = null
    private fun fillWhere(key: String) {
        val l = t.audio.firstOrNull { it.id == key }; val b = t.buses.firstOrNull { it.id == key }
        val now = listOf(key, l?.bus, t.buses.map { it.id to it.name }); if (now == whereShown) return
        whereShown = now; where.removeAllViews()
        if (l != null && t.buses.isNotEmpty()) a.options((listOf(null to "Main mix") + t.buses.map { it.id to it.name }).map { (id, n) -> Triple("Goes to $n", l.bus == id) { lane(key) { it.copy(bus = id) } } }, where)
        if (b != null) a.options(listOf(Triple("Rename…", false) { a.ask("Rename submix", b.name) { n -> a.apply(t.copy(buses = t.buses.map { if (it.id == key) it.copy(name = n) else it }), true) } },
            Triple("Delete submix", false) { a.apply(t.copy(buses = t.buses.filter { it.id != key }).lanes { if (it.bus == key) it.copy(bus = null) else it }, true) }), where)
    }

    // ---- Meters ----

    private var beating = false
    private val tick = Runnable { beating = false; beat() }
    /** Goes on by itself as long as something plays or a bar still falls. */
    fun beat() {
        if (beating || !root.isShown) return
        val r = a.reading(); var alive = a.playing
        for (s in strips) if (s.fader.meter(r?.peaks?.get(s.key))) alive = true
        if (r != null) { fun lu(v: Float) = if (v < -70) "–" else "%.1f".format(v)
            loud.text = "${lu(r.short)} LUFS now\n${lu(r.whole)} since play, peak ${lu(r.truePeak)}" } else if (!a.playing && loud.text.isEmpty()) loud.text = ""
        if (alive) { beating = true; root.postOnAnimation(tick) }
    }
}

/** Tracks changed one by one. */
private fun Timeline.lanes(f: (Lane) -> Lane) = copy(lanes = lanes.map(f))
