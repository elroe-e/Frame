package app.frame.ai

import app.frame.Mark

/**
 * Follows a subject and looks at it from close by. The model's masks are small, so the picture is cut to the area around
 * the subject, which moves along with it. A mark is looked at twice: in the whole picture, and then close up with the
 * first mask as a guide. On sample clips that gave better masks than either alone.
 *
 * Not every tap goes to the model. A tap for what does not belong to the subject only goes there while the mask covers its
 * place, and never more than [MOST] go at once: the model was made to have room left over, and with 8 taps it missed twice as
 * much of the subject.
 *
 * [aspect] is the picture's width by its height. [cut] gives a part of the frame at hand the way the model wants it.
 */
class Follower(private val find: Finder, private val aspect: Float, private val cut: (Area) -> FloatArray) {
    private var area = Area.WHOLE

    /** Starts at a marked frame. [base] is the mask that the taps of the mark correct, if there was one. */
    fun mark(us: Long, taps: List<Tap>, base: Matte? = null): Matte {
        val on = taps.filter { it.on }
        /** Taps that a mask does not agree with. They matter most. */
        val wrong = LinkedHashSet<Tap>()
        fun Matte.check(): Boolean = wrong.addAll(taps.filter { (at(it.x, it.y) > 0) != it.on })
        fun use() = wrong.take(MOST).let { w -> on.filter { it !in w }.take(MOST - w.size) + w }
        fun whole() = Matte.of(us, Area.WHOLE, find.step(cut(Area.WHOLE), use()))
        var guide = base
        if (base == null || base.empty) {
            var first = whole()
            if (first.check()) { first = whole(); first.check() }
            if (first.empty) return first.also { area = Area.WHOLE }
            guide = first
        } else base.check()
        area = around(guide!!, null, if (base != null) on else emptyList())!!
        val a = area
        // A correction without anything to correct still says where the subject is not.
        fun near() = use().ifEmpty { taps.take(MOST) }.filter { it in a }.map { it.copy((it.x - a.x) / a.w, (it.y - a.y) / a.h) }
        if (near().none { it.on } && base == null) { area = Area.WHOLE; return guide }
        val n = Tracker.SIZE
        val rough = FloatArray(n * n) { guide.at(a.x + (it % n + .5f) / n * a.w, a.y + (it / n + .5f) / n * a.h) }
        val picture = cut(a)
        var s = find.step(picture, near(), rough)
        if (Matte.of(us, a, s).check()) s = find.step(picture, near(), rough)
        return seen(us, s)
    }

    fun next(us: Long) = seen(us, find.step(cut(area)))

    private fun seen(us: Long, s: Seen): Matte {
        val m = Matte.of(us, area, s)
        area = around(m, area) ?: area.let { a ->
            // The subject is gone. Look for it in a wider and wider area.
            val w = minOf(1f, a.w * 1.15f); val h = minOf(1f, a.h * 1.15f)
            place(a.x + a.w / 2, a.y + a.h / 2, w, h)
        }
        return m
    }

    /** The area to look at for the subject in [m], a little larger or smaller than [old] at most. Null if nothing of it is left. */
    private fun around(m: Matte, old: Area?, also: List<Tap> = emptyList()): Area? {
        val n = Tracker.MASK
        val across = IntArray(n); val down = IntArray(n); var all = 0
        for (i in m.mask.indices) if (m.mask[i].toInt() and 255 > 128) { across[i % n]++; down[i / n]++; all++ }
        if (all < 3) return null
        // A few stray pixels do not make the area larger.
        fun ends(c: IntArray): Pair<Float, Float> { val few = all / 500; var a = 0; var k = c[0]; while (k <= few) k += c[++a]; var b = n - 1; k = c[b]; while (k <= few) k += c[--b]; return a / n.toFloat() to (b + 1) / n.toFloat() }
        val (x0, x1) = ends(across).let { (a, b) -> m.area.x + a * m.area.w to m.area.x + b * m.area.w }
        val (y0, y1) = ends(down).let { (a, b) -> m.area.y + a * m.area.h to m.area.y + b * m.area.h }
        val l = minOf(x0, also.minOfOrNull { it.x } ?: x0); val r = maxOf(x1, also.maxOfOrNull { it.x } ?: x1)
        val t = minOf(y0, also.minOfOrNull { it.y } ?: y0); val b = maxOf(y1, also.maxOfOrNull { it.y } ?: y1)
        // Square, so that the subject keeps its shape, as far as the picture reaches.
        val side = maxOf((r - l) * aspect, b - t, LEAST) * ROOM
        var w = minOf(side / aspect, 1f); var h = minOf(side, 1f)
        if (old != null) { w = minOf(1f, w.coerceIn(old.w * .96f, old.w * 1.1f)); h = minOf(1f, h.coerceIn(old.h * .96f, old.h * 1.1f)) }
        return place((l + r) / 2, (t + b) / 2, w, h)
    }

    private fun place(x: Float, y: Float, w: Float, h: Float) = Area((x - w / 2).coerceIn(0f, 1 - w), (y - h / 2).coerceIn(0f, 1 - h), w, h)

    private companion object { const val ROOM = 1.5f; const val LEAST = .25f; const val MOST = Tracker.TAPS - 1 }
}

/** Frames of a clip, one at a time, in either direction. */
interface Walk : java.io.Closeable {
    /** Stands on the frame at [us]. Returns false if the clip has none there. */
    fun goTo(us: Long): Boolean
    /** Goes through the frames from [fromUs] to [toUs], both included, and backward if that is earlier. Stops when [each] returns false. Returns whether the clip ended first. */
    fun walk(fromUs: Long, toUs: Long, each: (Long) -> Boolean): Boolean
    /** The part [a] of the frame at hand, as the model wants it. */
    fun cut(a: Area): FloatArray
    val aspect: Float
}

/** The stretch between two marks, or from a mark to where the subject is no longer needed. */
data class Span(val from: Mark?, val to: Mark?) {
    /** Names what decides the masks in it, so that tapping another frame leaves the masks of this one valid, and undo finds the old ones again. [old] is the name in versions before 0.9.4. */
    fun name(subject: Int, old: Boolean = false): String {
        // Since 0.9.4 marks like these give other masks.
        val kind = if (!old && listOfNotNull(from, to).any { m -> m.taps.size >= Tracker.TAPS || m.taps.any { !it.on } }) "$KIND taps-2" else KIND
        val h = java.security.MessageDigest.getInstance("SHA-256").digest("$kind $subject $from $to".toByteArray())
        return (if (from == null) "before-" else if (to == null) "after-" else "between-") + h.take(10).joinToString("") { "%02x".format(it) }
    }
    private companion object { const val KIND = "edgetam-512 crop-1.5" }
}

fun spans(marks: List<Mark>) = if (marks.isEmpty()) emptyList() else (listOf(null) + marks).zip(marks + null) { a, b -> Span(a, b) }
