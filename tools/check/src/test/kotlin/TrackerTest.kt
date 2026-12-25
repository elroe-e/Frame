import app.frame.ai.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** The subject tracker without its networks: what it asks them, when, and with which memory. */
class TrackerTest {
    private class Mem(val size: Int, val name: String) : Buf { var v = FloatArray(size); override fun write(v: FloatArray) { assertEquals(name, size, v.size); this.v = v.clone() }; override fun read() = v.clone(); override fun close() {} }
    private inner class Fake(val sizes: Map<String, Int>, val work: (Map<String, Mem>, Map<String, Mem>) -> Unit) : Net {
        override fun input(name: String) = Mem(sizes.getValue(name), name)
        override fun output(name: String) = Mem(sizes.getValue(name), name)
        override fun run(into: Map<String, Buf>, out: Map<String, Buf>) { @Suppress("UNCHECKED_CAST") work(into as Map<String, Mem>, out as Map<String, Mem>) }
        override fun close() {}
    }
    private val sizes = mapOf("image" to 512 * 512 * 3, "vision_features" to 32 * 32 * 256, "high_res_feats_0" to 128 * 128 * 32, "high_res_feats_1" to 64 * 64 * 64, "low_res_mask_logits" to 128 * 128,
        "iou_predictions" to 1, "object_score_logits" to 1, "sam_output_token" to 256, "sparse_embeddings" to 8 * 256, "is_reference_frame" to 1, "vision_pos_enc" to 32 * 32 * 256, "dense_embeddings" to 32 * 32 * 256,
        "memory_position_encoding" to 1088 * 64, "updated_memories" to 1088 * 64, "updated_memory_mask" to 1088, "points" to 16, "point_labels" to 8, "masks" to 512 * 512)

    private fun constants(): Constants {
        val d = java.nio.file.Files.createTempDirectory("c").toFile()
        fun put(n: String, count: Int, v: (Int) -> Float) = File(d, "$n.pb").writeBytes(ByteBuffer.allocate(count * 4 + 5).order(ByteOrder.LITTLE_ENDIAN).put(ByteArray(5) { 9 }).also { b -> repeat(count) { b.putFloat(v(it)) } }.array())
        put("vision_pos_enc", 32 * 32 * 256) { it.toFloat() }; put("no_mask_embed", 256) { it + .5f }; put("not_a_point_embed", 256) { -it.toFloat() }
        return Constants(d)
    }

    @Test fun trackerRemembersTheMarkedFrameAndEverySecondOne() {
        val log = ArrayList<String>()
        val see = Fake(sizes) { i, o -> o.getValue("vision_features").v.fill(i.getValue("image").v[0]) }
        var stored = 0
        val follow = Fake(sizes) { i, o ->
            val p = i.getValue("sparse_embeddings").v
            log += "find ${i.getValue("vision_features").v[0].toInt()} first=${i.getValue("is_reference_frame").v[0].toInt()} memory=${i.getValue("memory_features").v[0].toInt()} used=${i.getValue("memory_mask").v.sum().toInt()} mark=${if (p[1] == -1f) "none" else p[0].toInt()}"
            log += "shade ${i.getValue("dense_embeddings").v[256 + 3]}"; assertEquals(1000f, i.getValue("vision_pos_enc").v[1000], 0f)
            o.getValue("low_res_mask_logits").v.fill(2f); o.getValue("object_score_logits").v[0] = 7f; o.getValue("iou_predictions").v[0] = .9f
        }
        val remember = Fake(sizes + mapOf("current_memories" to 1088 * 64, "current_memory_mask" to 1088)) { i, o ->
            stored++; log += "store ${i.getValue("vision_features").v[0].toInt()} first=${i.getValue("is_reference_frame").v[0].toInt()} on ${i.getValue("current_memories").v[0].toInt()}"
            o.getValue("updated_memories").v.fill(stored.toFloat()); o.getValue("updated_memory_mask").v = FloatArray(1088) { if (it < 100 * stored) 1f else 0f }
        }
        val point = Fake(sizes) { i, o ->
            assertArrayEquals(floatArrayOf(128f, 384f, 256f, 51.2f), i.getValue("points").v.copyOf(4), 1e-4f)
            assertArrayEquals(floatArrayOf(1f, 0f, -1f, -1f, -1f, -1f, -1f, -1f), i.getValue("point_labels").v, 0f)
            o.getValue("sparse_embeddings").v.fill(42f)
        }
        val shade = Fake(sizes) { i, o -> o.getValue("dense_embeddings").v.fill(i.getValue("masks").v[7]) }
        val t = Tracker(see, follow, remember, point, shade, constants())
        val taps = listOf(Tap(.25f, .75f), Tap(.5f, .1f, false))
        for (n in 1..4) { val s = t.step(FloatArray(512 * 512 * 3) { n.toFloat() }, taps.takeIf { n == 1 }); assertEquals(7f, s.score, 0f); assertEquals(.9f, s.sure, 0f); assertEquals(2f, s.mask[5], 0f) }
        assertEquals(List(4) { "shade 3.5" }, log.filter { it.startsWith("shade") }); log.removeAll { it.startsWith("shade") }
        assertEquals(listOf("find 1 first=1 memory=0 used=0 mark=42", "store 1 first=1 on 0", "find 2 first=0 memory=1 used=100 mark=none", "find 3 first=0 memory=1 used=100 mark=none", "store 3 first=0 on 1", "find 4 first=0 memory=2 used=200 mark=none"), log)
        // A new mark forgets everything before it.
        log.clear(); t.step(FloatArray(512 * 512 * 3) { 5f }, taps, FloatArray(512 * 512) { 8f }); t.step(FloatArray(512 * 512 * 3) { 6f })
        assertTrue("find 5 first=1 memory=0 used=0 mark=42" in log); assertEquals("a rough mask counts for its own frame only", listOf("shade 8.0", "shade 3.5"), log.filter { it.startsWith("shade") })
    }

    @Test fun modelFilesComeApart() {
        val a = ByteArray(200_000) { (it * 7).toByte() }; val b = "hello".toByteArray()
        fun num(v: Long): ByteArray { var x = v; val o = java.io.ByteArrayOutputStream(); do { val c = (x and 127).toInt(); x = x ushr 7; o.write(if (x > 0) c or 128 else c) } while (x > 0); return o.toByteArray() }
        fun part(f: Int, v: ByteArray) = num((f shl 3 or 2).toLong()) + num(v.size.toLong()) + v
        fun entry(n: String, at: Long, size: Int) = part(3, part(1, n.toByteArray()) + part(2, byteArrayOf(9) + ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(at).array() + byteArrayOf(16) + num(size.toLong())))
        val list = byteArrayOf(8, 64) + entry("a.tflite", 512, a.size) + entry("../b.pb", 512L + a.size + 10, b.size)
        val pack = ByteArray(512 + a.size + 10 + b.size)
        ("XPAK".toByteArray() + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(list.size).array() + list).copyInto(pack)
        a.copyInto(pack, 512); b.copyInto(pack, 512 + a.size + 10)
        val dir = java.nio.file.Files.createTempDirectory("x").toFile(); val f = File(dir, "m.task")
        java.util.zip.ZipOutputStream(f.outputStream()).use { z -> z.setMethod(java.util.zip.ZipOutputStream.STORED); z.putNextEntry(java.util.zip.ZipEntry("mask_tracker.xpak").apply { size = pack.size.toLong(); crc = java.util.zip.CRC32().apply { update(pack) }.value }); z.write(pack) }
        // The real files begin with 23 empty bytes, which Android's own zip reader refuses.
        val z = f.readBytes(); val by = 23; val m = ByteBuffer.wrap(z).order(ByteOrder.LITTLE_ENDIAN); val e = z.size - 22; val at = m.getInt(e + 16)
        m.putInt(e + 16, at + by); m.putInt(at + 42, m.getInt(at + 42) + by); f.writeBytes(ByteArray(by) + z)
        val into = File(dir, "out"); unpack(f, into)
        assertArrayEquals(a, File(into, "a.tflite").readBytes()); assertArrayEquals(b, File(into, "b.pb").readBytes())
        assertFalse(File(dir, "b.pb").exists()); assertEquals(setOf("a.tflite", "b.pb"), into.list()!!.toSet())
    }

    @Test fun masksAreCompared() {
        val a = BooleanArray(100) { it < 50 }; val b = BooleanArray(100) { it in 25 until 75 }
        assertEquals(25.0 / 75, app.frame.ui.MaskSpeed.likeness(a, b), 1e-9); assertEquals(1.0, app.frame.ui.MaskSpeed.likeness(a, a), 0.0); assertEquals(1.0, app.frame.ui.MaskSpeed.likeness(BooleanArray(4), BooleanArray(4)), 0.0)
    }
}
