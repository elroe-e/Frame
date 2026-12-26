package app.frame.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.frame.Pose
import app.frame.Prop
import app.frame.Segment
import app.frame.Speed
import app.frame.sound.Strip
import app.frame.color.Anim
import app.frame.color.Ease
import app.frame.keyAt
import app.frame.keyed
import app.frame.keys
import app.frame.made
import app.frame.retime
import app.frame.set
import app.frame.unkeyed
import app.frame.titled
import app.frame.laid
import app.frame.adjusts
import app.frame.value
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

/** The settings of the chosen piece under the tracks: the clip itself, where its picture goes, and its speed. */
class ClipPanel(private val a: MainActivity, /** What was there before: volume, opacity, blending. */ private val clip: View) {
    enum class Part(val label: String) { CLIP("Clip"), TEXT("Text"), MOTION("Motion"), SPEED("Speed"), PASS("Transitions"), SOUND("Sound"), EFFECTS("Effects") }
    var part = Part.CLIP
    val text = TextPanel(a)
    val passes = PassPanel(a)
    internal val effects = EffectsPanel(a)
    private val decor = DecorPanel(a)
    private val sound = StripEditor(a, false, { a.sounds().firstOrNull()?.let { it.sound ?: Strip() } }) { s, done -> val ids = a.sounds().map { it.id }; a.apply(a.line.map { if (it.id in ids) it.copy(sound = s.takeIf { it != Strip() }) else it }, done) }
    /** The property whose curve is open. */
    private var open: Prop? = null

    /** The one piece that is being set up. A clip and its sound count as one. */
    val piece: Segment? get() = a.pictures().singleOrNull() ?: a.sounds().singleOrNull()?.takeIf { a.pictures().isEmpty() }
    private val picture: Segment? get() = a.pictures().singleOrNull()
    private val at: Long get() { val s = piece ?: return 0; return a.line.rate.floor(a.posUs.coerceIn(s.startUs, maxOf(s.startUs, s.endUs - 1))) }

    private val tabs = Part.entries.map { p -> a.button(p.label) { part = p; a.show() }.apply { textSize = 13f; maxLines = 1; minimumHeight = 0; setPadding(0, 0, 0, 0) } }
    private val head = LinearLayout(a).apply { setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(2)); tabs.forEach { addView(it, LinearLayout.LayoutParams(0, a.dp(34), if (it.text.length > 8) 1.5f else 1f).apply { setMargins(a.dp(3), 0, a.dp(3), 0) }) } }

    // ---- Motion ----

    private class Row(val p: Prop, val slider: Slider, val key: TextView, val curve: TextView)
    private fun small(s: String, name: String, f: () -> Unit) = a.button(s) { f() }.apply { textSize = 13f; minimumHeight = 0; minWidth = 0; minimumWidth = 0; setPadding(0, 0, 0, 0); contentDescription = name; tooltipText = name }
    /** Changes the piece at the playhead. A key can only be where the piece is, so the playhead goes there first. */
    private fun put(done: Boolean, f: Segment.(Long) -> Segment) {
        val s = picture ?: return; val t = at
        if (a.playing || a.posUs !in s.startUs until s.endUs && s.pose.keys.isNotEmpty()) a.seekTo(t)
        a.apply(a.line.change(s.id) { it.f(t) }, done)
    }

    private val rows = Prop.entries.map { p ->
        val zoom = p == Prop.ZOOM
        fun to(v: Float) = if (zoom) log2(v) else v
        fun from(v: Float) = if (zoom) 2f.pow(v) else v
        Row(p, Slider(a, p.label, to(p.lo), to(if (zoom) 4f else if (p == Prop.X || p == Prop.Y) 1f else p.hi), to(p.rest), { p.show(from(it)) }) { v, end -> put(end) { t -> set(p, from(v), t) } },
            small("◇", "Keyframe for ${p.label}") { put(true) { t -> keyed(p, t) } },
            small("Curve", "Curve of ${p.label}") { open = if (open == p) null else p; a.show() })
    }
    private val curveName = a.words("", 13f)
    private val curve = KeysView(a, { x, end -> val p = open; if (p != null) put(end) { copy(pose = pose.copy(keys = pose.keys + (p to x))) } }, { us -> a.seekTo(us.coerceIn(0, maxOf(0, a.line.endUs - 1))) }) { a.show() }
    private val easeButton = small("Smooth", "How this keyframe of the motion leads on") {
        val p = open ?: return@small; val k = curve.picked ?: return@small
        easeDialog(a, k.ease) { e -> put(true) { keys(p) { x -> x.with(k.us, k.value, e) } } }
    }
    private val dropButton = small("Delete", "Delete the keyframe") {
        val p = open ?: return@small; val k = curve.picked ?: return@small
        put(true) { t -> pose.keys[p]?.without(k.us)?.let { x -> copy(pose = pose.copy(keys = pose.keys + (p to x))) } ?: unkeyed(p, t) }
    }
    private val curveBox = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), 0, a.dp(8), 0)
        fun wide(v: View, w: Int) = v.also { it.layoutParams = LinearLayout.LayoutParams(a.dp(w), a.dp(34)).apply { marginStart = a.dp(5) } }
        addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; addView(curveName, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(wide(small("‹", "Keyframe before") { step(-1) }, 36)); addView(wide(small("›", "Keyframe after") { step(1) }, 36)); addView(wide(easeButton, 92)); addView(wide(dropButton, 64)) })
        addView(curve, MATCH_PARENT, a.dp(120))
    }

    private fun step(by: Int) {
        val s = picture ?: return; val l = s.pose.keys[open]?.keys?.map { it.us - s.inUs + s.startUs } ?: return; val t = at
        val to = if (by < 0) l.lastOrNull { it < t - Pose.NEAR } else l.firstOrNull { it > t + Pose.NEAR }
        if (to != null) { a.seekTo(to.coerceIn(s.startUs, s.endUs - 1)); a.show() }
    }

    private val motion = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(a.words("Drag, pinch or turn the picture with your fingers, or use the sliders. ◇ sets a keyframe at the playhead.", 12f, Ui.DIM).apply { setPadding(a.dp(16), a.dp(6), a.dp(16), a.dp(2)) })
        val top = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), 0, a.dp(8), 0) }
        a.options(listOf(Triple("Picture in picture…", false) { corners() }, Triple("Several clips at once…", false) { several() }, Triple("Slow zoom in", false) { slowZoom() }, Triple("Mirror", false) { put(true) { copy(pose = pose.copy(flipX = !pose.flipX)) } }, Triple("Upside down", false) { put(true) { copy(pose = pose.copy(flipY = !pose.flipY)) } }), top)
        addView(top)
        rows.forEach { r -> addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL
            addView(r.slider, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(r.curve, LinearLayout.LayoutParams(a.dp(50), a.dp(34))); addView(r.key, LinearLayout.LayoutParams(a.dp(38), a.dp(34)).apply { setMargins(a.dp(5), 0, a.dp(10), 0) }) }) }
        val end = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), 0, a.dp(8), a.dp(8)) }
        a.options(listOf(Triple("Reset motion", false) { put(true) { t -> copy(pose = Pose(), opacity = value(Prop.OPACITY, t)) } }), end, 1); addView(decor.view); addView(end)
    }

    /** Shares the frame between the clips that lie over each other here. */
    private fun several() {
        val t = at; val l = a.line.video.filter { it.on && it.caps == null }.mapNotNull { v -> v.items.firstOrNull { it.on && t >= it.startUs && t < it.endUs && !it.adjusts && !it.titled } }
        if (l.size < 2) return a.toast("Put two clips or more above each other first, each on its own track, and go to where all of them are.")
        val all = app.frame.Layout.entries.filter { it.places.size >= minOf(l.size, 9) || it.places.size == l.size }.sortedBy { it.places.size }
        val kinds = all.flatMap { x -> listOf(x to 0f, x to .015f) }
        AlertDialog.Builder(a).setTitle("Show ${l.size} clips at once").setItems(kinds.map { (x, g) -> x.label + if (g > 0) ", with gaps" else "" }.toTypedArray()) { _, i ->
            a.apply(a.line.laid(l.map { it.id }, kinds[i].first, kinds[i].second) { s -> a.project.of(s)?.shape ?: (16 to 9) }, true)
            a.toast("The lowest track comes first. Each clip can still be moved here.")
        }.setNegativeButton("Cancel", null).show()
    }

    private fun corners() {
        val s = picture ?: return
        val under = a.line.video.takeWhile { l -> l.items.none { it.id == s.id } }.any { l -> l.items.any { it.startUs < s.endUs && it.endUs > s.startUs } }
        val all = listOf("Bottom right" to (true to true), "Bottom left" to (false to true), "Top right" to (true to false), "Top left" to (false to false))
        AlertDialog.Builder(a).setTitle("Show this clip small in a corner").setItems(all.map { it.first }.toTypedArray()) { _, i ->
            val v = Pose.corner(all[i].second.first, all[i].second.second)
            put(true) { copy(pose = pose.copy(values = pose.values + v, keys = pose.keys - v.keys)) }
            if (!under) a.toast("There is no clip below it yet. Hold this clip and drag it up to a track above another one.")
        }.setNegativeButton("Cancel", null).show()
    }

    /** Puts two keys on the ends of the piece, a tenth larger at the last. */
    private fun slowZoom() = put(true) { t -> val z = value(Prop.ZOOM, t)
        copy(pose = pose.copy(keys = pose.keys + (Prop.ZOOM to Anim(listOf(app.frame.color.Key(inUs, listOf(z), Ease.SMOOTH), app.frame.color.Key(outUs - a.line.rate.us(1), listOf(z * 1.15f), Ease.SMOOTH)))))) }

    /** The piece as it was when fingers began to move its picture. */
    private var from: Segment? = null
    /** Fingers move, enlarge and turn the picture, all counted from where they came down. The movement is in shares of the frame. */
    fun placed(scale: Float, x: Float, y: Float, turn: Float, done: Boolean) {
        if (part == Part.EFFECTS) return effects.dragged(x, y, done)
        val s = from ?: picture?.also { from = it; if (a.playing) a.seekTo(at) } ?: return; val t = at
        fun rest(v: Float, near: Float, step: Float = 0f): Float { val r = if (step == 0f) 0f else Math.round(v / step) * step; return if (abs(v - r) < near) r else v }
        put(done) {
            // Only what the fingers changed, so that nothing else gets a keyframe.
            var n = s
            if (x != 0f || y != 0f) { n = n.set(Prop.X, rest(s.value(Prop.X, t) + x, .012f).coerceIn(Prop.X.lo, Prop.X.hi), t); n = n.set(Prop.Y, rest(s.value(Prop.Y, t) + y, .012f).coerceIn(Prop.Y.lo, Prop.Y.hi), t) }
            if (scale != 1f) n = n.set(Prop.ZOOM, (s.value(Prop.ZOOM, t) * scale).coerceIn(Prop.ZOOM.lo, Prop.ZOOM.hi).let { if (abs(it - 1) < .02f) 1f else it }, t)
            val w = s.value(Prop.ANGLE, t)
            if (abs(turn) > 4) n = n.set(Prop.ANGLE, rest(w + turn, 3f, 90f).let { ((it + 180) % 360 + 360) % 360 - 180 }, t)
            n
        }
        if (done) from = null
    }
    /** Whether fingers on the picture move it. */
    val placing get() = part == Part.MOTION && picture != null || writing || part == Part.EFFECTS && effects.placing
    /** Whether they move the text of a title. */
    val writing get() = part == Part.TEXT && picture?.titled == true

    // ---- Speed ----

    private val length: (Segment) -> Long = { s -> a.project.of(s)?.info?.durationUs ?: s.toUs }
    private val fps get() = a.project.of(piece)?.info?.fps ?: 25.0
    /** Gives the piece and its sound another speed. The playhead stays on its frame. */
    private fun run(f: (Speed) -> Speed) {
        val s = piece ?: return; val t = at; val old = s.speed ?: Speed(1f); val new = f(old); val file = s.mediaTime(t); val hold = s.clock(t) - (old.clockOf(file))
        a.edit { retime(a.group(s.id), a.rippling) { new } }
        val n = a.line[s.id] ?: return
        a.seekTo((a.line.rate.floor(n.timeOf(file) + a.line.rate.us(1) - 1) + hold.coerceIn(0, maxOf(0, new.holdAt(new.place(new.clockOf(file)))))).coerceIn(n.startUs, n.endUs - 1).let(a.line.rate::floor))
        a.show()
    }
    /** Where the playhead is in the clip, the way it runs, and which part that belongs to. */
    private fun here(): Triple<Speed, Long, Int>? { val s = piece ?: return null; val v = s.speed ?: Speed(1f); val p = v.place(s.clock(at)); return Triple(v, p, v.turnAt(p)) }

    private val graph = SpeedView(a) { a.seekTo(it) }
    private val rate = Slider(a, "Speed", log2(Speed.SLOWEST), log2(Speed.FASTEST), 0f, { percent(2f.pow(it)) }) { v, end -> if (end) { val i = here()!!.third; run { it.change(i) { t -> t.copy(speed = tidy(2f.pow(v))) } } } }
    private val ramp = Slider(a, "Change over", 0f, 4f, 0f, { if (it < .02f) "At once" else "%.1f s of the clip".format(it) }) { v, end -> if (end) { val i = here()!!.third; run { it.change(i) { t -> t.copy(ramp = (v * 1e6).toLong()) } } } }
    private val hold = Slider(a, "Stands still for", .1f, 10f, 2f, { "%.1f s".format(it) }) { v, end -> if (end) { val q = here()!!.second; if ((piece?.speed?.holdAt(q) ?: 0) > 0) run { it.hold(q, a.line.rate.snap((v * 1e6).toLong())) } } }
    private val about = a.words("", 13f, Ui.DIM).apply { setPadding(a.dp(16), a.dp(6), a.dp(16), 0) }
    private val choices = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), 0, a.dp(8), a.dp(8)) }
    private val speed = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(about); addView(graph, MATCH_PARENT, a.dp(76)); addView(rate); addView(ramp); addView(hold); addView(choices) }
    private var speedShown: Any? = null

    private fun fillSpeed() {
        val s = piece ?: return; val (v, p, i) = here() ?: return; val t = v.turns[i]
        graph.set(s, a.posUs)
        if (rate.value != log2(t.speed)) rate.value = log2(t.speed)
        ramp.visibility = if (i > 0) View.VISIBLE else View.GONE; (t.ramp / 1e6f).let { if (ramp.value != it) ramp.value = it }
        val still = v.holdAt(p); hold.visibility = if (still > 0) View.VISIBLE else View.GONE; if (still > 0) (still / 1e6f).let { if (hold.value != it) hold.value = it }
        val key = listOf(s.id, s.speed, i, still, s.lengthUs, a.linked(s))
        if (key == speedShown) return
        speedShown = key
        about.text = (if (v.turns.size > 1) "Part ${i + 1} of ${v.turns.size}, " else "") + "clip lasts ${"%.1f".format(s.lengthUs / 1e6)} s" + if (v.back > 0) ", runs backwards" else ""
        choices.removeAllViews()
        a.options(listOf(.25f, .5f, 1f, 2f, 4f).map { x -> Triple(percent(x), t.speed == x) { run { it.change(i) { o -> o.copy(speed = x) } } } }, choices, 5)
        a.options(listOfNotNull(
            Triple("Change speed from here", false) { val q = here()!!.second; if (abs(v.turns[v.turnAt(q)].us - q) <= 2) a.toast("The speed can change here already. Move the playhead to another place.") else run { it.with(q) { o -> o.copy(ramp = 1_000_000) } } },
            if (still > 0) Triple("End the freeze", false) { val q = here()!!.second; run { it.hold(q, 0) } }
            else Triple("Freeze this frame", false) { val q = here()!!.second; run { it.hold(q, 2_000_000) } },
            if (i > 0) Triple("Speed curve…", false) { easeDialog(a, t.ease) { e -> run { it.change(i) { o -> o.copy(ease = e) } } } } else null,
            if (i > 0) Triple("Join with part $i", false) { run { it.without(i) } } else null,
            Triple("Backwards", v.back > 0) { run { it.turned(length(s), fps) } },
            if (picture != null) Triple("Blend slow frames", v.mix) { run { it.copy(mix = !it.mix) } } else null,
        ), choices)
        if (!v.plain) a.options(listOf(Triple("Back to normal speed", false) { run { Speed(1f) } }), choices, 1)
        choices.addView(a.words((if (picture != null && v.mix) "Slow parts blend neighbouring frames in the export. The preview shows them without blending. " else "") + "The sound gets higher or lower with the speed.", 12f, Ui.DIM).apply { setPadding(a.dp(6), a.dp(6), a.dp(6), 0) })
    }

    // ---- All of it ----

    /** How high the whole page is. */
    var room = 0
    private val pages = listOf(clip, text.page, motion, speed, passes.page, sound.page, effects.page)
    private val holder = object : ScrollView(a) {
        /** Leaves room for the tracks. */
        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(((room * (if (part == Part.CLIP) .5f else .56f)).toInt() - (if (curveBox.visibility == View.VISIBLE) curveBox.measuredHeight else 0)).coerceAtLeast(a.dp(110)), View.MeasureSpec.AT_MOST))
    }
    val root: LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(head, MATCH_PARENT, WRAP_CONTENT); addView(curveBox, MATCH_PARENT, WRAP_CONTENT)
        holder.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; pages.forEach { addView(it, MATCH_PARENT, WRAP_CONTENT) } })
        addView(holder, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun View.shown(on: Boolean) { val v = if (on) View.VISIBLE else View.GONE; if (visibility != v) visibility = v }

    fun fill() {
        val s = piece
        if (part == Part.MOTION && picture == null || s == null) part = Part.CLIP
        if (part == Part.SPEED && s?.made == true) part = Part.CLIP
        // A title is there for its text, and that is what is wanted first.
        if (s?.id != last) { if (picture?.titled == true && part == Part.CLIP) part = Part.TEXT; last = s?.id }
        if (part == Part.TEXT && picture?.titled != true) part = Part.CLIP
        if (part == Part.EFFECTS && picture == null) part = Part.CLIP
        if (part == Part.SOUND && a.sounds().isEmpty()) part = Part.CLIP
        val line = picture?.let { a.line.laneOf(it.id) }?.caps != null
        if (line && part != Part.TEXT) part = Part.TEXT
        root.shown(!a.jogging && (a.pictures().isNotEmpty() || a.sounds().isNotEmpty()))
        head.shown(s != null); tabs[0].shown(!line); tabs[1].shown(picture?.titled == true); tabs[2].shown(picture != null && !line); tabs[3].shown(s?.made == false); tabs[4].shown(s?.adjusts == false && !line); tabs[5].shown(a.sounds().isNotEmpty()); tabs[6].shown(picture != null && !line && picture?.titled != true)
        tabs.forEachIndexed { i, t -> a.mark(t, i == part.ordinal) }
        pages.forEachIndexed { i, v -> v.shown(i == part.ordinal) }
        if (part == Part.TEXT) text.fill()
        if (part == Part.PASS) passes.fill()
        if (part == Part.SOUND) sound.fill()
        if (part == Part.EFFECTS) effects.fill()
        if (part == Part.MOTION) decor.fill()
        moved()
    }
    private var last: String? = null

    /** The playhead moved, or the piece changed. */
    fun moved() {
        val p = open
        curveBox.shown(part == Part.MOTION && p != null && picture?.pose?.keys?.get(p) != null)
        if (part == Part.SPEED) return fillSpeed()
        if (part == Part.EFFECTS) return effects.moved()
        if (part != Part.MOTION) return
        val s = picture ?: return; val t = at
        for (r in rows) {
            val v = s.value(r.p, t).let { if (r.p == Prop.ZOOM) log2(it) else it }
            if (r.slider.value != v) r.slider.value = v
            val has = r.p in s.pose.keys; val here = has && a.posUs in s.startUs until s.endUs && s.keyAt(r.p, t) != null
            val c = if (here) "◆" else "◇"; if (r.key.text != c) { r.key.text = c; r.key.contentDescription = if (here) "Remove the keyframe for ${r.p.label}" else "Keyframe for ${r.p.label}" }
            r.key.setTextColor(if (has) Ui.ACCENT else Ui.TEXT)
            r.curve.shown(has); if (has && r.curve.isSelected != (open == r.p)) a.mark(r.curve, open == r.p)
        }
        if (p != null) s.pose.keys[p]?.let { x ->
            curve.set(s, p, x, a.posUs); curveName.text = p.label
            val k = curve.picked; easeButton.text = k?.let { easeName(it.ease) } ?: "Ease"
            for (b in listOf(easeButton, dropButton)) { b.isEnabled = k != null; b.alpha = if (k != null) 1f else .4f }
        }
    }

    companion object {
        fun percent(v: Float) = if (v < .995f && v * 100 % 1 > .05f && v < .2f) "%.1f%%".format(v * 100) else "%.0f%%".format(v * 100)
        /** The round number that somebody aiming with a finger will have meant. */
        private fun tidy(v: Float): Float { val near = listOf(.1f, .25f, .5f, .75f, 1f, 1.5f, 2f, 3f, 4f, 8f).firstOrNull { abs(log2(v / it)) < .04f }; return near ?: (Math.round(v * 100) / 100f).coerceIn(Speed.SLOWEST, Speed.FASTEST) }
    }
}

private val EASES = listOf("Even" to Ease.LINEAR, "Smooth" to Ease.SMOOTH, "Slow start" to Ease.IN, "Slow end" to Ease.OUT, "Hold, then jump" to Ease.HOLD)
fun easeName(e: Ease) = when (e) { Ease.HOLD -> "Hold"; else -> EASES.firstOrNull { it.second == e }?.first ?: "Own" }

/** Asks how something changes from one keyframe to the next. */
fun easeDialog(a: MainActivity, now: Ease, use: (Ease) -> Unit) {
    AlertDialog.Builder(a).setTitle("From this keyframe to the next")
        .setSingleChoiceItems((EASES.map { it.first } + "Own curve…").toTypedArray(), EASES.indexOfFirst { it.second == now }.let { if (it < 0) EASES.size else it }) { d, i ->
            d.dismiss()
            if (i < EASES.size) use(EASES[i].second) else {
                val v = EaseView(a, if (now == Ease.HOLD) Ease.SMOOTH else now)
                AlertDialog.Builder(a).setTitle("Drag the two dots").setView(LinearLayout(a).apply { addView(v, MATCH_PARENT, a.dp(260)) })
                    .setPositiveButton("Use") { _, _ -> use(v.value) }.setNegativeButton("Cancel", null).show()
            }
        }.setNegativeButton("Cancel", null).show()
}

/** The keyframes of one setting over the length of a piece. Drag a key to move it, tap an empty place to go there, and double-tap to add a key. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class KeysView(c: Context, private val onChange: (Anim, Boolean) -> Unit, private val onSeek: (Long) -> Unit, private val onPick: () -> Unit) : Control(c) {
    /** What the curve is of: [at] is the place of its number in a value that has several. */
    data class Scale(val label: String, val rest: Float, val lo: Float, val hi: Float, val at: Int = 0, val show: (Float) -> String) { override fun equals(other: Any?) = other is Scale && other.label == label && other.at == at; override fun hashCode() = label.hashCode() }
    private var s: Segment? = null
    private var p = of(Prop.ZOOM)
    private var anim: Anim? = null
    private var timeUs = 0L
    private var pickedUs: Long? = null
    val picked get() = anim?.keys?.firstOrNull { it.us == pickedUs }
    /** The values at the lower and the upper end. They stay while a finger drags. */
    private var lo = 0f; private var hi = 1f
    private var held = false; private var moved = false
    private var from: Anim? = null
    private var downX = 0f; private var downY = 0f
    private val path = Path()

    private fun of(p: Prop) = Scale(p.label, p.rest, p.lo, p.hi, 0, p::show)
    fun set(s: Segment, p: Prop, x: Anim, timeUs: Long) = set(s, of(p), x, timeUs)
    fun set(s: Segment, p: Scale, x: Anim, timeUs: Long) {
        if (s == this.s && p == this.p && x == anim && timeUs == this.timeUs) return
        if (s.id != this.s?.id || p != this.p) pickedUs = null
        this.s = s; this.p = p; anim = x; this.timeUs = timeUs
        // The key at the playhead is the one that is meant.
        if (!held) { x.keys.firstOrNull { abs(it.us - s.clock(timeUs)) <= Pose.NEAR }?.let { pickedUs = it.us }
            val a = x.keys.minOf { it.value[p.at] }; val b = x.keys.maxOf { it.value[p.at] }; val room = maxOf((b - a) * .25f, (p.hi - p.lo) * .04f); lo = a - room; hi = b + room }
        contentDescription = "Curve of ${p.label}, ${x.keys.size} keyframes"
        invalidate()
    }

    private val side = 14 * d
    private fun x(clock: Long) = side + (width - 2 * side) * (clock - s!!.inUs) / s!!.lengthUs
    private fun clock(x: Float) = s!!.inUs + ((x - side) / (width - 2 * side) * s!!.lengthUs).toLong()
    private fun y(v: Float) = height - 14 * d - (height - 30 * d) * (v - lo) / (hi - lo)
    private fun value(y: Float) = lo + (height - 14 * d - y) / (height - 30 * d) * (hi - lo)

    override fun onDraw(c: android.graphics.Canvas) {
        val s = s ?: return; val a = anim ?: return
        fill.color = Ui.BG; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 6 * d, 6 * d, fill)
        line.color = Ui.LINE; line.strokeWidth = d; if (p.rest in lo..hi) c.drawLine(side, y(p.rest), width - side, y(p.rest), line)
        path.reset(); val n = 160
        for (i in 0..n) { val t = s.inUs + s.lengthUs * i / n; val px = x(t); val py = y(a.at(t)[p.at]); if (i == 0) path.moveTo(px, py) else path.lineTo(px, py) }
        c.save(); c.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        line.color = Ui.ACCENT; line.strokeWidth = 2 * d; c.drawPath(path, line)
        line.color = Ui.TEXT; line.strokeWidth = d; x(s.clock(timeUs)).let { if (it in side - 1..width - side + 1) c.drawLine(it, 0f, it, height.toFloat(), line) }
        for (k in a.keys) { val px = x(k.us); val py = y(k.value[p.at]); val r = (if (k.us == pickedUs) 8 else 6) * d
            path.reset(); path.moveTo(px, py - r); path.lineTo(px + r, py); path.lineTo(px, py + r); path.lineTo(px - r, py); path.close()
            fill.color = if (k.us == pickedUs) Ui.TEXT else Ui.ACCENT; c.drawPath(path, fill) }
        c.restore()
        picked?.let { label(c, p.show(it.value[p.at]), if (x(it.us) > width / 2) 8 * d else width - 8 * d, 14 * d, Ui.TEXT, if (x(it.us) > width / 2) Paint.Align.LEFT else Paint.Align.RIGHT) }
    }

    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val s = s ?: return true; val a = anim ?: return true; if (near(e) != null) return true
            val t = clock(e.x).coerceIn(s.inUs, s.outUs - 1); pickedUs = t; onChange(a.with(t, a.at(t)), true); return true
        }
    })
    private fun near(e: MotionEvent) = anim?.keys?.minByOrNull { kotlin.math.hypot(x(it.us) - e.x, y(it.value[p.at]) - e.y) }?.takeIf { kotlin.math.hypot(x(it.us) - e.x, y(it.value[p.at]) - e.y) < 26 * d }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val s = s ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); downX = e.x; downY = e.y; moved = false; from = anim
                near(e)?.let { held = true; pickedUs = it.us; onPick(); invalidate() } }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) moved = true
                if (moved && held) drag(e, false) else if (moved) onSeek(clock(e.x).coerceIn(s.inUs, s.outUs - 1) - s.inUs + s.startUs)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (moved && held) drag(e, true) else if (!moved && !held && e.actionMasked == MotionEvent.ACTION_UP) onSeek(clock(e.x).coerceIn(s.inUs, s.outUs - 1) - s.inUs + s.startUs)
                held = false; from = null; invalidate()
            }
        }
        taps.onTouchEvent(e)
        return true
    }

    private var draggedUs = 0L
    private fun drag(e: MotionEvent, done: Boolean) {
        val a = from ?: return; val s = s ?: return
        if (a === anim) draggedUs = pickedUs ?: return
        val k = a.keys.firstOrNull { it.us == draggedUs } ?: return; val i = a.keys.indexOf(k)
        // A finger that goes mostly one way moves the key only that way at first.
        val dx = e.x - downX; val dy = e.y - downY
        val t = if (abs(dx) < slop) k.us else (k.us + (clock(e.x) - clock(downX))).coerceIn(maxOf(s.inUs, (a.keys.getOrNull(i - 1)?.us ?: Long.MIN_VALUE / 2) + 2 * Pose.NEAR), minOf(s.outUs - 1, (a.keys.getOrNull(i + 1)?.us ?: Long.MAX_VALUE / 2) - 2 * Pose.NEAR).coerceAtLeast(maxOf(s.inUs, (a.keys.getOrNull(i - 1)?.us ?: Long.MIN_VALUE / 2) + 2 * Pose.NEAR)))
        val v = if (abs(dy) < slop) k.value[p.at] else (k.value[p.at] + value(e.y) - value(downY)).coerceIn(p.lo, p.hi)
        pickedUs = t
        onChange(Anim((a.keys - k + k.copy(us = t, value = k.value.mapIndexed { n, o -> if (n == p.at) v else o })).sortedBy { it.us }), done)
    }
}

/** How fast a piece runs over its length, with the places where that can change. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class SpeedView(c: Context, private val onSeek: (Long) -> Unit) : Control(c) {
    private var s: Segment? = null
    private var timeUs = 0L
    private val path = Path()
    init { contentDescription = "Speed over the length of the clip" }
    fun set(s: Segment, us: Long) { if (this.s != s || us != timeUs) { this.s = s; timeUs = us; invalidate() } }

    private val side = 16 * d
    private fun x(us: Long) = side + (width - 2 * side) * (us - s!!.startUs) / s!!.lengthUs
    /** Twice the speed is the same step up everywhere. Standing still is the lowest line. */
    private fun y(v: Float): Float { val lo = log2(Speed.SLOWEST) - .7f; return height - 8 * d - (height - 16 * d) * ((if (v < .02f) lo else log2(v).coerceAtLeast(lo)) - lo) / (log2(Speed.FASTEST) - lo) }

    override fun onDraw(c: android.graphics.Canvas) {
        val s = s ?: return; val v = s.speed ?: Speed(1f)
        fill.color = Ui.BG; c.drawRoundRect(8 * d, 0f, width - 8 * d, height.toFloat(), 6 * d, 6 * d, fill)
        line.color = Ui.LINE; line.strokeWidth = d; c.drawLine(side, y(1f), width - side, y(1f), line)
        path.reset(); val n = 200
        for (i in 0..n) { val t = s.startUs + s.lengthUs * i / n; val py = y(v.speedAt(s.clock(t))); if (i == 0) path.moveTo(x(t), py) else path.lineTo(x(t), py) }
        line.color = Ui.ACCENT; line.strokeWidth = 2 * d; c.drawPath(path, line)
        for (t in v.turns.drop(1)) { val at = v.clock(t.us) - s.inUs + s.startUs; if (at in s.startUs..s.endUs) { fill.color = Ui.ACCENT; c.drawCircle(x(at), y(v.speedAt(v.clock(t.us) - 1000)), 5 * d, fill) } }
        line.color = Ui.TEXT; line.strokeWidth = d; if (timeUs in s.startUs..s.endUs) c.drawLine(x(timeUs), 0f, x(timeUs), height.toFloat(), line)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val s = s ?: return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) parent.requestDisallowInterceptTouchEvent(true)
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) onSeek((s.startUs + ((e.x - side) / (width - 2 * side) * s.lengthUs).toLong()).coerceIn(s.startUs, s.endUs - 1))
        return true
    }
}

/** Asks for a color of normal video, as 0xRRGGBB. [use] is called while it changes, and with true at the end. */
fun colorDialog(a: MainActivity, title: String, now: Int, use: (Int, Boolean) -> Unit) {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(now or 0xFF000000.toInt(), it) }
    val swatch = View(a); val code = android.widget.EditText(a).apply { isSingleLine = true; contentDescription = "Color code"; textSize = 14f }
    var color = now; var writing = false
    val sliders = ArrayList<Slider>()
    fun show(typed: Boolean) { swatch.background = a.shape(color or 0xFF000000.toInt()); if (!typed) { writing = true; code.setText("#%06X".format(color)); writing = false } }
    fun turn(i: Int, v: Float) { hsv[i] = v; color = android.graphics.Color.HSVToColor(hsv) and 0xFFFFFF; show(false); use(color, false) }
    sliders += Slider(a, "Hue", 0f, 360f, 0f, { "%.0f°".format(it) }) { v, _ -> turn(0, v) }
    sliders += Slider(a, "Saturation", 0f, 1f, 0f, { "%.0f%%".format(it * 100) }) { v, _ -> turn(1, v) }
    sliders += Slider(a, "Brightness", 0f, 1f, 1f, { "%.0f%%".format(it * 100) }) { v, _ -> turn(2, v) }
    fun place() = sliders.forEachIndexed { i, s -> s.value = hsv[i] }
    place(); show(false)
    code.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable) {
            val c = s.toString().trim().removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)
            if (writing || c == null) return
            color = c; android.graphics.Color.colorToHSV(c or 0xFF000000.toInt(), hsv); place(); show(true); use(color, false)
        }
    })
    var kept = false
    AlertDialog.Builder(a).setTitle(title).setView(LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; setPadding(a.dp(12), a.dp(8), a.dp(12), 0)
        addView(LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; addView(swatch, LinearLayout.LayoutParams(0, a.dp(44), 1f).apply { marginEnd = a.dp(12) }); addView(code, a.dp(110), WRAP_CONTENT) })
        sliders.forEach { addView(it, MATCH_PARENT, WRAP_CONTENT) }
    }).setPositiveButton("Use") { _, _ -> kept = true; use(color, true) }.setNegativeButton("Cancel", null).setOnDismissListener { if (!kept) use(now, false) }.show()
}
