package app.frame.ui

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.TextView
import app.frame.color.Layer
import app.frame.color.Shape
import app.frame.media.Jobs
import app.frame.media.Trace
import app.frame.motion.Motion
import app.frame.motion.middle
import app.frame.motion.moved

/** The part of the Masks tab for a window that goes along with something: tracking it, and putting it right where it slips. */
internal class TrackPanel(private val a: MainActivity, private val g: Grading, private val at: () -> Int) {
    /** Moving the window puts only the frames around here right, instead of the whole track. */
    var here = false
        private set
    private var progress: TextView? = null
    private val layer: Layer? get() = g.grade.layers.getOrNull(at())
    val motion: Motion? get() = layer?.let { a.project.motions[it.track] }?.takeIf { it.media == a.seg?.media }
    private fun job(): Trace? { val s = a.seg ?: return null; return Jobs.all().filterIsInstance<Trace>().firstOrNull { it.piece == s.id && it.node == g.node.id && it.mask == at() && !it.cancelled } }

    /** The time in the file of the frame on the screen. */
    private val now: Long get() = a.shownUs()
    private fun frame() = (1_000_000 / (a.media?.info?.fps ?: 25.0)).toLong()
    /** The parts of the piece before and after the tracked frames, or null where it is tracked to the end. */
    private fun rest(m: Motion): Pair<Long?, Long?> { val s = a.seg!!; val f = frame() * 3 / 2; return m.from.takeIf { it > s.inUs + f } to m.to.takeIf { it < s.outUs - f } }

    fun key(): Any = listOf(here, job() != null, motion?.let { m -> val (x, y) = rest(m); listOf(m.from, m.to, x, y, now > m.to + Motion.SLACK || now < m.from - Motion.SLACK) }, layer?.track, layer?.use, g.scope)

    /** Where a correction in this frame starts to blend in: the frame that the track began from, or its end when it does not come this far. */
    fun anchor(): Long { val m = motion ?: return now
        return if (now > m.to + Motion.SLACK) m.to else if (now < m.from - Motion.SLACK) m.from else m.start }

    /** What to do before the first track. */
    val hint get() = if (motion == null && job() == null && g.scope == Scope.CLIP) "To have the window go along with something, put it around that in a frame where it is easy to see, and tap Track." else null

    fun fill(to: LinearLayout) {
        progress = null
        fun say(s: String, bright: Boolean = false) = a.words(s, if (bright) 13f else 12f, if (bright) Ui.TEXT else Ui.DIM).also { it.setPadding(a.dp(3), a.dp(6), a.dp(3), a.dp(4)); to.addView(it) }
        fun wide(s: String, strong: Boolean, f: () -> Unit) = to.addView(a.button(s, strong) { f() }, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(44)).apply { setMargins(a.dp(3), a.dp(5), a.dp(3), a.dp(3)) })
        val l = layer ?: return; val s = a.seg ?: return
        if (g.scope != Scope.CLIP) { say("Windows can follow motion in a clip's own nodes, not in those of a group or the timeline."); return }
        val m = motion; val spot = l.spot != 0
        if (job() != null) { progress = say("", true); wide("Stop", false) { Jobs.cancel { it is Trace && it.piece == s.id }; a.show() }; tick(); return }
        if (m == null) {
            a.options(listOf(Triple("Track", true) { trace(true, true) }, Triple("Only back", false) { trace(false, true) }, Triple("Only ahead", false) { trace(true, false) }), to, 3)
            return
        }
        val (before, after) = rest(m)
        fun go(us: Long) { here = true; a.seekTo((us - s.inUs + s.startUs).coerceIn(s.startUs, s.endUs - 1)) }
        fun time(us: Long) = "%.1f s".format((us - s.inUs) / 1e6)
        if (before == null && after == null) say("Goes along through the whole clip.", true)
        else {
            say("Not tracked ${listOfNotNull(before?.let { "before ${time(it)}" }, after?.let { "after ${time(it)}" }).joinToString(" and ")}. Go there, move the window back onto its place, and track on.", true)
            a.options(listOfNotNull(before?.let { Triple("Go to the start", false) { go(it - frame()) } }, after?.let { Triple("Go to where it ends", false) { go(it + frame()) } }), to)
        }
        a.options(listOf(Triple("Track back from here", false) { trace(false, true) }, Triple("Track on from here", false) { trace(true, false) }), to)
        say("When you move the window, change")
        a.options(listOf(Triple("The whole track", !here) { here = false; a.show() }, Triple("From here on", here) { here = true; a.show() }), to)
        if (spot) { a.options(listOf(Triple("Stop following", false) { free() }), to); return }
        say("Goes along with")
        fun turn(n: String, bit: Int) = Triple(n, l.use and bit != 0) { g.mask(at()) { it.copy(use = it.use xor bit) } }
        a.options(listOf(turn("Left, right", Motion.X), turn("Up, down", Motion.Y), turn("Zoom", Motion.ZOOM), turn("Turn", Motion.TURN)) + (if (l.shape == Shape.GRADIENT) emptyList() else listOf(turn("Perspective", Motion.DEEP))) + Triple("Stop following", false) { free() }, to, 3)
    }

    fun tick() { val t = progress ?: return; val j = job() ?: return; t.text = if (Jobs.current !== j) "Waiting for other work to finish…" else "Tracking, ${(j.progress * 100).toInt()}%" }

    /** The window as it is in the frame on the screen. */
    private fun placed(l: Layer): Layer { val m = motion ?: return l; val w = a.shapeOf(); val (x, y) = l.middle(w); return l.moved(m.at(now, l.use, x, y), w) }

    fun trace(ahead: Boolean, back: Boolean) {
        val s = a.seg ?: return; val l = layer ?: return
        if (a.playing) return a.toast("Stop playing first, at the frame to track from.")
        g.settle()
        a.toTop()
        Jobs.add(a, Trace(s.media, s.id, g.node.id, at(), placed(l), now, s.inUs, s.outUs - 1, ahead, back, if (motion == null) 0 else l.track))
        a.show()
    }

    /** The window stays where it is now, for the whole clip. */
    private fun free() { val l = placed(layer ?: return); here = false; g.free(at(), l.copy(track = 0, use = Motion.FLAT)) }
}
