package app.frame.media

import app.frame.Segment
import app.frame.Speed
import org.bytedeco.javacpp.BytePointer
import java.io.Closeable
import java.io.IOException
import kotlin.math.abs

/**
 * Finds the frames of a piece whose [speed] was changed, for the exporter. [load] gets each frame that comes on. [mix] gets the
 * one that comes after it and how much of it to lay over the frame loaded last, 0 to have that alone again.
 */
class Turned(private val src: FfmpegSource, private val s: Segment, private val speed: Speed, private val load: (Planes) -> Unit, private val mix: (Planes, Float) -> Unit) : Closeable {
    private val frame = (1_000_000 / src.info.fps).toLong()
    private val slack = Playable.ROUNDING
    private var next: Planes? = null
    private var at = Long.MIN_VALUE
    private var shown = Long.MIN_VALUE
    private var mixed = false
    /** Frames of a clip that runs backwards, in the order of the file. Reading them a few at a time saves going back for each one. */
    private val kept = ArrayDeque<Kept>()
    private val many = (256_000_000L / (src.info.width.toLong() * src.info.height * 4)).toInt().coerceIn(3, 32)
    /** Whether they begin with the first of the file. */
    private var begun = false

    /** A copy of a frame. Its memory is outside of what Android gives an app for its own objects. */
    private class Kept(f: Planes) {
        private val own = f.data.map { b -> BytePointer(b.remaining().toLong()).also { it.asByteBuffer().put(b.duplicate()) } }
        val f = Planes(f.width, f.height, f.depth, f.subX, f.subY, Array(3) { own[it].asByteBuffer() }, f.strides, f.timeUs)
        fun drop() = own.forEach { it.deallocate() }
    }

    private fun put(f: Planes) { load(f); shown = f.timeUs; mixed = false }
    private fun lost(): Nothing = throw IOException("A clip could not be read at the cut.")

    /** Brings on the frame for a time of the timeline. Slower than its frames last, the next one shows through as its time comes nearer. */
    fun show(us: Long) {
        val t = s.mediaTime(us)
        val v = speed.speedAt(s.clock(us)); val soft = speed.mix && v > .02f && v < .95f
        val after = if (speed.back == 0L) ahead(t) else behind(t)
        val part = if (after == null || !soft) 0f else (abs(t - shown).toFloat() / abs(after.timeUs - shown)).let { if (it in .02f..1f) it else 0f }
        if (after != null && (part > 0 || mixed)) mix(after, part)
        mixed = part > 0
    }

    private fun ahead(t: Long): Planes? {
        // Hidden for a while: jump instead of decoding everything in between.
        if (at == Long.MIN_VALUE || t - at > 2_000_000) { src.seek((t - frame / 2 + slack).coerceIn(0, maxOf(0, src.info.durationUs - 2 * frame))); put(src.next() ?: lost()); next = src.next() }
        at = t
        while (true) { val f = next?.takeIf { it.timeUs <= t + slack } ?: break; put(f); next = src.next() }
        return next
    }

    private fun behind(t: Long): Planes? {
        // The first frame that is not before this moment, and the one before it in the file, which comes after it here.
        if (kept.isEmpty() || (!begun && kept.first().f.timeUs > maxOf(0, t - frame + slack)) || kept.last().f.timeUs < t - slack) {
            close()
            val from = maxOf(0, t - (many - 2) * frame); begun = from == 0L; src.seek(from)
            while (true) { val f = src.next() ?: break; if (kept.size == many + 2) kept.removeFirst().drop(); kept += Kept(f); if (f.timeUs >= t - slack) break }
        }
        val i = kept.indexOfFirst { it.f.timeUs >= t - slack }.let { if (it >= 0) it else kept.size - 1 }
        if (i < 0) lost()
        if (shown != kept[i].f.timeUs) put(kept[i].f)
        return kept.getOrNull(i - 1)?.f
    }

    override fun close() { kept.forEach { it.drop() }; kept.clear() }
}
