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
        val j = d.toJson(); assertEquals(3, j.getInt("version")); assertEquals(d, Document.fromJson(JSONObject(j.toString())))
        assertThrows(IllegalArgumentException::class.java) { Document.fromJson(j.put("version", 4)) }
    }

    @Test fun opensVersion03Projects() {
        // Format 2: numbered, with nodes, and nothing about bins, ratings or notes.
        val now = start.withSegments(start.segments.map { it.with(Grade(exposure = .5f)) }).toJson()
        now.put("version", 2).remove("bins")
        now.getJSONArray("media").let { a -> for (i in 0 until a.length()) for (k in listOf("soundOnly", "notes", "bin", "rating", "take", "sound", "proxySide")) a.getJSONObject(i).remove(k) }
        val d = Document.fromJson(JSONObject(now.toString()))
        assertEquals(start.withSegments(start.segments.map { it.with(Grade(exposure = .5f)) }), d)
        assertNull("the camera's notes are still to be read", d.media[0].notes); assertTrue(d.bins.isEmpty())
    }

    @Test fun poolSurvivesSaving() {
        val full = start.copy(bins = listOf(Bin("b", "Day 1"), Bin("s", "Best", Filter("zv", 4, Take.GOOD, Log.SAMSUNG, true))),
            media = start.media.mapIndexed { i, m -> if (i == 0) m.copy(bin = "b", rating = 5, take = Take.GOOD, notes = mapOf("Camera" to "Sony ZV-E1"), sound = SoundLink("m2", -1234567), proxySide = 0) else if (i == 2) m.copy(soundOnly = true, notes = emptyMap()) else m })
        assertEquals(full, Document.fromJson(JSONObject(full.toJson().toString()))); assertEquals(full, full.settled())
        // Whatever pointed to a bin or recording that is gone lets go of it.
        val less = full.copy(bins = full.bins.drop(1), media = full.media.dropLast(1)).settled()
        assertNull(less.media[0].bin); assertNull(less.media[0].sound); assertEquals(5, less.media[0].rating)
    }

    @Test fun filtersClips() {
        val m = Media("a", "u", "C1070.MP4", rating = 3, take = Take.GOOD, log = Log.SLOG3_CINE, notes = mapOf("Camera" to "Sony ZV-E1", "Lens" to "FE 24-70mm"))
        fun yes(f: Filter, used: Set<String> = emptySet()) = assertTrue("$f", f.shows(m, used))
        fun no(f: Filter, used: Set<String> = emptySet()) = assertFalse("$f", f.shows(m, used))
        yes(Filter()); yes(Filter("c107")); yes(Filter("zv-e1 24-70")); no(Filter("zv-e1 85mm")); yes(Filter(rating = 3)); no(Filter(rating = 4))
        yes(Filter(take = Take.GOOD)); no(Filter(take = Take.NONE)); yes(Filter(log = Log.SLOG3_CINE)); no(Filter(log = Log.SAMSUNG)); yes(Filter(unused = true)); no(Filter(unused = true), setOf("a"))
        assertFalse(Filter(log = Log.SLOG3_CINE).shows(m.copy(soundOnly = true), emptySet()))
    }
}
