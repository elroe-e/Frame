import app.frame.*
import app.frame.ai.Tap
import app.frame.color.*
import app.frame.media.VideoInfo
import app.frame.text.*
import app.frame.sound.*
import app.frame.sound.Strip
import org.json.*
import org.junit.*
import org.junit.Assert.*
import java.util.Random

/** The project format and undo. */
class DocumentTest {
    private fun info(sec: Int) = VideoInfo(3840, 2160, 25.0, sec * 1_000_000L, "H.265", 10, "4:2:2", true, false, 0, true)
    private val start = Document(List(3) { Media("m$it", "content://x/$it", "C$it.MP4", info(5 + it), ready = true) }).withSegments(List(3) { Segment("s$it", "m$it") }).settled()

    /** Any edit a person could make, with random clips, times and pieces. One that is refused leaves everything as it was. */
    private fun edit(q: Random, d: Document): Document = try {
        val t = d.timeline; val at = q.nextInt(30_000_000).toLong(); val l = t.items
        val m = d.media[q.nextInt(d.media.size)].let { if (q.nextBoolean()) it.copy(markIn = 1_000_000, markOut = 1_000_000L + q.nextInt(3_000_000)) else it }
        val s = if (l.isEmpty()) "" else l[q.nextInt(l.size)].id
        val ids = if (q.nextInt(4) > 0) t.linked(setOf(s)) else setOf(s)
        val lane = t.lanes[q.nextInt(t.lanes.size)]
        val long = { x: Segment -> d[x.media]!!.info!!.durationUs }
        fun strip() = Strip(q.nextFloat() * 20 - 15, q.nextFloat() * 2 - 1).let { x -> Fx.entries.filter { q.nextInt(3) == 0 }.fold(x) { y, f -> y.with(Effect(f, q.nextBoolean()).with(0, q.nextFloat() * 300)) } }
        if (q.nextInt(12) == 0) d.withTimeline(when (q.nextInt(4)) {
            0 -> t.map { if (it.id in ids && it.id.endsWith("a")) it.copy(sound = strip()) else it }; 1 -> t.copy(main = strip()); 2 -> if (t.buses.size < 3) t.copy(buses = t.buses + Bus(newId(), "Sub", strip())) else t.copy(buses = emptyList(), lanes = t.lanes.map { it.copy(bus = null) })
            else -> t.copy(lanes = t.lanes.map { if (it.id == lane.id && it.kind == Kind.AUDIO) it.copy(strip = strip(), bus = t.buses.lastOrNull()?.id) else it })
        }) else if (q.nextInt(9) == 0) d.withTimeline(when (q.nextInt(6)) {
            0, 1, 2 -> t.pass(ids, q.nextBoolean(), if (q.nextInt(5) == 0) null else Passing(Way.entries[q.nextInt(Way.entries.size)], q.nextInt(3_000_000).toLong(), Ease.SMOOTH, q.nextInt(360).toFloat(), q.nextInt(0xFFFFFF)))
            3 -> t.lay(Segment(newId(), Made.TITLE, nodes = listOf(Node("1")), title = Title.TEMPLATES[q.nextInt(Title.TEMPLATES.size)].second), at, at + q.nextInt(4_000_000))
            4 -> if (t.lanes.size < 8) Subtitles.add(t, List(5) { Line(Cue(at / 1000 + it * 900L, at / 1000 + it * 900L + q.nextInt(1500) + 1), "Line $it") }) else t
            else -> t.change(s) { x -> x.title?.let { x.copy(title = it.change(it.texts[0].id) { w -> w.written("New words").dressed(1, 4) { d -> d.copy(color = 0xFF0000) } }) } ?: x }
        }) else if (q.nextInt(14) == 0) when (q.nextInt(6)) {
            0, 1 -> if (d.timelines.size < 6) d.compound(ids, newId(), "Compound") else d; 2, 3 -> d.apart(l.filter { it.line != null }.shuffled(q).take(1).map { it.id }.toSet())
            4 -> d.withTimeline(t.lay(Segment(newId(), if (q.nextBoolean()) Made.PAINT else Made.ADJUST, nodes = listOf(Node("1")), paint = Paint()), at, at + q.nextInt(4_000_000))); else -> d.nested(d.timelines[q.nextInt(d.timelines.size)].id, at)
        } else if (q.nextInt(28) == 0) d.withMedia(m.id) { it.copy(log = Log.entries[q.nextInt(Log.entries.size)], rating = q.nextInt(6)) } else d.withTimeline(when (q.nextInt(38)) {
            0, 1 -> t.insert(m, at); 2, 3 -> t.overwrite(m, at); 4 -> t.append(m); 5 -> t.replace(m, at); 6, 7 -> t.onTop(m, at)
            8 -> t.lift(ids); 9 -> t.rippleDelete(ids); 10 -> t.cut(at); 11 -> t.cut(at, ids); 12, 13 -> t.move(ids, at - 15_000_000, q.nextInt(3) - 1, listOf(null, Kind.VIDEO, Kind.AUDIO)[q.nextInt(3)])
            14, 15 -> t.trim(ids, q.nextBoolean(), q.nextInt(4_000_000) - 2_000_000L, q.nextBoolean(), long); 16 -> t.swap(s, if (q.nextBoolean()) 1 else -1)
            17 -> t.link(ids, q.nextBoolean()); 18 -> t.duplicate(ids); 19 -> if (t.lanes.size < 8) t.addLane(Kind.entries[q.nextInt(2)]) else t.removeLane(lane.id); 20 -> t.aim(lane.id)
            21 -> t.closeGap(lane.id, at); 22 -> t.copy(markers = t.markers + Marker(newId(), t.rate.snap(at), q.nextInt(6), "note")); 23 -> t.change(s) { it.with(it.grade.copy(exposure = q.nextFloat(), layers = List(q.nextInt(3)) { Layer(hue = q.nextFloat()) })) }
            24 -> t.change(s) { it.copy(opacity = q.nextFloat(), blend = Blend.entries[q.nextInt(9)], fill = q.nextBoolean(), volume = q.nextFloat(), on = q.nextBoolean()) }
            25 -> t.copy(lanes = t.lanes.map { if (it.id == lane.id) it.copy(locked = !it.locked && q.nextInt(3) == 0, on = q.nextBoolean(), solo = q.nextBoolean()) else it })
            26, 27 -> t.roll(ids, q.nextBoolean(), q.nextInt(4_000_000) - 2_000_000L, long); 28, 29 -> t.slip(ids, q.nextInt(4_000_000) - 2_000_000L, long); 30 -> t.slide(ids, q.nextInt(4_000_000) - 2_000_000L, long)
            31, 32, 33 -> t.retime(ids, q.nextBoolean()) { x -> val v = x.speed ?: Speed(1f); val p = v.place(x.inUs + (x.lengthUs * q.nextFloat()).toLong())
                when (q.nextInt(6)) { 0 -> Speed(.1f + q.nextFloat() * 5); 1, 2 -> v.with(p) { it.copy(speed = .1f + q.nextFloat() * 5, ramp = q.nextInt(1_500_000).toLong()) }; 3 -> v.hold(p, q.nextInt(2_000_000).toLong()); 4 -> v.turned(long(x), 25.0); else -> null } }
            34, 35 -> t.change(s) { x -> val at = x.startUs + (x.lengthUs * q.nextFloat()).toLong(); val p = Prop.entries[q.nextInt(Prop.entries.size)]; when (q.nextInt(3)) { 0 -> x.keyed(p, at); 1 -> x.set(p, q.nextFloat(), at); else -> x.copy(pose = x.pose.copy(flipX = q.nextBoolean())) } }
            else -> if (q.nextInt(5) == 0) t.at(Rate.ALL[q.nextInt(Rate.ALL.size)]) else t
        })
    } catch (e: Refused) { d }

    /** What must hold after any edit at all. */
    private fun check(d: Document, what: String) = d.timelines.forEach { t ->
        assertEquals(what, t.lanes.size, t.lanes.map { it.id }.toSet().size); assertEquals(what, t.items.size, t.items.map { it.id }.toSet().size)
        assertTrue(what, t.video.isNotEmpty() && t.audio.isNotEmpty())
        for (l in t.lanes) { var end = 0L
            for (s in l.items) { val say = "$what: ${t.nameOf(l)} $s"
                assertTrue("overlap, $say", s.startUs >= end); end = s.endUs; assertTrue("empty, $say", s.lengthUs > 0)
                assertEquals("start on a frame, $say", t.rate.snap(s.startUs), s.startUs); assertEquals("end on a frame, $say", t.rate.snap(s.endUs), s.endUs)
                // A little past the end is rounding, more after several changes of the frame rate. The last frame stays then.
                assertTrue("in the file, $say", s.inUs >= 0 && (s.line != null || s.outUs <= s.wholeUs(d[s.media]!!.info!!.durationUs) + 100_000 * maxOf(1f, 1 / (s.speed?.turns?.minOf { it.speed } ?: 1f)).toLong()))
                assertTrue("frames of the file, $say", s.fromUs >= 0 && s.toUs > s.fromUs && s.mediaTime(s.startUs) >= 0) } } }

    @Test fun thousandEditsUndoToTheByte() {
        for (k in 1..60) { var d = start; val r = Random(k.toLong()); for (i in 1..150) { d = edit(r, d).settled(); check(d, "run $k, edit $i") } }
        val q = Random(5); val h = History(start); val texts = arrayListOf(start.toJson().toString()); var n = 0
        while (n < 1000) if (h.change { edit(q, it) }) { n++; check(h.now, "edit $n"); texts += h.now.toJson().toString() }
        for (i in 999 downTo 0) { assertTrue(h.undo()); assertEquals(texts[i], h.now.toJson().toString()) }
        assertFalse(h.undo()); assertFalse(h.canUndo)
        for (i in 1..1000) { assertTrue(h.redo()); assertEquals(texts[i], h.now.toJson().toString()) }
        assertFalse(h.redo())
        // Every one of those projects also survives being saved and opened.
        for (t in texts.filterIndexed { i, _ -> i % 50 == 0 }) assertEquals(t, Document.fromJson(JSONObject(t)).toJson().toString())
    }

    @Test fun undoKeepsWhatFrameFoundOut() {
        val h = History(Document())
        h.change { it.copy(media = listOf(Media("a", "u", "n", place = true), Media("b", "u", "n", place = true))) }
        h.change { d -> d.withMedia("a") { it.copy(rating = 3) } }
        h.amend { d -> d.withMedia("b") { it.copy(info = info(2)) } }; assertTrue("b waits for a, which came first", h.now.segments.isEmpty())
        h.amend { d -> d.withMedia("a") { it.copy(info = info(4), log = Log.SAMSUNG, ready = true, proxy = true) } }
        assertEquals(listOf("a", "b"), h.now.segments.map { it.media }); assertEquals(4_000_000L, h.now.segments[1].startUs)
        h.change { d -> d.withTimeline(d.timeline.map { it.with(Grade(exposure = 1f)) }) }
        assertEquals(4_000_000L, h.now.segments[0].outUs)
        h.undo(); assertEquals(0f, h.now.segments[0].grade.exposure); val ids = h.now.timeline.items.map { it.id }; assertEquals(4_000_000L, h.now.segments[0].outUs); assertTrue(h.now["a"]!!.ready); assertEquals(Log.SAMSUNG, h.now["a"]!!.log)
        h.undo(); assertEquals("the same pieces in every step", ids, h.now.timeline.items.map { it.id }); h.undo(); assertTrue(h.now.media.isEmpty()); h.redo(); assertTrue(h.now["a"]!!.ready)
        assertFalse("doing nothing leaves no step", h.change { it })
        h.change { it.withTimeline(it.timeline.lift(it.timeline.items.map { s -> s.id }.toSet())) }; assertFalse(h.canRedo)
        h.amend { it.without("a").without("b") }; h.undo(); assertTrue("a file that could not be read is gone from every step", h.now.segments.isEmpty())
    }

    @Test fun opensVersion02Projects() {
        // Grades exactly as version 0.2 wrote them.
        val grades = JSONObject(javaClass.getResource("/v0.2-grades.json")!!.readText()).getJSONArray("grades").let { a -> List(a.length()) { a.getJSONObject(it).getJSONObject("grade") } }
        val old = JSONObject().put("media", JSONArray(listOf(JSONObject().put("id", "a").put("uri", "content://1").put("name", "C1.MP4").put("info", info(9).toJson()).put("proxy", true).put("ready", true).put("log", "SAMSUNG").put("levels", "EXPAND"))))
            .put("segments", JSONArray(grades.mapIndexed { i, g -> JSONObject().put("id", "s$i").put("media", "a").put("in", i * 1000).put("out", 5_000_000 + i).put("grade", g).put("volume", .5) }))
        val d = Document.fromJson(JSONObject(old.toString()))
        assertEquals(Media("a", "content://1", "C1.MP4", info(9), true, true, null, Log.SAMSUNG, Levels.EXPAND), d.media.single())
        assertEquals(grades.size, d.segments.size)
        d.segments.forEachIndexed { i, s -> assertEquals("s$i", s.id); assertEquals(i * 1000L, s.inUs); assertEquals((5_000_000L + i).toDouble(), s.outUs.toDouble(), 40_000.0); assertEquals(d.timeline.audio[0].items[i].volume, .5f); JSONObject(grades[i].toString()).let { g -> if (g.optString("look") == "REC709" && !Grade.fromJson(grades[i]).neutral) g.put("look", "FILMIC"); assertEquals(Grade.fromJson(g), s.grade); assertEquals(Output.fromJson(g).look.let { if (it == Look.REC709) Look.SCREEN else it }, (s.out ?: Output()).look) } }
        assertEquals(d, d.settled())
        val j = d.toJson(); assertEquals(19, j.getInt("version")); assertEquals(d, Document.fromJson(JSONObject(j.toString())))
        assertThrows(IllegalArgumentException::class.java) { Document.fromJson(j.put("version", 20)) }
    }

    @Test fun opensVersion03Projects() {
        // Format 2: numbered, with nodes, and nothing about bins, ratings or notes.
        val now = start.withSegments(start.segments.map { it.with(Grade(exposure = .5f)) }).toJson()
        now.put("version", 2).remove("bins")
        now.getJSONArray("media").let { a -> for (i in 0 until a.length()) for (k in listOf("soundOnly", "notes", "bin", "rating", "take", "sound", "proxySide")) a.getJSONObject(i).remove(k) }
        val d = Document.fromJson(JSONObject(now.toString()))
        assertEquals(start.withSegments(start.segments.map { it.with(Grade(exposure = .5f)).copy(out = Output(Look.FILMIC)) }), d)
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

    @Test fun rates() {
        for (r in Rate.ALL) for (f in listOf(0L, 1, 2, 999, 123_457, 10_000_000)) { assertEquals(f, r.frame(r.us(f))); assertEquals(f * 1e6 / r.fps, r.us(f).toDouble(), .51); assertEquals(r.us(f), r.floor(r.us(f + 1) - 1)); assertEquals(r.us(f), r.floor(r.us(f))) }
        assertEquals(Rate(24000, 1001), Rate.of(23.976)); assertEquals(Rate(30000, 1001), Rate.of(29.97)); assertEquals(Rate(60), Rate.of(59.99)); assertEquals(Rate(25), Rate.of(25.0)); assertEquals("23.976", Rate(24000, 1001).label)
    }

    /** Version 0.4 had one lane with the sound inside each piece. */
    @Test fun opensVersion04Projects() {
        val g = Grade(exposure = .5f)
        fun seg(id: String, m: String, a: Long, b: Long) = JSONObject().put("id", id).put("media", m).put("in", a).put("out", b).put("volume", .25).put("nodes", JSONArray(listOf(JSONObject().put("id", "1").put("grade", g.toJson()))))
        val media = start.media + Media("new", "content://x/9", "C9.MP4")
        val j = start.copy(media = media).toJson().put("version", 3).put("timelines", JSONArray(listOf(JSONObject().put("id", "1").put("name", "Timeline 1").put("tracks", JSONArray(listOf(JSONObject().put("id", "1").put("kind", "VIDEO").put("items", JSONArray(listOf(seg("x", "m1", 1_000_000, 3_500_000), seg("y", "m0", 0, 2_000_000), seg("z", "new", 0, -1))))))))))
        val d = Document.fromJson(JSONObject(j.toString())); val t = d.timeline; check(d, "0.4")
        assertEquals(listOf("x", "y"), d.segments.map { it.id }); assertEquals(listOf(0L, 2_520_000L), d.segments.map { it.startUs }) // 2.5 s is between two frames at 25 fps
        assertEquals(listOf(.25f, .25f), t.audio[0].items.map { it.volume }); assertEquals(d.segments.map { it.link }, t.audio[0].items.map { it.link }); assertTrue(d.segments.all { it.grade == g && it.out == Output(Look.FILMIC) && it.link != null })
        assertEquals(3840 to 2160, t.width to t.height); assertEquals(Rate(25), t.rate); assertTrue(t.lanes.all { it.target })
        // The clip that was still being read takes its place when it is done.
        val done = d.withMedia("new") { it.copy(info = info(3)) }.settled(); assertEquals(listOf("m1", "m0", "new"), done.segments.map { it.media }); assertEquals(done, Document.fromJson(JSONObject(done.toJson().toString())))
    }

    /** A project that version 0.5.2 itself wrote. The graph has the same nodes one after another, and the output is on its own. */
    @Test fun opensVersion05Projects() {
        val j = JSONObject(javaClass.getResource("/project-format-5.json")!!.readText())
        val d = Document.fromJson(j); check(d, "0.5.2")
        assertEquals(listOf(null, Output(Look.FILMIC), Output(Look.LOG), Output(Look.LUT, "x", .5f, true), Output(Look.REC709)), d.segments.map { it.out })
        assertEquals(listOf(Grade(), Grade(exposure = .5f, gain = Wheel(.2f, .1f, .1f)), Grade(contrast = 1.2f), Grade(saturation = 1.3f, layers = listOf(Layer(exposure = 1f))), Grade(temp = -20f)), d.segments.map { it.grade })
        assertEquals(serial(Grade(temp = -20f), Grade(exposure = 1f)), d.segments[4].nodes); assertEquals(Management(), d.timeline.color)
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
        // Before format 5, graded clips had the old Rec.709 output under the new one's name.
        assertEquals(listOf(null, Look.FILMIC, Look.LOG, Look.LUT, Look.FILMIC), Document.fromJson(j.put("version", 4)).segments.map { it.out?.look })
    }

    /** A project that version 0.6 itself wrote. Masks had one softness for both sides of their edge, also in their keyframes. */
    @Test fun opensVersion06Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-6.json")!!.readText())); check(d, "0.6")
        val n = d.segments[0].nodes; assertEquals(listOf("1", "2", "3"), n.map { it.id }); assertEquals("1", n[1].outside); assertEquals(Tool.SPACE, n[2].tool); assertEquals(Output(Look.LOG), d.segments[0].out)
        val want = listOf(Layer(rx = .2f, feather = .25f, exposure = 1f), Layer(key = true, hue = .4f, shape = Shape.RECT, invert = true)); assertEquals(want, n[0].gradeAt(0).layers); assertEquals(.25f, n[0].gradeAt(0).layers[0].outer)
        val half = n[0].gradeAt(500_000); assertEquals(.65f, half.layers[0].cx, 1e-5f); assertEquals(.7f, half.exposure, 1e-5f); assertEquals("old and new keys still blend", .8f, n[0].changed(half.copy(layers = listOf(half.layers[0].copy(outer = 0f), half.layers[1])), 500_000).gradeAt(1_000_000).layers[0].cx, 1e-5f)
        assertEquals(More.NONE, n[1].grade.more); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    /** A project that version 0.7 itself wrote. Masks could not follow a subject yet and had fewer numbers, also in their keyframes. */
    @Test fun opensVersion07Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-7.json")!!.readText())); check(d, "0.7")
        val want = listOf(Layer(rx = .2f, feather = .25f, outer = .1f, exposure = 1f), Layer(key = true, kind = KeyKind.COLORS, blur = .3f, grow = -.4f, reach = .6f, colors = listOf(Tapped(.1f, .2f, .3f), Tapped(.4f, .5f, .6f, false)), invert = true).shaped(Shape.CURVE), Layer(shape = Shape.NONE, key = true, rgb = List(6) { it * .1f }, kind = KeyKind.RGB))
        val n = d.segments[0].nodes[0]; assertEquals(want, n.gradeAt(0).layers); assertEquals(.2f, n.grade.more.boost); assertTrue(d.media.single().subjects.isEmpty() && d.media.single().rating == 3)
        val half = n.gradeAt(500_000).layers; assertEquals(.65f, half[0].cx, 1e-5f); assertEquals(.6f, half[1].cx, 1e-5f); assertEquals(want[1].colors, half[1].colors); assertEquals(6, half[1].corners.size); assertEquals(0 to 1f, half[1].subject to half[1].refine)
        assertEquals(listOf(Borrow("1", Join.CUT)), d.segments[0].nodes[1].areas); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    /** A project that version 0.8 itself wrote. Windows could not follow anything yet. */
    @Test fun opensVersion08Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-8.json")!!.readText())); check(d, "0.8")
        val n = d.segments[0].nodes[0]; val a = Layer(shape = Shape.SUBJECT, subject = 1234567, refine = .5f, swell = -.2f, soften = .3f, steady = .4f, exposure = 1f, more = 0f)
        val b = Layer(key = true, kind = KeyKind.COLORS, colors = listOf(Tapped(.1f, .2f, .3f))).shaped(Shape.POLYGON); assertEquals(listOf(a, b, Layer(cx = .3f)), n.gradeAt(0).layers)
        val half = n.gradeAt(500_000).layers; assertEquals(.4f, half[0].soften, 1e-5f); assertEquals(1234567, half[0].subject); assertEquals(.6f, half[1].cx, 1e-5f); assertEquals(6, half[1].corners.size); assertEquals(b.colors, half[1].colors); assertEquals(.4f, half[2].cx, 1e-5f)
        assertTrue(half.all { it.track == 0 && it.use == app.frame.motion.Motion.FLAT }); assertNull(d.segments[0].steady); assertEquals("base-x", d.media.single().subjects.single().marks.single().base); assertEquals(setOf(0), d.tracks())
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    /** A project that version 0.9.4 itself wrote. Clips graded with the Rec.709 output of then keep it, and the others get the new one. */
    @Test fun opensVersion094Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-10.json")!!.readText())); check(d, "0.9.4"); val s = d.segments; val old = Output(Look.REC709)
        assertEquals(Management(), d.timeline.color); assertEquals(listOf(null, old, Output(), old, Output(Look.FILMIC), old.copy(on = false)), s.map { it.out })
        assertEquals("a node that made the picture goes on as before", Log.REC709_DISPLAY, s[5].nodes[0].to); assertEquals(listOf(old, null), s[0].versions.map { it.out }); assertEquals(Layer(shape = Shape.SUBJECT, subject = 9, hair = .8f, more = 0f), s[1].grade.layers[0])
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    /** A project that version 0.9.5 itself wrote. Masks had no spots. */
    @Test fun opensVersion095Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-11.json")!!.readText())); check(d, "0.9.5")
        assertEquals(listOf(Layer(shape = Shape.SUBJECT, subject = 9, hair = .8f, more = .4f, exposure = .5f), Layer(track = 0xabcdef, use = 5, exposure = .2f).shaped(Shape.CURVE)), d.segments[1].nodes[0].grade.layers)
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    /** A project that version 0.9.6 itself wrote. Everything was normal video then. */
    @Test fun opensVersion096Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-12.json")!!.readText())); check(d, "0.9.6"); val s = d.segments.first()
        assertEquals(Management(output = Output(Look.LUT, "a.cube", .5f)), d.timeline.color); assertEquals(Master.SDR, d.timeline.color.master); assertTrue(d.timeline.items.all { it.trims.isEmpty() })
        assertEquals(listOf(0, 1), s.nodes[0].grade.layers.map { it.spot }); assertEquals(Log.HLG, s.nodes[1].to); assertEquals(.25f, d.timeline.nodes.single().grade.exposure)
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    /** A project that version 0.11 itself wrote. Every piece came from a file. */
    @Test fun opensVersion011Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-14.json")!!.readText())); check(d, "0.11"); val s = d.segments.first()
        assertEquals(listOf(.5f, 2f), s.speed!!.turns.map { it.speed }); assertEquals(1_000_000L, s.speed!!.holds.single().lengthUs); assertEquals(.1f, s.pose.values[Prop.X]); assertEquals(2, s.pose.keys[Prop.ZOOM]!!.keys.size); assertTrue(s.pose.flipX)
        assertTrue(d.timelines.none { it.nest } && d.timeline.items.all { it.paint == null && !it.made }); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    @Test fun opensVersion0111Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-15.json")!!.readText())); check(d, "0.11.1")
        assertEquals(2, d.timelines.size); assertEquals("in", d.timeline["c"]!!.line); assertEquals(30f, d.timeline["pic"]!!.paint!!.angle); assertTrue(d.timeline["adj"]!!.adjusts); assertEquals(1, d.timeline["s1"]!!.pose.keys.size)
        assertTrue(d.timelines.all { t -> t.lanes.all { it.caps == null } && t.items.all { it.intro == null && it.outro == null && it.title == null } }); assertEquals(d, d.settled()); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    @Test fun opensVersion012Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-16.json")!!.readText())); check(d, "0.12"); val t = d.timeline
        assertEquals(1, t.video.count { it.caps != null }); assertNotNull(t["ti"]!!.title); assertEquals(Way.WIPE, t.items.first { it.intro != null }.intro!!.way)
        assertTrue(d.timelines.all { x -> x.main.plain && x.buses.isEmpty() && x.lanes.all { it.strip.plain && it.bus == null } && x.items.all { it.sound == null } }); assertEquals(d, d.settled()); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    @Test fun opensVersion015Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-18.json")!!.readText())); check(d, "0.15")
        val s = d.timeline.items.single { it.effects.isNotEmpty() }; assertEquals(listOf("Blur", "Film grain"), s.effects.map { it.use!!.type }); assertEquals(Decor(.2f, .01f, 0xff8800, .5f), s.decor)
        assertTrue(d.timelines.all { t -> t.items.all { it.comp == null } }); assertEquals(d, d.settled()); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    /** A composite is kept, cut and copied with its piece, its movements stay, and nothing under it is taken for hidden. */
    @Test fun compositesBelongToTheirPiece() {
        val c = app.frame.comp.Comp.plain().add(app.frame.comp.Tile.of("3", app.frame.comp.Kind.TRACK).copy(track = 77), "1").add(app.frame.comp.Tile.of("4", app.frame.comp.Kind.MOVE).keyed("size", 500_000), "1")
        val d = start.withTimeline(start.timeline.change("s0") { it.copy(comp = c) }); check(d, "composite"); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString()))); assertTrue(77 in d.tracks())
        assertTrue(start.covers(start.timeline["s0"]!!)); assertFalse("what is keyed lets through what lies below", d.covers(d.timeline["s0"]!!)); assertTrue(d.withTimeline(d.timeline.change("s0") { it.copy(comp = c.copy(on = false)) }).let { it.covers(it.timeline["s0"]!!) })
        val s = d.timeline["s0"]!!; val k = d.timeline.cut(d.timeline.rate.snap(s.startUs + 1_000_000)); assertTrue(k.video[0].items.take(2).all { it.comp == c })
        // In a compound clip each track goes into the composite by itself, also one that is covered.
        val under = d.timeline.video[0].items[0]; val two = d.withTimeline(d.timeline.addLane(Kind.VIDEO, "vv").let { t -> t.copy(lanes = t.lanes.map { l -> if (l.id == "vv") l.copy(items = listOf(under.copy(id = "top", comp = null, link = null))) else l }) })
        val all = two.compound(setOf(under.id, "top"), "in", "Two", "piece"); fun inside(x: Document) = x.sheets().single { it.s.id == "piece" }.inside.map { it.row to it.hides(under.startUs + 1000) }
        assertEquals(listOf(0 to false, 1 to true), inside(all).map { it }); assertEquals(listOf(0 to false, 1 to false), inside(all.withTimeline(all.timeline.change("piece") { it.copy(comp = app.frame.comp.Comp.layers(listOf(0, 1))) })))
    }

    @Test fun opensVersion014Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-17.json")!!.readText())); check(d, "0.14"); val t = d.timeline
        assertEquals("Voices", t.buses.single().name); assertTrue(t.audio.all { it.bus == "b1" && it.strip.db == -6f } && t.audio[0].items[0].sound != null && !t.main.plain)
        assertTrue(d.timelines.all { x -> x.items.all { s -> s.effects.isEmpty() && s.decor == null && s.nodes.all { it.use == null } } }); assertEquals(d, d.settled()); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    /** Effects of a piece run after its grade, change with its keys, and are kept. Layouts fill their places to the pixel. */
    @Test fun effectsCornersAndLayouts() {
        val blur = Node("1", tool = app.frame.color.Tool.EFFECT, use = app.frame.color.Use("Blur")).used("size", listOf(0f), 0, true).used("size", listOf(1f), 2_000_000)
        val l = listOf(blur, Node("9", tool = app.frame.color.Tool.EFFECT, use = app.frame.color.Use("Vignette"))).inRow(); assertEquals(listOf("1", "2"), l.map { it.id }); assertEquals(listOf("1"), l[1].inputs)
        val d = start.withTimeline(start.timeline.change("s0") { it.copy(effects = l, decor = Decor(.2f, .01f, 0xff8800, .5f)) }); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString()))); check(d, "effects")
        val s = d.timeline["s0"]!!; val r = d.timeline.recipe(s, d[s.media]!!, s.timeOf(1_000_000)) { null }; assertEquals(s.nodes.size + 2, r.nodes.size); assertTrue(r.whole)
        assertEquals(.5f, r.nodes[s.nodes.size].use!!.v["size"]!![0], .02f); assertEquals(r.nodes[s.nodes.size - 1].id, r.nodes[s.nodes.size].inputs[0]); assertFalse("round corners let through what is below", d.covers(s)); assertNotNull(s.posed(0)!!.decor)
        val grain = listOf(Node("1", tool = app.frame.color.Tool.EFFECT, use = app.frame.color.Use("Film grain"))); val g = d.timeline.copy(groups = listOf(Group("g", "G", grain, grain))).change("s0") { it.copy(group = "g") }
        assertEquals("grain is new in every frame for a group too", listOf(1_000_000L, 1_000_000L), g.recipe(g["s0"]!!, d[s.media]!!, s.timeOf(1_000_000)) { null }.nodes.mapNotNull { it.use }.filter { it.type == "Film grain" }.map { it.us })
        // A cut keeps the keys at their place in the file.
        val k = d.timeline.cut(d.timeline.rate.snap(s.startUs + 1_000_000)); assertTrue(k.video[0].items.take(2).all { it.effects == l && it.decor == s.decor })
        val shape = { _: Segment -> 3840 to 2160 }
        for (how in Layout.entries) for (gap in listOf(0f, .02f)) { val ids = d.timeline.video[0].items.map { it.id }; val t = d.timeline.laid(ids, how, gap, shape)
            for ((i, id) in ids.withIndex()) { val p = how.places.getOrNull(i) ?: continue; val x = t[id]!!; val q = x.posed(x.startUs) ?: Posed.REST; val w = q.forth(app.frame.gl.Compositor.place(3840 to 2160, t.width to t.height, x.fill), t.width to t.height)
                val a = w.x(q.left.toDouble(), q.top.toDouble()) to w.y(q.left.toDouble(), q.top.toDouble()); val b = w.x(1.0 - q.right, 1.0 - q.bottom) to w.y(1.0 - q.right, 1.0 - q.bottom); val g = gap * t.height / t.width
                assertEquals(p.x + (if (p.x < .01f) g else g / 2).toDouble(), a.first, 1e-3); assertEquals(p.y + (if (p.y < .01f) gap else gap / 2).toDouble(), a.second, 1e-3); assertEquals(p.x + p.w - (if (p.x + p.w > .99f) g else g / 2).toDouble(), b.first, 1e-3); assertEquals(p.y + p.h - (if (p.y + p.h > .99f) gap else gap / 2).toDouble(), b.second, 1e-3) } }
    }

    /** Transitions borrow what the files hold beyond the cut, stand still where that is not enough, and never change the edit itself. */
    @Test fun transitionsUseWhatLiesBeyondTheCut() {
        val long = { x: Segment -> start[x.media]!!.info!!.durationUs }
        fun of(d: Document, t: Timeline) = d.withTimeline(t).let { x -> x.sheets().associateBy { it.s.id } }
        // Both have a second to spare: half on each side of the cut.
        val t0 = start.timeline.trim(setOf("s0", "s0.a"), false, -1_000_000, true, long).trim(setOf("s1", "s1.a"), true, 1_000_000, true, long); val cut = t0["s1"]!!.startUs
        val t = t0.pass(t0.linked(setOf("s1")), true, Passing(Way.WIPE)); val a = of(start, t).getValue("s0"); val b = of(start, t).getValue("s1")
        assertEquals(t0.map { it }, t.map { it.copy(intro = null) }); assertEquals(1_000_000L, a.outro!!.toUs - a.outro!!.fromUs); assertEquals(cut, t.rate.snap((a.outro!!.fromUs + a.outro!!.toUs) / 2 + 20_000 - 20_000).let { if (kotlin.math.abs(it - cut) <= 40_000) cut else it })
        assertEquals(a.s.endUs, a.outro!!.toUs); assertEquals(b.s.startUs, b.intro!!.fromUs); assertEquals("s0", b.intro!!.partner); assertEquals("s1", a.outro!!.partner); assertTrue(a.outro!!.leaves)
        assertEquals("the same frames at the same times", t0["s1"]!!.mediaTime(cut), b.s.mediaTime(cut)); assertTrue(b.s.inUs >= 0); assertTrue(a.s.outUs <= 5_000_000)
        val mid = cut; val l = start.withTimeline(t).sheets(); assertEquals(listOf("s0", "s1"), l.seen(mid).map { it.s.id }); assertEquals(listOf("s0"), l.seen(a.outro!!.fromUs - 1).map { it.s.id }); assertEquals(listOf("s1"), l.seen(a.outro!!.toUs).map { it.s.id })
        // Nothing left before the second: all of it lies after the cut, where the first goes on.
        val u0 = start.timeline.trim(setOf("s0", "s0.a"), false, -2_000_000, true, long); val c = u0["s1"]!!.startUs; val u = u0.pass(setOf("s1"), true, Passing()); assertEquals(c to c + 1_000_000, of(start, u).getValue("s1").intro!!.let { it.fromUs to it.toUs })
        // Nothing left on either side: around the cut, and the ends stand still.
        val v = start.timeline.pass(setOf("s1"), true, Passing(lengthUs = 2_000_000)); val z = of(start, v); assertTrue(z.getValue("s1").s.inUs < 0); assertEquals(2_000_000L, z.getValue("s1").intro!!.let { it.toUs - it.fromUs })
        // The end of a clip is the start of the next one, and without one it goes out.
        assertEquals(Way.PUSH, start.timeline.pass(setOf("s0"), false, Passing(Way.PUSH))["s1"]!!.intro!!.way); val o = start.timeline.pass(setOf("s2"), false, Passing()); assertNotNull(o["s2"]!!.outro); assertNull(of(start, o).getValue("s2").outro!!.partner)
        // Sound fades across, and the players see what is below when nothing covers it.
        val h = start.withTimeline(t).heard().associateBy { it.s.id }; assertEquals(listOf(Ramp(a.outro!!.fromUs, a.outro!!.toUs, false)), h.getValue("s0.a").ramps); assertTrue(h.getValue("s1.a").ramps.single().up)
        val f = start.withTimeline(t).sheets().flatMap { it.files() }.associateBy { it.sheet.s.id }; assertTrue(f.getValue("s0").bare.isEmpty()); assertEquals(1, f.getValue("s1").bare.size)
        // Cutting keeps each transition at its end. A transition into a compound clip goes to the clip.
        val k = t.pass(setOf("s1"), false, Passing(Way.DIP)).cut(cut + 2_000_000); val parts = k.video[0].items.filter { it.media == "m1" }; assertNotNull(parts[0].intro); assertNull(parts[1].intro)
        val q = start.withTimeline(t).compound(t.linked(setOf("s1")), "in", "C", "c"); assertEquals(Way.WIPE, q.timeline["c"]!!.intro!!.way); assertTrue(q.timelines[1].items.all { it.intro == null }); check(q, "compound")
        val w = q.sheets().first { it.s.id == "c" }; assertTrue(w.s.inUs < 0); assertEquals("what is inside goes on beyond its ends too", w.s.startUs, w.inside.single().s.startUs); assertEquals(b.s.mediaTime(w.s.startUs), w.inside.single().s.mediaTime(w.s.startUs))
    }

    @Test fun subtitlesComeBackAsTheyWere() {
        val srt = "1\n00:00:01,234 --> 00:00:02,999\nHello, <i>you</i>\nSecond line\n\n2\n00:00:02,999 --> 00:00:05,001\nሰላም – “quoted” 👋🏽\n\n3\n00:00:04,000 --> 00:00:06,000\n<font color=\"#ff0000\">- Both</font> at once\n\n4\n01:02:03,004 --> 01:02:04,000\nLate\n\n"
        val l = Subtitles.read(srt); assertEquals(4, l.size); val t = Subtitles.add(start.timeline, l); check(start.withTimeline(t), "subtitles"); assertEquals(2, t.lanes.count { it.caps != null })
       
        fun back(t: Timeline) = Subtitles.srt(t.video.filter { it.caps != null }.flatMap { Subtitles.of(t, it) }.sortedBy { it.cue.fromMs })
        assertEquals(srt, back(t))
        assertEquals(srt, back(Document.fromJson(JSONObject(start.withTimeline(t).toJson().toString())).timeline))
        assertEquals("Windows line ends and a mark in front change nothing", l, Subtitles.read("\uFEFF" + srt.replace("\n", "\r\n")))
        val vtt = Subtitles.vtt(l); assertTrue(vtt.startsWith("WEBVTT\n\n00:00:01.234 --> 00:00:02.999\n")); assertEquals(l, Subtitles.read(vtt)); assertEquals(1, Subtitles.read("WEBVTT\n\nintro\n01:02.500 --> 01:04.000 align:start\nHi\n").size)
        // Its words without the tags, and those as looks.
        val x = t.video.first { it.caps != null }; val shown = x.lettered(x.items[0])!!.texts.single(); assertEquals("Hello, you\nSecond line", shown.words); assertEquals(listOf(Dress(7, 10, italic = true)), shown.spans); assertEquals("Red", plain("{\\an8}<b>Red</b>")); assertEquals("a < b", plain("a < b"))
        // Clips keep away from the track, and lines that were moved get new times.
        assertEquals(t.plain.size + 1, t.addLane(Kind.VIDEO).plain.size); assertNotNull(t.addLane(Kind.VIDEO).lanes.last { it.kind == Kind.VIDEO }.caps); assertThrows(Refused::class.java) { t.aim(x.id) }
        val moved = t.move(setOf(x.items[0].id), 400_000); assertEquals(Cue(1640, 3400), Subtitles.of(moved, moved.lanes.first { it.id == x.id }).first().cue); assertThrows(Refused::class.java) { start.withTimeline(t).compound(setOf(x.items[0].id), "a", "b") }
        assertThrows(Refused::class.java) { Subtitles.add(t, Subtitles.read("nothing here")) }
    }

    @Test fun wordsKeepTheirLooks() {
        val w = Words("1", "One two three").dressed(4, 7) { it.copy(color = 0xFF0000) }; assertEquals(listOf(Dress(4, 7, color = 0xFF0000)), w.spans)
        assertEquals(listOf(Dress(8, 11, color = 0xFF0000)), w.written("Now One two three").spans); assertEquals(listOf(Dress(4, 8, color = 0xFF0000)), w.written("One twos three").spans); assertEquals(emptyList<Dress>(), w.written("One three").spans.filter { it.to - it.from > 1 })
        val more = w.dressed(0, 13) { it.copy(weight = 800) }; assertEquals(3, more.spans.size); assertEquals(w.spans, more.dressed(0, 13) { it.copy(weight = null) }.spans)
        for ((n, t) in Title.TEMPLATES) assertEquals(n, t, Title.fromJson(JSONObject(t.toJson().toString())))
    }

    @Test fun compoundsOpenEditAndCloseWithoutLosingGrades() {
        val g = Grade(exposure = .5f)
        val s0 = start.timeline.change("s1") { it.with(g).copy(group = "g") }.copy(groups = listOf(Group("g", "Night", serial(Grade(tint = .1f))), Group("h", "Other")), nodes = serial(Grade(saturation = 1.2f)), color = Management(master = Master.HDR10))
        val d = start.withTimeline(s0.onTop(start["m0"]!!, 6_000_000)); val top = d.timeline.video[1].items.single(); val ids = d.timeline.linked(setOf("s1", top.id))
        val a = d.compound(ids, "in", "Compound 1", "c"); check(a, "compound"); assertEquals(a, a.settled()); assertEquals(a, Document.fromJson(JSONObject(a.toJson().toString())))
        val c = a.timeline["c"]!!; val x = a.timelines.first { it.id == "in" }; val from = d.timeline["s1"]!!.startUs
        assertTrue(x.nest); assertEquals(from, c.startUs); assertEquals(listOf("s1", top.id), x.video.flatMap { it.items }.map { it.id }); assertEquals(0L, x["s1"]!!.startUs); assertEquals(g, x["s1"]!!.grade); assertEquals(listOf("g"), x.groups.map { it.id })
        assertEquals("picture and sound stay together", setOf("c", "c.a"), a.timeline.linked(setOf("c"))); assertTrue(a[c.media]!!.hasSound); assertEquals(x.endUs, a[c.media]!!.info!!.durationUs)
        // What is seen and heard stays the same, piece by piece, with the grade over the whole timeline once.
        fun open(l: List<Sheet>, us: Long): List<Sheet> = l.seen(us).flatMap { if (it.s.line == null) listOf(it) else open(it.inside, us) }
        fun show(d: Document, us: Long) = open(d.sheets(), us).map { h -> listOf(h.s.id.substringAfterLast('>'), h.s.startUs, h.s.mediaTime(us), h.recipe(us, { null }, h.s.mediaTime(us)) { null }.nodes.map { it.grade }) }
        for (us in 0 until d.timeline.endUs step 440_000) assertEquals("$us", show(d, us), show(a, us))
        fun sounds(d: Document) = d.heard().map { it.s }.map { listOf(it.id.substringAfterLast('>'), it.startUs, it.endUs, it.inUs, it.volume) }.toSet()
        assertEquals(sounds(d), sounds(a))
        // Cut in two, moved and turned down: both halves show their part of it.
        val cut = a.withTimeline(a.timeline.cut(from + 1_000_000, setOf("c", "c.a")).map { if (it.media == c.media) it.copy(volume = .5f) else it }.let { t -> t.move(t.items.filter { it.media == c.media }.map { it.id }.toSet(), 40_000_000, 0, null) }); check(cut, "cut")
        val at = from + 41_000_000; assertEquals(1_000_000 + d.timeline["s1"]!!.inUs, cut.sheets().flatMap { it.files() }.first { at >= it.sheet.s.startUs && at < it.sheet.s.endUs }.sheet.s.mediaTime(at)); assertTrue(cut.heard().map { it.s }.filter { it.startUs >= 40_000_000 }.let { l -> l.size >= 3 && l.all { it.volume == .5f } })
        // Opened, graded and closed again. The clip on the outside follows, and so does its length.
        val inside = a.copy(open = "in").let { it.withTimeline(it.timeline.change("s1") { s -> s.with(Grade(exposure = .9f)) }) }.settled(); val back = inside.copy(open = d.open).settled()
        assertEquals(.9f, back.sheets().flatMap { it.files() }.first { it.sheet.s.id == "c>s1" }.sheet.s.grade.exposure)
        // Color management belongs to the whole family.
        assertTrue(inside.colored(Management(master = Master.HLG)).timelines.all { it.color.master == Master.HLG }); assertTrue(a.colored(Management()).timelines.all { it.color.master == Master.SDR })
        // Taken apart, everything is back in its place with its grades.
        val apart = back.apart(back.timeline.linked(setOf("c"))).settled(); check(apart, "apart"); assertEquals(1, apart.timelines.size); fun places(d: Document) = d.timeline.items.map { listOf(it.media, it.startUs, it.endUs, it.inUs, it.volume, it.group, it.link != null) }.toSet()
        assertEquals(places(d), places(apart))
        assertEquals(.9f, apart.timeline.items.first { it.media == "m1" && it.nodes.isNotEmpty() && it.startUs == from }.grade.exposure); assertEquals(d.timeline.groups.toSet(), apart.timeline.groups.toSet()); assertEquals(3, apart.timeline.linked(setOf(apart.timeline.items.first { it.media == "m1" }.id)).size + 1)
        // A compound clip that is deleted takes its timeline with it, and the last step back brings both.
        val h = History(a); h.change { it.withTimeline(it.timeline.lift(setOf("c", "c.a"))) }; assertEquals(1, h.now.timelines.size); h.undo(); assertEquals(a, h.now)
        // One inside of another, and no timeline inside of itself.
        val deep = a.compound(setOf("c", "c.a"), "out", "Compound 2", "cc").settled(); check(deep, "deep"); assertEquals(3, deep.timelines.size); assertEquals(show(d, from + 80_000), show(deep, from + 80_000)); assertEquals(sounds(d), sounds(deep))
        assertThrows(Refused::class.java) { deep.copy(open = "in").nested(deep.open, 0) }; assertTrue(deep.holds(deep.open, "in")); assertThrows(Refused::class.java) { deep.timeline.retime(setOf("cc"), true) { Speed(2f) } }
        // Another timeline as a clip stays a timeline of its own.
        val two = d.copy(timelines = d.timelines + Timeline.empty("2", "Two"), open = "2").nested(d.open, 0).settled(); check(two, "nested"); assertEquals(d.timeline.endUs, two.timeline.endUs); assertEquals(d.timeline.width, two.timeline.width); assertFalse(two.timelines[0].nest); assertEquals(2, two.withTimeline(Timeline.empty("2", "Two")).settled().timelines.size)
    }

    @Test fun adjustmentsAndColorsLieOverClips() {
        val t = start.timeline.lay(Segment("a", Made.ADJUST, nodes = serial(Grade(exposure = 1f))), 1_000_000, 3_000_000); val d = start.withTimeline(t.lay(Segment("p", Made.PAINT, nodes = listOf(Node("1")), paint = Paint(Fill.ROUND, 1, 2, 30f)), 2_000_000, 2_000_000)).settled(); check(d, "made")
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString()))); assertEquals(3, d.timeline.video.size); assertEquals(40_000L, d.timeline["p"]!!.lengthUs)
        fun at(us: Long) = d.sheets().seen(us).map { it.s.id }
        assertEquals(listOf("s0"), at(0)); assertEquals(listOf("s0", "a"), at(1_000_000)); assertEquals("a color hides all below", listOf("p"), at(2_000_000)); assertEquals(listOf("s0", "a"), d.visible(1_000_000).map { it.id }); assertEquals(listOf("p"), d.visible(2_000_000).map { it.id })
        val x = d.sheets().first { it.s.id == "a" }.recipe(1_000_000, { null }, 0) { null }; assertTrue(x.done); assertEquals(Log.REC709_SCREEN, x.seen.log)
        // Both ends can go outwards, and the length has no real limit.
        val u = d.timeline.trim(setOf("a"), false, 600_000_000, false) { d[it.media]!!.info!!.durationUs }.trim(setOf("a"), true, -1_000_000, false) { d[it.media]!!.info!!.durationUs }; assertEquals(0L to 603_000_000L, u["a"]!!.startUs to u["a"]!!.endUs)
        assertEquals(1920 to 1080, Timeline.empty("", "").lay(Segment("p", Made.PAINT, nodes = listOf(Node("1")), paint = Paint()), 0, 5_000_000).let { it.width to it.height })
    }

    /** A project that version 0.10 itself wrote. Clips ran at their own speed and filled the frame. */
    @Test fun opensVersion010Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-13.json")!!.readText())); check(d, "0.10"); val s = d.segments.first()
        assertEquals(Master.HDR10 to 2000, d.timeline.color.master to d.timeline.color.peak); assertEquals(setOf(Master.HDR10), s.trims.keys); assertEquals(.7f, s.opacity); assertEquals(Blend.SCREEN, s.blend)
        assertTrue(d.timeline.items.all { it.speed == null && it.pose == Pose() }); assertEquals(s.inUs + 40_000, s.mediaTime(s.startUs + 40_000)); assertNull(s.posed(0)); assertEquals(.7f, s.value(Prop.OPACITY, 0))
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    @Test fun eachKindOfVideoHasItsOwnTrims() {
        val s = start.segments[0]; val trim = Node("1", Grade(exposure = .5f, layers = listOf(Layer(track = 99))))
        val d = start.withTimeline(start.timeline.copy(color = Management(master = Master.HDR10, peak = 4000)).change(s.id) { it.copy(trims = mapOf(Master.HDR10 to listOf(trim))) })
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString()))); assertTrue(99 in d.tracks())
        val t = d.timeline; val m = d[s.media]!!; val x = t.recipe(t[s.id]!!, m, 0) { null }; assertEquals(listOf("1", "trim/1"), x.nodes.map { it.id }); assertEquals(listOf("1"), x.nodes[1].inputs); assertEquals(Master.HDR10 to 4000, x.master to x.peak)
        val n = t.recipe(t[s.id]!!, m, 0, master = Master.SDR) { null }; assertEquals(listOf("1"), n.nodes.map { it.id }); assertEquals(Master.SDR, n.master); assertEquals(1, t.recipe(t[d.segments[1].id]!!, m, 0) { null }.nodes.size)
        // Both halves of a cut keep them.
        assertTrue(t.cut(1_000_000).video.flatMap { it.items }.take(2).all { it.trims.isNotEmpty() })
    }

    @Test fun spotsStayWithTheirMask() {
        val a = Layer(shape = Shape.SUBJECT, subject = 7); val way = List(80) { val t = it * .08; .4f + .1f * kotlin.math.cos(t).toFloat() to .5f + .1f * kotlin.math.sin(t).toFloat() }
        val f = Layer.loop(way, 16 / 9.0, 7, 1)!!; val c = Layer.loop(way, 16 / 9.0, 7, -1)!!; assertEquals(f, Layer.of(f.numbers())); assertEquals(c, Layer.of(c.numbers()))
        // The loop is where the finger went, without the part that it drew twice.
        assertEquals(.4f, f.cx, .004f); assertEquals(.5f, f.cy, .004f); assertEquals(.1f * 16 / 9, f.rx, .006f); assertEquals(.1f, f.ry, .004f)
        for ((x, y) in f.outline()) assertEquals(1.0, kotlin.math.hypot(x.toDouble(), y.toDouble()), .05)
        assertNull("a tap is no loop", Layer.loop(List(9) { .5f + it * .0005f to .5f }, 1.0, 7, 1))
        assertTrue(a.has(f)); assertFalse(f.has(c)); assertFalse(a.copy(subject = 8).has(f))
        // Another subject: the spots go along, unless a second mask shares the first one.
        assertEquals(listOf(8, 8, 8), Node("1", Grade(layers = listOf(a, f, c))).follow(0, 8).grade.layers.map { it.subject }); assertEquals(listOf(8, 7, 7), Node("1", Grade(layers = listOf(a, f, a))).follow(0, 8).grade.layers.map { it.subject })
        // A mask that goes with its spots leaves the keys of the others with them.
        val z = Layer(cx = .1f); val n = Node("1", Grade(layers = listOf(z, a, f, z.copy(cx = .2f)))).pinned(3, z.copy(cx = .9f), 100_000, 0).pinned(2, f.copy(cx = .9f), 100_000, 0)
        val l = n.gradeAt(0).layers; val m = n.changed(n.gradeAt(0).copy(layers = listOf(l[0], l[3])), 0); assertEquals(setOf("mask1"), m.keys.keys); assertEquals(.9f, m.gradeAt(100_000).layers[1].cx, 1e-5f); assertEquals(2, m.grade.layers.size)
    }

    /** A project that version 0.9.1 itself wrote. Subjects had no setting for loose hair. */
    @Test fun opensVersion09Projects() {
        val d = Document.fromJson(JSONObject(javaClass.getResource("/project-format-9.json")!!.readText())); check(d, "0.9.1"); val n = d.segments[0].nodes[0]
        val l = Layer(cx = .3f, track = 0xabcdef, use = 5); val c = Layer(track = 77, colors = listOf(Tapped(.1f, .2f, .3f))).shaped(Shape.POLYGON); val f = Layer(shape = Shape.SUBJECT, subject = 1234567, refine = .5f, more = 0f)
        assertEquals(listOf(l, c, f), n.gradeAt(0).layers); assertEquals(l.copy(cx = .7f), n.gradeAt(100_000).layers[0]); assertEquals(.5f, n.gradeAt(0).layers[2].hair)
        assertEquals(app.frame.motion.Steady(55, app.frame.motion.Calm.LEAN, 2f, .5f, 1.1f, true, true), d.segments[0].steady); assertEquals(Log.HLG, d.media.single().log)
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
    }

    @Test fun tracksSurviveSaving() {
        val s = start.segments[0]; val x = app.frame.motion.Steady(77, app.frame.motion.Calm.LEAN, 2f, .5f, 1.1f, true, false); val big = 0xfffffe
        for (corners in 0..5) for (colors in 0..3) { val l = Layer(track = big, use = 21, hair = .2f, corners = List(corners) { Corner(it.toFloat(), 1f) }, colors = List(colors) { Tapped(.1f, .2f, .3f) }); assertEquals(l, Layer.of(l.numbers())) }
        val l = Layer(track = big, use = 5); val n = Node("1", Grade(layers = listOf(Layer(), l))).pinned(1, l.copy(cx = .9f), 100_000, 0); assertEquals(setOf("mask1"), n.keys.keys)
        val half = n.gradeAt(50_000).layers[1]; assertEquals(.7f, half.cx, 1e-5f); assertEquals(big, half.track); assertEquals(5, half.use); assertEquals(.5f, n.gradeAt(0).layers[1].cx); assertEquals(.9f, n.gradeAt(900_000).layers[1].cx)
        val d = start.withTimeline(start.timeline.change(s.id) { it.copy(nodes = listOf(n), steady = x) }); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString()))); assertEquals(setOf(0, 77, big), d.tracks())
        assertEquals("the track stays wherever the clip's grade is kept", setOf(0, big), d.newVersion(s.id, "x", true, "v").let { it.withTimeline(it.timeline.change(s.id) { q -> q.copy(nodes = emptyList(), steady = null) }) }.tracks())
        // A window goes along with its clip's movement only.
        val m = start[s.media]!!; val w = m.shape.let { (a, b) -> a / b.toDouble() }; val t = d.timeline.change(s.id) { it.copy(nodes = listOf(Node("1", Grade(layers = listOf(Layer(track = 5)))))) }; val q = t[s.id]!!
        fun at(id: String) = t.recipe(q, m, 0, { k -> if (k == 5) app.frame.motion.Motion(id, longArrayOf(0, 40_000), listOf(app.frame.motion.Warp.NONE, app.frame.motion.Warp.of(.1, .2))) else null }, 40_000) { null }.nodes[0].grade.layers[0]
        assertEquals(.7f, at(m.id).cy, 1e-5f); assertEquals(.5 + .1 / w, at(m.id).cx.toDouble(), 1e-5); assertEquals(.5f, at("other").cy)
    }

    @Test fun subjectsSurviveSaving() {
        val id = Subject.newId(); val big = 0xfffffe; assertEquals(big, Layer.of(Layer(subject = big).numbers()).subject)
        val a = Mark(80_000, listOf(Tap(.1f, .2f), Tap(.3f, .4f, false))); val b = Mark(40_000, listOf(Tap(.5f, .5f)), "base-x")
        val m = start.media[0].id; var d = start.withSubject(m, id) { it.with(a) }.withSubject(m, id) { it.with(b) }; assertEquals(listOf(b, a), d[m]!!.subjects.single().marks)
        val l = Layer(shape = Shape.SUBJECT, subject = id, refine = .5f, swell = -.2f, soften = .3f, steady = .4f, more = -.3f, colors = listOf(Tapped(.1f, .2f, .3f)), corners = listOf(Corner(1f, 2f), Corner(1f, 3f), Corner(4f, 5f)))
        val g = Node("1", Grade(layers = listOf(l))).keyed(0).let { it.changed(it.grade.copy(layers = listOf(l.copy(soften = .5f))), 100_000) }; assertEquals(l.copy(soften = .4f), g.gradeAt(50_000).layers[0])
        d = d.withTimeline(d.timeline.change(d.segments[0].id) { it.copy(nodes = listOf(g)) }); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
        assertTrue("a subject without marks is gone", d.withSubject(m, id) { it.without(80_000).without(40_000) }[m]!!.subjects.isEmpty())
    }

    private fun Document.regrade(id: String, g: Grade) = withTimeline(timeline.change(id) { it.with(g) }).synced(id)

    @Test fun versionsAndEverythingNewSurviveSaving() {
        val a = start.segments[0].id
        var d = start.regrade(a, Grade(exposure = .1f)).newVersion(a, "Version 2", false, "v2").regrade(a, Grade(exposure = .2f))
        assertEquals(.1f, d.useVersion(a, "1", false).timeline[a]!!.grade.exposure); assertEquals(.2f, d.useVersion(a, "1", false).useVersion(a, "v2", false).timeline[a]!!.grade.exposure)
        // A shared version is one grade for every piece of the clip that uses it, on any timeline.
        d = d.newVersion(a, "Shared 1", true, "r"); val s = d.timeline[a]!!
        d = d.withTimeline(d.timeline.copy(lanes = d.timeline.lanes.map { l -> if (l.id != "v1") l else l.copy(items = l.items + s.copy(id = "twin", startUs = 90_000_000, versions = emptyList(), version = null, shared = false, link = null)) }))
        d = d.useVersion("twin", "r", true).regrade("twin", Grade(exposure = .9f)); assertEquals(.9f, d.timeline[a]!!.grade.exposure); assertEquals(.2f, d.useVersion(a, "v2", false).timeline[a]!!.grade.exposure)
        assertEquals("the other piece keeps the shared one", .9f, d.useVersion(a, "v2", false).timeline["twin"]!!.grade.exposure)
        val n = Node("3", Grade(layers = listOf(Layer())), listOf("1", "2"), Tool.LAYER, false, "Sky", true, "1", listOf(Borrow("2", Join.CUT)), .5f, Blend.SCREEN, Log.VLOG, Log.LOGC4).keyed(40_000, Ease.SMOOTH)
        d = d.withTimeline(d.timeline.copy(nodes = serial(Grade(tint = .01f)), groups = listOf(Group("g", "Night", serial(Grade()), listOf(n))), color = Management(null, Output(Look.LUT, "x", .5f, true)))).copy(stills = listOf(Still("q", "One", listOf(n), Output(Look.LOG))))
        assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString()))); assertEquals(d, d.settled())
        // Every tool of version 0.7, also with keyframes.
        val m = More(List(3) { Wheel(it * .1f, .2f, -.1f) }, .2f, .6f, Zone.ALL.map { it.copy(wheel = Wheel(.1f, 0f, .2f), fall = 2f) }, List(9) { it * .1f }, true, .3f, -.2f, List(2) { Curve(listOf(0f to .5f, .5f to .7f, 1f to .5f)) },
            List(More.STILL_HUE.size) { it * .001f }, List(More.STILL_LIGHT.size) { it * .001f }, .7f, listOf(Stroke(.1f, .2f, .3f, .4f), Stroke(0f, 0f, 0f, 0f, .5f)), .1f, .2f, .4f, .3f, .5f)
        val k = Node("1", Grade(more = m, layers = listOf(Layer(key = true, kind = KeyKind.COLORS, outer = .1f, rgb = List(6) { it * .1f }, cleanBlack = .1f, cleanWhite = .2f, blur = .3f, grow = -.4f, denoise = .5f, reach = .6f, colors = listOf(Tapped(.1f, .2f, .3f), Tapped(.4f, .5f, .6f, false))).shaped(Shape.CURVE))))
        val e = d.regrade(a, Grade()).let { it.withTimeline(it.timeline.change(a) { s -> s.copy(nodes = listOf(k, k.copy(id = "2", inputs = listOf("1")).keyed(0).changed(k.grade.copy(more = m.copy(boost = 1f, strokes = emptyList())), 80_000))) }) }
        assertEquals(e, Document.fromJson(JSONObject(e.toJson().toString()))); assertEquals(1f, e.timeline[a]!!.nodes[1].gradeAt(80_000).more.boost)
        // A corner added to a mask with keyframes is added to all of them, and the mask still moves.
        val s2 = k.copy(grade = Grade(layers = k.grade.layers)).keyed(0).let { it.changed(it.grade.copy(layers = listOf(it.grade.layers[0].copy(cx = .9f))), 100_000) }.mask(0) { it.split(0) }; assertEquals(listOf(7, 7, 7), listOf(0L, 50_000L, 100_000L).map { s2.gradeAt(it).layers[0].corners.size }); assertEquals(.7f, s2.gradeAt(50_000).layers[0].cx, 1e-5f)
        val gone = d.dropVersion(a, "r", true); assertEquals("a version in use stays", d, gone)
        assertTrue(d.useVersion(a, "v2", false).dropVersion(a, "r", true).let { it.timeline["twin"]!!.grade.exposure == .9f && !it.timeline["twin"]!!.shared && it[s.media]!!.grades.isEmpty() })
    }

    @Test fun recipesPutGroupsAndTheTimelineAroundTheClip() {
        val s = start.segments[0]; val m = start[s.media]!!; val x = Grade(exposure = 1f)
        val t = start.timeline.copy(groups = listOf(Group("g", "G", serial(x), serial(x, x))), nodes = serial(x)).change(s.id) { it.copy(group = "g") }
        val r = t.recipe(t[s.id]!!, m, 0) { null }
        assertEquals(listOf("pre/1", "1", "post/1", "post/2", "all/1"), r.nodes.map { it.id }); assertEquals(listOf("", "pre/1", "1", "post/1", "post/2"), r.nodes.map { it.inputs.single() })
        assertEquals(listOf("1"), start.timeline.recipe(s, m, 0) { null }.nodes.map { it.id })
        // Keys count from the start of the file, so they stay on their picture when the piece is cut and moved.
        val k = start.timeline.change(s.id) { it.copy(nodes = listOf(Node("1").changed(x, 1_000_000, true).changed(Grade(exposure = 2f), 2_000_000, true))) }
        val cut = k.cut(1_520_000, setOf(s.id)); val b = cut.video[0].items[1]; val moved = b.copy(startUs = b.startUs + 10_000_000)
        assertEquals(1.52f, cut.recipe(b, m, 1_520_000) { null }.nodes[0].grade.exposure, 1e-4f); assertEquals(1.72f, cut.recipe(moved, m, 11_720_000) { null }.nodes[0].grade.exposure, 1e-4f)
    }
}

/** The grade of the first node, which is all that most tests need. */
internal val Segment.grade get() = nodes[0].grade
internal fun Segment.with(g: Grade) = copy(nodes = listOf(nodes[0].copy(grade = g)) + nodes.drop(1))
