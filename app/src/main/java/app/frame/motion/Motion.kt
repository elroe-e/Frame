package app.frame.motion

import app.frame.ai.Matte
import app.frame.ai.Mattes
import app.frame.ai.Tape
import app.frame.color.Corner
import app.frame.color.Layer
import app.frame.color.Shape
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * A way of moving points of a picture: a 3 by 3 matrix, row by row. Both directions count in heights of the picture, so that
 * a turn keeps its angles in a picture that is wider than high.
 */
class Warp(val m: DoubleArray) {
    operator fun times(o: Warp) = Warp(DoubleArray(9) { i -> val r = i / 3 * 3; val c = i % 3; m[r] * o.m[c] + m[r + 1] * o.m[c + 3] + m[r + 2] * o.m[c + 6] })
    fun x(x: Double, y: Double) = (m[0] * x + m[1] * y + m[2]) / (m[6] * x + m[7] * y + m[8])
    fun y(x: Double, y: Double) = (m[3] * x + m[4] * y + m[5]) / (m[6] * x + m[7] * y + m[8])
    fun inverse(): Warp {
        val (a, b, c, d, e) = m; val f = m[5]; val g = m[6]; val h = m[7]; val i = m[8]
        val k = 1 / (a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g))
        return Warp(doubleArrayOf(e * i - f * h, c * h - b * i, b * f - c * e, f * g - d * i, a * i - c * g, c * d - a * f, d * h - e * g, b * g - a * h, a * e - b * d).also { for (n in it.indices) it[n] *= k }).even()
    }
    /** The same warp with a last number of 1. */
    fun even() = if (m[8] == 1.0) this else Warp(DoubleArray(9) { m[it] / m[8] })
    /** For places in shares of the width and the height, column by column as graphics chips want it. */
    fun shares(aspect: Double) = floatArrayOf(m[0].toFloat(), (m[3] * aspect).toFloat(), (m[6] * aspect).toFloat(), (m[1] / aspect).toFloat(), m[4].toFloat(), m[7].toFloat(), (m[2] / aspect).toFloat(), m[5].toFloat(), m[8].toFloat())
    /** Between this and leaving everything alone, which is 0. */
    fun part(k: Double) = if (k == 1.0) this else Warp(DoubleArray(9) { val i = if (it % 4 == 0) 1.0 else 0.0; i + (m[it] - i) * k })
    fun toward(o: Warp, k: Double) = Warp(DoubleArray(9) { m[it] + (o.m[it] - m[it]) * k })
    /** The scale and the turn, in radians, near a point. */
    fun scaleAt(x: Double, y: Double) = around(x, y).let { (a, b) -> hypot(a, b) }
    fun turnAt(x: Double, y: Double) = around(x, y).let { (a, b) -> atan2(b, a) }
    private fun around(x: Double, y: Double): Pair<Double, Double> {
        val e = 1e-3; val ux = x(x + e, y) - x(x - e, y); val uy = y(x + e, y) - y(x - e, y); val vx = x(x, y + e) - x(x, y - e); val vy = y(x, y + e) - y(x, y - e)
        return (ux + vy) / (4 * e) to (uy - vx) / (4 * e)
    }

    companion object {
        val NONE = Warp(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
        /** Moves by [x], [y], zooms and turns around the corner of the picture. */
        fun of(x: Double, y: Double, scale: Double = 1.0, turn: Double = 0.0): Warp { val c = scale * cos(turn); val s = scale * sin(turn); return Warp(doubleArrayOf(c, -s, x, s, c, y, 0.0, 0.0, 1.0)) }
    }
}

/**
 * How something in a clip moves: for each frame, by the time in the file, the warp that takes it there from where it was in
 * the frame it was tracked from. [flat] only moves, zooms and turns; [deep] also has the perspective. It never changes once
 * it is made: tracking again makes a new one.
 */
class Motion(val media: String, val times: LongArray, val flat: List<Warp>, val deep: List<Warp> = flat,
    /** Only for a camera, whose warps are the steps from the frame before: without zoom and turn. */
    val move: List<Warp> = emptyList()) {
    val from get() = times.first()
    val to get() = times.last()
    /** The frame that it was tracked from. */
    val start get() = times[maxOf(0, flat.indexOfFirst { it.m.contentEquals(Warp.NONE.m) })]

    /** The frame on the screen at [us]: the last one that started, give or take rounding. Outside of what was tracked it is the nearest. */
    fun frame(us: Long): Int { val i = times.binarySearch(us + SLACK); return (if (i >= 0) i else -i - 2).coerceIn(0, times.size - 1) }

    /** The movement at [us] of a window whose middle is at [x], [y], as far as [use] allows. */
    fun at(us: Long, use: Int, x: Double, y: Double): Warp {
        val i = frame(us)
        if (use and DEEP != 0) return deep[i]
        val w = flat[i]
        if (use and FLAT == FLAT) return w
        val nx = if (use and X != 0) w.x(x, y) else x; val ny = if (use and Y != 0) w.y(x, y) else y
        return Warp.of(nx, ny, if (use and ZOOM != 0) w.scaleAt(x, y) else 1.0, if (use and TURN != 0) w.turnAt(x, y) else 0.0) * Warp.of(-x, -y)
    }

    /** This up to the frame at [us], and [new] from there on or, with [back], the other way round. [new] starts from that frame. */
    fun joined(new: Motion, us: Long, back: Boolean): Motion {
        val i = frame(us); val f = flat[i]; val d = deep[i]
        // Past its ends, where it stands still, nothing of it is replaced.
        val cut = if (us > to + SLACK || us < from - SLACK) us else times[i]
        val keep = times.indices.filter { if (back) times[it] > cut else times[it] < cut }
        val add = new.times.indices.filter { if (back) new.times[it] <= cut + SLACK else new.times[it] >= cut - SLACK }
        val all = keep.map { Triple(times[it], flat[it], deep[it]) } + add.map { Triple(new.times[it], new.flat[it] * f, (new.deep[it] * d).even()) }
        return all.sortedBy { it.first }.let { l -> Motion(media, LongArray(l.size) { l[it].first }, l.map { it.second }, l.map { it.third }) }
    }

    fun write(f: File) {
        val part = File(f.path + ".part")
        DataOutputStream(part.outputStream().buffered()).use { o ->
            o.writeInt(if (move.isEmpty()) 1 else 2); o.writeUTF(media); o.writeInt(times.size); times.forEach(o::writeLong)
            for (l in listOf(flat, deep, move)) l.forEach { w -> w.m.forEach { o.writeFloat(it.toFloat()) } }
        }
        if (!part.renameTo(f)) throw java.io.IOException("${f.name} could not be saved.")
    }

    companion object {
        /** What of a movement a window takes on. */
        const val X = 1; const val Y = 2; const val ZOOM = 4; const val TURN = 8; const val DEEP = 16
        const val FLAT = X or Y or ZOOM or TURN
        const val SLACK = 2000L

        fun read(f: File): Motion = DataInputStream(f.inputStream().buffered()).use { i ->
            val kind = i.readInt(); require(kind in 1..2); val media = i.readUTF(); val n = i.readInt(); require(n in 1..10_000_000)
            val times = LongArray(n) { i.readLong() }
            fun warps() = List(n) { Warp(DoubleArray(9) { i.readFloat().toDouble() }) }
            Motion(media, times, warps(), warps(), if (kind == 2) warps() else emptyList())
        }
    }
}

/** The movements that a project uses, as files by their number. */
class Motions(private val dir: File) {
    private val open = object : LinkedHashMap<Int, Motion?>(16, .75f, true) { override fun removeEldestEntry(e: Map.Entry<Int, Motion?>) = size > 32 }

    @Synchronized operator fun get(id: Int): Motion? = if (id == 0) null else open.getOrPut(id) { runCatching { Motion.read(File(dir, "$id")) }.getOrNull() }
    @Synchronized fun add(m: Motion): Int {
        dir.mkdirs()
        val id = generateSequence { app.frame.Subject.newId() }.first { !File(dir, "$it").exists() }
        m.write(File(dir, "$id")); open[id] = m
        return id
    }
    /** What around a spot belongs to the subject, frame by frame, for the movement [id]. */
    private val tapes = HashMap<Int, Tape?>()
    private fun file(id: Int) = File(dir, "$id.spot")
    @Synchronized fun spot(id: Int, us: Long, fps: Double): Mattes.Three? {
        val t = tapes.getOrPut(id) { file(id).takeIf { it.exists() }?.let { f -> runCatching { Tape(f) }.getOrNull() } } ?: return null
        val step = (1_000_000 / fps).toLong(); val near = step * 3 / 4; val now = t.get(us, near) ?: return null
        return Mattes.Three(t.get(now.us - step, near), now, t.get(now.us + step, near))
    }
    /** Keeps what [make] finds. It is only there once it is complete. */
    fun spots(id: Int, make: ((Matte) -> Unit) -> Unit) {
        val part = File(dir, "$id.spot.part"); part.delete(); val t = Tape(part)
        try { make(t::add) } catch (e: Throwable) { t.close(); part.delete(); throw e }
        t.close()
        synchronized(this) { tapes.remove(id)?.close(); if (part.exists() && !part.renameTo(file(id))) throw java.io.IOException("The spot could not be saved.") }
    }
    /** Deletes those that are not in [keep]. */
    @Synchronized fun tidy(keep: Set<Int>) { dir.listFiles()?.forEach { val id = it.name.substringBefore('.').toIntOrNull(); if (id !in keep) { tapes.remove(id)?.close(); it.delete() } } }
}

/** The middle of a mask's window in heights of a picture that is [aspect] times as wide as high. */
fun Layer.middle(aspect: Double) = cx * aspect to cy.toDouble()

/** This mask moved along by [w]. Only a window of corners can lean, so with a perspective an oval or box becomes one. */
fun Layer.moved(w: Warp, aspect: Double): Layer {
    val (x, y) = middle(aspect)
    val tilted = kotlin.math.abs(w.m[6]) + kotlin.math.abs(w.m[7]) > 1e-9 || kotlin.math.abs(w.m[0] - w.m[4]) + kotlin.math.abs(w.m[1] + w.m[3]) > 1e-6
    val s = w.scaleAt(x, y); val a = w.turnAt(x, y); val nx = w.x(x, y); val ny = w.y(x, y)
    if (!tilted || shape == Shape.NONE || shape == Shape.GRADIENT || shape == Shape.SUBJECT) return copy(cx = (nx / aspect).toFloat(), cy = ny.toFloat(), rx = (rx * s).toFloat(), ry = (ry * s).toFloat(), angle = (angle + a / (2 * PI)).toFloat(),
        // The softness of a free shape counts in heights of the picture, that of the others in their own size.
        feather = if (shape.free) (feather * s).toFloat() else feather, outer = if (shape.free) (outer * s).toFloat() else outer)
    val soft = s * if (shape.free) 1.0 else (rx + ry) / .6
    val c = when (shape) {
        Shape.RECT -> listOf(Corner(-1f, -1f), Corner(1f, -1f), Corner(1f, 1f), Corner(-1f, 1f))
        Shape.ELLIPSE -> List(8) { val t = it * PI / 4; val h = 4 / 3.0 * kotlin.math.tan(PI / 16); Corner(cos(t).toFloat(), sin(t).toFloat(), (-h * sin(t)).toFloat(), (h * cos(t)).toFloat()) }
        else -> corners
    }
    val turn = angle * 2 * PI; val k = cos(turn); val q = sin(turn)
    fun at(u: Float, v: Float): Pair<Double, Double> { val px = u.toDouble() * rx; val py = v.toDouble() * ry; val ax = x + k * px - q * py; val ay = y + q * px + k * py; return (w.x(ax, ay) - nx) / rx to (w.y(ax, ay) - ny) / ry }
    return copy(shape = if (shape == Shape.RECT || shape == Shape.POLYGON) Shape.POLYGON else Shape.CURVE, cx = (nx / aspect).toFloat(), cy = ny.toFloat(), angle = 0f, feather = (feather * soft).toFloat(), outer = (outer * soft).toFloat(),
        corners = c.map { p -> val (u, v) = at(p.x, p.y); val (hu, hv) = at(p.x + p.hx, p.y + p.hy); val (gu, gv) = at(p.x - p.hx, p.y - p.hy); Corner(u.toFloat(), v.toFloat(), ((hu - gu) / 2).toFloat(), ((hv - gv) / 2).toFloat()) })
}
