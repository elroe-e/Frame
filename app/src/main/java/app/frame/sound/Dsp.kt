package app.frame.sound

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Everything runs at this rate, in stereo, with 1.0 as full scale. */
const val RATE = 48_000

/** Works on sound in place: [n] pairs of left and right. What comes out may be later than what went in by [latency] samples. */
interface Process { val latency: Int get() = 0; fun run(b: FloatArray, n: Int) }

/** A filter of the second order. */
class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) : Process {
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
    override fun run(b: FloatArray, n: Int) {
        var l1 = x1; var l2 = x2; var r1 = y1; var r2 = y2; var i = 0
        while (i < n * 2) {
            val l = b[i].toDouble(); val u = b0 * l + l1; l1 = b1 * l - a1 * u + l2; l2 = b2 * l - a2 * u; b[i] = u.toFloat()
            val r = b[i + 1].toDouble(); val w = b0 * r + r1; r1 = b1 * r - a1 * w + r2; r2 = b2 * r - a2 * w; b[i + 1] = w.toFloat()
            i += 2
        }
        // Numbers that fade towards nothing without end would slow processors down.
        fun calm(v: Double) = if (abs(v) < 1e-18) 0.0 else v
        x1 = calm(l1); x2 = calm(l2); y1 = calm(r1); y2 = calm(r2)
    }
    /** How much it lets through at a frequency, in dB. */
    fun at(hz: Double): Double {
        val w = 2 * PI * hz / RATE; val c1 = cos(w); val c2 = cos(2 * w); val s1 = sin(w); val s2 = sin(2 * w)
        val u = b0 + b1 * c1 + b2 * c2; val v = b1 * s1 + b2 * s2; val p = 1 + a1 * c1 + a2 * c2; val q = a1 * s1 + a2 * s2
        return 10 * log10(max(1e-20, (u * u + v * v) / (p * p + q * q)))
    }

    companion object {
        private fun of(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) = Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        private fun w(hz: Float) = 2 * PI * min(hz.toDouble(), RATE * .49) / RATE
        // After Robert Bristow-Johnson's audio EQ cookbook.
        fun highPass(hz: Float, q: Float): Biquad { val w = w(hz); val a = sin(w) / (2 * q); val c = cos(w); return of((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + a, -2 * c, 1 - a) }
        fun lowPass(hz: Float, q: Float): Biquad { val w = w(hz); val a = sin(w) / (2 * q); val c = cos(w); return of((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + a, -2 * c, 1 - a) }
        fun bell(hz: Float, q: Float, db: Float): Biquad { val w = w(hz); val g = 10.0.pow(db / 40.0); val a = sin(w) / (2 * q); val c = cos(w); return of(1 + a * g, -2 * c, 1 - a * g, 1 + a / g, -2 * c, 1 - a / g) }
        fun shelf(hz: Float, q: Float, db: Float, high: Boolean): Biquad { val w = w(hz); val g = 10.0.pow(db / 40.0); val s = if (high) -1 else 1; val c = cos(w); val a = 2 * sqrt(g) * sin(w) / (2 * q)
            return of(g * ((g + 1) - s * (g - 1) * c + a), s * 2 * g * ((g - 1) - s * (g + 1) * c), g * ((g + 1) - s * (g - 1) * c - a), (g + 1) + s * (g - 1) * c + a, -s * 2 * ((g - 1) + s * (g + 1) * c), (g + 1) + s * (g - 1) * c - a) }
        fun notch(hz: Float, q: Float, depth: Float): Biquad { val w = w(hz); val a = sin(w) / (2 * q); val c = cos(w); return of(1 + a * (1 - depth), -2 * c, 1 - a * (1 - depth), 1 + a, -2 * c, 1 - a) }

        /** The filters of an equalizer's settings, without those that do nothing. */
        fun bands(v: List<Float>): List<Biquad> = List(6) { i -> val (on, hz, db, q) = v.subList(i * 4, i * 4 + 4)
            if (on < .5f) null else when (i) { 0 -> highPass(hz, q); 5 -> lowPass(hz, q); 1 -> if (db == 0f) null else shelf(hz, q, db, false); 4 -> if (db == 0f) null else shelf(hz, q, db, true); else -> if (db == 0f) null else bell(hz, q, db) } }.filterNotNull()
    }
}

private fun db(v: Float) = if (v < 1e-6f) -120f else 20 * log10(v)
private fun lin(db: Float) = 10f.pow(db / 20)
/** How much is left after each step of [STEP] samples, for something that takes [ms]. */
private fun slow(ms: Float) = exp(-STEP / (RATE * max(ms, .02f) / 1000.0)).toFloat()
/** Gains are worked out for so many samples at a time, and run evenly from one to the next. */
private const val STEP = 8

/** Something that turns the sound down depending on how loud it is. */
abstract class Dynamics : Process {
    private var gain = 1f
    /** The gain in dB for a level in dB, a moment after the last one. */
    protected abstract fun follow(level: Float): Float
    protected open fun level(b: FloatArray, from: Int, to: Int): Float { var m = 0f; for (i in from until to) m = max(m, abs(b[i])); return m }
    /** The strongest that it turned down since it was asked, in dB. */
    @Volatile var down = 0f
    override fun run(b: FloatArray, n: Int) {
        var i = 0; var most = 0f
        while (i < n) {
            val to = min(n, i + STEP); val g = follow(db(level(b, i * 2, to * 2))); most = min(most, g)
            val want = lin(g); val d = (want - gain) / (to - i)
            for (k in i until to) { gain += d; b[k * 2] *= gain; b[k * 2 + 1] *= gain }
            gain = want; i = to
        }
        down = most
    }
}

class Compressor(v: List<Float>) : Dynamics() {
    private val threshold = v[0]; private val slope = if (v[1] >= 20f) 1f else 1 - 1 / v[1]; private val knee = v[2]; private val attack = slow(v[3]); private val release = slow(v[4]); private val up = v[5]
    private var now = 0f
    override fun follow(level: Float): Float {
        val over = level - threshold
        val want = if (over <= -knee / 2) 0f else if (over < knee / 2) -slope * (over + knee / 2) * (over + knee / 2) / (2 * knee) else -slope * over
        now = want + (now - want) * (if (want < now) attack else release)
        return now + up
    }
}

/** Turns down what is under a threshold. A high ratio shuts it, a low one only widens the distance between loud and quiet. */
class Gate(v: List<Float>) : Dynamics() {
    private val threshold = v[0]; private val ratio = if (v[1] >= 20f) 100f else v[1]; private val floor = v[2]; private val open = slow(v[3]); private val hold = (v[4] * RATE / 1000 / STEP).toInt(); private val close = slow(v[5])
    private var now = 0f; private var held = 0
    override fun follow(level: Float): Float {
        var want = if (level >= threshold) 0f else max(floor, (level - threshold) * (ratio - 1))
        if (want >= now) held = hold else if (held > 0) { held--; want = now }
        now = want + (now - want) * (if (want > now) open else close)
        return now
    }
}

/** Turns down only the high part, and only while that is loud. */
class DeEsser(v: List<Float>) : Process {
    private val threshold = v[1]; private val most = v[2]
    // Two halves that are in step with each other and add up to all of it.
    private val high = List(2) { Biquad.highPass(v[0], .70711f) }; private val low = List(2) { Biquad.lowPass(v[0], .70711f) }; private var part = FloatArray(0)
    private val attack = slow(1f); private val release = slow(60f); private var now = 0f; private var gain = 1f
    override fun run(b: FloatArray, n: Int) {
        if (part.size < n * 2) part = FloatArray(n * 2)
        b.copyInto(part, 0, 0, n * 2); high.forEach { it.run(part, n) }; low.forEach { it.run(b, n) }
        var i = 0
        while (i < n) {
            val to = min(n, i + STEP); var m = 0f; for (k in i * 2 until to * 2) m = max(m, abs(part[k]))
            val want = (threshold - db(m)).coerceIn(most, 0f); now = want + (now - want) * (if (want < now) attack else release)
            val g = lin(now); val d = (g - gain) / (to - i)
            for (k in i until to) { gain += d; b[k * 2] += part[k * 2] * gain; b[k * 2 + 1] += part[k * 2 + 1] * gain }
            gain = g; i = to
        }
    }
}

/** Looks a little ahead, so that it is quiet enough before a peak comes and never has to cut one off. */
class Limiter(v: List<Float>) : Process {
    private val ceiling = lin(v[0]); private val push = lin(v[1]); private val release = exp(-1 / (RATE * v[2] / 1000.0)).toFloat()
    override val latency = AHEAD
    private val wait = FloatArray(AHEAD * 2); private var at = 0
    /** The gain that each of the next samples needs. The lowest of them counts, and it is reached along a smooth way. */
    private val need = FloatArray(AHEAD) { 1f }; private var low = 1f; private var lowFor = 0
    private val smooth = FloatArray(AHEAD) { 1f }; private var sum = AHEAD.toDouble()
    private var now = 1f
    override fun run(b: FloatArray, n: Int) {
        for (i in 0 until n) {
            val l = b[i * 2] * push; val r = b[i * 2 + 1] * push; val p = max(abs(l), abs(r)); val g = if (p > ceiling) ceiling / p else 1f
            need[at] = g
            if (g <= low) { low = g; lowFor = AHEAD } else if (--lowFor <= 0) { low = 1f; for (k in 1..AHEAD) { val x = need[(at + k) % AHEAD]; if (x <= low) { low = x; lowFor = k } } }
            now = if (low < now) low else low + (now - low) * release
            sum += now - smooth[at]; smooth[at] = now
            val q = min(1.0, sum / AHEAD).toFloat(); val o = at * 2
            b[i * 2] = (wait[o] * q).coerceIn(-ceiling, ceiling); b[i * 2 + 1] = (wait[o + 1] * q).coerceIn(-ceiling, ceiling); wait[o] = l; wait[o + 1] = r
            if (++at == AHEAD) { at = 0; sum = 0.0; for (x in smooth) sum += x }
        }
        down = db(now)
    }
    @Volatile var down = 0f
    private companion object { const val AHEAD = 144 /* 3 ms */ }
}

class Echo(v: List<Float>) : Process {
    private val size = (v[0] * RATE / 1000).toInt().coerceAtLeast(1); private val again = v[1]; private val cross = v[2]; private val dark = 1 - v[3] * .9f; private val amount = v[4]
    private val line = FloatArray(size * 2); private var at = 0; private var lowL = 0f; private var lowR = 0f
    override fun run(b: FloatArray, n: Int) {
        for (i in 0 until n) {
            val o = at * 2; val l = line[o]; val r = line[o + 1]
            lowL += (l - lowL) * dark; lowR += (r - lowR) * dark
            val inL = b[i * 2]; val inR = b[i * 2 + 1]
            // From side to side, everything starts on the left and changes over each time.
            val mid = (inL + inR) / 2
            line[o] = inL + (mid - inL) * cross + (lowL + (lowR - lowL) * cross) * again + 1e-20f; line[o + 1] = inR * (1 - cross) + (lowR + (lowL - lowR) * cross) * again + 1e-20f
            b[i * 2] = inL + l * amount; b[i * 2 + 1] = inR + r * amount
            if (++at == size) at = 0
        }
    }
}

/** Eight delays that feed each other, which soon gives as many echoes as a room. */
class Reverb(v: List<Float>) : Process {
    private val sizes = IntArray(8) { (LENGTHS[it] * (.35f + v[1])).toInt() or 1 }
    private val lines = Array(8) { FloatArray(sizes[it]) }; private val at = IntArray(8); private val low = FloatArray(8)
    private val keep = FloatArray(8) { 10f.pow(-3f * sizes[it] / (RATE * v[0])) }; private val dark = v[2] * .85f; private val amount = v[4]
    private val before = FloatArray(max(1, (v[3] * RATE / 1000).toInt()) * 2); private var b0 = 0
    /** Short passes that spread a click before it goes in. */
    private val spread = Array(4) { FloatArray(SPREAD[it]) }; private val sAt = IntArray(4)
    private val x = FloatArray(8)
    override fun run(b: FloatArray, n: Int) {
        for (i in 0 until n) {
            val dl = before[b0]; val dr = before[b0 + 1]; before[b0] = b[i * 2]; before[b0 + 1] = b[i * 2 + 1]; b0 += 2; if (b0 == before.size) b0 = 0
            var p = dl; var q = dr
            for (k in 0..3) { val s = spread[k]; val a = sAt[k]; val y = s[a]; val z = if (k % 2 == 0) p else q; val u = z - .6f * y; s[a] = u + 1e-20f; if (k % 2 == 0) p = y + .6f * u else q = y + .6f * u; sAt[k] = if (a + 1 == s.size) 0 else a + 1 }
            var sum = 0f
            for (k in 0..7) { val y = lines[k][at[k]]; low[k] = y + (low[k] - y) * dark; x[k] = low[k] * keep[k]; sum += x[k] }
            sum *= .25f
            for (k in 0..7) { val l = lines[k]; l[at[k]] = x[k] - sum + (if (k % 2 == 0) p else q) * .5f + 1e-20f; if (++at[k] == l.size) at[k] = 0 }
            b[i * 2] += (x[0] + x[2] - x[4] - x[6]) * amount * .7f; b[i * 2 + 1] += (x[1] + x[3] - x[5] - x[7]) * amount * .7f
        }
    }
    private companion object { val LENGTHS = floatArrayOf(1423f, 1637f, 1873f, 2111f, 2393f, 2677f, 2999f, 3343f); val SPREAD = intArrayOf(142, 107, 379, 277) }
}

/**
 * Plays short pieces at another speed and lays them over each other. Each new piece starts where it fits best onto what
 * was played before, so that tones run on.
 */
class Pitch(v: List<Float>) : Process {
    private val ratio = 2.0.pow(v[0] / 12.0)
    override val latency = SEEN
    private val ring = FloatArray(SIZE * 2); private var wrote = 0L; private var read = 0.0; private var old = 0.0; private var fade = 0
    init { wrote = SEEN.toLong() }
    private fun at(x: Double, side: Int): Float { val k = Math.floor(x).toLong(); val f = (x - k).toFloat(); val a = ring[((k and MASK) * 2).toInt() + side]; return a + (ring[((k + 1 and MASK) * 2).toInt() + side] - a) * f }
    override fun run(b: FloatArray, n: Int) {
        for (i in 0 until n) {
            val w = ((wrote and MASK) * 2).toInt(); ring[w] = b[i * 2]; ring[w + 1] = b[i * 2 + 1]; wrote++
            val target = (wrote - SEEN).toDouble() // where it would be without a change
            val off = read - target
            if (fade == 0 && abs(off) > DRIFT) { old = read; read = fit(target - (if (off > 0) DRIFT else -DRIFT) * .8); fade = CROSS }
            val g = if (fade > 0) .5f - .5f * cos(PI.toFloat() * (CROSS - fade) / CROSS) else 1f
            for (s in 0..1) b[i * 2 + s] = if (fade > 0) at(read, s) * g + at(old, s) * (1 - g) else at(read, s)
            if (fade > 0) { fade--; old += ratio }
            read += ratio
        }
    }
    /** The place near [x] whose sound is most like that at [old]. */
    private fun fit(x: Double): Double {
        val o = Math.floor(old).toLong(); val f = old - o; var best = Float.NEGATIVE_INFINITY; var at = 0
        fun like(d: Int, step: Int): Float { val k = Math.floor(x).toLong() + d; var s = 0f; var e = 1e-9f; var i = 0
            while (i < MATCH) { val a = mono(o + i); val c = mono(k + i); s += a * c; e += c * c; i += step }; return s / sqrt(e) }
        var d = -SEARCH; while (d <= SEARCH) { val v = like(d, 8); if (v > best) { best = v; at = d }; d += 6 }
        val mid = at; best = Float.NEGATIVE_INFINITY; for (e in mid - 6..mid + 6) { val v = like(e, 3); if (v > best) { best = v; at = e } }
        return Math.floor(x) + at + f
    }
    private fun mono(k: Long): Float { val i = ((k and MASK) * 2).toInt(); return ring[i] + ring[i + 1] }
    private companion object { const val SIZE = 8192; const val MASK = (SIZE - 1).toLong(); const val SEEN = 2600; const val DRIFT = 900.0; const val CROSS = 480; const val SEARCH = 420; const val MATCH = 480 }
}

/** Everything that a strip does to a sound, but how loud it is at the end. */
class Chain(s: Strip) : Process {
    private class Link(val u: Effect) {
        val all: List<Process> = when (u.fx) {
            Fx.HUM -> List(Math.round(u.v[2])) { i -> Biquad.notch(u.v[0] * (i + 1), 12f + 6 * i, u.v[1]) }
            Fx.GATE -> listOf(Gate(u.v)); Fx.ESS -> listOf(DeEsser(u.v)); Fx.EQ -> Biquad.bands(u.v); Fx.COMP -> listOf(Compressor(u.v))
            Fx.PITCH -> listOf(Pitch(u.v)); Fx.ECHO -> listOf(Echo(u.v)); Fx.REVERB -> listOf(Reverb(u.v)); Fx.LIMIT -> listOf(Limiter(u.v)) }
        fun run(b: FloatArray, n: Int) { for (p in all) p.run(b, n) }
    }
    private fun links(s: Strip) = s.units.filter { it.on }
    private var links = links(s).map(::Link)
    /** Those that were there before a change, for one more block. */
    private var before: List<Link>? = null
    private var other = FloatArray(0)
    override val latency = links.sumOf { l -> l.all.sumOf { it.latency } }
    val empty get() = links.isEmpty() && before == null
    /** How much its compressor or limiter turns down now, in dB. */
    val down get() = links.minOfOrNull { l -> l.all.minOfOrNull { when (it) { is Compressor -> it.down; is Limiter -> it.down; is Gate -> it.down; else -> 0f } } ?: 0f } ?: 0f

    /** Takes other settings while it runs. What did not change goes on with its echoes. */
    fun tune(s: Strip) {
        val new = links(s); if (new == links.map { it.u }) return
        before = links; links = new.map { u -> links.firstOrNull { it.u == u } ?: Link(u) }
    }

    override fun run(b: FloatArray, n: Int) {
        val old = before
        if (old == null) { for (l in links) l.run(b, n); return }
        // The parts at the start and the end that both have run once. Between them both ways run, and one fades into the other.
        before = null
        val head = links.zip(old).takeWhile { (x, y) -> x === y }.size
        val tail = links.drop(head).reversed().zip(old.drop(head).reversed()).takeWhile { (x, y) -> x === y }.size
        for (l in links.take(head)) l.run(b, n)
        if (other.size < n * 2) other = FloatArray(n * 2)
        b.copyInto(other, 0, 0, n * 2)
        val a = old.subList(head, old.size - tail); val c = links.subList(head, links.size - tail)
        for (l in a) l.run(other, n)
        for (l in c) if (l !in a) l.run(b, n)
        for (i in 0 until n) { val g = i / n.toFloat(); for (k in i * 2..i * 2 + 1) b[k] = other[k] * (1 - g) + b[k] * g }
        for (l in links.takeLast(tail)) l.run(b, n)
    }
}

/** Holds sound back, so that what came through a slower effect stays in step. */
class Wait(private val by: Int) : Process {
    private val line = FloatArray(max(1, by) * 2); private var at = 0
    override fun run(b: FloatArray, n: Int) { if (by == 0) return
        for (i in 0 until n * 2) { val v = line[at]; line[at] = b[i]; b[i] = v; if (++at == line.size) at = 0 } }
}

/** Loudness after ITU-R BS.1770-4 and EBU R 128, and the true peak between the samples. */
class Loudness {
    // The two filters of the standard, for 48 kHz.
    private val shelf = Biquad(1.53512485958697, -2.69169618940638, 1.19839281085285, -1.69065929318241, .73248077421585)
    private val pass = Biquad(1.0, -2.0, 1.0, -1.99004745483398, .99007225036621)
    private var part = FloatArray(0)
    /** Energy of each tenth of a second. */
    private val tenths = ArrayList<Double>(); private var sum = 0.0; private var count = 0
    var peak = 0f; private set
    private val last = FloatArray(TAPS * 2); private var lastAt = 0

    fun add(b: FloatArray, n: Int) {
        if (part.size < n * 2) part = FloatArray(n * 2)
        b.copyInto(part, 0, 0, n * 2)
        for (i in 0 until n) between(b[i * 2], b[i * 2 + 1])
        shelf.run(part, n); pass.run(part, n)
        for (i in 0 until n) { val l = part[i * 2].toDouble(); val r = part[i * 2 + 1].toDouble(); sum += l * l + r * r; if (++count == RATE / 10) { tenths += sum / count; sum = 0.0; count = 0 } }
    }
    /** Three more values between two samples, because a peak can lie there. */
    private fun between(l: Float, r: Float) {
        last[lastAt * 2] = l; last[lastAt * 2 + 1] = r; lastAt = (lastAt + 1) % TAPS
        peak = max(peak, max(abs(l), abs(r)))
        // Far below the highest one so far, none between them can be higher.
        if (max(abs(l), abs(r)) < peak * .4f) return
        for (p in PHASES) { var x = 0f; var y = 0f; for (k in 0 until TAPS) { val i = (lastAt + k) % TAPS * 2; x += last[i] * p[k]; y += last[i + 1] * p[k] }; peak = max(peak, max(abs(x), abs(y))) }
    }
    private fun loud(e: Double) = if (e <= 0) -120.0 else -.691 + 10 * log10(e)
    private fun over(n: Int) = if (tenths.isEmpty()) -120f else tenths.subList(max(0, tenths.size - n), tenths.size).average().let { loud(it).toFloat() }
    /** Over the last 0.4 seconds, and the last 3. */
    val momentary get() = over(4)
    val short get() = over(30)
    /** Over all of it, without what is much quieter than the rest. */
    val whole: Float get() {
        val l = (0..tenths.size - 4).map { i -> (tenths[i] + tenths[i + 1] + tenths[i + 2] + tenths[i + 3]) / 4 }.filter { loud(it) > -70 }
        if (l.isEmpty()) return -120f
        val gate = loud(l.average()) - 10
        return loud(l.filter { loud(it) > gate }.average()).toFloat()
    }
    val truePeak get() = db(peak)
    val says get() = whole.let { if (it < -99) "silent" else "%.1f LUFS, highest peak %.1f dBTP".format(it, truePeak) }

    private companion object {
        const val TAPS = 12
        val PHASES = List(3) { p -> FloatArray(TAPS) { k -> val x = k - (TAPS / 2 - 1) - (p + 1) / 4.0; (if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x) * (.5 + .5 * cos(PI * x / (TAPS / 2.0 + .5)))).toFloat() } }
    }
}
