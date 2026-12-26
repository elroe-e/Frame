package app.frame.ui

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import app.frame.line
import app.frame.made
import app.frame.Segment
import app.frame.media.Jobs
import app.frame.media.Survey
import app.frame.motion.Calm
import app.frame.motion.Steadied
import app.frame.motion.Steady

/** The Stabilize tab: finding out how the camera moved, and how much of that to take away. */
internal class SteadyPanel(private val a: MainActivity) {
    private val head = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(13), a.dp(4), a.dp(13), 0) }
    private var progress: TextView? = null
    private var shown: Any? = null
    private val percent = { v: Float -> "%.0f%%".format(v * 100) }
    private fun slider(n: String, lo: Float, hi: Float, rest: Float, show: (Float) -> String, get: (Steady) -> Float, set: Steady.(Float) -> Steady) =
        Slider(a, n, lo, hi, rest, show) { v, end -> change(end) { it.set(v) } } to get
    private val smooth = slider("Smoothness", .1f, 5f, 1f, { "%.1f s".format(it) }, { it.smooth }) { copy(smooth = it) }
    private val sliders = listOf(smooth, slider("Strength", 0f, 1f, 1f, percent, { it.strength }) { copy(strength = it) },
        slider("Most enlargement", 1f, 1.6f, 1.25f, { if (it < 1.005f) "None, edges show" else "%.0f%%".format((it - 1) * 100) }, { it.zoom }) { copy(zoom = if (it < 1.005f) 1f else it) })
    val page = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(head, MATCH_PARENT, WRAP_CONTENT); sliders.forEach { addView(it.first, MATCH_PARENT, WRAP_CONTENT) } }

    private fun job(s: Segment) = Jobs.all().filterIsInstance<Survey>().firstOrNull { it.piece == s.id && !it.cancelled }
    private fun change(done: Boolean, f: (Steady) -> Steady) { val s = a.seg ?: return; s.steady?.let { x -> a.apply(a.line.change(s.id) { it.copy(steady = f(x)) }, done) } }

    fun fill() {
        val s = a.seg; val m = a.media; val x = s?.steady
        val motion = x?.let { a.project.motions[it.track] }?.takeIf { it.media == m?.id }
        val now: Steadied? = if (s != null && m != null) a.project.steadied(s, m) else null
        val slack = (1_500_000 / (m?.info?.fps ?: 25.0)).toLong()
        val short = motion != null && s != null && (motion.from > s.fromUs + slack || motion.to < s.toUs - slack)
        val key = listOf(s?.id, x?.copy(smooth = 0f, strength = 0f), motion == null, now?.let { (it.zoom * 1000).toInt() to (it.held * 100).toInt() }, s?.let(::job) != null, short)
        sliders.forEach { (v, get) -> v.visibility = if (motion != null && x!!.on && (v !== smooth.first || !x.lock)) android.view.View.VISIBLE else android.view.View.GONE; if (x != null && v.value != get(x)) v.value = get(x) }
        if (key == shown) return
        shown = key
        head.removeAllViews(); progress = null
        fun say(t: String, bright: Boolean = false) = a.words(t, if (bright) 13f else 12f, if (bright) Ui.TEXT else Ui.DIM).also { it.setPadding(a.dp(3), a.dp(8), a.dp(3), a.dp(4)); head.addView(it) }
        fun wide(t: String, strong: Boolean, f: () -> Unit) = head.addView(a.button(t, strong) { f() }, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(44)).apply { setMargins(a.dp(3), a.dp(5), a.dp(3), a.dp(3)) })
        if (s?.made == true) { say(if (s.line != null) "Steady the clips inside of this compound clip: choose it on the Edit page and press Open." else "Only clips from files can be steadied."); return }
        if (s == null || m?.info == null) { say("Move the playhead onto a clip to steady it."); return }
        fun survey() { val i = m.info; Jobs.add(a, Survey(m.id, s.id, maxOf(0, s.fromUs - 1_000_000), minOf(i.durationUs, s.toUs + 1_000_000))); a.show() }
        if (job(s) != null) { progress = say("", true); wide("Stop", false) { Jobs.cancel { it is Survey && it.piece == s.id }; a.show() }; tick(); if (motion == null) return }
        else if (motion == null) {
            say("Takes the shaking out of handheld shots. Frame first looks through the clip to find how the camera moved.")
            wide("Stabilize this clip", true) { survey() }
            return
        }
        else if (short) { say("The clip was made longer since Frame looked through it, and the new part is not steady yet.", true); wide("Look through it again", true) { survey() } }
        a.options(listOf(Triple(if (x!!.on) "Stabilizer on" else "Stabilizer off", x.on) { change(true) { it.copy(on = !it.on) } }, Triple("Hold the camera still", x.lock && x.on) { change(true) { it.copy(lock = !it.lock, on = true) } }), head)
        if (!x.on) return
        a.section("Take out", head)
        a.options(Calm.entries.map { c -> Triple(c.label, x.how == c) { change(true) { it.copy(how = c) } } }, head, 3)
        if (now != null) say((if (x.zoom <= 1f) "The picture is not enlarged, so its edges move into view." else "Enlarged by ${"%.0f".format((now.zoom - 1) * 100)}% to keep the edges out of view.") +
            if (now.held > .005) " In ${maxOf(1, Math.round(now.held * 100))}% of the frames that is not enough, and some of the movement stays. Allow more enlargement, or less smoothness." else "")
    }

    fun tick() { val t = progress ?: return; val j = a.seg?.let(::job) ?: return; t.text = if (Jobs.current !== j) "Waiting for other work to finish…" else "Finding the camera's movement, ${(j.progress * 100).toInt()}%" }
}
