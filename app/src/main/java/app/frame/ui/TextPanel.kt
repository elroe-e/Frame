package app.frame.ui

import android.app.AlertDialog
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.frame.Act
import app.frame.Anchor
import app.frame.Backing
import app.frame.By
import app.frame.Dress
import app.frame.Lane
import app.frame.Segment
import app.frame.Side
import app.frame.Stage
import app.frame.Style
import app.frame.Title
import app.frame.Words
import app.frame.lettered
import app.frame.newId
import app.frame.value
import app.frame.titled
import app.frame.text.Fonts
import app.frame.text.Lettering

/** The words of a title or a line of subtitles, how they look, where they stand and how they come and go. */
class TextPanel(private val a: MainActivity, /** Text that is not a title on the timeline but belongs to something of a clip. */ private val other: Other? = null) {
    interface Other {
        val piece: Segment?
        val title: Title?
        /** The size of the picture that it is in. */
        val size: Pair<Int, Int>
        fun change(done: Boolean, f: (Title) -> Title)
    }
    /** The block of the title that is being set up. */
    private var chosen: String? = null
    private val piece: Segment? get() = if (other != null) other.piece?.takeIf { other.title != null } else a.pictures().singleOrNull()?.takeIf { it.titled }
    private val text: Title? get() = if (other != null) other.title else piece?.title
    private val lane: Lane? get() = if (other != null) null else piece?.let { a.line.laneOf(it.id) }
    /** Subtitles get their looks from the track, and only the words are their own. */
    private val captions get() = lane?.caps != null
    private val words: Words? get() = lane?.caps ?: text?.let { t -> t.texts.firstOrNull { it.id == chosen } ?: t.texts.firstOrNull() }

    private fun words(done: Boolean, f: (Words) -> Words) {
        val w = words ?: return; val l = lane
        if (l?.caps != null) a.apply(a.line.copy(lanes = a.line.lanes.map { if (it.id == l.id) it.copy(caps = f(it.caps!!)) else it }), done)
        else title(done) { it.change(w.id, f) }
    }
    private fun style(done: Boolean, f: (Style) -> Style) = words(done) { it.copy(style = f(it.style)) }
    private fun title(done: Boolean, f: (Title) -> Title) { if (other != null) return other.change(done, f); val s = piece ?: return; a.apply(a.line.change(s.id) { it.copy(title = f(it.title!!)) }, done) }

    private class Row(val slider: Slider, val get: (Words) -> Float, val on: (Words) -> Boolean)
    private val percent = { v: Float -> "%.0f%%".format(v * 100) }
    private fun row(n: String, lo: Float, hi: Float, rest: Float, show: (Float) -> String, get: (Words) -> Float, on: (Words) -> Boolean = { true }, set: Words.(Float) -> Words) = Row(Slider(a, n, lo, hi, rest, show) { v, end -> words(end) { it.set(v) } }, get, on)
    private fun look(n: String, lo: Float, hi: Float, rest: Float, show: (Float) -> String, get: (Style) -> Float, on: (Style) -> Boolean = { true }, set: Style.(Float) -> Style) = row(n, lo, hi, rest, show, { get(it.style) }, { on(it.style) }) { copy(style = style.set(it)) }

    private val letters = listOf(
        look("Size", .015f, .5f, .1f, { "%.1f%%".format(it * 100) }, { it.size }) { copy(size = it) },
        look("Between letters", -.1f, 1f, 0f, percent, { it.spacing }) { copy(spacing = it) },
        look("Between lines", .5f, 2.5f, 1f, { "%.2f×".format(it) }, { it.leading }) { copy(leading = it) },
    )
    private val outline = listOf(look("Outline", 0f, .4f, 0f, percent, { it.stroke }) { copy(stroke = it) })
    private val shadow = listOf(
        look("Shadow", 0f, 1f, 0f, percent, { it.shadow }) { copy(shadow = it) },
        look("Shadow softness", 0f, .6f, .08f, percent, { it.shadowSoft }, { it.shadow > 0 }) { copy(shadowSoft = it) },
        look("Shadow distance", 0f, .4f, .05f, percent, { it.shadowFar }, { it.shadow > 0 }) { copy(shadowFar = it) },
    )
    private val behind = { s: Style -> s.backing != Backing.NONE }
    private val back = listOf(
        look("Background strength", 0f, 1f, .6f, percent, { it.backShow }, behind) { copy(backShow = it) },
        look("Room around the text", 0f, 1f, .25f, percent, { it.backRoom }, behind) { copy(backRoom = it) },
        look("Round corners", 0f, 1f, .15f, percent, { it.backRound }, { behind(it) && it.backing != Backing.BAR }) { copy(backRound = it) },
    )
    private val place = listOf(
        row("Across", 0f, 1f, .5f, percent, { it.x }) { copy(x = it) },
        row("Down", 0f, 1f, .5f, percent, { it.y }) { copy(y = it) },
        row("Longest line", .05f, 1.5f, .9f, { "%.0f%% of the frame".format(it * 100) }, { it.width }) { copy(width = it) },
        row("Turn", -180f, 180f, 0f, { "%.0f°".format(it) }, { it.turn }) { copy(turn = it) },
        row("Bend", -1f, 1f, 0f, { "%+.0f".format(it * 100) }, { it.bend }) { copy(bend = it) },
    )
    private val sliders = letters + outline + shadow + back + place
    private val stages = listOf(true, false).map { come -> Slider(a, if (come) "Takes" else "Goes within", .1f, 5f, .6f, { "%.1f s".format(it) }) { v, end -> title(end) { t -> if (come) t.copy(come = t.come?.copy(lengthUs = (v * 1e6).toLong())) else t.copy(go = t.go?.copy(lengthUs = (v * 1e6).toLong())) } } }

    val page: LinearLayout = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(12)) }
    private var shown: Any? = null

    /** Letters on a color that can be read. */
    private fun swatch(n: String, c: Int, f: (Int, Boolean) -> Unit) = a.button("$n  #%06X".format(c)) { val id = piece?.id; colorDialog(a, n, c) { v, done -> if (piece?.id == id) f(v, done) } }.apply {
        textSize = 13f; background = a.shape(c or 0xFF000000.toInt()); setTextColor(if ((c shr 8 and 255) + (c shr 16 and 255) / 2 > 190) Ui.BG else Ui.TEXT) }
    private fun beside(vararg v: View) = page.addView(LinearLayout(a).apply { v.forEach { addView(it, LinearLayout.LayoutParams(0, a.dp(42), 1f).apply { setMargins(a.dp(3), a.dp(3), a.dp(3), a.dp(3)) }) } })
    private fun add(l: List<Row>) = l.forEach { page.addView(it.slider, MATCH_PARENT, WRAP_CONTENT) }
    private fun note(s: String) = page.addView(a.words(s, 12f, Ui.DIM).apply { setPadding(a.dp(6), a.dp(5), a.dp(6), a.dp(2)) })

    fun fill() {
        val s = piece ?: return; val t = text ?: return; val w = words ?: return; val c = captions
        chosen = if (c) null else w.id
        for (r in sliders) { r.get(w).let { if (r.slider.value != it) r.slider.value = it }; (if (r.on(w)) View.VISIBLE else View.GONE).let { if (r.slider.visibility != it) r.slider.visibility = it } }
        for ((i, x) in listOf(t.come, t.go).withIndex()) x?.let { y -> (y.lengthUs / 1e6f).let { if (stages[i].value != it) stages[i].value = it } }
        val y = w.style
        // Everything but what the sliders show themselves.
        val key = listOf(s.id, c, t.texts.map { it.id to it.words }, w.id, w.hold, y.font, y.weight, y.italic, y.under, y.color, y.second, y.angle, y.side, y.stroke > 0, y.strokeColor, y.shadow > 0, y.shadowColor, y.backing, y.backColor, t.come?.copy(lengthUs = 0), t.go?.copy(lengthUs = 0), t.roll, a.project.titles.size)
        if (key == shown) return
        shown = key
        page.removeAllViews()
        if (c) note("The words belong to this line. The looks below are for the whole track.")
        else a.options(t.texts.mapIndexed { i, x -> Triple(x.words.replace('\n', ' ').trim().take(18).ifEmpty { "Text ${i + 1}" }, x.id == w.id) { chosen = x.id; shown = null; a.show() } } + Triple("+ Text", false) { more() }, page, 3)
        page.addView(a.button((if (c) t.texts.first().words else w.words).ifBlank { "Tap to write" }) { write() }.apply { contentDescription = "Edit the words"; maxLines = 3; textSize = 16f; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8)) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(a.dp(3), a.dp(4), a.dp(3), a.dp(4)) })

        a.options(listOf(Triple("Font: ${Fonts.name(y.font)}", false) { fonts() }), page, 1)
        a.options(WEIGHTS.map { (n, v) -> Triple(n, y.weight == v) { style(true) { it.copy(weight = v) } } }, page, 5)
        a.options(listOf(Triple("Italic", y.italic) { style(true) { it.copy(italic = !it.italic) } }, Triple("Underline", y.under) { style(true) { it.copy(under = !it.under) } }), page)
        a.options(Side.entries.map { v -> Triple(v.label, y.side == v) { style(true) { it.copy(side = v) } } }, page, 3)
        add(letters)

        val second = y.second
        if (second == null) beside(swatch("Color", y.color) { v, done -> style(done) { it.copy(color = v) } }, a.button("Blend into another") { style(true) { it.copy(second = 0xF2A33A) } }.apply { textSize = 13f })
        else {
            beside(swatch("From", y.color) { v, done -> style(done) { it.copy(color = v) } }, swatch("To", second) { v, done -> style(done) { it.copy(second = v) } }, a.button("One color") { style(true) { it.copy(second = null) } }.apply { textSize = 13f })
            a.options(DIRECTIONS.map { (v, n) -> Triple(n, y.angle == v) { style(true) { it.copy(angle = v) } } }, page, 6)
        }
        add(outline); if (y.stroke > 0) beside(swatch("Outline", y.strokeColor) { v, done -> style(done) { it.copy(strokeColor = v) } })
        add(shadow); if (y.shadow > 0) beside(swatch("Shadow", y.shadowColor) { v, done -> style(done) { it.copy(shadowColor = v) } })
        a.section("Background", page)
        a.options(Backing.entries.map { v -> Triple(v.label, y.backing == v) { style(true) { it.copy(backing = v) } } }, page, 4)
        if (y.backing != Backing.NONE) beside(swatch("Background", y.backColor) { v, done -> style(done) { it.copy(backColor = v) } })
        add(back)
        a.section("Place", page)
        note("Drag the text in the picture. Two fingers make it larger and turn it.")
        add(place)
        a.options(Anchor.entries.map { v -> Triple(v.label, w.hold == v) { hold(v) } }, page, 3)
        if (!c) {
            for ((i, x) in listOf(t.come, t.go).withIndex()) {
                a.section(if (i == 0) "How it comes" else "How it goes", page)
                fun set(f: (Stage?) -> Stage?) = title(true) { if (i == 0) it.copy(come = f(it.come), roll = false) else it.copy(go = f(it.go), roll = false) }
                a.options(listOf(Triple("At once", x == null) { set { null } }) + Act.entries.map { v -> Triple(if (i == 1) GOES[v] ?: v.label else v.label, x?.act == v) { set { (it ?: Stage()).copy(act = v, by = if (v == Act.TYPE) By.LETTER else it?.by ?: By.ALL) }; if (i == 0) replay() } }, page, 5)
                if (x != null) {
                    if (x.act != Act.TYPE) a.options(By.entries.map { v -> Triple(v.label, x.by == v) { set { it?.copy(by = v) }; if (i == 0) replay() } }, page, 2)
                    page.addView(stages[i], MATCH_PARENT, WRAP_CONTENT)
                    if (x.act != Act.TYPE) a.options(listOf(Triple("Movement: ${easeName(x.ease)}", false) { easeDialog(a, x.ease) { e -> set { it?.copy(ease = e) } } }), page, 1)
                }
            }
            a.options(listOf(Triple("Roll upwards, like credits", t.roll) { title(true) { it.copy(roll = !it.roll, come = null, go = null) } }), page, 1)
        }
        a.section(if (c) "This look" else "This title", page)
        a.options(listOfNotNull(
            if (c) null else Triple("Use a template…", false) { templates(a) { new -> title(true) { old -> new.copy(texts = new.texts.mapIndexed { i, x -> old.texts.getOrNull(i)?.let { o -> x.written(o.words) } ?: x }) } } },
            if (c) null else Triple("Keep as my template…", false) { a.ask("Name of the template", t.name) { n -> a.project.keepTitle(n, text ?: return@ask); a.toast("Kept. It is in the list of + Title."); a.show() } },
            if (!c && t.texts.size > 1) Triple("Delete this text", false) { title(true) { x -> x.copy(texts = x.texts.filter { it.id != w.id }) } } else null,
        ), page)
        if (c) a.options(listOf(Triple("Usual look of subtitles", false) { words(true) { app.frame.CAPTIONS } }), page, 1)
    }

    /** Plays the beginning, to see what was chosen. */
    private fun replay() { val s = piece ?: return; a.seekTo(s.startUs); a.play(true) }

    private fun more() {
        val t = text ?: return; val from = words ?: Words("", ""); val id = newId()
        title(true) { it.copy(texts = it.texts + Words(id, "Text", from.style, y = if (t.texts.any { x -> x.y in .4f..<.6f }) .75f else .5f, width = from.width)) }
        chosen = id; shown = null; a.show(); write()
    }

    /** Another edge is held, and nothing moves by that. */
    private fun hold(v: Anchor) {
        val l = lettering() ?: return; val w = words ?: return; val o = l.outline(w.id)
        words(true) { x -> if (o == null || x.turn != 0f) x.copy(hold = v) else x.copy(hold = v, y = when (v) { Anchor.TOP -> o[1]; Anchor.BOTTOM -> o[5]; Anchor.MIDDLE -> (o[1] + o[5]) / 2 }) }
    }

    // ---- Writing ----

    /** Shows the words in a window at the lower edge, so that the picture stays in view above it. */
    fun write() {
        val s = piece ?: return; val c = captions; val w = if (c) text!!.texts.first() else words ?: return
        // Text that is still on its way cannot be seen.
        text!!.let { t -> val x = a.posUs - s.startUs; val first = minOf(t.come?.lengthUs ?: 0, s.lengthUs / 2); if (t.roll) { } else if (x < first || a.posUs >= s.endUs - (t.go?.lengthUs ?: 0)) a.seekTo(a.line.rate.snap(s.startUs + first)) }
        var now = w; var quiet = false; var kept = false
        fun show(done: Boolean) = title(done) { x -> x.change(w.id) { o -> o.copy(words = now.words, spans = now.spans, style = now.style) } }
        val field = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            setText(w.words); setSelection(0, w.words.length); minLines = 2; maxLines = 5; gravity = Gravity.TOP; hint = "Write here"; contentDescription = "The words"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable) { if (!quiet && e.toString() != now.words) { now = now.written(e.toString()); show(false) } }
            })
        }
        /** Changes the chosen letters, or all of them. In subtitles the file's own marks do that. */
        fun dress(one: (Dress) -> Dress, all: (Style) -> Style, tag: Pair<String, String>?) {
            val p = minOf(field.selectionStart, field.selectionEnd); val q = maxOf(field.selectionStart, field.selectionEnd)
            if (c) { if (tag == null) return; val (i, j) = if (q > p) p to q else 0 to field.text.length; field.text.insert(j, tag.second); field.text.insert(i, tag.first); return }
            now = if (q > p && !(p == 0 && q == now.words.length)) now.dressed(p, q, one) else now.copy(style = all(now.style))
            show(false)
        }
        fun at() = now.dressAt(minOf(field.selectionStart, field.selectionEnd).coerceIn(0, maxOf(0, now.words.length - 1)))
        fun small(n: String, name: String, f: () -> Unit) = a.button(n) { f() }.apply { textSize = 14f; contentDescription = name; tooltipText = name; minimumWidth = 0; setPadding(0, 0, 0, 0) }
        val bar = LinearLayout(a).apply {
            fun put(v: TextView, wide: Float = 1f) = addView(v, LinearLayout.LayoutParams(0, a.dp(38), wide).apply { setMargins(a.dp(2), a.dp(6), a.dp(2), 0) })
            put(small("B", "Bold") { val on = (at().weight ?: now.style.weight) < 700; dress({ it.copy(weight = if (on) 800 else 400) }, { it.copy(weight = if (on) 800 else 400) }, "<b>" to "</b>") }.apply { typeface = android.graphics.Typeface.DEFAULT_BOLD })
            put(small("I", "Italic") { val on = !(at().italic ?: now.style.italic); dress({ it.copy(italic = on) }, { it.copy(italic = on) }, "<i>" to "</i>") }.apply { setTypeface(android.graphics.Typeface.SERIF, android.graphics.Typeface.ITALIC) })
            put(small("U", "Underline") { val on = !(at().under ?: now.style.under); dress({ it.copy(under = on) }, { it.copy(under = on) }, "<u>" to "</u>") }.apply { paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG })
            put(small("Color", "Color of the letters") {
                val p = field.selectionStart; val q = field.selectionEnd; val from = now
                colorDialog(a, "Color of the letters", at().color ?: now.style.color) { v, done ->
                    if (c) { if (done) "#%06x".format(v).let { x -> field.setSelection(p, q); dress({ it }, { it }, "<font color=\"$x\">" to "</font>") } }
                    else { now = from; field.setSelection(p, q); dress({ it.copy(color = v) }, { it.copy(color = v) }, null) }
                }
            }, 1.6f)
            if (!c) {
                put(small("A−", "Smaller") { dress({ it.copy(size = ((it.size ?: 1f) / 1.15f).coerceAtLeast(.2f)) }, { it.copy(size = (it.size / 1.15f).coerceAtLeast(.015f)) }, null) })
                put(small("A+", "Larger") { dress({ it.copy(size = ((it.size ?: 1f) * 1.15f).coerceAtMost(5f)) }, { it.copy(size = (it.size * 1.15f).coerceAtMost(.5f)) }, null) })
                put(small("Plain", "As the rest") { val p = minOf(field.selectionStart, field.selectionEnd); val q = maxOf(field.selectionStart, field.selectionEnd); now = if (q > p) now.dressed(p, q) { Dress(it.from, it.to) } else now.copy(spans = emptyList()); show(false) }, 1.6f)
            }
        }
        val d = AlertDialog.Builder(a).setView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(a.dp(14), a.dp(10), a.dp(14), 0)
            addView(field, MATCH_PARENT, WRAP_CONTENT); addView(bar, MATCH_PARENT, WRAP_CONTENT)
            addView(a.words("Choose letters to change only those.", 12f, Ui.DIM).apply { setPadding(a.dp(2), a.dp(6), 0, 0) })
        }).setPositiveButton("Done") { _, _ -> kept = true; if (a.line[s.id] != null) show(true) }.setNegativeButton("Cancel", null)
            .setOnDismissListener { quiet = true; if (!kept && a.line[s.id] != null) a.apply(a.project.document.timeline, false) }.create()
        d.window?.apply { setGravity(Gravity.BOTTOM); clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE) }
        d.show(); field.requestFocus()
    }

    private fun fonts() {
        val now = words?.style?.font ?: return; val own = Fonts.own(); val id = piece?.id
        val l = own + Fonts.USUAL + Fonts.phone
        val list = object : android.widget.ArrayAdapter<String>(a, android.R.layout.simple_list_item_1, l.map { it.second }) {
            override fun getView(i: Int, old: View?, g: android.view.ViewGroup) = (super.getView(i, old, g) as TextView).apply { typeface = Fonts.of(l[i].first, 400, false); textSize = 18f; setTextColor(if (l[i].first == now) Ui.ACCENT else Ui.TEXT) }
        }
        AlertDialog.Builder(a).setTitle("Font").setAdapter(list) { _, i -> style(true) { it.copy(font = l[i].first) } }
            .setNeutralButton("Import a font…") { _, _ -> a.pickAny { u ->
                runCatching { Fonts.add(a.contentResolver.openInputStream(u)!!.use { it.readBytes() }, a.nameOf(u)) }
                    .onSuccess { n -> if (piece?.id == id) style(true) { it.copy(font = n) } }.onFailure { a.say("That file is not a font that Android can read. Use a .ttf or .otf file.") } } }
            .setNegativeButton("Cancel", null).show()
    }

    // ---- In the picture ----

    private var laid: Pair<Any, Lettering>? = null
    private fun lettering(): Lettering? {
        val s = piece ?: return null; val t = if (other != null) other.title!! else lane!!.lettered(s) ?: return null; val size = other?.size ?: (a.line.width to a.line.height)
        val k = Triple(t, size, 0); return (laid?.takeIf { it.first == k } ?: (k to Lettering(t, size))).also { laid = it }.second
    }
    /** The corners of the chosen text, in shares of the frame. */
    fun outline(): FloatArray? = words?.let { lettering()?.outline(it.id) }
    /** Chooses the text under a finger. */
    fun tapped(x: Float, y: Float): Boolean {
        val id = lettering()?.at(x, y) ?: return false
        if (captions || id == words?.id) write() else { chosen = id; shown = null; a.show() }
        return true
    }

    private var from: Words? = null
    /** Fingers move, enlarge and turn the text, counted from where they came down. */
    fun placed(scale: Float, x: Float, y: Float, turn: Float, done: Boolean) {
        val w = from ?: words?.also { from = it; if (a.playing) a.seekTo(a.posUs) } ?: return; val zoom = if (other != null) 1f else piece?.pose?.let { p -> if (p.plain) 1f else piece!!.value(app.frame.Prop.ZOOM, a.posUs) } ?: 1f
        fun rest(v: Float) = if (kotlin.math.abs(v - .5f) < .012f) .5f else v
        words(done) { n -> n.copy(
            x = if (x == 0f && y == 0f) n.x else rest(w.x + x / zoom).coerceIn(-.2f, 1.2f), y = if (x == 0f && y == 0f) n.y else rest(w.y + y / zoom).coerceIn(-.2f, 1.2f),
            style = if (scale == 1f) n.style else n.style.copy(size = (w.style.size * scale).coerceIn(.015f, .5f)),
            turn = if (kotlin.math.abs(turn) > 4) (w.turn + turn).let { v -> val r = Math.round(v / 90) * 90f; if (kotlin.math.abs(v - r) < 3) r else v }.let { ((it + 180) % 360 + 360) % 360 - 180 } else n.turn) }
        if (done) from = null
    }

    companion object {
        private val WEIGHTS = listOf("Light" to 300, "Normal" to 400, "Medium" to 500, "Bold" to 700, "Heavy" to 900)
        val DIRECTIONS = listOf(0f to "→", 90f to "↓", 180f to "←", 270f to "↑", 45f to "↘", 135f to "↙")
        /** What the ways to come are called when it goes. */
        private val GOES = mapOf(Act.RISE to "Sink", Act.FALL to "Lift", Act.LEFT to "To the left", Act.RIGHT to "To the right", Act.GROW to "Shrink", Act.SHRINK to "Grow", Act.BLUR to "Blur")

        /** Shows the templates as they look, own ones first. */
        fun templates(a: MainActivity, use: (Title) -> Unit) {
            val own = a.project.titles; val all = own + Title.TEMPLATES; val size = (if (a.line.width > 0) a.line.width to a.line.height else 1920 to 1080)
            val h = if (size.first >= size.second) 84 else 132; val w = h * size.first / size.second
            lateinit var d: AlertDialog
            val rows = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(14), a.dp(6), a.dp(14), 0)
                all.chunked(if (w > 100) 2 else 3).forEach { r -> addView(LinearLayout(a).apply {
                    r.forEach { (n, t) -> addView(LinearLayout(a).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; contentDescription = "Template $n"; setPadding(0, a.dp(6), 0, a.dp(6))
                        addView(android.widget.ImageView(a).apply { background = a.shape(0xFF3A3F4A.toInt(), 4); setImageBitmap(Lettering(t, size).let { l -> l.picture(a.dp(w), a.dp(h), if (t.roll) l.moment(4, 10) else Lettering.Moment(1f, 1f, -1f)) }) }, a.dp(w), a.dp(h))
                        addView(a.words(n, 12f).apply { maxLines = 1; gravity = Gravity.CENTER; setPadding(0, a.dp(2), 0, 0) })
                        setOnClickListener { d.dismiss(); use(t.copy(texts = t.texts.map { it.copy(id = newId()) })) }
                        if (own.any { it.first == n && it.second === t }) setOnLongClickListener { AlertDialog.Builder(a).setMessage("Delete the template \"$n\"?").setPositiveButton("Delete") { _, _ -> a.project.dropTitle(n); d.dismiss() }.setNegativeButton("Cancel", null).show(); true }
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
                }) }
                if (own.isNotEmpty()) addView(a.words("Hold one of your own templates to delete it.", 12f, Ui.DIM))
            }
            d = AlertDialog.Builder(a).setTitle("Titles").setView(android.widget.ScrollView(a).apply { addView(rows) }).setNegativeButton("Cancel", null).show()
        }
    }
}
