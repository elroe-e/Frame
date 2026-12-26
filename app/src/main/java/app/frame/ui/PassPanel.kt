package app.frame.ui

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import app.frame.Passing
import app.frame.Refused
import app.frame.Segment
import app.frame.Way
import app.frame.after
import app.frame.before
import app.frame.met
import app.frame.pass
import app.frame.passing

/** The transitions at both ends of the chosen piece. */
class PassPanel(private val a: MainActivity) {
    /** Which end is being set up. */
    var start = true
    private val picture: Segment? get() = a.pictures().singleOrNull()
    private val piece: Segment? get() = picture ?: a.sounds().singleOrNull()
    private val now: Passing? get() = piece?.let { a.line.passing(it, start) }

    private fun put(done: Boolean, f: (Passing) -> Passing) {
        val s = piece ?: return; val p = f(now ?: Passing())
        try { a.apply(a.line.pass(a.group(s.id), start, p), done) } catch (e: Refused) { a.toast(e.message!!) }
    }
    private val length = Slider(a, "Length", .1f, 5f, 1f, { "%.1f s".format(it) }) { v, end -> put(end) { it.copy(lengthUs = (v * 1e6).toLong()) } }
    private val soft = Slider(a, "Soft edge", 0f, 1f, .1f, { "%.0f%%".format(it * 100) }) { v, end -> put(end) { it.copy(soft = v) } }
    val page: LinearLayout = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(12)) }
    private var shown: Any? = null

    /** Shows the way across, from a little before it. */
    private fun watch() {
        val s = piece ?: return; val x = a.project.document.sheets(a.line, s.id) ?: return
        a.seekTo(a.line.rate.floor(maxOf(0, x.fromUs - 500_000))); a.play(true)
    }

    fun fill() {
        val s = piece ?: return; val p = now; val seen = picture != null
        p?.let { x -> (x.lengthUs / 1e6f).let { if (length.value != it) length.value = it }; if (soft.value != x.soft) soft.value = x.soft }
        val other = if (start) a.line.before(s) else a.line.after(s)
        val key = listOf(s.id, start, seen, other?.id, p?.copy(lengthUs = 0, soft = 0f))
        if (key == shown) return
        shown = key
        page.removeAllViews()
        a.options(listOf(Triple("At the start", start) { start = true; a.show() }, Triple("At the end", !start) { start = false; a.show() }), page)
        page.addView(a.words(if (other != null) "Between this clip and the one ${if (start) "before" else "after"} it." else if (start) "Nothing touches the start of this clip, so it comes out of what is below it." else "Nothing touches the end of this clip, so it goes back into what is below it.", 12f, Ui.DIM).apply { setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(4)) })
        a.options(listOf(Triple("None", p == null) { try { a.apply(a.line.pass(a.group(s.id), start, null), true) } catch (e: Refused) { a.toast(e.message!!) } }) +
            if (seen) Way.entries.map { w -> Triple(w.label, p?.way == w) { put(true) { it.copy(way = w) }; watch() } } else listOf(Triple(if (other != null) "Cross-fade" else if (start) "Fade in" else "Fade out", p != null) { put(true) { it }; watch() }), page, if (seen) 3 else 2)
        if (p == null) return
        page.addView(length, MATCH_PARENT, WRAP_CONTENT)
        if (seen && p.way.turns) a.options(TextPanel.DIRECTIONS.map { (v, n) -> Triple(n, p.angle == v) { put(true) { it.copy(angle = v) }; watch() } }, page, 6)
        if (seen && p.way.soft) page.addView(soft, MATCH_PARENT, WRAP_CONTENT)
        if (seen && p.way == Way.DIP) page.addView(a.button("Color  #%06X".format(p.color)) { colorDialog(a, "Color", p.color) { v, done -> if (piece?.id == s.id) put(done) { it.copy(color = v) } } }.apply { textSize = 13f; background = a.shape(p.color or 0xFF000000.toInt()); setTextColor(if ((p.color shr 8 and 255) + (p.color shr 16 and 255) / 2 > 190) Ui.BG else Ui.TEXT) }, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(42)).apply { setMargins(a.dp(3), a.dp(3), a.dp(3), a.dp(3)) })
        a.options(listOfNotNull(if (seen) Triple("Movement: ${easeName(p.ease)}", false) { easeDialog(a, p.ease) { e -> put(true) { it.copy(ease = e) } } } else null, Triple("Watch it", false) { watch() }), page)
        if (seen && a.linked(s)) page.addView(a.words("The sound of the clip fades across together with it.", 12f, Ui.DIM).apply { setPadding(a.dp(6), a.dp(4), a.dp(6), 0) })
    }

    /** Where the transition lies on the timeline. */
    private class Place(val fromUs: Long)
    private fun app.frame.Document.sheets(t: app.frame.Timeline, id: String): Place? = t.laneOf(id)?.let { l -> met(t, l).firstOrNull { it.s.id == id } }?.let { (if (start) it.intro else it.outro)?.let { x -> Place(x.fromUs) } }
}
