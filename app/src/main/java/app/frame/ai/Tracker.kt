package app.frame.ai

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A block of numbers that a network reads or writes. It may live in the memory of the chip that runs the network. */
interface Buf : Closeable {
    fun write(v: FloatArray)
    fun read(): FloatArray
}

/** One network. The names of its inputs and outputs come with the model. */
interface Net : Closeable {
    fun input(name: String): Buf
    fun output(name: String): Buf
    fun run(into: Map<String, Buf>, out: Map<String, Buf>)
}

/** What the tracker saw in one frame. */
class Seen(
    /** [Tracker.MASK] values a side, above zero on the subject. */
    val mask: FloatArray,
    /** Below zero when the subject is gone. */
    val score: Float,
    /** How good the model thinks its mask is, from 0 to 1. */
    val sure: Float,
)

/** A place in the picture, from 0 to 1. [on] is false for something that does not belong to the subject. */
data class Tap(val x: Float, val y: Float, val on: Boolean = true)

/** Finds one subject in frame after frame. The first frame is marked. */
interface Finder { fun step(rgb: FloatArray, taps: List<Tap>? = null, rough: FloatArray? = null): Seen }

/** The constants that come with a model, by name. */
class Constants(private val dir: File) {
    operator fun get(name: String, count: Int): FloatArray {
        val b = File(dir, "$name.pb").readBytes()
        // The numbers are the last thing in the file.
        return FloatArray(count).also { ByteBuffer.wrap(b, b.size - count * 4, count * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
    }
}

/**
 * Follows one subject through a clip with EdgeTAM. The first frame is marked with taps. After that the model compares each
 * frame with what it remembers: the marked frame, and the last frame it stored.
 */
class Tracker(private val see: Net, private val follow: Net, private val remember: Net, private val point: Net, private val shade: Net, c: Constants) : Finder {
    private val image = see.input("image")
    private val features = listOf("vision_features", "high_res_feats_0", "high_res_feats_1").associateWith { see.output(it) }
    private val found = listOf("low_res_mask_logits", "iou_predictions", "object_score_logits", "sam_output_token").associateWith { follow.output(it) }
    private val prompt = follow.input("sparse_embeddings")
    private val first = follow.input("is_reference_frame")
    private val firstToo = remember.input("is_reference_frame")
    private val fixed = mapOf(
        "vision_pos_enc" to follow.input("vision_pos_enc").apply { write(c["vision_pos_enc", GRID * GRID * 256]) },
        // The converted model has these positions built in and does not look at this input.
        "memory_position_encoding" to follow.input("memory_position_encoding").apply { write(FloatArray(TOKENS * 64)) },
    )
    /** What the model gets in place of a mask to start from, and room for a real one. */
    private val unshaded = follow.input("dense_embeddings").apply { val v = c["no_mask_embed", 256]; write(FloatArray(GRID * GRID * 256) { v[it % 256] }) }
    private val shaded = follow.input("dense_embeddings")
    private val none = c["not_a_point_embed", 256].let { v -> FloatArray(TAPS * 256) { v[it % 256] } }

    private class Memory(val what: Buf, val used: Buf)
    private fun memory() = Memory(remember.output("updated_memories"), remember.output("updated_memory_mask"))
    private var now = memory()
    private var next = memory()
    private var n = 0

    /** Nanoseconds that the parts of the last [step] took: seeing the frame, finding the subject, storing the frame. */
    val took = LongArray(3)

    /**
     * The next frame, as [SIZE] by [SIZE] pixels of red, green and blue from 0 to 255. [taps] mark the subject and start
     * over. With them can come [rough], a mask of [SIZE] by [SIZE] numbers that is nearly right, above zero on the subject.
     */
    override fun step(rgb: FloatArray, taps: List<Tap>?, rough: FloatArray?): Seen {
        if (taps != null) {
            n = 0
            now.what.write(FloatArray(TOKENS * 64)); now.used.write(FloatArray(TOKENS))
        } else check(n > 0) { "The first frame needs a mark." }
        var t = System.nanoTime()
        fun lap(i: Int) { val x = System.nanoTime(); took[i] = x - t; t = x }
        image.write(rgb)
        see.run(mapOf("image" to image), features)
        lap(0)
        if (n < 2) {
            prompt.write(if (taps == null) none else marks(taps))
            floatArrayOf(if (taps == null) 0f else 1f).let { first.write(it); firstToo.write(it) }
        }
        if (taps != null && rough != null) shade(rough)
        follow.run(features + fixed + mapOf("dense_embeddings" to if (taps != null && rough != null) shaded else unshaded, "sparse_embeddings" to prompt, "is_reference_frame" to first, "memory_features" to now.what, "memory_mask" to now.used), found)
        val s = Seen(found.getValue("low_res_mask_logits").read(), found.getValue("object_score_logits").read()[0], found.getValue("iou_predictions").read()[0])
        lap(1)
        // Every second frame is enough to remember, and it is how Google's own tracker uses this model.
        if (n % 2 == 0) {
            remember.run(mapOf("vision_features" to features.getValue("vision_features"), "mask_logits" to found.getValue("low_res_mask_logits"), "sam_output_token" to found.getValue("sam_output_token"),
                "object_score_logits" to found.getValue("object_score_logits"), "is_reference_frame" to firstToo, "current_memories" to now.what, "current_memory_mask" to now.used),
                mapOf("updated_memories" to next.what, "updated_memory_mask" to next.used))
            now = next.also { next = now }
        }
        lap(2)
        n++
        return s
    }

    private fun shade(rough: FloatArray) {
        val at = shade.input("masks"); val out = shade.output("dense_embeddings")
        try { at.write(rough); shade.run(mapOf("masks" to at), mapOf("dense_embeddings" to out)); shaded.write(out.read()) } finally { at.close(); out.close() }
    }

    private fun marks(taps: List<Tap>): FloatArray {
        require(taps.size <= TAPS)
        val at = point.input("points"); val kind = point.input("point_labels"); val out = point.output("sparse_embeddings")
        try {
            at.write(FloatArray(TAPS * 2) { taps.getOrNull(it / 2)?.let { p -> (if (it % 2 == 0) p.x else p.y) * SIZE } ?: 0f })
            kind.write(FloatArray(TAPS) { taps.getOrNull(it)?.let { p -> if (p.on) 1f else 0f } ?: -1f })
            point.run(mapOf("points" to at, "point_labels" to kind), mapOf("sparse_embeddings" to out))
            return out.read()
        } finally { at.close(); kind.close(); out.close() }
    }

    companion object {
        /** The picture the model sees, and its mask, in pixels a side. */
        const val SIZE = 512
        const val MASK = 128
        const val TAPS = 8
        private const val GRID = 32
        private const val TOKENS = 1088
    }
}

/**
 * Takes the parts out of a MediaPipe model file: a zip with one uncompressed XPAK file, which begins with a list of names
 * and places and then holds the parts one after another.
 */
fun unpack(task: File, into: File) {
    into.mkdirs()
    RandomAccessFile(task, "r").use { f ->
        val base = packAt(f)
        f.seek(base)
        val head = ByteArray(8).also(f::readFully)
        if (String(head, 0, 4, Charsets.ISO_8859_1) != "XPAK") throw unknown()
        val list = ByteArray(ByteBuffer.wrap(head, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int).also(f::readFully)
        for ((k, v) in fields(list)) if (k == 3) {
            val part = fields(v as ByteArray).toMap()
            val place = fields(part.getValue(2) as ByteArray).toMap()
            f.seek(base + (place.getValue(1) as Long))
            File(into, String(part.getValue(1) as ByteArray).substringAfterLast('/')).outputStream().use { o ->
                var left = place.getValue(2) as Long
                val b = ByteArray(1 shl 16)
                while (left > 0) { val n = f.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) throw java.io.EOFException(); o.write(b, 0, n); left -= n }
            }
        }
    }
}

private fun unknown() = java.io.IOException("This is not a model file that Frame knows.")

/**
 * Where the XPAK file begins inside the zip. These zips start with some empty bytes, so that the parts lie at round
 * places, and Android's own zip reader refuses to open such a file. So the zip's table of contents is read here.
 */
private fun packAt(f: RandomAccessFile): Long {
    fun read(at: Long, n: Int) = ByteArray(n).also { if (at < 0) throw unknown(); f.seek(at); f.readFully(it) }.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
    val end = read(maxOf(0, f.length() - 65_557), minOf(f.length(), 65_557).toInt())
    val e = (end.limit() - 22 downTo 0).firstOrNull { end.getInt(it) == 0x06054b50 } ?: throw unknown()
    val count = end.getShort(e + 10).toInt(); var at = end.getInt(e + 16).toLong() and 0xffffffffL
    repeat(count) {
        val h = read(at, 46)
        if (h.getInt(0) != 0x02014b50) throw unknown()
        val name = String(read(at + 46, h.getShort(28).toInt()).array())
        if (name.endsWith(".xpak") && h.getShort(10).toInt() == 0) {
            val own = (h.getInt(42).toLong() and 0xffffffffL); val l = read(own, 30)
            return own + 30 + l.getShort(26) + l.getShort(28)
        }
        at += 46 + h.getShort(28) + h.getShort(30) + h.getShort(32)
    }
    throw unknown()
}

/** The fields of a protocol buffer message: a number for each, with a Long or a ByteArray. */
private fun fields(b: ByteArray): List<Pair<Int, Any>> {
    var i = 0
    fun number(): Long { var r = 0L; var s = 0; while (true) { val c = b[i++].toInt(); r = r or ((c and 127).toLong() shl s); if (c >= 0) return r; s += 7 } }
    val out = ArrayList<Pair<Int, Any>>()
    while (i < b.size) {
        val k = number().toInt()
        out += k ushr 3 to when (k and 7) {
            0 -> number()
            1 -> ByteBuffer.wrap(b, i, 8).order(ByteOrder.LITTLE_ENDIAN).long.also { i += 8 }
            2 -> { val n = number().toInt(); b.copyOfRange(i, i + n).also { i += n } }
            else -> throw unknown()
        }
    }
    return out
}
