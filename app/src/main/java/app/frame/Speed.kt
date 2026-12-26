package app.frame

import app.frame.color.Ease
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * From [us] on, a clip runs at [speed]. The change from the speed before is spread over [ramp] microseconds of the clip, half
 * of them before that place, and follows [ease].
 */
data class Turn(val us: Long, val speed: Float, val ramp: Long = 0, val ease: Ease = Ease.SMOOTH)

/** At [us] the picture stands still for [lengthUs]. */
data class Hold(val us: Long, val lengthUs: Long)

/**
 * How fast a clip runs, from place to place. With a speed a piece plays a clip that does not exist as a file: its times are
 * those of the clip as it runs, here called clock times, and this says which moment of the file each of them shows. So every
 * edit works on it as on any other clip. The first of the [turns] is at 0, and they and the [holds] are in order. A clip that runs backwards is [back] long, one
 * [frame] of it takes so long, and its places count from its end.
 */
data class Speed(val turns: List<Turn>, val holds: List<Hold> = emptyList(), val back: Long = 0, val frame: Long = 0,
    /** Mixes neighbouring frames where the clip runs slower than its frames last. */
    val mix: Boolean = true) {
    constructor(speed: Float) : this(listOf(Turn(0, speed)))

    /** Nothing but the clip as it is. */
    val plain get() = back == 0L && turns.size == 1 && turns[0].speed == 1f && holds.isEmpty()

    /** Matching places and clock times, with a straight line from each to the next. */
    private val table: Pair<DoubleArray, DoubleArray> by lazy {
        val p = ArrayList<Double>(); val c = ArrayList<Double>()
        fun add(place: Double, clock: Double) { p += place; c += clock }
        add(0.0, 0.0)
        turns.forEachIndexed { i, t ->
            val half = half(i)
            if (i > 0) {
                val a = ln(turns[i - 1].speed.toDouble()); val b = ln(t.speed.toDouble())
                fun still(u: Double) = exp(-(a + (b - a) * t.ease.at(u.toFloat()))) // clock time for each microsecond of the clip
                add(t.us - half, c.last() + (t.us - half - p.last()) / turns[i - 1].speed)
                if (half > 0) for (k in 0 until STEPS) {
                    val u = k.toDouble() / STEPS; val step = 2 * half / STEPS
                    add(p.last() + step, c.last() + step * (still(u) + 4 * still(u + .5 / STEPS) + still(u + 1.0 / STEPS)) / 6)
                }
            }
        }
        for (h in holds) {
            val at = h.us.toDouble(); val i = p.indexOfLast { it <= at }
            val on = if (i == p.size - 1) c[i] + (at - p[i]) / turns.last().speed else c[i] + (c[i + 1] - c[i]) * (at - p[i]) / (p[i + 1] - p[i])
            for (k in i + 1 until c.size) c[k] += h.lengthUs.toDouble()
            p.addAll(i + 1, listOf(at, at)); c.addAll(i + 1, listOf(on, on + h.lengthUs))
        }
        p.toDoubleArray() to c.toDoubleArray()
    }

    /** Half the length of a ramp. Two ramps never run into each other. */
    private fun half(i: Int): Double = if (i == 0) 0.0 else minOf(turns[i].ramp, turns[i].us - turns[i - 1].us, turns.getOrNull(i + 1)?.let { it.us - turns[i].us } ?: Long.MAX_VALUE) / 2.0

    /** The place in the clip, counted the way it runs, at a clock time. */
    fun at(clock: Double): Double {
        val (p, c) = table
        if (clock <= 0) return clock * turns[0].speed
        var i = c.binarySearch(clock).let { if (it >= 0) it else -it - 2 }
        while (i + 1 < c.size && c[i + 1] <= clock) i++
        if (i == c.size - 1) return p[i] + (clock - c[i]) * turns.last().speed
        return p[i] + (p[i + 1] - p[i]) * (clock - c[i]) / (c[i + 1] - c[i])
    }
    fun place(clock: Long) = Math.round(at(clock.toDouble()))

    /** The clock time at which a place comes. Where the picture stands still, that is when it starts to. */
    fun clock(place: Long): Long {
        val (p, c) = table
        if (place <= 0) return Math.round(place / turns[0].speed.toDouble())
        // Places are whole microseconds, so one may lie just beside where a hold begins.
        val i = p.indexOfFirst { it + SAME >= place }
        if (i < 0) return Math.round(c.last() + (place - p.last()) / turns.last().speed)
        if (i == 0) return 0
        return Math.round(c[i - 1] + (c[i] - c[i - 1]) * ((place - p[i - 1]) / (p[i] - p[i - 1])).coerceIn(0.0, 1.0))
    }

    /** The moment of the file that shows at a clock time, and the other way round. */
    fun file(clock: Long) = place(clock).let { if (back > 0) (back - frame - it).coerceAtLeast(0) else it }
    fun clockOf(file: Long) = clock(if (back > 0) back - frame - file else file)

    /** How fast the clip runs at a clock time. 0 while it stands still. */
    fun speedAt(clock: Long): Float = (at(clock + 500.0) - at(clock - 500.0)).toFloat() / 1000

    /** Which turn a place comes after. */
    fun turnAt(place: Long) = turns.indexOfLast { it.us <= place + SAME }.coerceAtLeast(0)
    fun holdAt(place: Long) = holds.firstOrNull { abs(it.us - place) <= SAME }?.lengthUs ?: 0
    /** Stands still at a place for so long. 0 ends that. */
    fun hold(place: Long, lengthUs: Long): Speed { val h = holds.firstOrNull { abs(it.us - place) <= SAME }; val rest = holds.filter { it !== h }
        return copy(holds = if (lengthUs <= 0) rest else (rest + Hold(h?.us ?: place, lengthUs)).sortedBy { it.us }) }

    fun change(i: Int, f: (Turn) -> Turn) = copy(turns = turns.mapIndexed { k, t -> if (k == i) f(t) else t })
    /** A new place where the speed can change, or what is there already. */
    fun with(place: Long, f: (Turn) -> Turn = { it }): Speed {
        val i = turnAt(place)
        return if (abs(turns[i].us - place) <= SAME) change(i, f) else copy(turns = turns.take(i + 1) + f(Turn(place, turns[i].speed)) + turns.drop(i + 1))
    }
    fun without(i: Int) = copy(turns = turns.filterIndexed { k, _ -> k != i })

    /** The same places at the same speeds, but the other way round. */
    fun turned(fileUs: Long, fps: Double): Speed {
        val l = turns.indices.reversed().map { i -> val next = turns.getOrNull(i + 1)
            if (next == null) Turn(0, turns[i].speed) else Turn(maxOf(1, fileUs - next.us), turns[i].speed, next.ramp, next.ease.let { Ease(rest(it.x2), rest(it.y2), rest(it.x1), rest(it.y1)) }) }
        val h = holds.reversed().map { it.copy(us = maxOf(0, (if (back > 0) back - frame else fileUs - (1_000_000 / fps).toLong()) - it.us)) }
        return if (back > 0) copy(turns = l, holds = h, back = 0, frame = 0) else copy(turns = l, holds = h, back = fileUs, frame = (1_000_000 / fps).toLong())
    }

    fun toJson(): JSONObject = JSONObject().put("back", back).put("frame", frame).put("mix", mix)
        .put("turns", JSONArray(turns.map { JSONObject().put("at", it.us).put("speed", it.speed.toDouble()).put("ramp", it.ramp).put("ease", JSONArray(listOf(it.ease.x1, it.ease.y1, it.ease.x2, it.ease.y2).map(Float::toDouble))) }))
        .put("holds", JSONArray(holds.map { JSONObject().put("at", it.us).put("length", it.lengthUs) }))

    /** Rounded, so that turning twice changes nothing. */
    private fun rest(v: Float) = Math.round((1 - v) * 10_000) / 10_000f

    companion object {
        private const val STEPS = 32
        private const val SAME = 2
        const val SLOWEST = .05f
        const val FASTEST = 16f

        fun fromJson(j: JSONObject) = Speed(j.getJSONArray("turns").let { a -> List(a.length()) { i -> a.getJSONObject(i).let { t ->
            val e = t.getJSONArray("ease"); fun x(k: Int) = e.getDouble(k).toFloat()
            Turn(t.getLong("at"), t.getDouble("speed").toFloat(), t.getLong("ramp"), Ease(x(0), x(1), x(2), x(3))) } } }, j.getJSONArray("holds").let { a -> List(a.length()) { i -> a.getJSONObject(i).let { Hold(it.getLong("at"), it.getLong("length")) } } }, j.getLong("back"), j.getLong("frame"), j.getBoolean("mix"))
    }
}
