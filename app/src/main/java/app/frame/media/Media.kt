package app.frame.media

import java.nio.ByteBuffer
import org.json.JSONObject

/** What a video stream contains, as reported by the file itself. */
data class VideoInfo(
    val width: Int, val height: Int, val fps: Double, val durationUs: Long,
    val codec: String, val depth: Int, val chroma: String,
    val fullRange: Boolean, val bt2020: Boolean, val rotation: Int, val hasAudio: Boolean,
) {
    val summary get() = "${width}×$height · ${"%.2f".format(fps).trimEnd('0').trimEnd('.')} fps · ${codec.uppercase()} $chroma $depth-bit"

    fun toJson(): JSONObject = JSONObject().put("w", width).put("h", height).put("fps", fps).put("dur", durationUs)
        .put("codec", codec).put("depth", depth).put("chroma", chroma).put("full", fullRange).put("bt2020", bt2020)
        .put("rot", rotation).put("audio", hasAudio)

    companion object {
        fun fromJson(j: JSONObject) = VideoInfo(j.getInt("w"), j.getInt("h"), j.getDouble("fps"), j.getLong("dur"),
            j.getString("codec"), j.getInt("depth"), j.getString("chroma"), j.getBoolean("full"), j.getBoolean("bt2020"),
            j.getInt("rot"), j.getBoolean("audio"))
    }
}

/** One decoded picture. The buffers belong to the decoder and are only valid until the next frame. */
class Planes(
    val width: Int, val height: Int, val depth: Int, val subX: Int, val subY: Int,
    val data: Array<ByteBuffer>, val strides: IntArray, val timeUs: Long,
)

/** A piece as the players see it, ready to open. [picture] gives a fresh descriptor each time; the caller closes it. */
class Playable(
    val id: String, val startUs: Long, val inUs: Long, val outUs: Long, val fps: Double, val volume: Float,
    /** Identifies the picture file, so cuts within one file do not reopen it. */
    val file: String,
    val picture: () -> android.os.ParcelFileDescriptor, val sound: (() -> FfmpegAudio)?,
    /** How far ahead of the picture's own time a separate recording runs. */
    val soundShiftUs: Long = 0,
    /** Height in the stack of tracks, and whether the piece hides everything below. */
    val lane: Int = 0, val covers: Boolean = true,
    /** Set for a file that the phone's decoders cannot play. Frame decodes it by itself then, with these colors. */
    val soft: app.frame.color.YuvToCode? = null,
    /** See [app.frame.Segment.speed]. */
    val speed: app.frame.Speed? = null,
    /** Times of the timeline when it does not cover what is below, because it is in a transition. */
    val bare: List<Pair<Long, Long>> = emptyList(),
    /** How long the file is. A transition can look beyond its ends, where the first and the last picture stand still. */
    val fileUs: Long = Long.MAX_VALUE,
    val ramps: List<app.frame.Ramp> = emptyList(),
) {
    fun covers(us: Long) = covers && bare.none { us >= it.first && us < it.second }
    val endUs get() = startUs + outUs - inUs
    /** The time of the timeline at which a frame of the file comes on, when the piece runs forwards. */
    fun comes(fileUs: Long) = (speed?.clock(fileUs) ?: fileUs) - inUs + startUs
    val backwards get() = (speed?.back ?: 0) > 0

    /** The time to look for in the file: the frame less than half a frame away from it is the one that shows at [us] of the timeline. */
    fun aim(us: Long) = aim(speed, startUs, inUs, outUs, fps, us).coerceIn(0, maxOf(0, fileUs - (1_000_000 / fps).toLong()))

    companion object {
        /** How far the time of a frame may be off. */
        const val ROUNDING = 1000L

        fun aim(s: app.frame.Segment, us: Long, fps: Double) = aim(s.speed, s.startUs, s.inUs, s.outUs, fps, us)
        private fun aim(speed: app.frame.Speed?, startUs: Long, inUs: Long, outUs: Long, fps: Double, us: Long): Long {
            val half = (500_000 / fps).toLong()
            if (speed == null) return (inUs + us - startUs).coerceIn(inUs, maxOf(inUs, outUs - 2 * half))
            val t = speed.file((us - startUs + inUs).coerceIn(inUs, maxOf(inUs, outUs - 1)))
            // At another speed most moments fall between two frames. The one that came on last is still there.
            return maxOf(0, if (speed.back > 0) t + half - ROUNDING else t - half + ROUNDING)
        }
    }
}

private fun frames(us: Long) = Math.floorDiv(us * FfmpegAudio.RATE, 1_000_000L)

/** How loud the cross-fades leave it at a sample. Two sounds that fade across each other stay about as loud together as each was. */
private fun Playable.gain(i: Long): Float { var g = 1.0
    for (r in ramps) { val t = ((i * 1e6 / FfmpegAudio.RATE - r.fromUs) / (r.toUs - r.fromUs)).coerceIn(0.0, 1.0); g *= Math.sin((if (r.up) t else 1 - t) * Math.PI / 2) }
    return g.toFloat() }

/** Reads one piece's sound block by block. */
private class Voice(private val p: Playable, fromUs: Long, private val smoothIn: Boolean, private val smoothOut: Boolean) : java.io.Closeable {
    private val first = frames(maxOf(p.startUs, fromUs))
    val end = frames(p.endUs)
    val start = frames(p.startUs)
    private val shift = frames(p.inUs + p.soundShiftUs) - start
    private var a: FfmpegAudio? = null
    private var have = ByteArray(0)
    private var haveAt = 0L
    private var over = false
    private val tape = p.speed?.let { Tape(p, it) }

    /** Adds this piece's part of the [n] frames from [pos] to [mix]. */
    fun add(mix: FloatArray, pos: Long, n: Int) {
        if (tape != null) return tape.add(mix, pos, n, first, end, start, if (smoothIn) EDGE else 0, if (smoothOut) EDGE else 0)
        for (i in maxOf(pos, first) until minOf(pos + n, end)) {
            val want = i + shift
            if (!reach(want)) return
            if (want < haveAt) continue // the recording starts later
            var g = p.volume
            if (smoothIn) g *= minOf(1f, (i - first + 1f) / EDGE)
            if (smoothOut) g *= minOf(1f, (end - i).toFloat() / EDGE)
            if (p.ramps.isNotEmpty()) g *= p.gain(i)
            val k = ((want - haveAt) * 4).toInt(); val o = ((i - pos) * 2).toInt()
            mix[o] += (have[k].toInt() and 255 or (have[k + 1].toInt() shl 8)) * g
            mix[o + 1] += (have[k + 2].toInt() and 255 or (have[k + 3].toInt() shl 8)) * g
        }
    }

    /** Reads on until the block at hand holds or lies after a place in the file. False when there is no more. */
    private fun reach(want: Long): Boolean {
        if (over) return false
        try {
            if (a == null) {
                a = p.sound!!.invoke().also { it.seek(maxOf(0, p.inUs + p.soundShiftUs + maxOf(0, first - start) * 1_000_000 / FfmpegAudio.RATE)) }
                val (b, t) = a!!.next() ?: return false.also { over = true }
                have = b; haveAt = frames(t)
            }
            while (want >= haveAt + have.size / 4) { haveAt += have.size / 4; have = a!!.next()?.first ?: return false.also { over = true } }
            return true
        } catch (e: java.io.IOException) {
            // A clip whose sound cannot be read plays silent rather than stopping the edit.
            return false.also { over = true }
        }
    }

    override fun close() { a?.close(); a = null; over = true; tape?.close() }

    private companion object { const val EDGE = 240 /* 5 ms fades stop cuts from clicking */ }
}

/** Plays a sound the way a tape would, faster or slower, backwards too. It is silent while the picture stands still. */
private class Tape(private val p: Playable, private val speed: app.frame.Speed) : java.io.Closeable {
    private var a: FfmpegAudio? = null
    private var over = false
    /** The block read last and where it lies in the file, when the reading can go on from there. */
    private var have = ByteArray(0)
    private var haveAt = -1L
    /** Seconds of the file, the one used last at the end. */
    private val parts = LinkedHashMap<Long, ShortArray>(4, .75f, true)
    private var last: Pair<Long, ShortArray>? = null
    private var gain = 1f

    fun add(mix: FloatArray, pos: Long, n: Int, first: Long, end: Long, start: Long, fadeIn: Int, fadeOut: Int) {
        val from = maxOf(pos, first); val to = minOf(pos + n, end)
        if (to <= from) return
        fun place(i: Long): Double { val c = speed.at(p.inUs + (i - start) * 1e6 / RATE); return ((if (speed.back > 0) speed.back - c else c) + p.soundShiftUs) * RATE / 1e6 }
        var x = place(from); var step = 0.0; var way = 0.0
        for (i in from until to) {
            // Worked out for a few samples at a time: speeds hardly change within a millisecond.
            if ((i - from) % FEW == 0L) { val n = minOf(FEW, to - i); x = place(i); way = (place(i + n) - x) / n; step = kotlin.math.abs(way) }
            val y = x + way
            gain = if (step < STILL) maxOf(0f, gain - 1f / FADE) else minOf(1f, gain + 1f / FADE)
            var g = p.volume * gain
            if (fadeIn > 0) g *= minOf(1f, (i - first + 1f) / fadeIn)
            if (fadeOut > 0) g *= minOf(1f, (end - i).toFloat() / fadeOut)
            if (p.ramps.isNotEmpty()) g *= p.gain(i)
            val o = ((i - pos) * 2).toInt()
            if (g > 0) for (side in 0..1) mix[o + side] += (if (step <= 1.01) between(x, side) else mean(minOf(x, y), step, side)) * g
            x = y
        }
    }

    private fun between(x: Double, side: Int): Float { val k = kotlin.math.floor(x).toLong(); val f = (x - k).toFloat(); return sample(k, side) * (1 - f) + sample(k + 1, side) * f }
    /** Faster than recorded, every sample passed on the way counts. Leaving some out would add whistling. */
    private fun mean(x: Double, step: Double, side: Int): Float {
        var sum = 0.0; var k = kotlin.math.floor(x).toLong(); val end = x + step
        while (k < end) { sum += sample(k, side) * (minOf(end, k + 1.0) - maxOf(x, k.toDouble())); k++ }
        return (sum / step).toFloat()
    }

    private fun sample(k: Long, side: Int): Short {
        if (k < 0) return 0
        val c = k / RATE; val l = last
        val part = if (l != null && l.first == c) l.second else (parts[c] ?: read(c).also { parts[c] = it; if (parts.size > 3) parts.remove(parts.keys.first()) }).also { last = c to it }
        return part[((k - c * RATE) * 2).toInt() + side]
    }

    private fun read(c: Long): ShortArray {
        val out = ShortArray(RATE * 2)
        if (over && a == null) return out
        val from = c * RATE; val to = from + RATE
        try {
            val r = a ?: p.sound!!.invoke().also { a = it }
            if (haveAt < 0 || haveAt > from || from - haveAt > 2L * RATE) {
                r.seek(maxOf(0, c * 1_000_000 - 100_000))
                val (b, t) = r.next() ?: return out.also { haveAt = -1 }
                have = b; haveAt = frames(maxOf(0, t))
            }
            while (haveAt < to) {
                val size = have.size / 4
                for (k in maxOf(haveAt, from) until minOf(haveAt + size, to)) for (side in 0..1) {
                    val i = ((k - haveAt) * 4).toInt() + side * 2
                    out[((k - from) * 2).toInt() + side] = (have[i].toInt() and 255 or (have[i + 1].toInt() shl 8)).toShort()
                }
                if (haveAt + size >= to) break // the rest of the block belongs to the next second
                haveAt += size
                have = r.next()?.first ?: return out.also { haveAt = -1 }
            }
        } catch (e: java.io.IOException) { over = true; close() }
        return out
    }

    override fun close() { a?.close(); a = null; over = true }

    private companion object { const val RATE = FfmpegAudio.RATE; const val FADE = 240; const val STILL = .01; const val FEW = 32L }
}

/** Mixes the sound of [items] from [fromUs] until [endUs], exactly in step with the picture. [emit] returns false to stop. */
fun timelineSound(items: List<Playable>, fromUs: Long, endUs: Long = items.maxOfOrNull { it.endUs } ?: 0, emit: (ByteArray) -> Boolean) {
    var pos = frames(fromUs)
    val end = frames(endUs)
    val all = items.filter { it.sound != null && it.volume > 0f && it.endUs > fromUs }
    // A cut that nobody hears, because the same recording simply runs on, needs no fade.
    fun runsOn(a: Playable, b: Playable) = a !== b && a.file == b.file && a.endUs == b.startUs && a.outUs == b.inUs && a.soundShiftUs == b.soundShiftUs && a.volume == b.volume && a.speed == b.speed
    val waiting = all.sortedBy { it.startUs }.map { p -> Voice(p, fromUs, p.startUs < fromUs || all.none { runsOn(it, p) }, all.none { runsOn(p, it) }) }.toMutableList()
    val voices = ArrayList<Voice>()
    val mix = FloatArray(BLOCK * 2)
    try {
        while (pos < end) {
            val n = minOf(BLOCK.toLong(), end - pos).toInt()
            while (waiting.isNotEmpty() && waiting[0].start < pos + n) voices += waiting.removeAt(0)
            mix.fill(0f)
            for (v in voices) v.add(mix, pos, n)
            voices.removeAll { v -> (v.end <= pos + n).also { if (it) v.close() } }
            val out = ByteArray(n * 4)
            for (i in 0 until n * 2) { val s = Math.round(mix[i]).coerceIn(-32768, 32767); out[i * 2] = s.toByte(); out[i * 2 + 1] = (s shr 8).toByte() }
            if (!emit(out)) return
            pos += n
        }
    } finally {
        voices.forEach { it.close() }
    }
}

private const val BLOCK = 2048
