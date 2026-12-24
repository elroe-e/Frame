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
) {
    val endUs get() = startUs + outUs - inUs
}

private fun frames(us: Long) = Math.floorDiv(us * FfmpegAudio.RATE, 1_000_000L)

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

    /** Adds this piece's part of the [n] frames from [pos] to [mix]. */
    fun add(mix: FloatArray, pos: Long, n: Int) {
        for (i in maxOf(pos, first) until minOf(pos + n, end)) {
            val want = i + shift
            if (!reach(want)) return
            if (want < haveAt) continue // the recording starts later
            var g = p.volume
            if (smoothIn) g *= minOf(1f, (i - first + 1f) / EDGE)
            if (smoothOut) g *= minOf(1f, (end - i).toFloat() / EDGE)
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
                a = p.sound!!.invoke().also { it.seek((p.inUs + p.soundShiftUs + maxOf(0, first - start) * 1_000_000 / FfmpegAudio.RATE)) }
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

    override fun close() { a?.close(); a = null; over = true }

    private companion object { const val EDGE = 240 /* 5 ms fades stop cuts from clicking */ }
}

/** Mixes the sound of [items] from [fromUs] until [endUs], exactly in step with the picture. [emit] returns false to stop. */
fun timelineSound(items: List<Playable>, fromUs: Long, endUs: Long = items.maxOfOrNull { it.endUs } ?: 0, emit: (ByteArray) -> Boolean) {
    var pos = frames(fromUs)
    val end = frames(endUs)
    val all = items.filter { it.sound != null && it.volume > 0f && it.endUs > fromUs }
    // A cut that nobody hears, because the same recording simply runs on, needs no fade.
    fun runsOn(a: Playable, b: Playable) = a !== b && a.file == b.file && a.endUs == b.startUs && a.outUs == b.inUs && a.soundShiftUs == b.soundShiftUs && a.volume == b.volume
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
