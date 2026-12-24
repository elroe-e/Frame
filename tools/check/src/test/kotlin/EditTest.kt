import app.frame.*
import app.frame.media.VideoInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Every way to edit the timeline. Times are in seconds at 25 frames per second. */
class EditTest {
    private fun info(sec: Int, sound: Boolean = true, w: Int = 3840, h: Int = 2160) = VideoInfo(w, h, 25.0, sec * 1_000_000L, "H.265", 10, "4:2:2", true, false, 0, sound)
    private val a = Media("a", "u", "A", info(10)); private val b = Media("b", "u", "B", info(4)); private val quiet = Media("q", "u", "Q", info(2, false))
    private val music = Media("m", "u", "M", VideoInfo(0, 0, 25.0, 60_000_000, "mp3", 0, "", false, false, 0, true), soundOnly = true)
    private val tall = Media("t", "u", "T", info(3, w = 2160, h = 3840))
    private val doc = Document(listOf(a, b, quiet, music, tall))
    private fun s(x: Double) = (x * 1e6).toLong()
    private fun Media.part(x: Double, y: Double) = copy(markIn = s(x), markOut = s(y))
    /** A lane written as "a 0-10 from 0". */
    private fun Timeline.says(lane: String) = lanes.first { nameOf(it) == lane }.items.map { "${it.media} ${n(it.startUs)}-${n(it.endUs)}" + if (it.inUs == 0L) "" else " from ${n(it.inUs)}" }
    private fun n(us: Long) = "%.2f".format(us / 1e6).trimEnd('0').trimEnd('.')
    private fun Timeline.id(lane: String, i: Int) = lanes.first { nameOf(it) == lane }.items[i].id
    private fun refused(f: () -> Unit) = assertThrows(Refused::class.java) { f() }.message!!

    /** Runs an edit through the undo history and a saved file, then hands back its result. */
    private fun Timeline.done(f: Timeline.() -> Timeline): Timeline {
        val before = doc.withTimeline(copy(id = "1")); val h = History(before)
        assertTrue(h.change { it.withTimeline(it.timeline.f()) }); val after = h.now
        assertEquals(after, Document.fromJson(JSONObject(after.toJson().toString())))
        assertTrue(h.undo()); assertEquals(before, h.now); assertTrue(h.redo()); assertEquals(after, h.now)
        return after.timeline
    }
    private val base = doc.timeline.append(a).append(b)

    @Test fun append() {
        assertEquals(listOf("a 0-10", "b 10-14"), base.says("V1")); assertEquals(base.says("V1"), base.says("A1")); assertEquals(3840, base.width); assertEquals(Rate(25), base.rate)
        assertEquals(base.items.map { it.link }.toSet().size, 2)
        val t = base.done { append(quiet) }; assertEquals("q 14-16", t.says("V1").last()); assertEquals(2, t.says("A1").size); assertNull(t[t.id("V1", 2)]!!.link)
        val m = t.done { append(music) }; assertEquals(listOf("m 0-60"), m.says("A2"))
    }
    @Test fun insert() {
        val t = base.done { insert(b.part(1.0, 3.0), s(4.0)) }
        assertEquals(listOf("a 0-4", "b 4-6 from 1", "a 6-12 from 4", "b 12-16"), t.says("V1")); assertEquals(t.says("V1"), t.says("A1"))
        assertEquals("both halves keep their own sound", t.linked(setOf(t.id("V1", 2))), setOf(t.id("V1", 2), t.id("A1", 2)))
        val lock = base.append(music).let { x -> x.copy(lanes = x.lanes.map { if (x.nameOf(it) == "A2") it.copy(locked = true) else it }) }.done { insert(quiet, 0) }
        assertEquals("a locked track stays", listOf("m 0-60"), lock.says("A2")); assertEquals("a 2-12", lock.says("A1")[0])
    }
    @Test fun overwrite() {
        val t = base.done { overwrite(b.part(0.0, 2.0), s(9.0)) }
        assertEquals(listOf("a 0-9", "b 9-11", "b 11-14 from 1"), t.says("V1")); assertEquals(t.says("V1"), t.says("A1"))
        val inside = base.done { overwrite(quiet, s(3.0)) }; assertEquals(listOf("a 0-3", "q 3-5", "a 5-10 from 5", "b 10-14"), inside.says("V1")); assertEquals(listOf("a 0-10", "b 10-14"), inside.says("A1"))
        // Without an audio track to go to, only the picture is placed.
        val v = base.aim(base.audio[0].id).done { overwrite(b, 0) }; assertEquals("b 0-4", v.says("V1")[0]); assertEquals("a 0-10", v.says("A1")[0])
        assertTrue(refused { base.copy(lanes = base.lanes.map { it.copy(locked = true) }).overwrite(b, 0) }.contains("V1 is locked"))
    }
    @Test fun replace() {
        val t = base.done { replace(a.part(5.0, 10.0), s(11.0)) }; assertEquals(listOf("a 0-10", "a 10-14 from 5"), t.says("V1")); assertEquals(t.says("V1"), t.says("A1"))
        // Sound that is longer than its picture ends where the new file ends.
        val l = base.copy(lanes = base.lanes.map { x -> if (x.kind == Kind.VIDEO) x.copy(items = listOf(x.items[0].copy(outUs = s(3.0)))) else x.copy(items = listOf(x.items[0])) })
        assertEquals(listOf("b 0-3 from 1"), l.done { replace(b.part(1.0, 4.0), 0) }.says("A1"))
        assertEquals(base.id("V1", 1), t.id("V1", 1)); assertTrue(refused { base.replace(b, s(1.0)) }.contains("too short")); refused { base.replace(b, s(20.0)) }
    }
    @Test fun onTop() {
        val t = base.done { onTop(b, s(2.0)) }; assertEquals(listOf("b 2-6"), t.says("V2")); assertEquals(listOf("b 2-6"), t.says("A2")); assertEquals(base.says("V1"), t.says("V1"))
        val u = t.done { onTop(b, s(5.0)) }; assertEquals(listOf("b 5-9"), u.says("V3")); val w = t.done { onTop(b, s(6.0)) }; assertEquals(listOf("b 2-6", "b 6-10"), w.says("V2"))
        val x = doc.withTimeline(u); fun seen(at: Double, d: Document = x) = d.visible(s(at)).map { it.media to d.timeline.nameOf(d.timeline.laneOf(it.id)!!) }
        assertEquals(listOf("a" to "V1"), seen(1.0)); assertEquals("an opaque clip hides what is below", listOf("b" to "V3"), seen(5.5)); assertEquals(listOf("b" to "V1"), seen(99.0))
        val half = x.withTimeline(u.change(u.id("V3", 0)) { it.copy(opacity = .5f) }); assertEquals(listOf("b" to "V2", "b" to "V3"), seen(5.5, half))
        val up = x.withTimeline(base.onTop(tall, 0)); assertEquals("an upright clip leaves the sides open", 2, up.visible(s(1.0)).size); assertEquals(1, up.withTimeline(up.timeline.map { it.copy(fill = true) }).visible(s(1.0)).size)
        assertEquals(listOf(0.0, 2.0, 5.0, 9.0, 10.0), u.tops().map { it.second / 1e6 })
    }
    @Test fun liftAndRippleDelete() {
        val ids = base.linked(setOf(base.id("V1", 0)))
        assertEquals(listOf("b 10-14"), base.done { lift(ids) }.says("V1")); val t = base.done { rippleDelete(ids) }; assertEquals(listOf("b 0-4"), t.says("V1")); assertEquals(listOf("b 0-4"), t.says("A1"))
        assertEquals("the gap closes", listOf("b 0-4"), base.lift(ids).done { closeGap(video[0].id, s(3.0)) }.says("V1"))
        // Music that plays through the cut stays whole.
        val m = base.append(music).done { rippleDelete(ids) }; assertEquals(listOf("m 0-60"), m.says("A2")); assertEquals(listOf("b 0-4"), m.says("V1"))
        // Only the picture goes: its sound still plays, and nothing slides under it.
        val v = base.done { rippleDelete(setOf(id("V1", 0))) }; assertEquals(listOf("a 0-10", "b 10-14"), v.says("A1"))
        val two = base.cut(s(2.0)).cut(s(4.0)).let { x -> x.done { rippleDelete(linked(setOf(id("V1", 0), id("V1", 2)))) } }; assertEquals(listOf("a 0-2 from 2", "b 2-6"), two.says("V1")); assertEquals(two.says("V1"), two.says("A1"))
    }
    @Test fun cutAndLink() {
        val t = base.done { cut(s(3.0)) }; assertEquals(listOf("a 0-3", "a 3-10 from 3", "b 10-14"), t.says("V1")); assertEquals(2, t.linked(setOf(t.id("V1", 1))).size)
        val one = base.done { cut(s(3.0), setOf(id("V1", 0))) }; assertEquals(3, one.says("V1").size); assertEquals(2, one.says("A1").size)
        val u = t.done { link(linked(setOf(id("V1", 1))), false) }; assertEquals(1, u.linked(setOf(u.id("V1", 1))).size)
        // A J cut: with the link off, the sound of the second part starts a second earlier than its picture.
        val early = u.done { trim(setOf(id("A1", 0)), false, -s(1.0), false) { 10_000_000 } }.done { trim(setOf(id("A1", 1)), true, -s(1.0), false) { 10_000_000 } }
        assertEquals(listOf("a 0-2", "a 2-10 from 2", "b 10-14"), early.says("A1")); assertEquals(t.says("V1"), early.says("V1"))
        val back = early.done { link(setOf(id("V1", 1), id("A1", 1)), true) }; assertEquals(2, back.linked(setOf(back.id("V1", 1))).size)
    }
    @Test fun trims() {
        val ids = base.linked(setOf(base.id("V1", 0))); val long = { x: Segment -> doc[x.media]!!.info!!.durationUs }
        assertEquals(listOf("a 0-8", "b 8-12"), base.done { trim(ids, false, -s(2.0), true, long) }.says("V1")); assertEquals(listOf("a 0-8", "b 10-14"), base.done { trim(ids, false, -s(2.0), false, long) }.says("A1"))
        assertEquals(listOf("a 0-7 from 3", "b 7-11"), base.done { trim(ids, true, s(3.0), true, long) }.says("V1")); val t = base.done { trim(ids, true, s(3.0), false, long) }; assertEquals(listOf("a 3-10 from 3", "b 10-14"), t.says("V1"))
        assertEquals("not past the file", base, base.trim(ids, false, s(5.0), true, long)); assertEquals("not past the file", "a 0-10", t.trim(ids, true, -s(9.0), false, long).says("V1")[0])
        val back = base.trim(ids, false, -s(4.0), false, long); assertEquals("not into the neighbour", "a 0-10", back.trim(ids, false, s(9.0), false, long).says("V1")[0]); assertEquals("a 0-0.04", base.trim(ids, false, -s(99.0), true, long).says("V1")[0])
        // The sound runs a second past the picture: both tracks still close up and make room by the same time.
        val l = base.copy(lanes = base.lanes.map { x -> if (x.kind == Kind.VIDEO) x.copy(items = x.items.map { if (it.media == "a") it.copy(outUs = s(6.0)) else it.copy(startUs = s(6.0)) }) else x.copy(items = x.items.map { if (it.media == "a") it.copy(outUs = s(7.0)) else it.copy(startUs = s(7.0)) }) })
        val g = l.done { trim(ids, false, s(2.0), true, long) }; assertEquals(listOf("a 0-8", "b 8-12"), g.says("V1")); assertEquals(listOf("a 0-9", "b 9-13"), g.says("A1"))
        refused { base.trim(setOf(base.id("V1", 0), base.id("V1", 1)), false, -s(1.0), false, long) }; refused { base.link(setOf(base.id("V1", 0), base.id("V1", 1)), true) }
        assertEquals(listOf("a 0-9", "b 9-13"), back.done { rippleDelete(setOf("none")).closeGap(video[0].id, s(8.0)).trim(ids, false, s(3.0), true, long) }.says("V1"))
    }
    @Test fun movesAndSwaps() {
        val ids = base.linked(setOf(base.id("V1", 1)))
        val t = base.done { move(ids, -s(5.0), 1) }; assertEquals(listOf("a 0-10"), t.says("V1")); assertEquals(listOf("b 5-9"), t.says("V2")); assertEquals("both sounds are kept", listOf("a 0-10"), t.says("A1")); assertEquals(listOf("b 5-9"), t.says("A2"))
        assertEquals(listOf("b 0-4", "a 4-10 from 4"), base.done { move(ids, -s(50.0)) }.says("V1")); assertEquals(listOf("a 0-10", "b 12-16"), base.done { move(ids, s(2.01)) }.says("V1"))
        assertEquals(listOf("b 0-4", "a 4-14"), base.done { swap(id("V1", 1), -1) }.says("V1")); assertEquals(listOf("b 0-4", "a 4-14"), base.done { swap(id("V1", 0), 1) }.says("A1")); assertEquals(base, base.swap(base.id("V1", 1), 1))
        assertEquals(listOf("a 0-10", "a 10-20", "b 20-24"), base.done { duplicate(linked(setOf(id("V1", 0)))) }.says("A1"))
        val down = base.append(music).done { move(setOf(id("A2", 0)), s(1.0), -1) }; assertEquals(listOf("m 1-61"), down.says("A3"))
    }
    @Test fun tracksRatesAndSnapping() {
        val t = base.done { addLane(Kind.VIDEO) }.done { aim(video[1].id) }; assertEquals("V2", t.nameOf(t.video[1])); assertEquals(listOf("b 0-4"), t.overwrite(b, 0).says("V2")); assertEquals(1, t.video.count { it.target })
        assertTrue(t.done { removeLane(video[1].id) }.video.single().target); refused { base.removeLane(base.video[0].id) }
        val r = base.cut(s(3.0)).done { at(Rate(24000, 1001)) }; for (x in r.items) { assertEquals(x.startUs, r.rate.snap(x.startUs)); assertEquals(x.endUs, r.rate.snap(x.endUs)) }; assertEquals(r.video[0].items[0].endUs, r.video[0].items[1].startUs)
        assertEquals(s(10.0), base.near(s(10.1), s(.2), emptySet(), 0)); assertNull(base.near(s(10.3), s(.2), emptySet(), 0)); assertEquals(s(7.0), base.near(s(7.1), s(.2), emptySet(), s(7.0)))
        val solo = base.append(music).let { x -> x.copy(lanes = x.lanes.map { if (x.nameOf(it) == "A2") it.copy(solo = true) else it }) }; assertEquals(listOf("A2"), solo.heard.map { solo.nameOf(it) })
        // Music first, then the clip that decides the frame rate.
        val m = doc.timeline.append(music).append(a.copy(info = a.info!!.copy(fps = 29.97))); assertEquals(Rate(30000, 1001), m.rate); for (x in m.items) assertEquals(x.endUs, m.rate.snap(x.endUs))
    }
    /** Reported from 0.5: the second of two clips, dragged over the first on a track of its own, took the first one's sound away. */
    @Test fun movingAClipKeepsTheOthersSound() {
        val ids = base.linked(setOf(base.id("V1", 1)))
        for (by in listOf(-s(10.0), -s(7.0), -s(1.0))) { val t = base.done { move(ids, by, 1, Kind.VIDEO) }; assertEquals(listOf("a 0-10"), t.says("A1")); assertEquals(t.says("V2"), t.says("A2")); assertEquals(2, t.linked(setOf(t.id("V2", 0))).size) }
        // Straight up nothing is in the way, so no track is made for the sound.
        assertEquals(listOf("a 0-10", "b 10-14"), base.done { move(ids, 0, 1, Kind.VIDEO) }.says("A1"))
        // A track that is free there is used, and a locked one is not.
        val more = base.addLane(Kind.AUDIO).addLane(Kind.AUDIO).let { x -> x.copy(lanes = x.lanes.map { if (x.nameOf(it) == "A2") it.copy(locked = true) else it }) }
        more.done { move(ids, -s(9.0), 1, Kind.VIDEO) }.let { assertEquals(listOf("b 1-5"), it.says("A3")); assertEquals(3, it.audio.size) }
        // Dropped on the clip itself, it replaces picture and sound alike. Music there is not part of that clip and stays.
        base.done { move(ids, -s(9.0), 0, Kind.VIDEO) }.let { assertEquals(it.says("V1"), it.says("A1")); assertEquals(1, it.audio.size) }
        val m = doc.timeline.append(quiet).let { x -> x.copy(lanes = x.lanes.map { if (it.kind == Kind.AUDIO) it.copy(items = listOf(Segment("mu", "m", 0, s(5.0)))) else it }) }.append(b)
        m.done { move(linked(setOf(id("V1", 1))), -s(4.0), 0, Kind.VIDEO) }.let { assertEquals(listOf("m 0-5"), it.says("A1")); assertEquals(listOf("b 1-5"), it.says("A2")) }
        // Held by its sound, a clip's sound changes tracks and the picture stays on its own.
        base.done { move(ids, 0, -1, Kind.AUDIO) }.let { assertEquals(listOf("b 10-14"), it.says("A2")); assertEquals(base.says("V1"), it.says("V1")) }
        base.done { move(ids, -s(5.0), -1, Kind.AUDIO) }.let { assertEquals(listOf("a 0-10"), it.says("V1")); assertEquals(listOf("b 5-9"), it.says("V2")); assertEquals(listOf("a 0-10"), it.says("A1")) }
    }
    @Test fun duplicatingKeepsAnEarlySound() {
        // The sound of b starts a second before its picture.
        val j = base.copy(lanes = base.lanes.map { l -> if (l.kind == Kind.VIDEO) l else l.copy(items = l.items.map { if (it.media == "a") it.copy(outUs = s(9.0)) else it.copy(startUs = s(9.0)) }) })
        val t = j.done { duplicate(linked(setOf(id("V1", 0)))) }; assertEquals(listOf("a 0-10", "a 10-20", "b 20-24"), t.says("V1")); assertEquals(listOf("a 0-9", "a 10-19", "b 19-23"), t.says("A1"))
    }
}
