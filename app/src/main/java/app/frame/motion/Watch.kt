package app.frame.motion

import app.frame.Media
import app.frame.Project
import app.frame.Segment
import app.frame.color.Layer
import app.frame.color.Node
import app.frame.color.Shape
import app.frame.media.FfmpegSource
import app.frame.media.Frames
import app.frame.media.Survey
import app.frame.media.Trace
import java.io.Closeable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A clip's frames in grey, from one time of the file to another in either direction, until [walk]'s function says to stop. */
interface Greys : Closeable {
    fun walk(fromUs: Long, toUs: Long, each: (Long, Grey) -> Boolean)
    /** The same in color, where there is any. */
    fun colors(fromUs: Long, toUs: Long, each: (Long, Colors) -> Boolean) {}
}

/** Looks through clips for how windows and cameras move. Runs as background work. */
object Watch {
    /** Replaced in tests. */
    var look: (Project, Media) -> Greys = { p, m ->
        val fd = p.picture(m)
        try {
            val s = FfmpegSource("", fd.fd)
            val f = try { Frames(s, m, longer = 960) } catch (e: Throwable) { s.close(); throw e }
            object : Greys {
                override fun walk(fromUs: Long, toUs: Long, each: (Long, Grey) -> Boolean) { f.walk(fromUs, toUs) { us -> each(us, f.grey()) } }
                override fun colors(fromUs: Long, toUs: Long, each: (Long, Colors) -> Boolean) { f.walk(fromUs, toUs) { us -> each(us, f.colors()) } }
                override fun close() { f.close(); fd.close() }
            }
        } catch (e: Throwable) { fd.close(); throw e }
    }

    /** Frames in a row without the window before it counts as lost. */
    private const val GIVE_UP = 12

    /** How deep inside a mask's window a place is: 1 in its middle and nothing at its edge. Places are in heights of the picture. */
    fun inside(l: Layer, aspect: Double): (Double, Double) -> Double {
        val (cx, cy) = l.middle(aspect); val a = l.angle * 2 * PI; val k = cos(a); val s = sin(a)
        val o = if (l.shape.free) l.outline() else emptyList()
        return { x, y ->
            val u = (k * (x - cx) + s * (y - cy)) / l.rx; val v = (-s * (x - cx) + k * (y - cy)) / l.ry
            when (l.shape) {
                Shape.ELLIPSE -> 1 - hypot(u, v)
                Shape.RECT -> 1 - maxOf(abs(u), abs(v))
                Shape.POLYGON, Shape.CURVE -> { var w = false; var j = o.size - 1
                    for (i in o.indices) { val (ax, ay) = o[i]; val (bx, by) = o[j]; if ((ay > v) != (by > v) && u < (bx - ax) * (v - ay) / (by - ay) + ax) w = !w; j = i }
                    if (w) .5 else -1.0 }
                else -> .5 // everything there is
            }
        }
    }

    /** Follows a window. Returns null when there is nothing in it to hold on to. */
    fun follow(g: Greys, media: String, inside: (Double, Double) -> Double, us: Long, from: Long, to: Long, ahead: Boolean, back: Boolean, progress: (Float) -> Unit): Motion? {
        class Seen(val us: Long, val flat: Warp, val deep: Warp)
        val all = ArrayList<Seen>(); val ways = listOf(to).filter { ahead } + listOf(from).filter { back }
        val total = ways.sumOf { abs(it - us) }.coerceAtLeast(1); var done = 0L
        for (end in ways) {
            var t: WindowTracker? = null; val gap = ArrayList<Long>(); val l = ArrayList<Seen>()
            g.walk(us, end) { at, p ->
                progress(((done + abs(at - us)).toFloat() / total).coerceIn(0f, 1f))
                val w = t
                if (w == null) {
                    t = WindowTracker(p, inside).also { if (!it.able) return@walk false }; l += Seen(at, Warp.NONE, Warp.NONE); true
                } else if (w.next(p)) {
                    // Frames in which it was out of sight for a moment lie between those around them.
                    val a = l.last(); val b = Seen(at, w.flat, w.deep)
                    gap.forEach { x -> val k = (x - a.us).toDouble() / (at - a.us); l += Seen(x, a.flat.toward(b.flat, k), a.deep.toward(b.deep, k)) }
                    gap.clear(); l += b; true
                } else { gap += at; gap.size < GIVE_UP }
            }
            if (t?.able != true) return null
            done += abs(end - us)
            all += if (all.isEmpty()) l else l.drop(1)
        }
        all.sortBy { it.us }
        return Motion(media, LongArray(all.size) { all[it].us }, all.map { it.flat }, all.map { it.deep })
    }

    /** Tracks a mask's window and has the mask go along. Returns what to tell the person, if anything. */
    fun trace(p: Project, m: Media, j: Trace, progress: (Float) -> Unit): String? {
        val aspect = m.shape.let { (w, h) -> w / h.toDouble() }
        val fps = m.info?.fps ?: 25.0; val subject = if (j.layer.spot != 0) m.subjects.firstOrNull { it.id == j.layer.subject } else null
        return look(p, m).use { g ->
            val new = follow(g, m.id, inside(j.layer, aspect), j.us, j.fromUs, j.toUs, j.ahead, j.back) { progress(if (subject == null) it else it * .6f) }
                ?: return "There is too little detail in this window to follow, such as plain sky or a blurred wall. Make it larger, or put it on something with edges."
            val old = p.motions[j.old]; val whole = if (old == null) new else old.joined(new, j.us, j.back); val id = p.motions.add(whole)
            if (j.tile != null) { p.change { d -> d.copy(timelines = d.timelines.map { t -> t.change(j.piece) { s -> s.copy(comp = s.comp?.change(j.tile) { x -> x.copy(track = id) }) } }) }; return null }
            fun Node.with() = mask(j.mask) { if (it.shape == Shape.SUBJECT) it else it.copy(track = id) }
            val node = p.document.timelines.firstNotNullOfOrNull { it[j.piece] }?.nodes?.firstOrNull { it.id == j.node }?.with()
            // A spot also looks at the colors in every frame, because the outline of what it lies on changes.
            if (subject != null && node != null) { val by = Belongs(aspect)
                p.motions.spots(id) { keep -> g.colors(whole.from, whole.to) { us, c ->
                    progress(.6f + .4f * ((us - whole.from).toFloat() / (whole.to - whole.from).coerceAtLeast(1)).coerceIn(0f, 1f))
                    val l = node.gradeAt(us).layers.getOrNull(j.mask) ?: return@colors false; val (x, y) = l.middle(aspect)
                    p.mattes.at(subject, us, fps)?.let { by.look(us, c, l.moved(whole.at(us, l.use, x, y), aspect), it) }?.let(keep); true } } }
            p.change { d -> d.copy(timelines = d.timelines.map { t -> t.change(j.piece) { s -> s.copy(nodes = s.nodes.map { n -> if (n.id != j.node) n else n.with() }) } }) }
            null
        }
    }

    /** How the camera moves from each frame to the next. */
    fun camera(g: Greys, media: String, from: Long, to: Long, progress: (Float) -> Unit): Motion {
        val times = ArrayList<Long>(); val steps = ArrayList<CameraStep>(); var last: Grey? = null
        g.walk(from, to) { at, p ->
            progress(((at - from).toFloat() / (to - from).coerceAtLeast(1)).coerceIn(0f, 1f))
            times += at; steps += last?.let { CameraStep.between(it, p) } ?: CameraStep(Warp.NONE, Warp.NONE, Warp.NONE); last = p; true
        }
        if (times.isEmpty()) throw java.io.IOException("No frames could be read from this clip.")
        return Motion(media, times.toLongArray(), steps.map { it.flat }, steps.map { it.deep }, steps.map { it.move })
    }

    fun survey(p: Project, m: Media, j: Survey, progress: (Float) -> Unit) {
        val id = p.motions.add(look(p, m).use { camera(it, m.id, j.fromUs, j.toUs, progress) })
        p.change { d -> d.copy(timelines = d.timelines.map { t -> t.change(j.piece) { s: Segment -> s.copy(steady = (s.steady ?: Steady(0)).copy(track = id, on = true)) } }) }
    }
}
