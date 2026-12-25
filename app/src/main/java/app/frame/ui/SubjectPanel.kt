package app.frame.ui

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.TextView
import app.frame.Mark
import app.frame.Media
import app.frame.Segment
import app.frame.Subject
import app.frame.ai.Matte
import app.frame.ai.Subjects
import app.frame.ai.Tap
import app.frame.ai.Tracker
import app.frame.color.Layer
import app.frame.color.Shape
import app.frame.media.Fetch
import app.frame.media.Follow
import app.frame.media.Jobs

/** The part of the Masks tab for a mask that follows a subject: tapping it, tracking it, and mending a frame. */
internal class SubjectPanel(private val a: MainActivity, private val layer: () -> Layer?, private val follow: (Int) -> Unit) {
    /** The next tap marks something that does not belong to the subject. */
    private var leave = false
    /** Frames being looked at right now. */
    private var looking = 0
    private var progress: TextView? = null

    private val here: Triple<Segment, Media, Double>? get() { val s = a.seg ?: return null; val m = a.media ?: return null; return Triple(s, m, m.info?.fps ?: return null) }
    private val subject: Subject? get() = layer()?.takeIf { it.shape == Shape.SUBJECT }?.let { l -> a.media?.subjects?.firstOrNull { it.id == l.subject } }
    /** The mask of this frame is there and nothing is being worked on, so that its spots can be mended. */
    val tracked: Boolean get() { val (s, m, fps) = here ?: return false; val x = subject ?: return false; return m.id == s.media && job() == null && looking == 0 && a.project.mattes.missing(x, s.inUs, s.outUs, fps).isEmpty() }
    private fun job(): Follow? = subject?.let { s -> Jobs.all().filterIsInstance<Follow>().firstOrNull { it.subject == s.id && !it.cancelled } }
    private val fetch get() = Jobs.all().firstOrNull { it is Fetch && !it.cancelled }

    /** The frame on the screen, as a time of the file. */
    private fun now(s: Segment) = a.preview.shownUs(s.id) ?: s.mediaTime(a.line.rate.floor(a.posUs.coerceIn(s.startUs, maxOf(s.startUs, s.endUs - 1))))
    private fun markAt(us: Long, fps: Double) = subject?.marks?.firstOrNull { Math.abs(it.us - us) <= (750_000 / fps).toLong() }
    /** The taps on the frame in view. */
    val taps: List<Tap> get() { val (s, _, fps) = here ?: return emptyList(); return markAt(now(s), fps)?.taps ?: emptyList() }

    /** Where the model would like to know whether that belongs to the subject. Only on a tapped frame, and not where a tap already says so. */
    val asked: List<Tap> get() {
        val (s, _, fps) = here ?: return emptyList(); val x = subject ?: return emptyList(); val m = markAt(now(s), fps) ?: return emptyList()
        if (looking > 0 || m.taps.size >= Tracker.TAPS - 1) return emptyList()
        val at = a.project.mattes.at(x, m.us, fps) ?: return emptyList()
        if (at !== seen?.first) seen = at to at.unsure()
        val near = Math.max(at.area.w, at.area.h) * .06f
        return seen!!.second.filter { p -> m.taps.none { Math.abs(it.x - p.x) < near && Math.abs(it.y - p.y) < near } }
    }
    private var seen: Pair<Matte, List<Tap>>? = null

    /** What the panel shows depends on this. */
    fun key(): Any {
        val (s, m, fps) = here ?: return 0
        val x = subject
        return listOf(Subjects.known(), Subjects.ready(a), fetch != null, leave, looking > 0, m.subjects.map { it.id }, x, taps.size, asked.size, job() != null,
            x?.let { a.project.mattes.missing(it, s.inUs, s.outUs, fps).size }, x?.let { lost(it, s).size })
    }

    private fun lost(x: Subject, s: Segment) = a.project.mattes.lost(x, s.inUs, s.outUs - 1)

    fun fill(to: LinearLayout) {
        progress = null
        fun say(s: String, bright: Boolean = false) = a.words(s, if (bright) 13f else 12f, if (bright) Ui.TEXT else Ui.DIM).also { it.setPadding(a.dp(3), a.dp(6), a.dp(3), a.dp(4)); to.addView(it) }
        fun wide(s: String, strong: Boolean, f: () -> Unit) = to.addView(a.button(s, strong) { f() }, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(44)).apply { setMargins(a.dp(3), a.dp(5), a.dp(3), a.dp(3)) })
        val (s, m, fps) = here ?: return
        if (!Subjects.known()) { say("Following a subject needs a phone with an AI chip that Frame has a mask model for. For now that is the Snapdragon 8 Gen 3, as in the Galaxy S24 Ultra. The other kinds of masks work on every phone."); return }
        if (!Subjects.ready(a)) {
            if (fetch != null) { progress = say("", true); wide("Stop", false) { Jobs.cancel { it is Fetch }; a.show() }; tick(); return }
            say("Tap a person or thing, and the mask follows it through the clip. For this Frame downloads a mask model once, ${(Subjects.model?.bytes ?: 0) / 1_000_000} MB from Hugging Face. Your clips stay on the phone.")
            wide("Download the model", true) { Jobs.add(a, Fetch()); a.show() }
            return
        }
        val x = subject; val n = taps.size; val at = now(s)
        fun list() {
            if (m.subjects.isNotEmpty()) a.options(m.subjects.mapIndexed { i, o -> Triple("Subject ${i + 1}", o.id == x?.id) { follow(o.id) } } +
                Triple("New subject", x == null) { leave = false; follow(Subject.newId()) }, to, 3)
        }
        say(when {
            x == null -> "Tap the person or thing in the picture. Then tap whatever is still missing, such as hair, arms or hands."
            n > 0 && asked.isNotEmpty() -> "The model is not sure at the question marks. Tap those that belong to the subject. $n of ${Tracker.TAPS} taps here."
            n > 0 -> "$n of ${Tracker.TAPS} taps here. Tap a dot to take it away."
            a.project.mattes.at(x, at, fps) != null -> "Mask wrong here? Tap to correct it, then track again."
            else -> "The subject was not tracked in this frame yet."
        })
        a.options(listOf(Triple("Add to the mask", !leave) { leave = false; a.show() }, Triple("Not this", leave) { leave = true; a.show() }), to)
        if (x == null) return list()
        val missing = a.project.mattes.missing(x, s.inUs, s.outUs, fps); val gone = lost(x, s)
        if (job() != null) { progress = say("", true); wide("Stop", false) { Jobs.cancel { it is Follow && it.subject == x.id }; a.show() }; tick() }
        else if (looking > 0) say("Looking at this frame…", true)
        else if (missing.isNotEmpty()) wide(if (a.project.mattes.older(x)) "Track again for a better mask" else if (x.marks.size == 1 && a.project.mattes.at(x, x.marks[0].us + (1_500_000 / fps).toLong(), fps) == null) "Track through the clip" else "Track the rest", true) { track(x, s) }
        else say(if (gone.isEmpty()) "Tracked through this whole clip." else "Tracked through this whole clip. The subject was out of sight or lost in ${gone.size} ${if (gone.size == 1) "frame" else "frames"}.", true)
        // Frames that may need a look.
        val stops = ArrayList<Triple<String, Boolean, () -> Unit>>()
        fun go(us: Long) = a.seekTo((us - s.inUs + s.startUs).coerceIn(s.startUs, s.endUs - 1))
        if (n > 0) stops += Triple("Clear this frame", false) { write(x.without(markAt(at, fps)!!.us)) }
        if (gone.isNotEmpty()) stops += Triple("Go to where it is lost", false) { go(gone.withIndex().filter { (i, t) -> i == 0 || t - gone[i - 1] > 1_500_000 / fps }.map { it.value }.let { l -> l.firstOrNull { it > at + 1000 } ?: l[0] }) }
        val other = x.marks.map { it.us }.filter { Math.abs(it - at) > 750_000 / fps && it in s.inUs until s.outUs }
        if (other.isNotEmpty()) stops += Triple(if (other.size == 1) "Go to the tapped frame" else "Next tapped frame", false) { go(other.firstOrNull { it > at } ?: other[0]) }
        if (stops.isNotEmpty()) a.options(stops, to)
        list()
    }

    /** Brings the numbers up to date while a job runs. */
    fun tick() {
        val t = progress ?: return
        val f = job(); val j = f ?: fetch ?: return
        t.text = if (Jobs.current !== j) "Waiting for other work to finish…" else (if (f != null) "Tracking" else "Downloading the model") + ", ${(j.progress * 100).toInt()}%"
    }

    private fun track(x: Subject, s: Segment) { Jobs.add(a, Follow(s.media, x.id, s.inUs, s.outUs)); a.show() }

    /** Keeps a subject's new marks as one undo step. What is being tracked for the old ones is not needed any more. */
    private fun write(x: Subject) {
        val m = a.media ?: return
        Jobs.cancel { it is Follow && it.subject == x.id }
        m.subjects.firstOrNull { it.id == x.id }?.let(a.project.mattes::remember)
        a.document { it.withSubject(m.id, x.id) { x } }
    }

    /** A tap on the picture, from 0 to 1. [near] is how far away a dot still counts as touched, in widths and heights. */
    fun tapped(x: Float, y: Float, near: Pair<Float, Float>) {
        val (s, m, fps) = here ?: return
        val l = layer() ?: return
        if (!Subjects.known() || !Subjects.ready(a)) return
        a.showMask = true
        val old = subject ?: Subject(l.subject)
        val us = now(s); val mark = markAt(us, fps)
        val touched = mark?.taps?.indices?.firstOrNull { i -> Math.abs(mark.taps[i].x - x) < near.first && Math.abs(mark.taps[i].y - y) < near.second }
        val next = if (touched != null) mark.copy(taps = mark.taps.filterIndexed { i, _ -> i != touched }) else {
            if ((mark?.taps?.size ?: 0) >= Tracker.TAPS) return a.toast("${Tracker.TAPS} taps on one frame are the most. Tap a dot to take it away first.")
            val t = Tap(x, y, !leave)
            if (mark != null) mark.copy(taps = mark.taps + t) else {
                // The mask that is here already stays, and the tap adds to it or takes away from it.
                val there = a.project.mattes.at(old, us, fps)?.takeIf { !it.empty }
                Mark(us, listOf(t), there?.let { a.project.mattes.keep(old.id, it) })
            }
        }
        if (next.base == null && next.taps.isNotEmpty() && next.taps.none { it.on }) return a.toast("Tap the subject itself first, then what does not belong to it.")
        val now = if (next.taps.isEmpty()) old.without(next.us) else old.with(next)
        if (next.taps.isNotEmpty()) looking++
        write(now)
        if (next.taps.isEmpty()) return
        Subjects.mark(a, a.project, m, now, next) { e -> a.runOnUiThread {
            looking--
            if (a.isDestroyed) return@runOnUiThread
            if (e != null) a.say("The mask model could not look at this frame: ${e.message ?: e.javaClass.simpleName}")
            else if (a.project.mattes.at(now, us, fps)?.empty == true) a.toast("Nothing was found there. Try another place on the subject.")
            a.show()
        } }
    }
}
