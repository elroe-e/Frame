package app.frame.ai

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.TreeMap
import java.util.zip.Deflater
import java.util.zip.Inflater

/** A part of the upright picture, from 0 to 1. */
data class Area(val x: Float, val y: Float, val w: Float, val h: Float) {
    operator fun contains(t: Tap) = t.x in x..x + w && t.y in y..y + h
    companion object { val WHOLE = Area(0f, 0f, 1f, 1f) }
}

/**
 * Where the subject is in the frame at [us] of the file: [Tracker.MASK] values a side for the [area] that was looked at,
 * and nothing around it. 128 is the edge, and [STEP] values above or below are one unit of the model.
 */
class Matte(val us: Long, val area: Area, val mask: ByteArray, val score: Float) {
    fun at(i: Int) = ((mask[i].toInt() and 255) - 128) / STEP
    /** The model's number at a place of the whole picture, blended between its pixels. */
    fun at(x: Float, y: Float): Float {
        val n = Tracker.MASK
        val u = (x - area.x) / area.w; val v = (y - area.y) / area.h
        if (u < 0 || u > 1 || v < 0 || v > 1) return NOTHING
        val a = (u * n - .5f).coerceIn(0f, n - 1f); val b = (v * n - .5f).coerceIn(0f, n - 1f)
        val i = minOf(a.toInt(), n - 2); val j = minOf(b.toInt(), n - 2); val s = a - i; val t = b - j; val o = j * n + i
        return (at(o) * (1 - s) + at(o + 1) * s) * (1 - t) + (at(o + n) * (1 - s) + at(o + n + 1) * s) * t
    }
    /** Places as large as a hand or an arm where the model is not sure, the largest first, at most three. Nothing of the narrow band along every outline. */
    fun unsure(): List<Tap> {
        val n = Tracker.MASK
        // How many pixels away the nearest sure one is, across corners too.
        val far = IntArray(n * n) { if (at(it) > -2.5f && at(it) < 2f) n else 0 }
        for (i in far.indices) if (far[i] > 0) { val x = i % n; far[i] = minOf(far[i], 1 + minOf(if (x > 0) far[i - 1] else 0, if (i >= n) far[i - n] else 0, minOf(if (i >= n && x > 0) far[i - n - 1] else 0, if (i >= n && x < n - 1) far[i - n + 1] else 0))) }
        for (i in far.indices.reversed()) if (far[i] > 0) { val x = i % n; val end = i >= n * (n - 1); far[i] = minOf(far[i], 1 + minOf(if (x < n - 1) far[i + 1] else 0, if (!end) far[i + n] else 0, minOf(if (!end && x < n - 1) far[i + n + 1] else 0, if (!end && x > 0) far[i + n - 1] else 0))) }
        val out = ArrayList<Tap>()
        while (out.size < 3) {
            val k = far.indices.maxBy { far[it] }
            if (far[k] < THICK) break
            out += Tap(area.x + (k % n + .5f) / n * area.w, area.y + (k / n + .5f) / n * area.h)
            for (i in far.indices) if (maxOf(Math.abs(i % n - k % n), Math.abs(i / n - k / n)) < APART) far[i] = 0
        }
        return out
    }
    /** Nothing of the subject is in this frame. */
    val empty get() = mask.none { it.toInt() and 255 > 128 }

    /** How much two mattes cover the same place, from 0 to 1. */
    fun likeness(o: Matte): Float {
        var both = 0; var any = 0
        for (j in 0 until GRID) for (i in 0 until GRID) { val x = (i + .5f) / GRID; val y = (j + .5f) / GRID; val a = at(x, y) > 0; val b = o.at(x, y) > 0; if (a && b) both++; if (a || b) any++ }
        return if (any == 0) 1f else both.toFloat() / any
    }

    companion object {
        const val STEP = 127 / 8f
        const val NOTHING = -8f
        private const val GRID = 192
        private const val THICK = 4
        private const val APART = 14
        /** A subject that is gone leaves nothing, whatever the model draws then. */
        fun of(us: Long, area: Area, s: Seen) = Matte(us, area, ByteArray(s.mask.size) { if (s.score < 0) 1 else Math.round(s.mask[it].coerceIn(-8f, 8f) * STEP + 128).toByte() }, s.score)
    }
}

/**
 * Mattes of one stretch of a clip in a file, in any order. The same tape is written by the tracker and read by the picture
 * meanwhile.
 */
class Tape(private val file: File) {
    private val at = TreeMap<Long, Long>()
    private var f: RandomAccessFile? = null
    private val gone = java.util.TreeSet<Long>()
    /** The clip had no more frames in the direction of this tape. */
    var ended = false
        private set
    private val recent = object : LinkedHashMap<Long, Matte>(16, .75f, true) { override fun removeEldestEntry(e: Map.Entry<Long, Matte>) = size > 12 }

    init {
        if (file.length() >= 4) {
            val r = RandomAccessFile(file, "rw").also { f = it }
            // A tape that was cut off in the middle of a frame is good up to there.
            val all = r.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, r.length())
            var p = 4L; val head = ByteArray(HEAD); val b = ByteBuffer.wrap(head)
            if (all.getInt(0) == MAGIC) while (p + HEAD <= r.length()) {
                all.position(p.toInt()); all.get(head)
                val n = b.getInt(HEAD - 4)
                if (n < 0 || p + HEAD + n > r.length()) break
                if (n == 0) ended = true else { at[b.getLong(0)] = p; if (b.getFloat(8) < 0) gone += b.getLong(0) }
                p += HEAD + n
            }
            if (p < r.length()) r.setLength(p)
        }
    }

    @get:Synchronized val times: List<Long> get() = at.keys.toList()
    @get:Synchronized val first get() = if (at.isEmpty()) null else at.firstKey()
    @get:Synchronized val last get() = if (at.isEmpty()) null else at.lastKey()

    @Synchronized fun add(m: Matte) = put(m.us, m)
    @Synchronized fun end() { put(0, null); ended = true }

    private fun put(us: Long, m: Matte?) {
        val r = f ?: RandomAccessFile(file.apply { parentFile!!.mkdirs() }, "rw").also { f = it; it.setLength(0); it.writeInt(MAGIC) }
        val data = m?.let { squeeze(it.mask) } ?: ByteArray(0)
        val b = ByteBuffer.allocate(HEAD + data.size).putLong(us).putFloat(m?.score ?: 0f)
        (m?.area ?: Area.WHOLE).let { b.putFloat(it.x).putFloat(it.y).putFloat(it.w).putFloat(it.h) }
        b.putInt(data.size).put(data)
        val p = r.length()
        r.seek(p); r.write(b.array())
        if (m != null) { at[us] = p; recent[us] = m; if (m.score < 0) gone += us else gone -= us }
    }

    /** The matte nearest to a time, if there is one within [near]. The same frame gives the same object while it is in use. */
    @Synchronized fun get(us: Long, near: Long): Matte? {
        val t = listOfNotNull(at.floorKey(us), at.ceilingKey(us)).minByOrNull { Math.abs(it - us) }?.takeIf { Math.abs(it - us) <= near } ?: return null
        return recent[t] ?: read(at.getValue(t))?.also { recent[t] = it }
    }

    private fun read(p: Long): Matte? {
        val r = f ?: return null // closed meanwhile, because the tracker made a new one
        r.seek(p)
        val h = ByteBuffer.wrap(ByteArray(HEAD).also(r::readFully))
        val us = h.getLong(); val score = h.getFloat(); val a = Area(h.getFloat(), h.getFloat(), h.getFloat(), h.getFloat())
        val data = ByteArray(h.getInt()).also(r::readFully)
        val out = ByteArray(Tracker.MASK * Tracker.MASK)
        Inflater().run { setInput(data); var n = 0; while (n < out.size) { val k = inflate(out, n, out.size - n); if (k <= 0) break; n += k }; end() }
        // Each row was kept as the change from the one above.
        for (i in Tracker.MASK until out.size) out[i] = (out[i] + out[i - Tracker.MASK]).toByte()
        return Matte(us, a, out, score)
    }

    private fun squeeze(m: ByteArray): ByteArray {
        val d = ByteArray(m.size) { if (it < Tracker.MASK) m[it] else (m[it] - m[it - Tracker.MASK]).toByte() }
        val o = ByteArrayOutputStream(); val b = ByteArray(8192)
        Deflater(Deflater.BEST_SPEED).run { setInput(d); finish(); while (!finished()) o.write(b, 0, deflate(b)); end() }
        return o.toByteArray()
    }

    /** Frames in which the subject could not be found. */
    @get:Synchronized val lost: List<Long> get() = gone.toList()

    @Synchronized fun close() { f?.close(); f = null }

    private companion object { const val MAGIC = 0x46724d31; const val HEAD = 8 + 4 + 16 + 4 }
}
