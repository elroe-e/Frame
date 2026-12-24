import app.frame.media.*
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.util.Random
import kotlin.math.*

/** Sound matching, card copies and camera notes, on this computer. */
class MediaTest {
    private val dir = File("/tmp/clips/made").apply { mkdirs() }
    private val rate = 48000

    /** Bursts of noise with uneven gaps, like someone talking. */
    private fun talk(seed: Long, seconds: Int): FloatArray {
        val q = Random(seed); val x = FloatArray(seconds * rate); var i = 0
        while (i < x.size) {
            val n = (rate * (.05 + q.nextDouble() * .4)).toInt(); val a = .05f + q.nextFloat() * .4f
            for (k in 0 until n) if (i + k < x.size) x[i + k] = (q.nextFloat() - .5f) * a * sin(PI * k / n).toFloat()
            i += n + (rate * q.nextDouble() * .5).toInt()
        }
        return x
    }
    private fun wav(name: String, x: FloatArray, gain: Float, hiss: Float, seed: Long): File = File(dir, name).also { f ->
        val q = Random(seed)
        DataOutputStream(BufferedOutputStream(f.outputStream())).use { o ->
            fun i4(v: Int) = o.writeInt(Integer.reverseBytes(v))
            fun i2(v: Int) = o.writeShort(java.lang.Short.reverseBytes(v.toShort()).toInt())
            o.writeBytes("RIFF"); i4(36 + x.size * 2); o.writeBytes("WAVEfmt "); i4(16); i2(1); i2(1); i4(rate); i4(rate * 2); i2(2); i2(16); o.writeBytes("data"); i4(x.size * 2)
            for (v in x) i2(((v * gain + (q.nextFloat() - .5f) * hiss) * 32767).roundToInt().coerceIn(-32768, 32767))
        }
    }
    private fun heard(f: File) = FfmpegAudio(f.path).use { SoundSync.envelope(it) }

    @Test fun soundMatchesWithinAFrame() {
        val scene = talk(1, 120)
        fun part(from: Double, seconds: Double) = scene.copyOfRange((from * rate).toInt(), ((from + seconds) * rate).toInt())
        // The recorder runs from 10 s. The camera hears the same scene quietly and with a lot of hiss.
        val recorder = heard(wav("recorder.wav", part(10.0, 90.0), .9f, .002f, 2))
        for ((from, length) in listOf(27.3137 to 12.0, 50.0 to 4.0, 3.777 to 20.0, 92.4 to 15.0)) {
            val m = SoundSync.match(heard(wav("camera.wav", part(from, length), .25f, .02f, 3)), recorder)!!
            assertTrue("$from: $m", m.sure)
            assertEquals("from $from", (from - 10) * 1e6, m.offsetUs.toDouble(), 10_000.0) // a frame at 60 fps is 16,667
        }
        // Another scene, and a clip where nothing happens, must not be matched to anything.
        for (s in 4L..43L) { val m = SoundSync.match(heard(wav("other.wav", talk(s, 3 + s.toInt() % 20), .5f, .01f, 5)), recorder); assertFalse("$s $m", m?.sure == true) }
        assertFalse(SoundSync.match(heard(wav("quiet.wav", FloatArray(rate * 10), 0f, .01f, 6)), recorder)?.sure == true)
        assertFalse(SoundSync.match(heard(wav("mute.wav", FloatArray(rate * 10), 0f, 0f, 6)), recorder)?.sure == true)
    }

    @Test fun linkedSoundPlaysInStep() {
        // The recorder started 0.3 s before the clip, or 0.2 s after it. A click at 1 s of the clip must play at 1 s.
        fun click(at: Double) = FloatArray(rate * 3).also { x -> for (i in 0 until 480) x[(at * rate).toInt() + i] = .8f }
        for (shift in listOf(300_000L, -200_000L)) {
            val f = wav("click.wav", click(1 + shift / 1e6), 1f, 0f, 1)
            val p = Playable("a", 0, 500_000, 1_500_000, 25.0, 1f, "f", { error("") }, { FfmpegAudio(f.path) }, shift)
            val o = ByteArrayOutputStream(); timelineSound(listOf(p), 0) { o.write(it); true }
            val b = java.nio.ByteBuffer.wrap(o.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN); val n = o.size() / 4
            assertEquals(rate, n)
            assertEquals("shift $shift", rate / 2.0, (0 until n).first { abs(b.getShort(it * 4).toInt()) > 8000 }.toDouble(), 100.0)
        }
        // The recorder starts after the piece does: silence first, and still the full length.
        val f = wav("click.wav", click(.1), 1f, 0f, 1)
        val o = ByteArrayOutputStream(); timelineSound(listOf(Playable("a", 0, 0, 1_000_000, 25.0, 1f, "f", { error("") }, { FfmpegAudio(f.path) }, -500_000)), 0) { o.write(it); true }
        val b = java.nio.ByteBuffer.wrap(o.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(rate, o.size() / 4); assertEquals(.6 * rate, (0 until rate).first { abs(b.getShort(it * 4).toInt()) > 8000 }.toDouble(), 100.0)
    }

    private class Memory(val spoil: (String, ByteArray) -> ByteArray = { _, b -> b }) : Shelf {
        val files = HashMap<String, ByteArray>()
        override fun write(path: String, from: InputStream, each: (ByteArray, Int) -> Unit) { val b = from.readBytes(); each(b, b.size); files[path] = spoil(path, b) }
        override fun read(path: String) = files[path]?.inputStream() ?: throw IOException("gone")
    }

    @Test fun cardCopiesAreOnlySafeWhenEveryFileMatches() {
        val q = Random(1); val data = (1..20).associate { "PRIVATE/M4ROOT/CLIP/C$it.MP4" to ByteArray(1000 + it).also(q::nextBytes) }
        val card = data.map { (p, b) -> Entry(p, b.size.toLong(), "video/mp4", p) { b.inputStream() } }
        var last = 0f; val good = Memory(); val r = copyCard(card, good) { assertTrue(it >= last); last = it }
        assertTrue(r.safe); assertEquals(1f, last); assertEquals(20, r.files); for ((p, b) in data) assertArrayEquals(b, good.files[p])
        assertEquals(20, String(good.files["frame-checksums.sha256"]!!).lines().count { it.isNotEmpty() })
        // One flipped bit, a short copy, a lost copy and a card that gives too little each make the whole copy unsafe.
        val one = "PRIVATE/M4ROOT/CLIP/C7.MP4"
        val flipped = copyCard(card, Memory { p, b -> if (p == one) b.copyOf().also { it[500] = (it[500].toInt() xor 1).toByte() } else b }) {}
        assertFalse(flipped.safe); assertEquals(1, flipped.wrong.size); assertTrue(flipped.wrong[0].startsWith(one))
        assertFalse(copyCard(card, Memory { p, b -> if (p == one) b.copyOf(b.size - 1) else b }) {}.safe)
        assertFalse(copyCard(card, object : Shelf { val m = Memory(); override fun write(path: String, from: InputStream, each: (ByteArray, Int) -> Unit) = m.write(path, from, each); override fun read(path: String) = if (path == one) throw IOException("x") else m.read(path) }) {}.safe)
        assertFalse(copyCard(card + Entry("C9.MP4", 50, "", "") { ByteArray(40).inputStream() }, Memory()) {}.safe)
        assertFalse(copyCard(emptyList(), Memory()) {}.safe)
    }

    @Test fun findsFootageOnACard() {
        fun e(p: String, t: String = "") = Entry(p, 1, t, p) { error("") }
        val l = footage(listOf("PRIVATE/M4ROOT/CLIP/C1.MP4", "PRIVATE/M4ROOT/CLIP/C1M01.XML", "PRIVATE/M4ROOT/SUB/C1S03.MP4", "PRIVATE/M4ROOT/THMBNL/C1T01.JPG", "ZOOM0001.WAV", "._C1.MP4").map { e(it) } + e("noname", "video/mp4"))
        assertEquals(listOf("C1.MP4" to false, "ZOOM0001.WAV" to true, "noname" to false), l.map { it.first.name to it.second })
    }

    @Test fun readsCameraNotes() {
        val f = File(dir, "tagged.mov")
        ProcessBuilder("ffmpeg", "-v", "error", "-y", "-i", "/tmp/clips/r.mov", "-c", "copy", "-timecode", "01:02:03:04", "-movflags", "use_metadata_tags", "-metadata", "com.android.model=SM-S928B", "-metadata", "com.android.manufacturer=samsung", f.path).inheritIO().start().waitFor()
        FfmpegSource(f.path).use { s ->
            val n = s.notes(""); assertEquals("samsung SM-S928B", n["Camera"]); assertEquals("01:02:03:04", n["Timecode"])
            val x = s.notes("""<CreationDate value="2026-12-20T10:11:12+03:00"/><Device manufacturer="Sony" modelName="ZV-E1" serialNo="1"/><Lens modelName="FE 24-70mm F2.8 GM II"/>""")
            assertEquals(mapOf("Camera" to "Sony ZV-E1", "Lens" to "FE 24-70mm F2.8 GM II", "Shot" to "2026-12-20 10:11:12", "Timecode" to "01:02:03:04"), x)
            for (k in 0 until STRIP) assertNotNull("$k", s.keyframe(s.info.durationUs * k / STRIP))
        }
    }
}
