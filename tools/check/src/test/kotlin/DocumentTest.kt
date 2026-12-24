import app.frame.*
import app.frame.color.*
import app.frame.media.VideoInfo
import org.json.*
import org.junit.*
import org.junit.Assert.*
import java.util.Random

/** The project format and undo. */
class DocumentTest {
    private fun info(sec: Int) = VideoInfo(3840, 2160, 25.0, sec * 1_000_000L, "H.265", 10, "4:2:2", true, false, 0, true)
    private val start = Document(List(3) { Media("m$it", "content://x/$it", "C$it.MP4", info(5 + it), ready = true) }).withSegments(List(3) { Segment("s$it", "m$it") }).settled()

    private fun edit(q: Random, d: Document): Document {
        val l = d.segments; val i = if (l.isEmpty()) 0 else q.nextInt(l.size)
        return when (if (l.isEmpty()) 0 else q.nextInt(9)) {
            0 -> newId().let { n -> d.copy(media = d.media + Media(n, "content://y", "new", info(2))).withSegments(l + Segment(newId(), n)) }
            1 -> d.withSegments(l.split(q.nextInt(10_000_000).toLong(), 25.0))
            2 -> d.withSegments(l.filterIndexed { k, _ -> k != i })
            3 -> d.withSegments(l.shuffled(q))
            4 -> d.withSegments(l.replace(l[i].id) { listOf(it.copy(volume = q.nextFloat())) })
            5 -> d.withSegments(l.replace(l[i].id) { listOf(it.with(it.grade.copy(exposure = q.nextFloat(), lift = Wheel(q.nextFloat(), 0f, 0f)))) })
            6 -> d.withSegments(l.replace(l[i].id) { listOf(it.with(it.grade.copy(layers = List(q.nextInt(4)) { Layer(hue = q.nextFloat()) }))) })
            7 -> d.withMedia(l[i].media) { it.copy(log = Log.entries[q.nextInt(Log.entries.size)]) }
            else -> d.withSegments(l.replace(l[i].id) { listOf(it.copy(inUs = it.outUs / (2 + q.nextInt(5)))) })
        }
    }

    @Test fun thousandEditsUndoToTheByte() {
        val q = Random(5); val h = History(start); val texts = arrayListOf(start.toJson().toString()); var n = 0
        while (n < 1000) if (h.change { edit(q, it) }) { n++; texts += h.now.toJson().toString() }
        for (i in 999 downTo 0) { assertTrue(h.undo()); assertEquals(texts[i], h.now.toJson().toString()) }
        assertFalse(h.undo()); assertFalse(h.canUndo)
        for (i in 1..1000) { assertTrue(h.redo()); assertEquals(texts[i], h.now.toJson().toString()) }
        assertFalse(h.redo())
        // Every one of those projects also survives being saved and opened.
        for (t in texts.filterIndexed { i, _ -> i % 50 == 0 }) assertEquals(t, Document.fromJson(JSONObject(t)).toJson().toString())
    }

    @Test fun undoKeepsWhatFrameFoundOut() {
        val h = History(Document())
        h.change { it.copy(media = listOf(Media("a", "u", "n"))).withSegments(listOf(Segment("s", "a"))) }
        h.change { d -> d.withSegments(d.segments.map { it.with(Grade(exposure = 1f)) }) }
        h.amend { d -> d.withMedia("a") { it.copy(info = info(4), log = Log.SAMSUNG, ready = true, proxy = true) } }
        assertEquals(4_000_000L, h.now.segments[0].outUs)
        h.undo(); assertEquals(0f, h.now.segments[0].grade.exposure); assertEquals(4_000_000L, h.now.segments[0].outUs); assertTrue(h.now["a"]!!.ready); assertEquals(Log.SAMSUNG, h.now["a"]!!.log)
        h.undo(); assertTrue(h.now.media.isEmpty()); h.redo(); assertTrue(h.now["a"]!!.ready)
        assertFalse("doing nothing leaves no step", h.change { it })
        h.change { it.copy(open = it.open).withSegments(emptyList()) }; assertFalse(h.canRedo)
        h.amend { it.without("a") }; h.undo(); assertTrue("a file that could not be read is gone from every step", h.now.segments.isEmpty())
    }

    @Test fun opensVersion02Projects() {
        // Grades exactly as version 0.2 wrote them.
        val grades = JSONObject(javaClass.getResource("/v0.2-grades.json")!!.readText()).getJSONArray("grades").let { a -> List(a.length()) { a.getJSONObject(it).getJSONObject("grade") } }
        val old = JSONObject().put("media", JSONArray(listOf(JSONObject().put("id", "a").put("uri", "content://1").put("name", "C1.MP4").put("info", info(9).toJson()).put("proxy", true).put("ready", true).put("log", "SAMSUNG").put("levels", "EXPAND"))))
            .put("segments", JSONArray(grades.mapIndexed { i, g -> JSONObject().put("id", "s$i").put("media", "a").put("in", i * 1000).put("out", 5_000_000 + i).put("grade", g).put("volume", .5) }))
        val d = Document.fromJson(JSONObject(old.toString()))
        assertEquals(Media("a", "content://1", "C1.MP4", info(9), true, true, null, Log.SAMSUNG, Levels.EXPAND), d.media.single())
        assertEquals(grades.size, d.segments.size)
        d.segments.forEachIndexed { i, s -> assertEquals("s$i", s.id); assertEquals(i * 1000L, s.inUs); assertEquals(5_000_000L + i, s.outUs); assertEquals(.5f, s.volume); assertEquals(grades[i].toString(), s.grade.toJson().toString()) }
        assertEquals(d, d.settled())
        val j = d.toJson(); assertEquals(2, j.getInt("version")); assertEquals(d, Document.fromJson(JSONObject(j.toString())))
        assertThrows(IllegalArgumentException::class.java) { Document.fromJson(j.put("version", 3)) }
    }
}
