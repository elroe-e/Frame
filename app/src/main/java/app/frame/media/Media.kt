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

/** A clip as the timeline sees it, ready to open. [open] gives a fresh descriptor each time; the caller closes it. */
class Playable(
    val id: String, val startUs: Long, val inUs: Long, val outUs: Long, val fps: Double, val volume: Float,
    /** Identifies the picture file, so cuts within one file do not reopen it. */
    val file: String,
    val picture: () -> android.os.ParcelFileDescriptor, val sound: (() -> FfmpegAudio)?,
    /** How far ahead of the picture's own time a separate recording runs. */
    val soundShiftUs: Long = 0,
) {
    val endUs get() = startUs + outUs - inUs
}

/** Writes the timeline's sound from [fromUs] to its end, exactly in step with the picture. [emit] returns false to stop. */
fun timelineSound(items: List<Playable>, fromUs: Long, emit: (ByteArray) -> Boolean) {
    fun frames(us: Long) = us * FfmpegAudio.RATE / 1_000_000
    val edge = 240 // 5 ms fades stop cuts from clicking
    for (p in items) {
        if (p.endUs <= fromUs) continue
        val begin = maxOf(fromUs, p.startUs)
        var left = frames(p.endUs) - frames(begin)
        val total = left
        fun out(b: ByteArray, at: Int, n: Int): Boolean {
            val o = ByteArray(n * 4)
            for (i in 0 until n) {
                val done = total - left + i
                val g = p.volume * minOf(1f, (done + 1f) / edge, (left - i).toFloat() / edge)
                for (c in 0..1) {
                    val k = (at + i) * 4 + c * 2
                    val v = ((b[k].toInt() and 255 or (b[k + 1].toInt() shl 8)) * g).toInt().coerceIn(-32768, 32767)
                    o[i * 4 + c * 2] = v.toByte(); o[i * 4 + c * 2 + 1] = (v shr 8).toByte()
                }
            }
            left -= n
            return emit(o)
        }
        val silence = ByteArray(4096 * 4)
        fun quiet(n: Long): Boolean {
            var q = n
            while (q > 0) { val k = minOf(q, 4096L).toInt(); if (!out(silence, 0, k)) return false; q -= k }
            return true
        }
        if (p.sound != null && p.volume > 0f) try {
            p.sound.invoke().use { a ->
                val target = p.inUs + begin - p.startUs + p.soundShiftUs
                // A recording that starts after the clip leaves silence before it.
                a.seek(target)
                var skip = Long.MIN_VALUE
                while (left > 0) {
                    val (b, t) = a.next() ?: break
                    if (skip == Long.MIN_VALUE) {
                        skip = frames(target) - frames(t)
                        if (skip < 0) { if (!quiet(minOf(-skip, left))) return; skip = 0 }
                    }
                    val n = b.size / 4
                    val from = minOf(skip, n.toLong()).toInt()
                    skip -= from
                    val k = minOf((n - from).toLong(), left).toInt()
                    if (k > 0 && !out(b, from, k)) return
                }
            }
        } catch (e: java.io.IOException) {
            // A clip whose sound cannot be read plays silent rather than stopping the edit.
        }
        if (!quiet(left)) return
    }
}
