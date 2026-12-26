package app.frame.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.frame.Decor
import app.frame.Posed
import app.frame.Segment
import app.frame.color.EffectType
import app.frame.color.Effects
import app.frame.color.Knob
import app.frame.color.Node
import app.frame.color.Tool
import app.frame.color.Use
import app.frame.color.inRow
import app.frame.gl.Compositor
import app.frame.posed
import app.frame.titled
import java.io.File
import kotlin.math.roundToInt

private fun column(a: MainActivity) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
private fun Int.floats() = listOf(16, 8, 0).map { (this shr it and 255) / 255f }
private fun List<Float>.color() = fold(0) { c, v -> c shl 8 or (v * 255).roundToInt().coerceIn(0, 255) }

/** The settings of one effect. [onPoint] is there where a place can be tapped in the picture. */
internal class EffectRows(private val a: MainActivity, private val onPoint: ((Knob) -> Unit)?, /** Where every setting has keyframes of its own. */ private val keys: Keys? = null, private val put: (String, List<Float>, Boolean) -> Unit) {
    interface Keys {
        /** What the button for a keyframe shows: nothing there, keyframes elsewhere, or one at the playhead. */
        fun at(knob: Knob): Int
        fun press(knob: Knob, view: View)
    }
    val view = column(a)
    private var type: Any? = null
    private val dots = ArrayList<Pair<TextView, Knob>>()
    private var now: Map<String, List<Float>> = emptyMap()
    private val sliders = ArrayList<Triple<Slider, Knob, Int>>()
    private var chosen: Any? = null

    private fun words(k: Knob, v: Float) = if (k.to >= 45) "%.0f°".format(v) else if (k.to <= 3 && k.from >= -3) (if (k.from < 0) "%+.0f%%" else "%.0f%%").format(v * 100) else "%.1f".format(v)

    fun fill(t: EffectType?, v: Map<String, List<Float>>) = fill(t, t?.knobs ?: emptyList(), t?.says ?: "", v)
    /** The settings [knobs] of something else, [t]. */
    fun fill(t: Any?, knobs: List<Knob>, says: String, v: Map<String, List<Float>>) {
        now = knobs.associate { k -> k.name to (v[k.name]?.takeIf { it.size == k.kind.size } ?: k.start) }
        val fixed = knobs.filter { it.kind == Knob.Kind.SWITCH || it.kind == Knob.Kind.CHOICE || it.kind == Knob.Kind.COLOR }.map { now[it.name] }
        if (t != type || fixed != chosen) build(t, knobs, says)
        type = t; chosen = fixed
        for ((s, k, i) in sliders) now.getValue(k.name)[i].let { if (s.value != it) s.value = it }
        for ((d, k) in dots) { val x = keys!!.at(k); val c = if (x == 2) "◆" else "◇"; if (d.text.toString() != c) { d.text = c; d.contentDescription = if (x == 2) "Keyframe of ${k.label}, here" else "Keyframe for ${k.label}" }; d.setTextColor(if (x > 0) Ui.ACCENT else Ui.TEXT) }
    }

    private fun build(t: Any?, knobs: List<Knob>, says: String) {
        view.removeAllViews(); sliders.clear(); dots.clear(); if (t == null) return
        val whole = view
        /** Puts the button for a keyframe beside a setting. */
        fun beside(k: Knob, v: View) {
            if (keys == null) { whole.addView(v, MATCH_PARENT, WRAP_CONTENT); return }
            val b = a.button("◇") { keys.press(k, it) }.apply { textSize = 13f; minimumHeight = 0; minimumWidth = 0; setPadding(0, 0, 0, 0); contentDescription = "Keyframe for ${k.label}" }; dots += b to k
            whole.addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; addView(v, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(b, LinearLayout.LayoutParams(a.dp(38), a.dp(34)).apply { marginEnd = a.dp(10) }) }, MATCH_PARENT, WRAP_CONTENT)
        }
        fun slider(k: Knob, name: String, i: Int) = Slider(a, name, k.from, k.to, k.start[i], { words(k, it) }) { x, end -> put(k.name, now.getValue(k.name).mapIndexed { n, o -> if (n == i) x else o }, end) }
            .also { sliders += Triple(it, k, i); if (i == 0) beside(k, it) else view.addView(it, MATCH_PARENT, WRAP_CONTENT) }
        fun row(k: Knob? = null) = column(a).apply { setPadding(a.dp(10), 0, a.dp(10), 0) }.also { if (k == null) view.addView(it, MATCH_PARENT, WRAP_CONTENT) else beside(k, it) }
        for (k in knobs) when (k.kind) {
            Knob.Kind.NUMBER -> slider(k, k.label, 0)
            Knob.Kind.POINT -> { slider(k, "${k.label}, across", 0); slider(k, "${k.label}, down", 1); if (onPoint != null) a.options(listOf(Triple("${k.label}: tap it in the picture", false) { onPoint.invoke(k) }), row(), 1) }
            Knob.Kind.SWITCH -> { val on = now.getValue(k.name)[0] > .5f; a.options(listOf(Triple("${k.label}: ${if (on) "on" else "off"}", on) { put(k.name, listOf(if (on) 0f else 1f), true) }), row(), 1) }
            Knob.Kind.CHOICE -> { view.addView(a.words(k.label, 12f, Ui.DIM).apply { setPadding(a.dp(16), a.dp(6), a.dp(16), 0) }); val at = now.getValue(k.name)[0].roundToInt()
                a.options(k.names.mapIndexed { i, n -> Triple(n, i == at) { put(k.name, listOf(i.toFloat()), true) } }, row(), if (k.names.maxOf { it.length } > 9) 2 else minOf(4, k.names.size)) }
            Knob.Kind.COLOR -> { val c = now.getValue(k.name); row(k).addView(a.button("${k.label}  #%06X".format(c.color())) { colorDialog(a, k.label, c.color()) { v, done -> put(k.name, v.floats(), done) } }.apply {
                textSize = 13f; background = a.shape(c.color() or 0xFF000000.toInt()); setTextColor(if (c[0] * .3f + c[1] * .6f + c[2] * .1f > .5f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()) }, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(40)).apply { setMargins(a.dp(3), a.dp(4), a.dp(3), a.dp(4)) }) }
        }
        if (says.isNotEmpty()) view.addView(a.words(says, 12f, Ui.DIM).apply { setPadding(a.dp(16), a.dp(6), a.dp(16), a.dp(6)) })
    }
}

/** Lets one of all effects be chosen, or one's own be added. */
internal fun chooseEffect(a: MainActivity, use: (EffectType) -> Unit) {
    val list = column(a).apply { setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(12)) }
    val d = AlertDialog.Builder(a).setTitle("Add an effect").setView(ScrollView(a).apply { addView(list) }).setNeutralButton("Own effects…") { _, _ -> OwnEffects(a).show() }.setNegativeButton("Cancel", null).create()
    for ((group, l) in Effects.all.groupBy { it.group }) {
        list.addView(a.words(group, 13f, Ui.ACCENT).apply { setPadding(0, a.dp(12), 0, a.dp(2)) })
        for (t in l) list.addView(column(a).apply {
            setPadding(a.dp(8), a.dp(7), a.dp(8), a.dp(7)); contentDescription = "Effect ${t.label}"; background = a.shape(Ui.RAISED)
            addView(a.words(t.label, 14f)); if (t.says.isNotEmpty()) addView(a.words(t.says, 12f, Ui.DIM)); setOnClickListener { d.dismiss(); use(t) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = a.dp(4) })
    }
    d.show()
}

/** Effects that somebody wrote: added from a file or as text, changed, passed on. */
internal class OwnEffects(private val a: MainActivity) {
    private val dir get() = File(a.filesDir, "effects")

    fun show() {
        val own = Effects.own
        val all = listOf("From a text file…" to { a.pickAny { u -> runCatching { a.contentResolver.openInputStream(u)!!.use { x -> String(x.readNBytes(200_000)) } }.onSuccess(::add).onFailure { a.toast("That file could not be read.") } } }, "Write or paste one…" to { write(START) }, "Begin with a copy of one of Frame's…" to { copyOf() }) + own.map { t -> t.label to { one(t) } }
        AlertDialog.Builder(a).setTitle("Own effects").setItems(all.map { it.first }.toTypedArray()) { _, i -> all[i].second() }.setNegativeButton("Close", null).show()
    }
    private fun copyOf() = Effects.built.let { l -> AlertDialog.Builder(a).setTitle("Begin with a copy of").setItems(l.map { it.label }.toTypedArray()) { _, i -> write(l[i].source.replaceFirst("effect \"${l[i].label}\" ${l[i].group}", "effect \"My ${l[i].label.lowercase()}\" Own")) }.setNegativeButton("Cancel", null).show() }

    private fun one(t: EffectType) = AlertDialog.Builder(a).setTitle(t.label).setItems(arrayOf("Change its text", "Send it to someone", "Delete")) { _, i -> when (i) {
        0 -> write(t.source)
        1 -> a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "${t.label}.txt").putExtra(Intent.EXTRA_TEXT, t.source), null))
        else -> AlertDialog.Builder(a).setTitle("Delete ${t.label}?").setMessage("Clips that use it stay as they are without it.").setPositiveButton("Delete") { _, _ -> Effects.remove(dir, t.id); a.preview.requestRender(); a.show() }.setNegativeButton("Cancel", null).show()
    } }.setNegativeButton("Close", null).show()

    /** Shows the text to change it, with what was wrong the last time. */
    fun write(text: String, wrong: String? = null) {
        val t = EditText(a).apply { setText(text); textSize = 12f; typeface = Typeface.MONOSPACE; setHorizontallyScrolling(true); gravity = Gravity.TOP; contentDescription = "Text of the effect"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        AlertDialog.Builder(a).setTitle("Text of the effect").setView(column(a).apply {
            setPadding(a.dp(16), a.dp(4), a.dp(16), 0); if (wrong != null) addView(a.words(wrong, 13f, 0xFFFF8A80.toInt()).apply { setPadding(0, 0, 0, a.dp(6)); setTextIsSelectable(true) }); addView(t, MATCH_PARENT, a.dp(320))
        }).setPositiveButton("Save") { _, _ -> add(t.text.toString()) }.setNegativeButton("Cancel", null).show()
    }

    /** Keeps an effect once the phone could make its shaders. */
    fun add(text: String) {
        val t = try { EffectType.read(text) } catch (e: EffectType.Companion.Wrong) { return write(text, e.message) }
        a.preview.tryOut(t) { e -> if (e != null) write(text, "This phone's graphics chip says:\n${e.take(600)}") else {
            val kept = runCatching { Effects.add(dir, text) }.getOrElse { x -> a.toast("It could not be kept. ${x.message ?: ""}"); return@tryOut }
            a.toast("${kept.label} is under Own effects now"); a.preview.requestRender(); a.show() } }
    }

    private companion object {
        const val START = "effect \"My effect\" Own\nsays \"What it does.\"\nnumber amount \"Strength\" 0 1 .5\npicture {\n    vec3 c = image(uv);\n    return mix(c, vec3(luma(c)), amount);\n}\n"
    }
}

/** The effects of the chosen piece on the Edit page. */
internal class EffectsPanel(private val a: MainActivity) {
    val page = column(a).apply { setPadding(0, a.dp(4), 0, a.dp(12)) }
    private val top = column(a).apply { setPadding(a.dp(8), 0, a.dp(8), 0) }
    private val s: Segment? get() = a.pictures().singleOrNull()
    private var at = 0
    private val list get() = s?.effects ?: emptyList()
    val node: Node? get() = list.getOrNull(at.coerceIn(0, maxOf(0, list.size - 1)))
    /** The time of the timeline and of the file that the controls work on. */
    private val us: Long get() { val s = s ?: return 0; return a.line.rate.floor(a.posUs.coerceIn(s.startUs, maxOf(s.startUs, s.endUs - 1))) }
    private val file: Long get() = s?.mediaTime(us) ?: 0

    private fun put(l: List<Node>, done: Boolean = true) { val s = s ?: return; a.apply(a.line.change(s.id) { it.copy(effects = l.inRow()) }, done) }
    private fun edit(done: Boolean = true, f: (Node) -> Node) { val n = node ?: return
        if (n.keys.isNotEmpty() && (a.playing || a.posUs != us)) a.seekTo(us)
        put(list.map { if (it.id == n.id) f(it) else it }, done) }

    private val rows = EffectRows(a, null, null) { name, v, done -> edit(done) { it.used(name, v, file) } }
    private val strength = Slider(a, "Strength of the effect", 0f, 1f, 1f, { "%.0f%%".format(it * 100) }) { v, end -> edit(end) { it.copy(strength = v) } }
    private fun small(s: String, name: String, f: () -> Unit) = a.button(s) { f() }.apply { textSize = 13f; minimumHeight = 0; minWidth = 0; minimumWidth = 0; setPadding(0, 0, 0, 0); contentDescription = name }
    private val name = a.words("", 13f)
    private val dot: TextView = small("◇", "Keyframe for this effect") { edit { n -> if (file in n.times) n.unkeyed(file) else n.keyed(file) } }
    private val ease: TextView = small("Ease", "How this keyframe of the effect leads on") { val t = file; val now = node?.keys?.values?.firstNotNullOfOrNull { x -> x.keys.firstOrNull { it.us == t } }?.ease; if (now != null) easeDialog(a, now) { e -> edit { it.eased(t, e) } } }
    private val back = small("‹", "Keyframe of the effect before") { key(-1) }
    private val forth = small("›", "Keyframe of the effect after") { key(1) }
    private fun key(by: Int) { val s = s ?: return; val l = node?.times?.map(s::timeOf)?.filter { it in s.startUs until s.endUs }?.sorted() ?: return; val t = us
        (if (by < 0) l.lastOrNull { it < t - 1500 } else l.firstOrNull { it > t + 1500 })?.let { a.seekTo(it); a.show() } }
    private val bar = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(16), a.dp(8), a.dp(10), 0); addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        for ((v, w) in listOf(back to 34, dot to 38, forth to 34, ease to 50)) addView(v, LinearLayout.LayoutParams(a.dp(w), a.dp(34)).apply { marginStart = a.dp(5) }) }
    init { page.addView(top); page.addView(bar); page.addView(strength); page.addView(rows.view) }

    private fun add(t: EffectType) { val l = list; if (l.size >= 12) return a.toast("A clip can have 12 effects."); at = l.size; put(l + Node("${l.size + 1}", tool = Tool.EFFECT, use = Use(t.id)))
        if (t.remember != null) a.toast("${t.label} compares frames, so press play to see it. The export always has it.") }

    private var shown: Any? = null
    fun fill() {
        val s = s ?: return; val l = list; if (at >= l.size) at = maxOf(0, l.size - 1)
        val key = listOf(s.id, at, l.map { Triple(it.use?.type, it.on, it.id) }, copied == null, Effects.own.size)
        if (key != shown) { shown = key; build(s, l) }
        moved()
    }
    private fun build(s: Segment, l: List<Node>) {
        top.removeAllViews()
        l.forEachIndexed { i, n -> top.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(10), a.dp(3), a.dp(4), a.dp(3)); background = a.shape(if (i == at) Ui.LINE else Ui.RAISED); val title = Effects[n.use!!.type]?.label ?: "${n.use.type.removePrefix(Effects.OWN)} (not on this phone)"
            contentDescription = "Effect ${i + 1}, $title"; setOnClickListener { at = i; a.show() }
            addView(a.words("${i + 1}  $title", 13f, if (n.on) Ui.TEXT else Ui.DIM), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            fun b(t: String, what: String, w: Int, f: () -> Unit) = small(t, "$what $title", f).also { addView(it, LinearLayout.LayoutParams(a.dp(w), a.dp(34)).apply { marginStart = a.dp(4) }) }
            if (i > 0) b("↑", "Move up", 34) { at = i - 1; put(l.toMutableList().also { it.add(i - 1, it.removeAt(i)) }) }
            b(if (n.on) "On" else "Off", if (n.on) "Turn off" else "Turn on", 44) { put(l.map { if (it === n) it.copy(on = !it.on) else it }) }.also { a.mark(it, n.on) }
            b("✕", "Delete", 34) { put(l - n) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(a.dp(3), a.dp(3), a.dp(3), 0) }) }
        a.options(listOfNotNull(Triple("+ Effect", false) { chooseEffect(a, ::add) }, Triple("Copy", false) { copied = l; a.show(); a.toast("${l.size} ${if (l.size == 1) "effect" else "effects"} copied") }.takeIf { l.isNotEmpty() },
            Triple("Paste", false) { put(list + (copied ?: emptyList())) }.takeIf { copied?.isNotEmpty() == true }), top, 3)
        if (l.isEmpty()) top.addView(a.words(if (s.titled) "Effects work on the letters." else "Effects work on the graded picture, one after the other. On an adjustment clip they work on everything below it. To limit one to a face or a place, add it as a node on the Color page and give it a mask.", 12f, Ui.DIM).apply { setPadding(a.dp(8), a.dp(6), a.dp(8), 0) })
    }

    /** The playhead moved. */
    fun moved() {
        val n = node; val t = n?.use?.let { Effects[it.type] }
        for (v in listOf(bar, strength)) v.visibility = if (n == null) View.GONE else View.VISIBLE
        rows.fill(t, n?.useAt(file)?.v ?: emptyMap())
        if (n == null) return
        if (strength.value != n.strength) strength.value = n.strength
        (t?.label ?: "").let { if (name.text.toString() != it) name.text = it }
        val here = file in n.times && a.posUs in s!!.startUs until s!!.endUs; val c = if (here) "◆" else "◇"
        if (dot.text.toString() != c) { dot.text = c; dot.contentDescription = if (here) "Remove the keyframe of this effect" else "Keyframe for this effect" }
        dot.setTextColor(if (n.keys.isNotEmpty()) Ui.ACCENT else Ui.TEXT)
        for (v in listOf(back, forth)) v.visibility = if (n.keys.isNotEmpty()) View.VISIBLE else View.GONE; ease.visibility = if (here) View.VISIBLE else View.GONE
    }

    // ---- Places in the picture ----

    /** The first place that the chosen effect has, which a finger can drag. */
    private val spot get() = node?.takeIf { it.on }?.use?.let { Effects[it.type] }?.knobs?.firstOrNull { it.kind == Knob.Kind.POINT }
    val placing get() = spot != null
    private fun value(k: Knob) = Effects[node!!.use!!.type]!!.values(node!!.useAt(file).v, k)
    private fun way(s: Segment) = (s.posed(us) ?: Posed.REST).forth(Compositor.place(a.project.of(s)!!.shape, a.line.width to a.line.height, s.fill), a.line.width to a.line.height)
    private var from: List<Float>? = null
    fun dragged(x: Float, y: Float, done: Boolean) {
        val k = spot ?: return; val s = s ?: return; val p = from ?: value(k).also { from = it }; val w = way(s)
        val u = w.x(p[0].toDouble(), p[1].toDouble()) + x; val v = w.y(p[0].toDouble(), p[1].toDouble()) + y; val b = w.inverse()
        edit(done) { it.used(k.name, listOf(b.x(u, v).toFloat().coerceIn(0f, 1f), b.y(u, v).toFloat().coerceIn(0f, 1f)), file) }
        if (done) from = null
    }
    /** A small mark around that place, in shares of the picture. */
    fun outline(): List<Pair<Float, Float>>? { val s = s ?: return null; val (x, y) = value(spot ?: return null); val r = .03f; val k = a.project.of(s)!!.shape.let { it.second / it.first.toFloat() }; return listOf(x - r * k to y, x to y - r, x + r * k to y, x to y + r) }

    private companion object { var copied: List<Node>? = null }
}

/** Corners, border and shadow, on the Motion page. */
internal class DecorPanel(private val a: MainActivity) {
    private val s: Segment? get() = a.pictures().singleOrNull()
    private fun put(done: Boolean, f: Decor.() -> Decor) { val s = s ?: return; a.apply(a.line.change(s.id) { x -> x.copy(decor = (x.decor ?: Decor()).f().takeIf { it.round > 0 || it.border > 0 || it.shadow > 0 }) }, done) }
    private val per = { v: Float -> "%.0f%%".format(v * 100) }
    private val all = listOf<Pair<Slider, (Decor) -> Float>>(
        Slider(a, "Round corners", 0f, 1f, 0f, per) { v, end -> put(end) { copy(round = v) } } to { it.round },
        Slider(a, "Border", 0f, .05f, 0f, { "%.1f%%".format(it * 100) }) { v, end -> put(end) { copy(border = v) } } to { it.border },
        Slider(a, "Shadow", 0f, 1f, 0f, per) { v, end -> put(end) { copy(shadow = v) } } to { it.shadow },
        Slider(a, "Shadow softness", 0f, .15f, .03f, { "%.1f%%".format(it * 100) }) { v, end -> put(end) { copy(soft = v) } } to { it.soft },
        Slider(a, "Shadow distance", 0f, .1f, .015f, { "%.1f%%".format(it * 100) }) { v, end -> put(end) { copy(away = v) } } to { it.away },
        Slider(a, "Shadow direction", -180f, 180f, 45f, { "%.0f°".format(it) }) { v, end -> put(end) { copy(angle = v) } } to { it.angle })
    private val color = a.button("Border color") { val s = s; colorDialog(a, "Border color", s?.decor?.color ?: 0xFFFFFF) { v, done -> if (this.s?.id == s?.id) put(done) { copy(color = v) } } }.apply { textSize = 13f }
    val view = column(a).apply {
        addView(a.words("Corners, border and shadow. A shadow shows once the picture is smaller than the frame.", 12f, Ui.DIM).apply { setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(2)) })
        all.forEachIndexed { i, (s, _) -> addView(s, MATCH_PARENT, WRAP_CONTENT); if (i == 1) addView(color, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(38)).apply { setMargins(a.dp(16), a.dp(2), a.dp(16), a.dp(4)) }) }
    }
    fun fill() {
        val s = s ?: return; view.visibility = if (s.titled) View.GONE else View.VISIBLE; val d = s.decor ?: Decor()
        for ((v, get) in all) get(d).let { if (v.value != it) v.value = it }
        for (i in 3..5) all[i].first.visibility = if (d.shadow > 0) View.VISIBLE else View.GONE
        color.visibility = if (d.border > 0) View.VISIBLE else View.GONE
    }
}
