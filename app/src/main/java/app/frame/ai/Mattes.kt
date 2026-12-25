package app.frame.ai

import app.frame.Mark
import app.frame.Media
import app.frame.Subject
import java.io.File
import java.util.concurrent.CancellationException

/**
 * The masks of every subject, kept as files so that they play back at once. Each stretch between two marks has a file of
 * its own. Any thread can read while another one follows a subject.
 */
class Mattes(private val dir: File) {
    /** A frame's matte with those of the frames before and after it. */
    class Three(val before: Matte?, val now: Matte, val after: Matte?)

    private val open = HashMap<String, Tape>()

    @Synchronized private fun tape(subject: Int, name: String): Tape? {
        val k = "$subject/$name"
        return open[k] ?: File(dir, k).takeIf { it.exists() }?.let { f -> Tape(f).also { open[k] = it } }
    }
    @Synchronized private fun fresh(subject: Int, name: String): Tape {
        drop(subject, name)
        return Tape(File(dir, "$subject/$name")).also { open["$subject/$name"] = it }
    }
    @Synchronized private fun drop(subject: Int, name: String) { open.remove("$subject/$name")?.close(); File(dir, "$subject/$name").delete() }
    @Synchronized private fun rename(subject: Int, from: String, to: String) { drop(subject, to); open.remove("$subject/$from")?.close(); File(dir, "$subject/$from").renameTo(File(dir, "$subject/$to")) }

    private fun nameOf(subject: Int, m: Mark, old: Boolean = false) = Span(m, m).name(subject, old).replace("between", "mark")

    /** Subjects as they were before their marks changed, the latest first. Their masks show until the new ones are made. */
    private val before = HashMap<Int, List<Subject>>()
    @Synchronized fun remember(s: Subject) { before[s.id] = (listOf(s) + (before[s.id] ?: emptyList())).distinct().take(8) }

    /** The matte for the frame at [us], or null where the subject was not followed. */
    fun at(s: Subject, us: Long, fps: Double): Matte? = exact(s, us, fps) ?: synchronized(this) { before[s.id] }?.firstNotNullOfOrNull { exact(it, us, fps) }

    private fun exact(s: Subject, us: Long, fps: Double): Matte? {
        val near = (750_000 / fps).toLong()
        val span = spans(s.marks).firstOrNull { (it.from == null || it.from.us <= us) && (it.to == null || us < it.to.us) } ?: return null
        val n = span.name(s.id)
        val mark = listOfNotNull(span.from, span.to).firstOrNull { Math.abs(it.us - us) <= near }
        // Masks of an older version show until they are tracked again.
        return listOf(n, n + FORWARD, n + BACK).firstNotNullOfOrNull { tape(s.id, it)?.get(us, near) } ?: mark?.let { tape(s.id, nameOf(s.id, it))?.get(it.us, near) }
            ?: tape(s.id, span.name(s.id, old = true))?.get(us, near) ?: mark?.let { tape(s.id, nameOf(s.id, it, old = true))?.get(it.us, near) }
    }

    fun three(s: Subject, us: Long, fps: Double): Three? {
        val now = at(s, us, fps) ?: return null
        val step = (1_000_000 / fps).toLong()
        return Three(at(s, now.us - step, fps), now, at(s, now.us + step, fps))
    }

    /** Keeps a mask that a mark corrects, and returns its name. */
    fun keep(subject: Int, m: Matte): String = ("base-" + app.frame.newId().take(8)).also { fresh(subject, it).add(m) }
    fun base(subject: Int, m: Mark): Matte? = m.base?.let { tape(subject, it) }?.let { t -> t.first?.let { t.get(it, 0) } }

    /** Marks one frame and keeps its matte. The walk stands on that frame. */
    fun mark(s: Subject, m: Mark, find: Finder, w: Walk): Matte = Follower(find, w.aspect, w::cut).mark(m.us, m.taps, base(s.id, m)).also { fresh(s.id, nameOf(s.id, m)).add(it) }

    /** The stretches still to follow so that the subject is known from [from] to [to] of the file. */
    fun missing(s: Subject, from: Long, to: Long, fps: Double): List<Span> {
        val slack = (2_500_000 / fps).toLong()
        return spans(s.marks).filter { p ->
            val t = tape(s.id, p.name(s.id))
            when {
                p.from == null -> p.to!!.us > from + slack && !(t != null && (t.ended || (t.first ?: Long.MAX_VALUE) <= from + slack))
                p.to == null -> p.from.us < to - slack && !(t != null && (t.ended || (t.last ?: Long.MIN_VALUE) >= to - slack))
                else -> p.to.us > from && p.from.us < to && t == null
            }
        }
    }

    /** The masks that show were made by an older version, and tracking again gives better ones. */
    fun older(s: Subject) = spans(s.marks).any { val n = it.name(s.id); val o = it.name(s.id, old = true); n != o && tape(s.id, n) == null && tape(s.id, o) != null }

    /** Frames from [from] to [to] in which the subject could not be found. */
    fun lost(s: Subject, from: Long, to: Long): List<Long> = spans(s.marks).flatMap { p -> tape(s.id, p.name(s.id))?.lost ?: emptyList() }.filter { it in from..to }.distinct().sorted()

    /**
     * Follows the subject through [todo]. Between two marks it goes both ways and changes over where the two agree best, so
     * that a correction also mends the frames before it. [progress] throws to stop. What was found until then stays, except
     * between marks.
     */
    fun follow(s: Subject, todo: List<Span>, from: Long, to: Long, find: Finder, w: Walk, progress: (Float) -> Unit) {
        fun length(p: Span) = if (p.from == null) p.to!!.us - from else if (p.to == null) to - p.from.us else 2 * (p.to.us - p.from.us)
        val all = todo.sumOf(::length).coerceAtLeast(1).toFloat(); var done = 0L
        fun run(name: String, m: Mark, end: Long, each: (Matte) -> Unit = {}) {
            val f = Follower(find, w.aspect, w::cut); val t = fresh(s.id, name)
            var first = true
            val ended = w.walk(m.us, end) { us ->
                val x = if (first) f.mark(us, m.taps, base(s.id, m)) else f.next(us)
                first = false
                t.add(x); each(x)
                progress(((done + Math.abs(us - m.us)) / all).coerceIn(0f, 1f))
                true
            }
            if (first) throw java.io.IOException("The marked frame could not be read.")
            if (ended) t.end()
            done += Math.abs(end - m.us)
        }
        for (p in todo) {
            val n = p.name(s.id)
            if (p.from == null) run(n, p.to!!, from)
            else if (p.to == null) run(n, p.from, to)
            else try {
                run(n + FORWARD, p.from, p.to.us)
                val there = tape(s.id, n + FORWARD)!!
                var best = -1f; var change = p.to.us; val middle = (p.from.us + p.to.us) / 2
                run(n + BACK, p.to, p.from.us) { b ->
                    val a = there.get(b.us, 1) ?: return@run
                    // Among places that are as good, the one in the middle.
                    val like = a.likeness(b) - .02f * Math.abs(b.us - middle) / (p.to.us - p.from.us)
                    if (like > best) { best = like; change = b.us }
                }
                val back = tape(s.id, n + BACK)!!
                val whole = fresh(s.id, n + PART)
                for (t in there.times) if (t < change) whole.add(there.get(t, 0)!!)
                for (t in back.times) if (t >= change) whole.add(back.get(t, 0)!!)
                rename(s.id, n + PART, n)
            } finally { for (x in listOf(FORWARD, BACK, PART)) drop(s.id, n + x) }
        }
    }

    /** Deletes what no mark needs any more. */
    @Synchronized fun tidy(media: List<Media>) {
        val keep = media.flatMap { m -> m.subjects.flatMap { s -> spans(s.marks).flatMap { listOf(it.name(s.id), it.name(s.id, old = true)) }.map { "${s.id}/$it" } + s.marks.flatMap { x -> listOfNotNull(nameOf(s.id, x), nameOf(s.id, x, old = true), x.base).map { "${s.id}/$it" } } } }.toSet()
        dir.walkBottomUp().forEach { f -> if (f.isFile) { if ("${f.parentFile!!.name}/${f.name}" !in keep) f.delete() } else if (f != dir && f.list().isNullOrEmpty()) f.delete() }
    }

    private companion object { const val FORWARD = ".f"; const val BACK = ".b"; const val PART = ".p" }
}
