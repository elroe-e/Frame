import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.frame.adjusts
import app.frame.linked
import app.frame.loose
import app.frame.sheets
import app.frame.covers
import app.frame.Prop
import org.robolectric.shadows.ShadowAlertDialog
import app.frame.gl.Meter
import app.frame.gl.Meters
import app.frame.Document
import app.frame.Media
import app.frame.Segment
import app.frame.Project
import app.frame.color.*
import app.frame.media.*
import app.frame.Bin
import app.frame.Filter
import app.frame.Take
import app.frame.ui.*
import app.frame.Marker
import app.frame.onTop
import app.frame.media.Prepare
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.io.File
import kotlin.math.*

/** Opens the real screens in Android's own view system, off a phone. The GL picture itself is black here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h891dp-port-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ScreenTest {
    private val OPENERS = listOf("Bins", "Search", "Add", "More for this clip", "Options", "More color tools", "View", "More…", "Whose nodes these are", "Add media", "Rate", "Place on the timeline", "More for the composite", "More")

    private fun shot(a: MainActivity, name: String) {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File("/tmp/shots").mkdirs()
        File("/tmp/shots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun shadowOf(l: android.os.Looper) = Shadows.shadowOf(l)
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun tab(a: MainActivity, s: String) = press(a, s)
    private fun drag(v: View, x0: Float, y0: Float, x1: Float, y1: Float) {
        for ((i, act) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).withIndex()) {
            val k = min(i, 2) / 2f
            v.dispatchTouchEvent(MotionEvent.obtain(0L, i * 16L, act, x0 + (x1 - x0) * k, y0 + (y1 - y0) * k, 0))
        }
    }
    private fun pinch(v: View, from: Float, to: Float) {
        val x = v.width / 2f; val y = v.height / 2f; var t = 0L
        fun send(act: Int, n: Int, d: Float) { val p = Array(n) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val c = Array(n) { MotionEvent.PointerCoords().apply { this.x = x + (if (it == 0) -d else d); this.y = y; pressure = 1f; size = 1f } }
            t += 16; v.dispatchTouchEvent(MotionEvent.obtain(0L, t, act, n, p, c, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)) }
        send(MotionEvent.ACTION_DOWN, 1, from); send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, from)
        for (i in 1..20) send(MotionEvent.ACTION_MOVE, 2, from + (to - from) * i / 20)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, to); send(MotionEvent.ACTION_UP, 1, to)
    }
    private fun info(w: Int, h: Int, fps: Double, sec: Double, codec: String, chroma: String, full: Boolean, rot: Int = 0) =
        VideoInfo(w, h, fps, (sec * 1e6).toLong(), codec, 10, chroma, full, !full, rot, true)
    private fun seed(p: Project) = p.change { Document(listOf(
        Media("a", "content://x/1", "C1070.MP4", info(3840, 2160, 25.0, 3.0, "H.265", "4:2:2", true), proxy = true, ready = true),
        Media("b", "content://x/2", "20261224_1201.mp4", info(3840, 2160, 30.0, 6.0, "H.265", "4:2:0", false), ready = true, log = Log.SAMSUNG))).withSegments(
        listOf(Segment("s1", "a"), Segment("s2", "b"))) }
    /** What the person would find: something in sight, or behind one of the buttons and headings that open more. Everything that Frame can do has to be found this way. */
    private fun reach(a: MainActivity, s: String): View? {
        // What slid up lies over the rest.
        fun seen() = (a.tray.takeIf { it.open }?.let(::all) ?: all(a.window.decorView)).firstOrNull { it.isShown && (it.contentDescription?.toString() == s || (it as? TextView)?.text?.toString() == s) }
        seen()?.let { return it }
        for (o in OPENERS) {
            val v = all(a.window.decorView).lastOrNull { it.isShown && it.isEnabled && (it.contentDescription?.toString() == o || (it as? TextView)?.text?.toString() == o) } ?: continue
            generateSequence(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle()
            seen()?.let { return it }
            all(a.window.decorView).lastOrNull { it.isShown && it.contentDescription == "Close" }?.performClick(); idle()
        }
        // Headings that are closed.
        for (n in all(a.window.decorView).filter { it.isShown && it.stateDescription == "closed" }.map { it.contentDescription }) {
            fun head() = all(a.window.decorView).firstOrNull { it.isShown && it.contentDescription == n && it.stateDescription != null }
            head()?.performClick(); idle(); seen()?.let { return it }; head()?.performClick(); idle()
        }
        return null
    }
    /** Opens a heading. */
    private fun unfold(a: MainActivity, n: String) { all(a.window.decorView).first { it.isShown && it.contentDescription == n && it.stateDescription != null }.let { if (it.stateDescription == "closed") it.performClick() }; idle() }
    private fun find(a: MainActivity, d: String) = reach(a, d) ?: throw NoSuchElementException("$d is nowhere among ${all(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text }}")
    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()
    private fun fakeScopes(a: MainActivity) {
        val b = java.nio.ByteBuffer.allocateDirect(Meters.W * Meters.H * 4).order(java.nio.ByteOrder.nativeOrder())
        for (v in all(a.window.decorView).filterIsInstance<ScopeView>()) { b.clear()
            if (v.meter == Meter.HISTOGRAM) for (k in 0..2) for (x in 0 until Meters.W) b.asIntBuffer().put(k * Meters.W + x, (900 * exp(-((x - 200 - k * 40) / 60.0).pow(2))).toInt())
            else for (y in 0 until Meters.H) for (x in 0 until Meters.W) { val on = if (v.meter.round) hypot(x - (if (v.meter == Meter.CIE) 128 + .3127 / .9 * 256 else 256.0), y - (if (v.meter == Meter.CIE) 256 - .329 / .9 * 256 else 128.0)) < 12 else abs(y - 150 + 40 * sin(x / 25.0)) < 9
                b.putInt((y * Meters.W + x) * 4, if (on) 0xff000000.toInt() or (if (v.meter != Meter.PARADE) 0x90b0c0 else listOf(0x3030e0, 0x30e030, 0xe05030)[(x * 3 / Meters.W).coerceAtMost(2)]) else 0xff000000.toInt()) }
            v.update(v.meter, a.line.color.master, b) }
    }

    private fun thumbs(p: Project) { for ((id, c) in listOf("a" to 0xff8a6a4a.toInt(), "b" to 0xff4a6a8a.toInt())) { val b = Bitmap.createBitmap(200, 112, Bitmap.Config.ARGB_8888); b.eraseColor(c); p.thumbFile(id).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) } } }

    @Test fun readsHowClipsWereRecorded() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); p.change { d -> d.copy(media = d.media.map { if (it.id == "a") it.copy(uri = "file:///tmp/clips/tags-pq.mp4") else it }) }; idle()
            assertEquals(Look.LOG, a.recorded(p.media[0]).look); assertEquals(Look.SCREEN, a.recorded(p.media[0].copy(log = Log.REC709)).look)
            press(a, "Look"); idle(); press(a, "S-Log3 / S-Gamut3.Cine  ▾"); idle()
            org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(android.content.DialogInterface.BUTTON_NEUTRAL).performClick()
            for (i in 0 until 100) { if (p.media[0].log != Log.SLOG3_CINE) break; Thread.sleep(50); idle() }
            assertEquals(Log.PQ, p.media[0].log); assertEquals("others stay", Log.SAMSUNG, p.media[1].log); shot(a, "recorded")
            find(a, "Undo").performClick(); idle(); assertEquals(Log.SLOG3_CINE, p.media[0].log)
        }
    }

    /** Trims, speed and motion on the Edit page. */
    @Test fun editPageTools() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); val d = a.resources.displayMetrics.density; val s = 60 * d
            val was = p.document
            val slider = { n: String -> all(a.window.decorView).filterIsInstance<Slider>().first { it.isShown && it.contentDescription.startsWith(n) } }
            find(a, "Edit page").performClick(); idle()
            val f = all(a.window.decorView).filterIsInstance<TimelineView>().first { it.isShown }; val mid = (38 * d + f.width) / 2; val v1 = 40 * d
            fun tap(x: Float, y: Float) { f.dispatchTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, x, y, 0)); f.dispatchTouchEvent(MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, x, y, 0)); idle() }
            tap(mid + s / 2, v1); assertEquals(2, f.chosen.size); shot(a, "clip")
            // Half the speed: twice as long, sound included, and the next clip moves along.
            tab(a, "Speed"); idle(); shot(a, "speed0"); tab(a, "50%"); idle(); assertEquals(6_000_000L, p.segments[0].endUs); assertEquals(6_000_000L, p.segments[1].startUs); assertEquals(6_000_000L, p.document.timeline.audio[0].items[0].endUs)
            // A second part from 3 s on, twice as fast, and a freeze there.
            drag(f, mid, 10 * d, mid - 3 * s, 10 * d); idle(); tab(a, "Change speed from here"); idle(); tab(a, "200%"); idle(); shot(a, "speed-ramp")
            val v = p.segments[0].speed!!; assertEquals(2, v.turns.size); assertEquals(2f, v.turns[1].speed); assertTrue(p.segments[0].lengthUs in 3_500_000L..4_500_000L); assertEquals(p.segments[0].endUs, p.segments[1].startUs)
            tab(a, "Freeze this frame"); idle(); assertTrue(p.segments[0].speed!!.holds.any { it.lengthUs == 2_000_000L }); assertTrue(slider("Stands still for").isShown); shot(a, "speed-freeze")
            tab(a, "End the freeze"); idle(); assertTrue(p.segments[0].speed!!.holds.isEmpty())
            tab(a, "Backwards"); idle(); assertTrue(p.segments[0].speed!!.back > 0); shot(a, "speed-back"); tab(a, "Back to normal speed"); idle(); assertNull(p.segments[0].speed); assertEquals(was.segments.map { it.endUs }, p.segments.map { it.endUs })
            // Motion: a zoom with two keyframes, a picture in the corner, and fingers on the picture.
            tab(a, "Motion"); idle(); shot(a, "motion"); find(a, "Keyframe for Zoom").performClick(); idle(); drag(f, mid, 10 * d, mid + s, 10 * d); idle()
            slider("Zoom").let { drag(it, 400f, 90f, 520f, 92f) }; idle(); val z = p.segments[0].pose.keys[Prop.ZOOM]!!; assertEquals(2, z.keys.size); assertTrue(z.keys[0].value[0] > 1.05f); assertEquals(1f, z.keys[1].value[0], 1e-4f)
            tab(a, "Curve"); idle(); shot(a, "motion-curve"); val k = all(a.window.decorView).filterIsInstance<KeysView>().first { it.isShown }; assertNotNull(k.picked)
            find(a, "Delete the keyframe").performClick(); idle(); assertEquals(1, p.segments[0].pose.keys[Prop.ZOOM]!!.keys.size); find(a, "Undo").performClick(); idle(); assertEquals(z, p.segments[0].pose.keys[Prop.ZOOM])
            val view = all(a.window.decorView).filterIsInstance<Viewer>().first(); drag(view, view.width / 2f, view.height / 2f, view.width / 2f + 200, view.height / 2f + 60); idle()
            assertTrue("fingers move the picture", p.segments[0].pose.values[Prop.X]!! > .1f); assertTrue(p.segments[0].pose.values[Prop.Y]!! > .02f); shot(a, "motion-moved")
            find(a, "Undo").performClick(); idle(); assertNull("in one step", p.segments[0].pose.values[Prop.X])
            tab(a, "Reset motion"); idle(); assertTrue(p.segments[0].pose.plain)
            // Slip and roll by dragging.
            press(a, "Slip"); idle(); shot(a, "slip")
            find(a, "Undo") // still there
        }
    }

    /** Compound clips, adjustments, colors, and trimming while it plays. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun madeClips() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); find(a, "Edit page").performClick(); idle()
            fun <T> get(n: String): T { @Suppress("UNCHECKED_CAST") return MainActivity::class.java.getDeclaredField(n).apply { isAccessible = true }.get(a) as T }
            fun call(n: String, v: Any?, k: Class<*>) { MainActivity::class.java.getDeclaredMethod(n, k).apply { isAccessible = true }.invoke(a, v); idle() }
            fun pick(ids: Set<String>) { MainActivity::class.java.getDeclaredField("chosen").apply { isAccessible = true }.set(a, ids); MainActivity::class.java.declaredMethods.first { it.name.startsWith("show") && it.parameterCount == 0 && it.name.removePrefix("show").let { n -> n.isEmpty() || n.startsWith("$") } }.apply { isAccessible = true }.invoke(a); idle() }
            fun ok() { org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick(); idle() }
            val start = p.document; val first = p.segments[0]; val all = start.timeline.items.map { it.id }.toSet()
            // A color above everything, set up with buttons and the dialog.
            press(a, "Plain color"); idle(); assertEquals(2, p.document.timeline.video.size); fun paint() = p.document.timeline.video[1].items.single().paint!!
            press(a, "Gradient"); idle(); assertEquals(app.frame.Fill.LINEAR, paint().fill); press(a, "↓"); idle(); assertEquals(90f, paint().angle); shot(a, "made-color")
            all(a.window.decorView).first { it is TextView && it.isShown && it.text.startsWith("From") }.performClick(); idle()
            val d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog(); val code = all(d.window!!.decorView).filterIsInstance<android.widget.EditText>().single(); code.setText("#3366cc"); idle(); d.window!!.decorView.let { w -> Bitmap.createBitmap(w.width, w.height, Bitmap.Config.ARGB_8888).let { b -> w.draw(Canvas(b)); File("/tmp/shots/made-dialog.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
            ok(); assertEquals(0x3366CC, paint().a); find(a, "Undo").performClick(); idle(); assertEquals("one step for the dialog", app.frame.Paint().a, paint().a)
            repeat(3) { find(a, "Undo").performClick(); idle() }; assertEquals(start, p.document)
            // An adjustment over a chosen clip is as long as that.
            pick(p.document.timeline.linked(setOf(first.id))); press(a, "Adjustment"); idle(); val j = p.document.timeline.video[1].items.single(); assertEquals(first.startUs to first.endUs, j.startUs to j.endUs); shot(a, "made-adjustment")
            find(a, "Color page").performClick(); idle(); press(a, "Look"); idle(); assertFalse(has(a, "Recorded as")); shot(a, "made-look"); press(a, "Masks"); idle(); press(a, "+ Mask"); idle(); assertFalse(has(a, "Follow motion")); assertFalse(has(a, "Subject")); press(a, "Stabilize"); idle(); assertTrue(has(a, "Only clips from files"))
            assertEquals("the mask went to the adjustment", 1, p.document.timeline[j.id]!!.nodes[0].grade.layers.size); find(a, "Edit page").performClick(); idle()
            // All of it becomes one clip, is opened, changed and closed again.
            val flat = p.document; pick(flat.timeline.items.map { it.id }.toSet()); press(a, "Make compound"); idle(); ok()
            val t = p.document.timeline; val whole = t.video.flatMap { it.items }.single(); assertEquals(2, t.items.size); assertEquals(flat.timeline.endUs, whole.endUs); assertFalse(has(a, "Speed")); shot(a, "made-compound")
            press(a, "Open"); idle(); assertTrue(p.document.timeline.nest); assertEquals(flat.timeline.items.map { it.id }.toSet(), p.document.timeline.items.map { it.id }.toSet()); shot(a, "made-inside")
            pick(setOf(j.id)); press(a, "Turn off"); idle(); press(a, "Back"); idle(); assertEquals(start.open, p.document.open)
            assertFalse(p.document.sheets().single().inside.any { it.s.adjusts }); press(a, "Take apart"); idle(); assertEquals(1, p.document.timelines.size); assertEquals(flat.timeline.items.size, p.document.timeline.items.size); assertEquals(1, p.document.timeline.items.single { it.adjusts }.nodes[0].grade.layers.size)
            // Trimming while it plays. There is no player here, so the clip is moved on by hand.
            p.change { start }; idle(); val old = p.segments[0]; pick(p.document.timeline.linked(setOf(old.id))); press(a, "Start here"); idle(); org.robolectric.shadows.ShadowToast.reset()
            call("seekTo${MainActivity::class.java.declaredMethods.first { it.name.startsWith("seekTo") }.name.removePrefix("seekTo")}", old.endUs - 400_000, Long::class.java)
            press(a, "End here"); idle(); val now = p.segments[0]; assertEquals(old.endUs - 400_000, now.endUs); press(a, "Trim while playing"); idle(); assertTrue(has(a, "Ends at") || has(a, "End ⇄")); shot(a, "made-trim")
            val jog = get<Any>("jog"); fun put(n: String, v: Any?) = jog.javaClass.getDeclaredField(n).apply { isAccessible = true }.set(jog, v)
            val run = p.document.timeline.loose(p.document.timeline.linked(setOf(old.id)), 2, { p.document[it.media]!!.info!!.durationUs }, 25.0); put("run", run); put("times", 2); MainActivity::class.java.getDeclaredField("line").apply { isAccessible = true }.set(a, run)
            call("moveTo", run[old.id]!!.timeOf(now.outUs + 160_000), Long::class.java); assertEquals("nothing is kept yet", now, p.segments[0]); press(a, "■ K"); idle(); press(a, "+1"); idle(); press(a, "Set"); idle()
            assertEquals(now.endUs + 200_000 + 40_000, p.segments[0].endUs); assertEquals(p.segments[0].endUs, p.document.timeline.audio[0].items[0].endUs); find(a, "Undo").performClick(); idle(); assertEquals("one step to undo", now, p.segments[0])
            pick(setOf(now.id)); press(a, "Trim while playing"); idle(); press(a, "−1"); idle(); press(a, "Cancel"); idle(); assertEquals(now, p.segments[0]); assertNotNull(reach(a, "Snap")); assertTrue(all.isNotEmpty())
        }
    }

    /** Titles, subtitles and transitions, by their buttons. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun titlesAndTransitions() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); find(a, "Edit page").performClick(); idle()
            fun pick(ids: Set<String>) { MainActivity::class.java.getDeclaredField("chosen").apply { isAccessible = true }.set(a, ids); MainActivity::class.java.declaredMethods.first { it.name.startsWith("show") && it.parameterCount == 0 && it.name.removePrefix("show").let { n -> n.isEmpty() || n.startsWith("$") } }.apply { isAccessible = true }.invoke(a); idle() }
            fun top() = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            fun ok() { top().getButton(-1).performClick(); idle() }
            fun dialog(n: String) = top().window!!.decorView.let { w -> Bitmap.createBitmap(w.width, w.height, Bitmap.Config.ARGB_8888).let { b -> w.draw(Canvas(b)); File("/tmp/shots/$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
            fun inside(n: String) = all(top().window!!.decorView).first { it.contentDescription == n }
            fun row() = p.document.timeline.video.flatMap { it.items }.filter { it.title != null }
            // A title from a template, with other words, letters of another color and a place that a finger chose.
            val start = p.document; press(a, "Title"); idle(); dialog("title-templates"); inside("Template Title and line").performClick(); idle(); val s = row().single(); assertEquals(5_000_000L, s.lengthUs)
            val field = inside("The words") as android.widget.EditText; assertEquals("Title", field.text.toString()); assertTrue("its spelling is checked", field.isSuggestionsEnabled); field.setText("Addis at night"); field.setSelection(0, 5); inside("Italic").performClick(); idle(); dialog("title-words"); ok()
            fun words(i: Int = 0) = row().single().title!!.texts[i]
            assertEquals("Addis at night", words().words); assertEquals(listOf(true), words().spans.map { it.italic }); assertEquals(5, words().spans[0].to); shot(a, "title-panel")
            press(a, "Heavy"); idle(); assertEquals(900, words().style.weight); press(a, "Blend into another"); idle(); assertNotNull(words().style.second); press(a, "Each line"); idle(); assertEquals(app.frame.Backing.LINES, words().style.backing); press(a, "Typewriter"); idle(); assertEquals(app.frame.Act.TYPE, row().single().title!!.come!!.act)
            val v = all(a.window.decorView).filterIsInstance<Viewer>().single(); val y = words().y; drag(v, v.width / 2f, v.height / 2f, v.width / 2f, v.height / 2f + 60); idle(); assertTrue(words().y > y); find(a, "Undo").performClick(); idle(); assertEquals("a drag is one step", y, words().y)
            press(a, "A line below it"); idle(); press(a, "Delete this text"); idle(); assertEquals(1, row().single().title!!.texts.size); shot(a, "title-panel2")
            press(a, "Keep as my template…"); idle(); ok(); assertEquals("Addis at night", p.titles.single().first); p.flush(); assertTrue("Addis" in File(Project::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(p) as File, "titles.json").readText()); p.dropTitle("Addis at night")
            // Cancel leaves everything as it was.
            find(a, "Edit the words").performClick(); idle(); (inside("The words") as android.widget.EditText).setText("No"); idle(); val was = p.document; top().getButton(-2).performClick(); idle(); assertEquals(was, p.document)
            // Subtitles by hand, whose looks belong to the track.
            pick(emptySet()); press(a, "Subtitle"); idle(); (inside("The words") as android.widget.EditText).setText("Hello <i>there</i>"); ok(); val caps = p.document.timeline.video.last(); assertNotNull(caps.caps); assertEquals("Hello <i>there</i>", caps.items.single().title!!.texts[0].words)
            press(a, "Bold"); idle(); assertEquals(700, p.document.timeline.video.last().caps!!.style.weight); assertFalse(has(a, "Speed")); assertFalse(has(a, "How it comes")); shot(a, "title-subtitle")
            press(a, "Subtitle files…"); idle(); dialog("title-files"); top().dismiss()
            // A transition at the cut between the clips, from the button, then its settings.
            p.change { start }; idle(); pick(emptySet()); val (one, two) = p.segments; press(a, "Transition"); idle(); assertEquals(app.frame.Way.DISSOLVE, p.segments[1].intro!!.way); assertNotNull("the sound goes along", p.document.timeline.audio.flatMap { it.items }.first { it.startUs == two.startUs }.intro); shot(a, "pass-dissolve")
            press(a, "Wipe"); idle(); press(a, "↓"); idle(); assertEquals(90f, p.segments[1].intro!!.angle); press(a, "At the end"); idle(); press(a, "Through a color"); idle(); assertEquals(app.frame.Way.DIP, p.segments[1].outro!!.way); shot(a, "pass-end")
            press(a, "None"); idle(); assertNull(p.segments[1].outro); pick(p.document.timeline.linked(setOf(one.id))); press(a, "At the end"); idle(); assertTrue(has(a, "one after")); press(a, "None"); idle(); assertNull(p.segments[1].intro)
        }
    }

    /** The mixer: faders, mute and solo, submixes, effects of tracks and clips. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun setsUpFiles() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); find(a, "Deliver page").performClick(); idle(); shot(a, "deliver")
            fun orders() = p.orders.tasks
            fun words() = all(a.window.decorView).filterIsInstance<android.widget.TextView>().filter { it.isShown }.joinToString("\n") { it.text }
            fun top() = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            press(a, "TikTok"); idle(); assertTrue(words(), "1080×1920" in words()); shot(a, "deliver-tall")
            press(a, "Add to the queue"); idle(); orders().single().order.let { assertEquals(app.frame.media.Format.H264, it.format); assertEquals(9 to 16, it.shape); assertEquals(20, it.mbps) }; assertTrue(orders()[0].name, orders()[0].name.endsWith("for TikTok"))
            press(a, "ProRes"); idle(); press(a, "HLG"); idle(); press(a, "All of it, with bars"); idle(); press(a, "A file for each clip"); idle(); press(a, "Time"); idle(); press(a, "Clip name"); idle(); press(a, "At the top"); idle()
            press(a, "Text…"); idle(); all(top().window!!.decorView).filterIsInstance<android.widget.EditText>().first().setText("Draft"); top().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); idle()
            find(a, "Edit page").performClick(); idle(); a.seekTo(1_000_000); idle(); find(a, "Deliver page").performClick(); idle(); press(a, "Start here"); idle(); shot(a, "deliver-prores")
            press(a, "Add to the queue"); idle(); orders()[1].order.let { assertEquals(listOf(true, true, true, true, false), listOf(it.each, it.time, it.clip, it.top, it.fill)); assertEquals("Draft", it.note); assertEquals(1_000_000L, it.fromUs); assertEquals(Master.HLG, it.kind) }
            press(a, "Keep these settings…"); idle(); all(top().window!!.decorView).filterIsInstance<android.widget.EditText>().first().setText("Dailies"); top().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); idle(); assertTrue("Forget \"Dailies\"" in words()); assertEquals(0L, p.orders.own.single().second.fromUs)
            // Two wait. Both are started, and one is stopped again.
            press(a, "Start all 2"); idle(); assertEquals(orders(), Jobs.all().filterIsInstance<app.frame.media.Export>().filter { !it.cancelled }.map { it.task }); shot(a, "deliver-queue")
            press(a, "Stop"); idle(); assertEquals(1, orders().count { it.state == app.frame.media.Task.State.STOPPED }); press(a, "Take off the list"); idle(); assertEquals(1, orders().size)
            // Finished and failed ones say so.
            Jobs.cancel { true }; idle(); orders()[0].let { it.state = app.frame.media.Task.State.DONE; it.files = listOf("content://media/1", "content://media/2"); it.says = "Saved to Movies/Frame in 0:12\nLoudness: -14.0 LUFS" }; p.orders.changed(); a.refreshJobs(); idle(); shot(a, "deliver-done")
            press(a, "Share"); idle(); val i = org.robolectric.Shadows.shadowOf(a).nextStartedActivity; assertEquals(android.content.Intent.ACTION_CHOOSER, i.action); assertEquals(android.content.Intent.ACTION_SEND_MULTIPLE, i.getParcelableExtra(android.content.Intent.EXTRA_INTENT, android.content.Intent::class.java)!!.action)
            press(a, "WAV sound"); idle(); assertFalse("Frame rate" in words()); shot(a, "deliver-sound"); press(a, "Take off the list"); idle(); assertTrue(orders().isEmpty()); p.orders.forget("Dailies")
        }
    }
    /** Effects on a clip and as a node, one's own effects, corners and layouts. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun effectsAndLayouts() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); find(a, "Edit page").performClick(); idle()
            fun s() = p.document.timeline["s1"]!!
            fun top() = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            fun choose(n: String) { all(top().window!!.decorView).first { it.contentDescription == "Effect $n" }.performClick(); idle() }
            fun slider(n: String) = all(a.window.decorView).filterIsInstance<Slider>().first { it.isShown && it.contentDescription.startsWith(n) }
            a.chosen = setOf("s1", "s1.a"); a.show(); idle()
            press(a, "Effects"); idle(); press(a, "+ Effect"); idle(); top().window!!.decorView.let { v -> val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b)); File("/tmp/shots/effects-list.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            choose("Vignette"); assertEquals("Vignette", s().effects.single().use!!.type); shot(a, "effects-one")
            // A keyframe, a change somewhere else, and back.
            a.seekTo(0); idle(); find(a, "Keyframe for this effect").performClick(); idle(); a.seekTo(1_000_000); idle(); slider("Strength of").let { drag(it, it.width * .5f, 20f, it.width * .8f, 20f) }; slider("Strength -").let { drag(it, it.width * .5f, 20f, it.width * .8f, 20f) }; idle()
            assertEquals(2, s().effects[0].times.size); assertTrue(s().effects[0].strength < 1.01f); assertEquals(-1.2f, s().effects[0].useAt(0).v["amount"]!![0], .01f); assertTrue(s().effects[0].useAt(1_000_000).v["amount"]!![0] > -1f); find(a, "Keyframe of the effect before").performClick(); idle(); assertEquals(0L, a.posUs)
            // More of them, their order, off and gone.
            press(a, "+ Effect"); idle(); choose("Mosaic"); press(a, "Hexagons"); idle(); assertEquals(1f, s().effects[1].use!!.v["shape"]!![0], 0f); find(a, "Move up Mosaic").performClick(); idle(); assertEquals(listOf("Mosaic", "Vignette"), s().effects.map { it.use!!.type }); assertEquals(listOf("1", "2"), s().effects.map { it.id })
            find(a, "Turn off Mosaic").performClick(); idle(); assertFalse(s().effects[0].on); shot(a, "effects-two"); press(a, "Copy"); idle(); find(a, "Delete Mosaic").performClick(); idle(); assertEquals(1, s().effects.size); press(a, "Paste"); idle(); assertEquals(3, s().effects.size); find(a, "Undo").performClick(); idle(); assertEquals(1, s().effects.size)
            // Motion: corners and a border.
            press(a, "Motion"); idle(); slider("Round corners").let { drag(it, it.width * .1f, 20f, it.width * .6f, 20f) }; idle(); assertTrue(s().decor!!.round > .2f); all(a.window.decorView).first { it is TextView && it.text == "Several clips at once…" }.performClick(); idle(); assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().startsWith("Put two clips"))
            p.change { d -> d.withTimeline(d.timeline.copy(lanes = listOf(d.timeline.lanes[0].copy(items = listOf(s())), app.frame.Lane("v2", items = listOf(d.timeline["s2"]!!.copy(startUs = 0)))) + d.timeline.audio.map { it.copy(items = emptyList()) })) }; idle(); a.seekTo(0); a.chosen = setOf("s1"); a.show(); idle()
            press(a, "Several clips at once…"); idle(); pickItem(0); assertEquals(-.25f, s().pose.values[app.frame.Prop.X]!!, .01f); assertEquals(.25f, p.document.timeline["s2"]!!.pose.values[app.frame.Prop.X]!!, .01f); shot(a, "layout")
            // On the Color page it is a node, with masks.
            find(a, "Color page").performClick(); idle(); press(a, "Nodes"); idle(); plus(a, "Effect"); choose("Twirl"); assertEquals("Twirl", s().nodes.last().use!!.type); shot(a, "effect-node")
            slider("Turns").let { drag(it, it.width * .5f, 20f, it.width * .7f, 20f) }; idle(); assertTrue(s().nodes.last().use!!.v["amount"]!![0] > .5f)
            press(a, "Middle: tap it in the picture"); idle(); val v = all(a.window.decorView).filterIsInstance<ShapeView>().single(); assertTrue(v.picking); drag(v, v.width * .4f, v.height / 2f, v.width * .4f, v.height / 2f); idle(); assertEquals("in the clip, which lies further left now", .65f, s().nodes.last().use!!.v["middle"]!![0], .05f); assertFalse(v.picking)
            press(a, "Masks"); idle(); press(a, "+ Mask"); idle(); assertEquals(1, s().nodes.last().grade.layers.size); assertTrue(s().nodes.last().masked)
            // One's own.
            val dir = File(a.filesDir, "effects"); val t = app.frame.color.Effects.add(dir, "effect \"Test\" Own\npicture { return image(uv).bgr; }"); assertEquals("own:Test", t.id); app.frame.color.Effects.remove(dir, t.id)
            app.frame.ui.OwnEffects(a).add("effect \"Test\"\npicture {"); idle(); assertTrue(all(top().window!!.decorView).filterIsInstance<TextView>().any { "never closed" in it.text }); top().dismiss()
        }
    }
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun mixesSound() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); find(a, "Audio page").performClick(); idle()
            fun lane() = p.document.timeline.audio[0]
            fun main() = p.document.timeline.main
            fun top() = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            shot(a, "mixer")
            val f = all(a.window.decorView).filterIsInstance<app.frame.ui.FaderView>().filter { it.isShown }; assertEquals(2, f.size)
            drag(f[1], f[1].width / 3f, f[1].height / 2f, f[1].width / 3f, f[1].height / 2f + f[1].height / 4f); idle(); assertTrue("${lane().strip.db}", lane().strip.db in -30f..-5f); assertEquals(0f, main().db, 0f)
            find(a, "Mute A1").performClick(); idle(); assertFalse(lane().on); find(a, "Mute A1").performClick(); idle(); find(a, "Solo A1").performClick(); idle(); assertTrue(lane().solo); find(a, "Undo").performClick(); idle(); assertFalse(lane().solo)
            find(a, "New submix").performClick(); idle(); top().getButton(-1).performClick(); idle(); assertEquals("Submix 1", p.document.timeline.buses.single().name)
            // The effects of a track, with the equalizer's points.
            find(a, "Effects of A1").performClick(); idle(); press(a, "Goes to Submix 1"); idle(); assertEquals(p.document.timeline.buses[0].id, lane().bus)
            press(a, "Ready-made…"); idle(); pickItem(0); assertEquals(app.frame.sound.Strip.PRESETS[0].second.units, lane().strip.units); press(a, "Equalizer  ▾"); idle(); shot(a, "mixer-equalizer")
            val q = all(a.window.decorView).filterIsInstance<app.frame.ui.EqView>().single(); q.parent.let { var v: android.view.View? = q; while (v != null && v !is android.widget.ScrollView) v = v.parent as? android.view.View; }
            fun eq() = lane().strip[app.frame.sound.Fx.EQ]!!.v
            val was = eq(); val x = q.width * (kotlin.math.ln(320f / 20) / kotlin.math.ln(1000f)); val y = q.height / 2f + 3 / 26f * q.height / 2
            drag(q, x, y, x + q.width * .1f, y - q.height * .3f); idle(); assertTrue(eq()[9] > was[9] * 1.7f); assertTrue(eq()[10] > 8f); assertEquals(was[13], eq()[13], 0f)
            press(a, "Compressor  ▾"); idle(); find(a, "Remove Compressor").performClick(); idle(); assertNull(lane().strip[app.frame.sound.Fx.COMP]); press(a, "‹ Mixer"); idle(); shot(a, "mixer-submix")
            // Deleting the submix sends its track to the main mix.
            find(a, "Effects of Submix 1").performClick(); idle(); press(a, "Delete submix"); idle(); assertNull(lane().bus); assertTrue(p.document.timeline.buses.isEmpty())
            // Record asks for the microphone first.
            find(a, "Record a voice-over").performClick(); idle(); assertEquals(listOf(android.Manifest.permission.RECORD_AUDIO), Shadows.shadowOf(a).lastRequestedPermission.requestedPermissions.toList())
            Shadows.shadowOf(a.application).grantPermissions(android.Manifest.permission.RECORD_AUDIO); find(a, "Record a voice-over").performClick(); idle(); assertTrue(top().isShowing); top().dismiss()
            // One clip alone, on the Edit page.
            find(a, "Edit page").performClick(); idle(); MainActivity::class.java.getDeclaredField("chosen").apply { isAccessible = true }.set(a, setOf(lane().items[0].id)); MainActivity::class.java.declaredMethods.first { it.name.startsWith("show") && it.parameterCount == 0 }.apply { isAccessible = true }.invoke(a); idle()
            press(a, "Sound"); idle(); press(a, "+ Effect"); idle(); pickItem(app.frame.sound.Fx.REVERB.ordinal); assertNotNull(lane().items[0].sound!![app.frame.sound.Fx.REVERB]); assertNull(lane().items[1].sound); shot(a, "clip-sound")
            find(a, "Remove Reverb").performClick(); idle(); assertNull("nothing is left of it", lane().items[0].sound)
        }
    }

    @Test fun portrait() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); shot(a, "empty")
            val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a)
            assertEquals("lengths come from the files", listOf(3_000_000L, 6_000_000L), p.segments.map { it.outUs })
            val g = { i: Int -> p.segments[i].grade }
            val w = all(a.window.decorView).filterIsInstance<WheelView>().take(4)
            assertTrue("wheels are on screen", w.all { it.width > 200 && it.height > 200 })
            drag(w[2], w[2].width / 2f, w[2].height / 2f, w[2].width / 2f + 90, w[2].height / 2f - 60)
            drag(w[0], w[0].width / 2f, w[0].height - 20f, w[0].width / 2f - 90, w[0].height - 20f)
            assertTrue(g(0).gain.x > .05f && g(0).gain.y > .05f && g(0).lift.master < -.05f); assertEquals(Grade(), g(1))
            shot(a, "wheels")
            find(a, "Undo").performClick(); idle(); assertEquals(0f, g(0).lift.master); assertTrue(g(0).gain.x > 0)
            find(a, "Redo").performClick(); idle(); assertTrue(g(0).lift.master < 0)

            // The slim timeline: move the playhead 1 s in, split, and both halves keep the grade.
            val t = all(a.window.decorView).filterIsInstance<TimelineView>().first { it.isShown }; val s = 60 * a.resources.displayMetrics.density; val d = a.resources.displayMetrics.density
            drag(t, t.width * .7f, 80f, t.width * .7f - s, 80f)
            find(a, "Edit page").performClick(); idle(); find(a, "Split at the playhead").performClick(); idle()
            assertEquals(3, p.segments.size); assertEquals(1_000_000L, p.segments[0].outUs); assertEquals(p.segments[0].outUs, p.segments[1].inUs); assertEquals(g(0), g(1))
            find(a, "Edit page").performClick(); idle(); shot(a, "edit")
            // The full one: choose the second half with a tap and pull its end in by half a second. Everything after it follows.
            val f = all(a.window.decorView).filterIsInstance<TimelineView>().first { it.isShown }; val mid = (38 * d + f.width) / 2; val v1 = 40 * d; val a1 = 85 * d
            fun x(sec: Double) = mid + ((sec - 1.0) * s).toFloat() // the playhead is at 1 s
            f.dispatchTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, x(2.0), v1, 0)); f.dispatchTouchEvent(MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, x(2.0), v1, 0)); idle()
            assertEquals("the sound is chosen too", 2, f.chosen.size); assertTrue(p.segments[1].id in f.chosen); shot(a, "edit-chosen")
            drag(f, x(3.0) - 5, v1, x(3.0) - 5 - s / 2, v1); idle()
            assertEquals(2_520_000L, p.segments[1].outUs); assertEquals(2_520_000L, p.segments[2].startUs); assertEquals(p.segments.map { it.endUs }, p.document.timeline.audio[0].items.map { it.endUs })
            tab(a, "Later"); idle(); assertEquals(listOf("a", "b", "a"), p.segments.map { it.media })
            find(a, "Delete this piece").performClick(); idle(); assertEquals(listOf("a", "b"), p.segments.map { it.media }); assertTrue(f.chosen.isEmpty())
            find(a, "Undo").performClick(); idle(); assertEquals(3, p.segments.size)
            find(a, "Undo").performClick(); idle(); assertEquals(listOf("a", "a", "b"), p.segments.map { it.media })
            // Hold the last clip and drag it up: it makes a track of its own, and the whole drag is one step.
            val was = p.document
            f.dispatchTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, x(3.2), v1, 0)); Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
            for (k in 1..5) f.dispatchTouchEvent(MotionEvent.obtain(0L, 500L + k * 16, MotionEvent.ACTION_MOVE, x(3.2) - s * k / 5, v1 - 30 * d * k / 5, 0))
            shot(a, "edit-moving"); f.dispatchTouchEvent(MotionEvent.obtain(0L, 600L, MotionEvent.ACTION_UP, x(3.2) - s, v1 - 30 * d, 0)); idle()
            assertEquals(2, p.document.timeline.video.size); assertEquals("b", p.document.timeline.video[1].items.single().media)
            assertEquals("each clip keeps its sound", listOf(listOf("a", "a"), listOf("b")), p.document.timeline.audio.map { l -> l.items.map { it.media } }); shot(a, "edit-tracks")
            tab(a, "Marker"); idle(); assertEquals(1, p.document.timeline.markers.size)
            find(a, "Undo").performClick(); find(a, "Undo").performClick(); idle(); assertEquals(was, p.document)

            find(a, "Color page").performClick(); tab(a, "Adjust"); val e = all(a.window.decorView).filterIsInstance<Slider>().first { it.contentDescription.startsWith("Exposure") }; drag(e, 300f, 90f, 500f, 92f)
            shot(a, "adjust")
            tab(a, "Curves")
            val v = all(a.window.decorView).filterIsInstance<CurveView>().first(); idle(); shot(a, "curves0")
            drag(v, v.width * .7f, v.height * .5f, v.width * .7f, v.height * .2f)
            assertTrue(p.segments.any { it.grade.curves[0].points.size == 3 })
            tab(a, "Sat by hue"); drag(v, v.width * .5f, v.height * .5f, v.width * .5f, v.height * .2f); shot(a, "huecurve")
            assertTrue(p.segments.any { it.grade.hueCurves[1] != FLAT })
            tab(a, "Masks"); shot(a, "masks0"); tab(a, "+ Mask"); idle(); shot(a, "masks"); 
            val m = all(a.window.decorView).filterIsInstance<ShapeView>().first(); drag(m, m.width / 2f, m.height / 2f, m.width / 2f + 120, m.height / 2f - 40); idle(); shot(a, "masks2")
            val l = p.segments.flatMap { it.grade.layers }.first(); assertTrue(l.cx > .55f && l.cy < .48f)
            tab(a, "Use the key"); idle(); shot(a, "masks3")
            tab(a, "Look"); idle(); shot(a, "look")
            for (n in listOf("Media", "Audio", "Deliver")) { find(a, "$n page").performClick(); idle(); shot(a, "page-$n") }
            assertTrue(all(a.window.decorView).any { it is TextView && it.isShown && "3840×2160" in it.text })
            for (x in p.segments) assertEquals(x.grade, Grade.fromJson(org.json.JSONObject(x.grade.toJson().toString())))
        }
    }

    private fun has(a: MainActivity, s: String) = all(a.window.decorView).any { it is TextView && it.isShown && it.text.contains(s) }
    private fun pickItem(i: Int) { val d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog(); d.listView.performItemClick(null, i, i.toLong()); idle() }

    /** Like [tab], for a button that another page has too. */
    private fun press(a: MainActivity, s: String) { generateSequence(find(a, s)) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick() }

    private fun plus(a: MainActivity, s: String) { press(a, "+ Node"); idle(); val l = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().listView; pickItem((0 until l.adapter.count).first { val t = l.adapter.getItem(it).toString(); t.startsWith(s) || s == "After" && t == "Node after this one" }) }

    @Test fun hdrAndScopes() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); val views = { all(a.window.decorView).filterIsInstance<ScopeView>() }; assertTrue("no scopes until they are asked for", a.preview.meters.isEmpty()); find(a, "Scopes off").performClick(); idle(); fakeScopes(a); shot(a, "scopes")
            assertEquals(listOf(Meter.PARADE, Meter.VECTOR), a.preview.meters); assertEquals(Master.SDR, a.preview.master)
            // A tap on a scope offers all of them, and the choice stays.
            fun menu() = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
            views()[0].performClick(); idle(); menu().menu.tap("Waveform"); idle(); views()[1].performClick(); idle(); menu().menu.tap("CIE colors"); idle()
            assertEquals(listOf(Meter.WAVE, Meter.CIE), a.preview.meters)
            press(a, "Larger scopes"); idle(); idle(); fakeScopes(a); shot(a, "scopes-large"); assertTrue(views()[0].height > 200 * a.resources.displayMetrics.density)
            press(a, "Larger scopes"); idle(); press(a, "False color"); idle(); press(a, "Safe areas"); idle()
            press(a, "2.39:1"); idle(); press(a, "From 95%"); idle(); idle()
            assertTrue(a.preview.watch.bands.isNotEmpty()); assertEquals(.95f, a.preview.watch.zebra); shot(a, "view-help")
            // HDR for the timeline, with trims that only it gets.
            press(a, "Look"); idle(); press(a, "HDR10 (PQ)"); idle(); assertEquals(Master.HDR10, p.document.timeline.color.master); assertEquals(1, a.recipe()!!.rise); press(a, "4000 nits"); idle(); assertEquals(4000, a.recipe()!!.peak)
            fakeScopes(a); shot(a, "hdr-look"); all(a.window.decorView).filterIsInstance<android.widget.ScrollView>().first { it.isShown }.let { it.scrollTo(0, 1500) }; shot(a, "hdr-look2")
            assertFalse("this pretended phone has no HDR screen", a.preview.canHdr); assertTrue("so false colors go by the normal picture", a.preview.watch.bands.size == app.frame.gl.Exposure.NORMAL.size)
            press(a, "Nodes"); idle(); press(a, "This clip, only in HDR10"); idle(); press(a, "Adjust"); idle(); val s = all(a.window.decorView).filterIsInstance<Slider>().first { it.isShown }; drag(s, s.width / 2f, s.height * .75f, s.width * .7f, s.height * .75f); idle()
            val trim = p.segments[0].trims.getValue(Master.HDR10).single(); assertTrue(trim.grade.exposure != 0f); assertEquals("the clip's own nodes stay", Grade(), p.segments[0].grade); assertEquals("trim/1", a.recipe()!!.nodes.last().id); press(a, "Nodes"); idle(); shot(a, "hdr-trim")
            // Any kind can be exported, whatever the timeline is graded for.
            find(a, "Deliver page").performClick(); idle(); shot(a, "hdr-deliver"); press(a, "Normal (Rec.709)"); idle(); assertEquals(Master.HDR10, p.document.timeline.color.master)
            find(a, "Color page").performClick(); idle(); press(a, "Look"); idle(); press(a, "Normal (Rec.709)"); idle(); press(a, "Nodes"); idle(); press(a, "This clip, only in SDR"); idle(); assertEquals(Grade(), a.grade); assertEquals(1, a.recipe()!!.nodes.size)
            find(a, "Undo").performClick(); idle(); assertEquals(Master.HDR10, p.document.timeline.color.master)
        }
    }
    private fun android.view.Menu.tap(s: String): Boolean { for (i in 0 until size()) { val m = getItem(i); if (m.title.toString() == s) { m.javaClass.getMethod("invoke").invoke(m); return true }; if (m.subMenu?.tap(s) == true) return true }; return false }

    @Test fun nodeGraph() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a)
            val n = { p.segments[0].nodes }; var from = 400f; fun exposure(v: Float) { press(a, "Adjust"); idle(); from += 120; val e = all(a.window.decorView).filterIsInstance<Slider>().first { it.contentDescription.startsWith("Exposure") }; drag(e, from, 90f, from + v, 92f); idle() }
            exposure(120f); press(a, "Nodes"); idle(); shot(a, "nodes1")
            plus(a, "After"); idle(); exposure(-150f); assertTrue(n()[0].grade.exposure > .2f && n()[1].grade.exposure < -.2f); shot(a, "nodes-bar")
            press(a, "Nodes"); plus(a, "Parallel"); idle(); press(a, "Masks"); press(a, "+ Mask"); idle(); press(a, "Nodes"); plus(a, "Outside"); idle()
            assertEquals(listOf("1", "2", "3", "5", "4"), n().map { it.id }); assertEquals("3", n()[3].outside); unfold(a, "All nodes"); assertTrue(has(a, "Outside node 3"))
            plus(a, "Color space"); idle(); assertEquals("behind the branches", listOf("4"), n().first { it.tool == Tool.SPACE }.inputs); assertEquals(Output(on = false), p.segments[0].out); assertTrue(has(a, "Not used, because")); shot(a, "out-node")
            press(a, "Delete"); idle(); assertNull("the automatic output comes back", p.segments[0].out); assertEquals(5, n().size)
            val g = all(a.window.decorView).filterIsInstance<GraphView>().first { it.isShown }; fun tap(id: String) { val b = g.place(id)!!; for ((i, act) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).withIndex()) g.dispatchTouchEvent(MotionEvent.obtain(0L, i * 10L, act, b.centerX(), b.centerY(), 0)); idle() }
            tap("2"); assertEquals("2", g.chosen); assertTrue(has(a, "Node 2")); shot(a, "nodes2")
            press(a, "Turn off"); idle(); assertFalse(n()[1].on); shot(a, "nodes-off"); find(a, "Node off").performClick(); idle(); assertTrue(n()[1].on)
            find(a, "Next node").performClick(); idle(); assertEquals("3", g.chosen); press(a, "Only in its masks"); idle(); assertTrue(n()[2].limit)
            press(a, "Copy"); tap("1"); press(a, "Paste"); idle(); assertEquals(1, n()[0].grade.layers.size); find(a, "Undo").performClick(); idle(); assertEquals(0, n()[0].grade.layers.size)
            assertEquals("the other clip is as it was", listOf(Node("1")), p.segments[1].nodes)
            // White balance gets its own node ahead of everything, and Pick white works on that one.
            plus(a, "White balance"); idle(); assertEquals("White balance", n()[0].label); a.white(floatArrayOf(.55f, .52f, .45f)); idle(); assertTrue(n()[0].grade.temp < -5); assertEquals(0f, n()[1].grade.temp)
            shot(a, "nodes3")
            // The whole timeline has nodes of its own.
            press(a, "Whole timeline"); idle(); exposure(100f); assertTrue(p.document.timeline.nodes[0].grade.exposure > 0); press(a, "Nodes"); press(a, "This clip"); idle()
            find(a, "Undo").performClick(); idle(); assertTrue(p.document.timeline.nodes.isEmpty())
            press(a, "Look"); idle(); shot(a, "look6"); a.read(floatArrayOf(.55f, .52f, .45f)); idle(); unfold(a, "What the camera recorded"); assertTrue(has(a, "Red +31, blue −72 against green")); shot(a, "look-read")
            p.flush(); assertEquals(p.document.timelines, open(p.thumbFile("a").parentFile!!).document.timelines) // the tests share one project, so its folder may be an earlier one's
            // Twenty nodes with keyframes must not slow the playhead down.
            val many = serial(*Array(20) { Grade(exposure = it * .1f, layers = listOf(Layer())) }).map { it.keyed(0).keyed(2_000_000) }
            p.change { d -> d.withTimeline(d.timeline.change("s1") { it.copy(nodes = many) }) }; press(a, "Nodes"); idle(); shot(a, "nodes20")
            val ms = (1..60).map { k -> val t = System.nanoTime(); a.seekTo(k * 40_000L); (System.nanoTime() - t) / 1e6 }.drop(20).sorted(); println("moving the playhead with 20 nodes: ${"%.1f".format(ms[20])} ms, at most ${"%.1f".format(ms.last())}"); assertTrue(ms[20] < 8)
        }
    }

    /** With every switch on the Nodes tab off, nothing converts the picture any more. */
    @Test fun everythingOffShowsLog() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a); val s = { p.segments[0] }; val look = { a.recipe()!!.look }
            press(a, "Nodes"); idle(); shot(a, "out-on"); assertEquals(Look.SCREEN, look()); find(a, "Color space transform on").performClick(); idle(); assertEquals(Look.LOG, look()); assertTrue(has(a, "Off. The picture is")); shot(a, "out-off")
            find(a, "Color space transform off").performClick(); idle(); assertNull(s().out); assertEquals(Look.SCREEN, look())
            // The step, its list and the Look tab are one setting.
            find(a, "Color space transform").performClick(); idle(); pickItem(2); assertEquals(Output(Look.FILMIC), s().out); press(a, "Look"); idle(); press(a, "Off"); idle(); press(a, "Nodes"); idle(); assertEquals(Look.LOG, look()); find(a, "Color space transform off").performClick(); idle(); assertEquals(Look.SCREEN, look())
            // The end of the graph is the same switch.
            val g = all(a.window.decorView).filterIsInstance<GraphView>().first { it.isShown }; for ((i, act) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).withIndex()) g.dispatchTouchEvent(MotionEvent.obtain(0L, i * 10L, act, g.end().centerX(), g.end().centerY(), 0)); idle(); assertEquals(Look.LOG, look()); find(a, "Undo").performClick(); idle()
            // A grade from before 0.5.2 has an output of its own, which waits while a node of the timeline does the work.
            p.change { d -> d.withTimeline(d.timeline.change("s1") { it.copy(out = Output(Look.FILMIC)) }) }; idle(); assertEquals(Look.FILMIC, look())
            press(a, "Whole timeline"); plus(a, "Color space"); idle(); assertEquals(Look.LOG, look()); assertEquals(Output(Look.FILMIC), s().out); press(a, "Delete"); idle(); assertEquals(Look.FILMIC, look()); assertEquals(Output(), p.document.timeline.color.output)
            // The same on the clip itself, and the output is what it was afterwards.
            press(a, "This clip"); plus(a, "Color space"); idle(); press(a, "Turn off"); idle(); assertEquals("off means log", Look.LOG, look()); assertFalse(a.recipe()!!.finished)
            press(a, "Turn on"); idle(); press(a, "Look"); idle(); press(a, "Rec.709"); idle(); assertEquals("never twice", Look.LOG, look()); assertTrue(has(a, "Not used right now")); shot(a, "out-look")
            press(a, "Nodes"); press(a, "Turn off"); idle(); assertTrue(has(a, "S-Log3 / S-Gamut3.Cine to Rec.709")); find(a, "Color space transform on").performClick(); idle(); assertEquals(Look.LOG, look())
            p.flush(); assertEquals(p.document.timelines, open(p.thumbFile("a").parentFile!!).document.timelines)
        }
    }

    /** The size of an S24 Ultra with the usual display settings. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun addingNodesIsInSight() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a); press(a, "Nodes"); idle(); shot(a, "ultra-nodes")
            for (v in listOf(all(a.window.decorView).first { it is TextView && it.isShown && it.text == "+ Node" }, find(a, "Color space transform on"))) { val r = android.graphics.Rect(); assertTrue(v.getGlobalVisibleRect(r)); assertEquals("nothing cut off", v.height, r.height()); assertEquals(v.width, r.width()) }
            plus(a, "After"); plus(a, "After"); shot(a, "ultra-nodes3"); find(a, "Color space transform on").performClick(); idle(); shot(a, "ultra-off")
        }
    }

    /** The tools of version 0.7, at the size of an S24 Ultra. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun advancedTools() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a); val g = { p.segments[0].grade }; val m = { g().more }
            fun slide(n: String, by: Float) { val e = all(a.window.decorView).filterIsInstance<Slider>().first { it.isShown && it.contentDescription.startsWith(n) }; drag(e, 200f, 100f, 200f + by, 102f); idle() }
            fun way(i: Int) { find(a, "Kind of wheels").performClick(); idle(); pickItem(i) }
            press(a, "Wheels"); idle(); shot(a, "t-wheels"); way(1); shot(a, "t-bars0")
            val b = all(a.window.decorView).filterIsInstance<BarsView>().first { it.isShown }; drag(b, b.width * .375f, b.height * .6f, b.width * .375f, b.height * .4f); idle(); val l = g().lift.rgb(.5f, 1f); assertTrue(l.toList().toString(), l[0] > .1f && kotlin.math.abs(l[1]) < 1e-4f && kotlin.math.abs(l[2]) < 1e-4f); shot(a, "t-bars")
            way(2); shot(a, "t-log"); val w = all(a.window.decorView).filterIsInstance<WheelView>().first { it.isShown }; drag(w, w.width / 2f, w.height * .4f, w.width / 2f + 60f, w.height * .4f); idle(); assertTrue("${m().logs}", m().logs[0].x > .05f); slide("Shadows end", 200f); assertTrue(m().logLow > .3f)
            way(3); press(a, "Shadow  ▾"); idle(); pickItem(4); slide("Edge", 200f); assertTrue(m().zones[4].edge > 1.6f); assertEquals(Zone.ALL[2], m().zones[2]); shot(a, "t-zones")
            press(a, "Adjust"); idle(); shot(a, "t-adjust"); val s = all(a.window.decorView).filterIsInstance<android.widget.ScrollView>().first { it.isShown }; s.scrollTo(0, 100000); idle(); shot(a, "t-mixer"); press(a, "Green from"); idle(); slide("Red", 200f); assertTrue(m().mixer[3] > .05f); assertEquals(1f, m().mixer[4]); press(a, "Reset"); idle(); assertEquals(More.MIXER, m().mixer)
            press(a, "Curves"); idle(); press(a, "Sat by light"); idle(); val v = all(a.window.decorView).filterIsInstance<CurveView>().first(); drag(v, v.width / 2f, v.height / 2f, v.width / 2f, v.height * .2f); idle(); assertEquals(3, m().satCurves[0].points.size); shot(a, "t-curves")
            press(a, "Warper"); idle(); val n = all(a.window.decorView).filterIsInstance<WarpView>().single(); shot(a, "t-warp0")
            val r = minOf(n.width, n.height) / 2f - 10 * a.resources.displayMetrics.density; val x = { u: Float -> n.width / 2f + u * r }; val y = { u: Float -> n.height / 2f - u * r }
            val q = Warp.hue(1 + 24 + 2); drag(n, x(q.first), y(q.second), x(q.first) + 40, y(q.second) - 40); idle(); val at = m().warpHue.indices.filter { m().warpHue[it] != 0f }; assertEquals(listOf((1 + 24 + 2) * 2, (1 + 24 + 2) * 2 + 1), at); shot(a, "t-warp")
            press(a, "Light"); idle(); shot(a, "t-warplight"); press(a, "Strokes"); idle(); drag(n, x(.3f), y(.3f), x(.6f), y(.1f)); idle(); assertEquals(1, m().strokes.size); assertEquals(.3f, m().strokes[0].x, .02f); assertEquals(.6f, m().strokes[0].toX, .03f); shot(a, "t-strokes")
            press(a, "Find a color"); idle(); assertTrue(a.warping); press(a, "Tap the picture…"); idle(); assertFalse(a.warping)
            press(a, "Effects"); idle(); slide("Blur", 200f); assertTrue(m().blur > 0); shot(a, "t-effects")
            press(a, "Masks"); press(a, "+ Mask"); idle()
            // At the end of the masks, a swipe beside the wheel or up from its bar scrolls the page and leaves the color alone. On the wheel it sets the color.
            run {
                val page = all(a.window.decorView).filterIsInstance<android.widget.ScrollView>().first { it.isShown }; val c = page.getChildAt(0)
                fun over(x: Float, y: Float): Int { page.scrollTo(0, c.height); idle(); val was = page.scrollY; val v = all(page).filterIsInstance<WheelView>().single(); val at = android.graphics.Rect(0, 0, v.width, v.height).also { page.offsetDescendantRectToMyCoords(v, it) }
                    // It rests before it lifts, so that the page does not run on.
                    for (i in 0..16) { page.dispatchTouchEvent(MotionEvent.obtain(0L, i * 16L + maxOf(0, i - 11) * 200L, if (i == 0) MotionEvent.ACTION_DOWN else if (i == 16) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE, x * v.width, at.top - was + y * v.height + min(i, 11) * 12f, 0)) }; idle(); return was - page.scrollY }
                val layer = { g().layers[0] }; val was = layer().push
                for ((x, y) in listOf(.06f to .4f, .94f to .4f, .5f to .93f)) { val by = over(x, y); assertTrue("$x $y scrolled $by", by > 60); assertEquals(was, layer().push) }
                assertEquals(0, over(.5f, .4f)); assertTrue("${layer().push}", layer().push != was); find(a, "Undo").performClick(); idle(); assertEquals(was, layer().push)
            }
            press(a, "Curve"); idle(); assertEquals(6, g().layers[0].corners.size); shot(a, "t-curve")
            val h = all(a.window.decorView).filterIsInstance<ShapeView>().single(); val k = g().layers[0]; val f = h.picture; drag(h, f.left + k.cx * f.width() + k.rx * f.height(), f.centerY(), f.left + k.cx * f.width() + k.rx * f.height() + 60, f.centerY() + 30); idle(); assertTrue(g().layers[0].corners[0].x > 1.1f); assertEquals(k.corners[1], g().layers[0].corners[1]); assertEquals(0, h.corner); shot(a, "t-curve2")
            press(a, "Red, green, blue"); idle(); press(a, "Use the key"); idle(); val seen = { q: String -> all(a.window.decorView).any { it is Slider && it.isShown && it.contentDescription.startsWith(q) } }; assertTrue(seen("Red from")); assertFalse(seen("Brightness from")); press(a, "Tapped colors"); idle(); val t = all(a.window.decorView).filterIsInstance<android.widget.ScrollView>().first { it.isShown }; t.scrollTo(0, 700); idle(); shot(a, "t-keys")
            press(a, "Nodes"); plus(a, "After"); press(a, "Areas of nodes…"); idle(); pickItem(0); assertEquals(listOf(Borrow("1")), p.segments[0].nodes[1].areas); unfold(a, "All nodes"); assertTrue(has(a, "Area of node 1")); shot(a, "t-areas")
            p.flush(); assertEquals(p.document.timelines, open(p.thumbFile("a").parentFile!!).document.timelines)
        }
    }

    @Test fun keyframes() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a); press(a, "Adjust"); idle()
            fun e() = all(a.window.decorView).filterIsInstance<Slider>().first { it.contentDescription.startsWith("Exposure") }
            val n = { p.segments[0].nodes[0] }
            find(a, "Add a keyframe").performClick(); idle(); assertEquals(listOf(0L), n().times)
            a.seekTo(2_000_000); idle(); drag(e(), 300f, 90f, 500f, 92f); idle(); assertEquals(listOf(0L, 2_000_000L), n().times); val top = n().gradeAt(2_000_000).exposure; assertTrue(top > .5f)
            a.seekTo(1_000_000); idle(); assertEquals("the slider follows the playhead", top / 2, e().value, 1e-3f); shot(a, "keys")
            find(a, "Previous keyframe").performClick(); idle(); assertEquals(0L, a.posUs); assertEquals(0f, e().value)
            find(a, "How the keyframe leads to the next").performClick(); idle(); pickItem(1); assertEquals(Ease.SMOOTH, n().keys["exposure"]!!.keys[0].ease); assertTrue(n().gradeAt(400_000).exposure < top * .15f)
            // The keys go with the picture when the clip is cut.
            a.seekTo(1_000_000); find(a, "Edit page").performClick(); idle(); find(a, "Split at the playhead").performClick(); idle(); find(a, "Color page").performClick(); idle(); a.seekTo(2_000_000); idle(); assertEquals(top, e().value, 1e-4f)
            find(a, "Remove this keyframe").performClick(); idle(); assertEquals(listOf(0L), p.segments[1].nodes[0].times); assertEquals(listOf(0L, 2_000_000L), n().times)
            assertEquals("the second clip has none", emptyMap<String, Anim>(), p.segments[2].nodes[0].keys)
        }
    }

    @Test fun gallery() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a); val s = { p.segments[0] }
            p.change { d -> d.withTimeline(d.timeline.change("s1") { it.with(Grade(exposure = 1f)) }) }; idle(); press(a, "Gallery"); idle(); shot(a, "gallery0")
            press(a, "+ Version"); idle(); assertEquals(2, s().versions.size); press(a, "Adjust"); idle(); val e = all(a.window.decorView).filterIsInstance<Slider>().first { it.contentDescription.startsWith("Exposure") }; drag(e, 500f, 90f, 300f, 92f); idle(); assertTrue(s().grade.exposure < 1f)
            press(a, "Gallery"); press(a, "Version 1"); idle(); assertEquals(1f, s().grade.exposure); press(a, "Version 2"); idle(); assertTrue(s().grade.exposure < 1f)
            press(a, "+ Group"); idle(); assertEquals("Group 1", p.document.timeline.groups.single().name); press(a, "Nodes"); press(a, "Group, before clip"); idle(); assertTrue(has(a, "Group · Node 1"))
            val b = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).also { it.eraseColor(0xff806040.toInt()) }; for (k in 1..4) p.stillFile("k$k").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            p.change { d -> d.copy(stills = (1..4).map { app.frame.Still("k$it", "C1070 $it", serial(Grade(exposure = 2f)), Output(Look.LOG)) }) }; idle()
            press(a, "Gallery"); idle(); a.comparing(Compare(b)); idle(); shot(a, "gallery"); assertTrue(has(a, "Stop comparing"))
            press(a, "Copy"); a.seekTo(4_000_000); idle(); press(a, "Paste"); idle(); assertEquals(s().grade, p.segments[1].grade)
            press(a, "Add after"); idle(); assertEquals(2, p.segments[1].nodes.size); press(a, "Stop comparing"); idle()
            val all = all(a.window.decorView).filterIsInstance<android.widget.ScrollView>().first { it.isShown }; all.scrollTo(0, 100000); shot(a, "gallery-end")
        }
    }

    @Test fun readsVersion01Projects() {
        val dir = File(org.robolectric.RuntimeEnvironment.getApplication().filesDir, "project").apply { mkdirs() }
        val g = """{"lift":[0.1,0.2,0.3],"exposure":0.5,"gamut":"S_GAMUT3","expandLevels":true,"look":"LUT","lut":"x","curves":[[0,0,1,1],[0,0,1,1],[0,0.1,1,1],[0,0,1,1]]}"""
        File(dir, "project.json").writeText("""{"clips":[{"id":"q","uri":"content://1","name":"C1070.MP4","info":${info(3840, 2160, 25.0, 3.0, "H.265", "4:2:2", true).toJson()},"proxy":true,"ready":true,"grade":$g}]}""")
        File(dir, "q.mp4").writeText("proxy")
        val k = open(dir)
        assertEquals(Log.SLOG3, k.media[0].log); assertEquals(Levels.EXPAND, k.media[0].levels); assertTrue(k.media[0].proxy)
        assertEquals(3_000_000L, k.segments[0].outUs); assertEquals(.3f, k.segments[0].grade.lift.master); assertEquals(.1f, k.segments[0].grade.curves[2].points[0].second); assertEquals(Output(Look.LUT, "x", lutSLog3 = true), k.segments[0].out)
    }

    /** The Samsung clip that looked tiny in 0.2: shot upright, second on a timeline that starts with a wide clip. */
    @Test fun uprightClipsGetABigPicture() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p)
            p.change { Document(listOf(Media("a", "u", "C1070.MP4", info(3840, 2160, 25.0, 3.0, "H.265", "4:2:2", true), ready = true),
                Media("b", "u", "20261219_081917.mp4", info(3840, 2160, 24.0, 6.0, "H.265", "4:2:0", false, 90), ready = true, log = Log.SAMSUNG))).withSegments(listOf(Segment("s1", "a"), Segment("s2", "b"))) }
            idle(); fakeScopes(a)
            val t = all(a.window.decorView).filterIsInstance<TimelineView>().first { it.isShown }; val s = 60 * a.resources.displayMetrics.density
            val m = all(a.window.decorView).filterIsInstance<ShapeView>().first()
            tab(a, "Masks"); tab(a, "+ Mask"); idle(); val wide = m.picture.width()
            assertEquals("a wide clip spans the screen", m.width.toFloat(), wide, 2f)
            drag(t, t.width * .7f, 80f, t.width * .7f - 4 * s, 80f); idle(); tab(a, "+ Mask"); idle(); shot(a, "upright")
            assertTrue("${m.picture} in ${m.width}x${m.height}", m.picture.width() > m.width * .5f); assertTrue("the timeline stays in reach", t.isShown); tab(a, "Wheels"); idle(); shot(a, "upright-wheels"); tab(a, "Masks"); idle()
            // Every page gives the clip all the room there is, and two fingers enlarge it without touching the mask.
            find(a, "Edit page").performClick(); idle(); shot(a, "upright-edit"); assertEquals("inside the wide timeline frame here", m.width * 9 / 16f, m.picture.height(), 2f); find(a, "Color page").performClick(); idle()
            val v = all(a.window.decorView).filterIsInstance<Viewer>().first(); val before = p.segments[1].grade; val w0 = m.picture.width()
            pinch(v, 230f, 535f); idle(); assertTrue("${m.picture.width()} from $w0", m.picture.width() > w0 * 1.6f); assertEquals(before, p.segments[1].grade); shot(a, "upright-zoom")
            assertTrue("${m.picture} in ${m.width}×${m.height}", m.picture.left <= 0 && m.picture.right >= m.width)
            all(a.window.decorView).first { it is TextView && it.isShown && it.text.startsWith("Reset zoom") }.performClick(); idle(); assertEquals(w0, m.picture.width(), 1f)
            press(a, "Grade"); idle(); shot(a, "upright-off"); assertTrue(find(a, "Grade off").isShown); assertEquals("only the view changes", 1, p.segments[1].grade.layers.size); find(a, "Grade off").performClick()
            find(a, "Full screen").performClick(); idle(); shot(a, "upright-full"); assertNull(reach(a, "Edit page")); assertTrue(m.height > 1900)
            find(a, "Leave full screen").performClick(); idle(); find(a, "Scopes off").performClick(); idle(); assertTrue(t.isShown); shot(a, "upright-scopes")
        }
    }

    private fun open(dir: File) = Project::class.java.getDeclaredConstructor(File::class.java, android.content.Context::class.java).also { it.isAccessible = true }.newInstance(dir, org.robolectric.RuntimeEnvironment.getApplication())

    @Test fun nothingIsLostWhenTheAppDies() {
        val dir = File(org.robolectric.RuntimeEnvironment.getApplication().filesDir, "p2").apply { mkdirs() }; val file = File(dir, "project.json")
        val one = open(dir); seed(one); File(dir, "a.mp4").writeText("proxy"); one.flush()
        val two = open(dir); assertEquals(one.document, two.document); assertNull(two.notice); assertFalse(two.canUndo)
        // An edit is on disk without anyone asking.
        two.change { d -> d.withTimeline(d.timeline.map { it.with(Grade(exposure = 1f)) }) }
        val until = System.currentTimeMillis() + 5000; while (!file.readText().contains("\"exposure\":1") && System.currentTimeMillis() < until) Thread.sleep(5)
        val three = open(dir); assertEquals(two.document, three.document)
        // A file cut short goes back to the last one that opened well, and is kept.
        val whole = file.readBytes(); file.writeBytes(whole.copyOf(whole.size / 2))
        val four = open(dir); assertEquals(three.document, four.document); assertTrue(four.notice!!.contains("went back")); assertTrue(dir.list()!!.any { it.startsWith("project-unreadable") })
        // A missing proxy is made again, and files nobody uses are cleared away.
        four.flush();  File(dir, "a.mp4").delete(); File(dir, "old.mp4").writeText("x")
        file.writeText(four.document.toJson().toString()); val five = open(dir); assertFalse(five["a"]!!.ready); assertTrue(five["b"]!!.ready); assertFalse(File(dir, "old.mp4").exists())
        file.writeText("""{"version":99}"""); assertTrue(open(dir).notice!!.contains("newer version"))
    }

    @Test @Config(qualifiers = "w891dp-h412dp-land-420dpi") fun landscape() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a); shot(a, "land-wheels")
            // An upright timeline with four picture tracks, music, markers and a locked track, on a wide screen.
            val was = p.document
            p.change { d -> val m = d.media.filter { it.info != null }; var t = d.timeline.copy(width = 1080, height = 1920)
                for (k in 1..3) t = t.onTop(m[k % m.size], k * 700_000L)
                d.withTimeline(t.copy(markers = listOf(Marker("k", 1_000_000, 2, "Drop")), lanes = t.lanes.mapIndexed { i, l -> if (i == 1) l.copy(locked = true) else if (i == 2) l.copy(on = false) else l })) }; idle()
            assertEquals(4, p.document.timeline.video.size); find(a, "Edit page").performClick(); idle(); shot(a, "land-edit"); p.undo(); idle(); assertEquals(was, p.document); find(a, "Color page").performClick(); idle()
            tab(a, "Masks"); idle(); tab(a, "+ Mask"); idle(); shot(a, "land-masks")
        }
    }

    @Test fun mediaPageHoldsFiftyClips() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); disk(); val names = listOf("Sony ZV-E1", "Sony ILCE-7M4")
            find(a, "Media page").performClick(); idle(); shot(a, "media-empty")
            val clips = List(50) { i -> Media("m$i", if (i == 3) "content://disk/document/%2Fgone" else "content://disk/document/%2Ftmp%2Fclips%2Fr.mov", "C10${10 + i}.MP4", info(3840, 2160, 25.0, 3.0 + i, "H.265", if (i % 2 == 0) "4:2:2" else "4:2:0", true, if (i == 3) 90 else 0), ready = i % 2 == 1, notes = mapOf("Camera" to names[i % 2], "Lens" to "FE 24-70mm F2.8 GM II"), log = if (i % 5 == 0) Log.SAMSUNG else Log.SLOG3_CINE) } +
                Media("w", "content://disk/document/%2Ftmp%2Fclips%2Fr.mov", "ZOOM0001.WAV", VideoInfo(0, 0, 25.0, 60_000_000, "pcm_s24le 48.0 kHz", 0, "", false, false, 0, true), ready = true, soundOnly = true, notes = emptyMap())
            for (i in 0 until 50) { val w = if (i == 3) 180 else 320; val b = Bitmap.createBitmap(w, if (i == 3) 320 else 180, Bitmap.Config.ARGB_8888); b.eraseColor(android.graphics.Color.HSVToColor(floatArrayOf(i * 7f, .4f, .5f))); p.thumbFile("m$i").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
            Bitmap.createBitmap(1920, 670, Bitmap.Config.ARGB_8888).let { b -> val q = Canvas(b); for (k in 0 until 40) { q.save(); val x = k % 8 * 240; val y = k / 8 * 134; q.clipRect(x, y, x + 240, y + 134); q.drawColor(android.graphics.Color.HSVToColor(floatArrayOf(k * 9f, .9f, .9f))); q.restore() }; p.stripFile("m1").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
            p.change { it.copy(media = clips).withSegments(listOf(Segment("s", "m1"))) }; idle(); idle()
            fun tiles() = all(a.window.decorView).filterIsInstance<ClipTile>().filter { it.isShown }
            val grid = all(a.window.decorView).filterIsInstance<android.widget.GridView>().first()
            assertEquals(51, grid.adapter.count); assertTrue("${tiles().size}", tiles().size in 4..20)
            find(a, "Media page").performClick(); Thread.sleep(400); idle(); assertEquals(listOf("", "", "", "File missing"), tiles().map { it.problem }.take(4)); shot(a, "media")

            // Tap, rate, tag.
            tiles()[1].performClick(); idle(); find(a, "Rate 4").performClick(); tab(a, "Good"); idle(); assertTrue(find(a, "Position in the clip").isShown)
            assertEquals(4, p["m1"]!!.rating); assertEquals(Take.GOOD, p["m1"]!!.take); shot(a, "media-chosen")
            assertTrue("the timeline makes room", all(a.window.decorView).filterIsInstance<TimelineView>().none { it.isShown })
            find(a, "Rate 4").performClick(); idle(); assertEquals(0, p["m1"]!!.rating); find(a, "Undo").performClick(); idle(); assertEquals(4, p["m1"]!!.rating)
            // Drag across a thumbnail.
            val t = tiles()[1]; val opened = t.chosen
            for ((n, act) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE).withIndex()) t.dispatchTouchEvent(MotionEvent.obtain(0L, n * 16L, act, t.width * (.1f + .3f * n), 60f, 0))
            shot(a, "media-scrub"); t.dispatchTouchEvent(MotionEvent.obtain(0L, 60L, MotionEvent.ACTION_UP, t.width * .7f, 60f, 0)); idle(); assertEquals(opened, t.chosen)
            // Several at once, onto the timeline.
            find(a, "Position in the clip").let { it as android.widget.SeekBar }; assertEquals("a chosen clip offers its in and out points", true, reach(a, "In") != null && reach(a, "Overwrite") != null); find(a, "Close").performClick()
            tiles()[2].performLongClick(); idle(); assertEquals(2, tiles().count { it.chosen }); find(a, "Add to the timeline").performClick(); idle()
            assertEquals(listOf("m1", "m1", "m2"), p.segments.map { it.media })
            // Search, then a list.
            val s = find(a, "Search clips") as android.widget.EditText; s.setText("7m4 24-70"); idle(); assertEquals(25, grid.adapter.count); s.setText("zoom"); idle(); assertEquals(1, grid.adapter.count); s.setText(""); idle()
            find(a, "Show as a list").performClick(); idle(); assertEquals(1, grid.numColumns); shot(a, "media-list")
            // Bins, plain and smart.
            p.change { d -> d.copy(bins = listOf(Bin("b", "Day 1"), Bin("q", "Best", Filter(rating = 4))), media = d.media.map { if (it.id in listOf("m5", "m6", "m7")) it.copy(bin = "b") else it }) }; idle()
            tab(a, "Day 1"); idle(); assertEquals(3, grid.adapter.count); shot(a, "media-bin"); tab(a, "✦ Best"); idle(); assertEquals(1, grid.adapter.count); tab(a, "All clips"); idle(); assertEquals(51, grid.adapter.count)
            // Drawing everything again after news about a clip has to fit into one frame.
            val t0 = System.nanoTime(); repeat(20) { all(a.window.decorView).filterIsInstance<MediaPage>().first().refresh() }; println("media refresh ${(System.nanoTime() - t0) / 20 / 1000} us")
            assertNull(reach(a, "Position in the clip")); find(a, "Color page").performClick(); idle(); assertTrue(all(a.window.decorView).filterIsInstance<TimelineView>().first { it.isShown }.isShown); assertEquals(3, p.segments.size)
        }
    }

    @Test @Config(qualifiers = "w891dp-h412dp-land-420dpi") fun mediaLandscape() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c -> val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); find(a, "Media page").performClick(); idle()
            all(a.window.decorView).filterIsInstance<ClipTile>().first().performClick(); shot(a, "land-media") }
    }

    private fun disk() = Robolectric.buildContentProvider(Disk::class.java).create(android.content.pm.ProviderInfo().apply { authority = "disk"; exported = true })

    /** A card and a phone folder behind Android's own folder access, and the jobs that use them. */
    class Disk : android.content.ContentProvider() {
        override fun onCreate() = true
        private fun file(u: android.net.Uri) = File(android.provider.DocumentsContract.getDocumentId(u))
        override fun query(u: android.net.Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = android.database.MatrixCursor(p!!).apply {
            for (f in if (u.lastPathSegment == "children") file(u).listFiles()!!.toList() else listOf(file(u))) addRow(p.map { when (it) { "document_id" -> f.path; "_display_name" -> f.name; "mime_type" -> if (f.isDirectory) "vnd.android.document/directory" else "application/octet-stream"; else -> f.length() } })
        }
        override fun call(m: String, arg: String?, x: android.os.Bundle?): android.os.Bundle {
            assertEquals("android:createDocument", m); val at = x!!.getParcelable("uri", android.net.Uri::class.java)!!; val f = File(file(at), x.getString("_display_name")!!)
            assertTrue(if (x.getString("mime_type") == "vnd.android.document/directory") f.mkdir() else f.createNewFile())
            return android.os.Bundle().apply { putParcelable("uri", android.provider.DocumentsContract.buildDocumentUriUsingTree(at, f.path)) }
        }
        override fun openFile(u: android.net.Uri, mode: String) = android.os.ParcelFileDescriptor.open(file(u), android.os.ParcelFileDescriptor.parseMode(mode))
        override fun getType(u: android.net.Uri) = null
        override fun insert(u: android.net.Uri, v: android.content.ContentValues?) = null
        override fun delete(u: android.net.Uri, s: String?, a: Array<String>?) = 0
        override fun update(u: android.net.Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?) = 0
    }

    @Test fun copiesACardThroughAndroidsFolders() {
        disk()
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val card = File("/tmp/disk/CARD").apply { deleteRecursively() }; val phone = File("/tmp/disk/phone").apply { deleteRecursively(); mkdirs() }
        File(card, "PRIVATE/M4ROOT/CLIP").mkdirs(); File(card, "PRIVATE/M4ROOT/CLIP/C1.MP4").writeBytes(ByteArray(3_000_000) { (it * 7).toByte() }); File(card, "PRIVATE/M4ROOT/CLIP/C1M01.XML").writeText("x"); File(card, "ZOOM.WAV").writeText("snd")
        fun tree(f: File) = android.provider.DocumentsContract.buildTreeDocumentUri("disk", f.path)
        val l = walk(app, tree(card)); assertEquals(setOf("PRIVATE/M4ROOT/CLIP/C1.MP4", "PRIVATE/M4ROOT/CLIP/C1M01.XML", "ZOOM.WAV"), l.map { it.path }.toSet())
        val r = copyCard(l, TreeShelf(app, tree(phone), "Card 1")) {}
        assertTrue("${r.wrong}", r.safe)
        for (e in l) assertArrayEquals(File(card, e.path).readBytes(), File(phone, "Card 1/${e.path}").readBytes())
        assertEquals(4, File(phone, "Card 1").walk().count { it.isFile })
        ProcessBuilder("sha256sum", "-c", "--quiet", "frame-checksums.sha256").directory(File(phone, "Card 1")).inheritIO().start().let { assertEquals("other tools can check the list too", 0, it.waitFor()) }
        // The folder job puts the clips in a bin of their own, and a second import adds nothing.
        val c = Robolectric.buildService(JobService::class.java).create(); val p = Project.get(app); p.change { Document() }; Jobs.cancel { true }
        fun run(j: Job) { Jobs.message = null; Jobs.add(app, j); c.get().onStartCommand(null, 0, 1); val end = System.currentTimeMillis() + 20_000; while (Jobs.all().isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(20) }
        run(AddFolder(tree(card).toString())); assertEquals(Jobs.message, listOf("C1.MP4", "ZOOM.WAV"), p.media.map { it.name }.sorted()); assertEquals("CARD", p.document.bins.single().name)
        run(AddFolder(tree(card).toString())); assertEquals(2, p.media.size); assertTrue(Jobs.message!!.contains("already"))
        // The card comes back under another name: the clips are found again, not added twice.
        val moved = File("/tmp/disk/CARD2").apply { deleteRecursively() }; card.renameTo(moved); val ids = p.media.map { it.id }
        run(AddFolder(tree(moved).toString())); assertEquals(Jobs.message, ids, p.media.map { it.id }); assertTrue(p.media.all { it.uri.contains("CARD2") })
        run(CopyCard(tree(moved).toString(), tree(phone).toString())); assertTrue(Jobs.message, Jobs.message!!.startsWith("Copied 3 files"))
    }

    /** The whole window gets the touches here, as on a phone, so lists and parents can take them away. */
    @Test fun scrubThroughTheWindow() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); p.change { Document() }; Jobs.cancel { true }; idle()
            find(a, "Media page").performClick(); idle()
            p.change { it.copy(media = List(12) { i -> Media("k$i", "content://x/$i", "C$i.MP4", info(3840, 2160, 25.0, 3.0, "H.265", "4:2:2", true), ready = true, notes = emptyMap()) }) }; idle(); idle()
            val w = a.window.decorView
            fun tile(n: String) = all(w).filterIsInstance<ClipTile>().first { it.isShown && it.media?.name == n }
            fun at(v: ClipTile) = ClipTile::class.java.getDeclaredField("at").also { it.isAccessible = true }.getFloat(v)
            for (busy in listOf(false, true)) for (n in listOf("C0.MP4", "C1.MP4", "C2.MP4")) {
                val t = tile(n); val o = IntArray(2); t.getLocationInWindow(o); var time = 0L
                fun send(act: Int, x: Float, y: Float) { w.dispatchTouchEvent(MotionEvent.obtain(0, time, act, o[0] + x, o[1] + y, 0)); time += 16; idle() }
                send(MotionEvent.ACTION_DOWN, 40f, 80f)
                for (k in 1..12) { send(MotionEvent.ACTION_MOVE, 40f + k * 25, 80f + k * 6); if (busy) { all(w).filterIsInstance<MediaPage>().first().refresh(); idle() } }
                assertEquals("$n, with news coming in: $busy", 1f, at(t), .01f); assertSame(t, tile(n))
                send(MotionEvent.ACTION_UP, 340f, 150f); assertEquals(-1f, at(t), 0f)
            }
        }
    }

    /** 55 clips came in from a folder and Frame made proxies for them all, even after it was swiped away. */
    @Test fun proxiesAreMadeWhenAsked() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); p.change { Document() }; Jobs.cancel { true }; idle(); find(a, "Media page").performClick(); idle()
            fun making() = Jobs.all().filterIsInstance<Prepare>().filter { !it.cancelled }.map { it.media }
            p.change { it.copy(media = List(55) { i -> Media("k$i", "content://x/$i", "C$i.MP4", info(3840, 2160, 25.0, 3.0, "H.265", "4:2:2", true), notes = emptyMap()) } + Media("easy", "content://x/e", "E.MP4", info(1920, 1080, 25.0, 3.0, "H.264", "4:2:0", true), ready = true, notes = emptyMap())).withSegments(listOf(Segment("s", "k3"))) }
            idle(); idle(); assertEquals("nothing without being asked", emptyList<String>(), making())
            assertTrue("only clips in view get small pictures", Jobs.all().filterIsInstance<app.frame.media.Strip>().size in 1..20)
            val tile = all(a.window.decorView).filterIsInstance<ClipTile>().first { it.isShown }; assertTrue(tile.bare); shot(a, "proxies-manual")
            // The clip on the timeline can be played from the camera file.
            val k3 = p.playables(a, p.document.timeline).first.single(); assertNotNull(k3.soft)
            // One, then the chosen ones, then all.
            tile.performClick(); idle(); tab(a, "Make 1"); idle(); assertEquals(listOf("k0"), making()); shot(a, "proxies-making")
            find(a, "Stop making proxies").performClick(); idle(); assertEquals(emptyList<String>(), making())
            tile.performClick(); idle(); all(a.window.decorView).filterIsInstance<ClipTile>().filter { it.isShown }[1].performLongClick(); idle(); tab(a, "Make 2"); idle(); assertEquals(listOf("k0", "k1"), making())
            // Stopped stays stopped: after news about clips, and after opening Frame again.
            Jobs.stop(a); idle(); p.change { it.withMedia("k5") { m -> m.copy(rating = 1) } }; idle(); assertEquals(emptyList<String>(), making()); assertTrue(Jobs.all().none { it is app.frame.media.Strip && !it.cancelled })
            c.pause().stop().start().resume(); idle(); assertEquals(emptyList<String>(), making()); assertFalse(Jobs.automatic(a)); assertTrue(Jobs.all().all { it.cancelled || it is app.frame.media.Wave })
            // Automatic takes every clip that needs one, and swiping Frame away ends it but not an export.
            find(a, "Automatic proxies off").performClick(); idle(); assertEquals(55, making().size); assertFalse("easy" in making()); shot(a, "proxies-automatic")
            val e = app.frame.media.Export(app.frame.media.Task("x", "x", "1", app.frame.media.Order(), null)); Jobs.add(a, e); Robolectric.buildService(app.frame.media.JobService::class.java).get().onTaskRemoved(null); idle()
            assertEquals(listOf(e), Jobs.all().filter { !it.cancelled }); p.change { it.withMedia("k5") { m -> m.copy(rating = 2) } }; idle(); assertEquals(emptyList<String>(), making())
            Jobs.cancel { true }; find(a, "Automatic proxies on").performClick(); idle(); Jobs.gone = false
        }
    }

    /** Frame n of this clip has luma 100 + n. */
    @Test fun playsWithoutAProxy() {
        val seen = java.util.Collections.synchronizedList(ArrayList<Pair<String, Int>>())
        val f = File(System.getProperty("clips") ?: "/tmp/clips", "counter.mp4")
        fun piece(id: String, start: Long, a: Long, b: Long) = app.frame.media.Playable(id, start, a, b, 25.0, 1f, "c", { android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY) }, null, soft = app.frame.color.YuvToCode(true, false, 10, false))
        var up: List<Pair<Int, String>> = emptyList()
        val p = app.frame.media.Player(List(6) { android.view.Surface(android.graphics.SurfaceTexture(0)) }, { _, _ -> }, { up = it }, { _, q, x -> seen += q.id to x.data[0].order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(0) / 4 - 100; true }, {}, {}, { fail(it) })
        fun until(id: String, n: Int) { val t = System.currentTimeMillis(); while (seen.lastOrNull() != id to n && System.currentTimeMillis() - t < 5000) { Thread.sleep(5); Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(15)) }; assertEquals(id to n, seen.lastOrNull()) }
        p.load(listOf(piece("a", 0, 400_000, 1_000_000), piece("b", 600_000, 1_200_000, 2_000_000)), emptyList(), 1_400_000, 0)
        until("a", 10); p.seek(200_000); until("a", 15); p.seek(40_000); until("a", 11); p.seek(600_000); until("b", 30); p.seek(1_400_000); until("b", 49); p.seek(0); until("a", 10)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); assertEquals(listOf("a"), up.map { it.second })
        p.release()
    }

    @Test fun whiteIsPicked() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a); find(a, "Color page").performClick(); tab(a, "Adjust"); idle()
            fun now() = p.segments[0].grade
            tab(a, "Pick white"); idle(); shot(a, "pick-white"); assertTrue(all(a.window.decorView).filterIsInstance<ShapeView>().first().picking)
            a.white(floatArrayOf(.55f, .52f, .45f)); idle(); assertTrue("a warm spot is cooled, ${now().temp}", now().temp < -5); assertFalse(all(a.window.decorView).filterIsInstance<ShapeView>().first().picking); shot(a, "white-picked")
            val g = now(); a.white(floatArrayOf(.95f, .95f, .9f)); idle(); assertEquals("a clipped spot says nothing", g, now()); find(a, "Undo").performClick(); idle(); assertEquals(0f, now().temp)
            tab(a, "Look"); idle(); shot(a, "looks")
        }
    }

    @Test fun maskSpeedTest() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle()
            fun until(f: () -> Boolean) { val t = System.currentTimeMillis(); while (!f() && System.currentTimeMillis() - t < 10_000) { Thread.sleep(10); idle() }; assertTrue(f()) }
            fun words(d: MaskTest) = all(d.window!!.decorView).filterIsInstance<TextView>().filter { it.isShown }.joinToString("\n") { it.text }
            // The app died in the middle of a test before.
            MaskSpeed.file(a).writeText("Samsung\n\nAI chip, first run\n")
            val d = MaskTest(a, p.media[0], { throw java.io.IOException("gone") }, 0); d.show(); until { "could not be opened: gone" in words(d) }
            val v = all(d.window!!.decorView).filterIsInstance<MaskPicture>().single()
            v.set(Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff556677.toInt()) }, null)
            fun press(s: String) = all(d.window!!.decorView).first { it is TextView && it.text == s }.performClick()
            press("Start"); idle(); assertTrue("Start" in words(d))
            v.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, v.width / 2f, v.height / 2f, 0)); v.dispatchTouchEvent(MotionEvent.obtain(0, 9, MotionEvent.ACTION_UP, v.width / 2f, v.height / 2f, 0))
            assertEquals(.5f, v.tap!!.x, .01f); assertEquals(.5f, v.tap!!.y, .01f)
            fun shot(n: String) { val w = d.window!!.decorView; val b = Bitmap.createBitmap(w.width, w.height, Bitmap.Config.ARGB_8888); w.draw(Canvas(b)); File("/tmp/shots/$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            shot("masktest-tap")
            // LiteRT is not here, so every run fails, and the report must say so without ending the app.
            for (m in listOf(app.frame.ai.Model.ANY)) { m.dir(a).mkdirs(); File(m.dir(a), "done").writeText("") }
            press("Start"); until { "Finished." in words(d) }; val r = words(d); assertTrue(r, "Graphics chip\n  failed" in r && "Processor\n  failed" in r && "Share the report" in r)
            v.set(Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff556677.toInt()) }, app.frame.ai.Seen(FloatArray(128 * 128) { 8f - hypot(it % 128 - 64f, it / 128 - 64f) / 3 }, 5f, .9f)); shot("masktest-report")
            d.dismiss()
            app.frame.ai.Model.ANY.dir(a).deleteRecursively()
        }
    }

    /** On the phone the test asked for a frame past the end, because it did not use the playhead's own place. */
    @Test fun maskTestStartsAtThePlayhead() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); idle()
            fun open(): MaskTest {
                find(a, "Subject mask speed test").let { assertTrue(it.isEnabled); it.performClick() }
                idle(); return org.robolectric.shadows.ShadowDialog.getLatestDialog() as MaskTest
            }
            val long = Media("a", "content://x/1", "C2007.MP4", info(3840, 2160, 24.0, 21.0, "H.265", "4:2:2", true), proxy = true, ready = true)
            // Adding a clip leaves the insert place at its end, which is what went wrong.
            p.change { Document(listOf(long)).withSegments(listOf(Segment("s1", "a"))) }; idle()
            MainActivity::class.java.getDeclaredField("linePos").apply { isAccessible = true }.setLong(a, 21_000_000)
            find(a, "Color page").performClick(); idle()
            fun at(us: Long): Long { MainActivity::class.java.getDeclaredField("posUs").apply { isAccessible = true }.setLong(a, us); val d = open(); return d.fromUs.also { d.dismiss() } }
            assertEquals(0L, at(0)); assertEquals(4_000_000L, at(4_000_000)); val last = at(20_900_000); assertTrue("$last leaves ten seconds", last in 10_700_000..10_900_000)
            val s = Segment("x", "a", 5_000_000, 9_000_000); assertEquals("a short piece from its start", 5_000_000L, MaskSpeed.from(s, s.startUs + 3_000_000, 24.0))
        }
    }

    /** Tapping, tracking and mending a subject on the Color page. A stand-in for the model finds a disc around the first tap that wanders to the right. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun masksThatFollowASubject() {
        val at = ArrayList<List<app.frame.ai.Tap>>(); var slow = 0L; var arm = false
        val find = object : app.frame.ai.Finder { override fun step(rgb: FloatArray, taps: List<app.frame.ai.Tap>?, rough: FloatArray?): app.frame.ai.Seen { if (taps != null) at += taps; Thread.sleep(slow); return app.frame.ai.Seen(FloatArray(128 * 128) { if (arm && it % 128 in 104..116 && it / 128 in 58..70) 0f else 30f - hypot(it % 128 - 64f, it / 128 - 64f) }, 5f, .9f) } }
        class Clip : app.frame.ai.Walk {
            override fun goTo(us: Long) = true; override val aspect = 16 / 9f; override fun cut(a: app.frame.ai.Area) = FloatArray(3); override fun close() {}
            override fun walk(fromUs: Long, toUs: Long, each: (Long) -> Boolean): Boolean { var t = fromUs; val d = if (toUs < fromUs) -40_000 else 40_000; while (if (d > 0) t <= toUs + 20_000 else t >= toUs - 20_000) { if (t !in 0 until 3_000_000) return true; if (!each(t)) return false; t += d }; return false }
        }
        val was = listOf(app.frame.ai.Subjects.known, app.frame.ai.Subjects.ready, app.frame.ai.Subjects.open, app.frame.ai.Subjects.look)
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a)
            fun words() = all(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.joinToString("\n") { it.text }
            fun until(what: String, f: () -> Boolean) { val t = System.currentTimeMillis(); while (!f() && System.currentTimeMillis() - t < 10_000) { Thread.sleep(10); idle() }; assertTrue(what + "\n" + words(), f()) }
            val v = all(a.window.decorView).filterIsInstance<ShapeView>().single(); val s0 = { p.segments[0] }; fun subject() = p.media[0].subjects.singleOrNull()
            fun tap(x: Float, y: Float) { val r = v.picture; val u = r.left + x * r.width(); val w = r.top + y * r.height(); v.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, u, w, 0)); v.dispatchTouchEvent(MotionEvent.obtain(0, 9, MotionEvent.ACTION_UP, u, w, 0)); idle() }
            tab(a, "Masks"); idle(); tab(a, "+ Mask"); idle(); app.frame.ai.Subjects.known = { false }; tab(a, "Subject"); idle()
            assertTrue(words(), "Snapdragon 8 Gen 3" in words()); tap(.5f, .5f); assertNull(subject())
            app.frame.ai.Subjects.known = { true }; app.frame.ai.Subjects.ready = { false }; tab(a, "Invert"); tab(a, "Invert"); idle(); assertTrue(words(), "Download the model" in words()); shot(a, "subject-download")
            app.frame.ai.Subjects.ready = { true }; app.frame.ai.Subjects.open = { app.frame.ai.Subjects.Brain(find) {} }; app.frame.ai.Subjects.look = { _, _ -> Clip() }
            tab(a, "Invert"); tab(a, "Invert"); idle(); shot(a, "subject-new")
            tab(a, "Not this"); idle(); tap(.5f, .5f); assertNull("a subject cannot begin with what it is not", subject()); tab(a, "Add to the mask"); idle()
            // Three taps on one subject and one on something else.
            tap(.5f, .4f); tap(.5f, .6f); tab(a, "Not this"); idle(); tap(.8f, .5f); until("marked") { "Looking at" !in words() && "Track through the clip" in words() }
            assertEquals(listOf(true, true, false), subject()!!.marks.single().taps.map { it.on }); assertEquals(.5f, subject()!!.marks[0].taps[0].x, .01f); assertEquals(.4f, subject()!!.marks[0].taps[0].y, .01f); assertEquals(subject()!!.id, s0().nodes[0].grade.layers[0].subject)
            assertNotNull(p.matte(p.media[0], subject()!!.id, 0)); assertNull(p.matte(p.media[0], subject()!!.id, 1_000_000)); assertEquals(3, v.dots.size); shot(a, "subject-tapped")
            // Touching a dot takes it away, and undo brings it back.
            tap(.8f, .5f); assertEquals(2, subject()!!.marks[0].taps.size); find(a, "Undo").performClick(); idle(); assertEquals(3, subject()!!.marks[0].taps.size)
            // Exporting now would leave the mask empty nearly everywhere.
            assertEquals(1, p.unfollowed(p.document.timeline).size)
            assertTrue(v.asked.isEmpty()); arm = true; tab(a, "Add to the mask"); idle(); tap(.8f, .5f); tap(.4f, .5f); until("asked") { "question marks" in words() }; assertEquals(1, v.asked.size); shot(a, "subject-asked")
            val q = v.asked[0]; tap(q.x, q.y); until("answered") { v.asked.isEmpty() && "Looking at" !in words() }; assertTrue(subject()!!.marks[0].taps.last().on)
            tab(a, "Not this"); idle(); arm = false; repeat(3) { find(a, "Undo").performClick(); idle() }; assertEquals(3, subject()!!.marks[0].taps.size)
            slow = 5; tab(a, "Track through the clip"); idle(); assertEquals(1, Jobs.all().filterIsInstance<app.frame.media.Follow>().size); assertTrue(words(), "Stop" in words())
            val service = Robolectric.buildService(app.frame.media.JobService::class.java).create(); service.get().onStartCommand(null, 0, 1); until("progress") { Regex("Tracking, [1-9]").containsMatchIn(words()) }; shot(a, "subject-tracking"); until("tracked") { "Tracked through this whole clip." in words() }; shot(a, "subject-tracked")
            assertEquals("the model needs only the taps on the subject, because its mask leaves out the third by itself", listOf(2, 2), at.takeLast(2).map { it.size }); assertNotNull(p.matte(p.media[0], subject()!!.id, 2_900_000)); assertTrue(p.unfollowed(p.document.timeline).isEmpty())
            // A hole is circled with a finger. The spot goes along by itself, and belongs to the mask.
            val looked = app.frame.motion.Watch.look; app.frame.motion.Watch.look = { _, _ -> MotionTest.Film(75) { n -> MotionTest.frame(app.frame.motion.Warp.NONE, app.frame.motion.Warp.of(.002 * n, 0.0), n) } }
            fun layers() = s0().nodes[0].grade.layers
            fun page() = all(a.window.decorView).filterIsInstance<Slider>().filter { it.isShown }.joinToString { it.contentDescription }
            fun circle(x: Float, y: Float, by: Float) { val r = v.picture; for (i in 0..40) { val t = i * .157; v.dispatchTouchEvent(MotionEvent.obtain(0, i * 9L, if (i == 0) MotionEvent.ACTION_DOWN else if (i == 40) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE, r.left + x * r.width() + by * r.height() * cos(t).toFloat(), r.top + y * r.height() + by * r.height() * sin(t).toFloat(), 0)); if (i == 30 && by > .05f) shot(a, "spot-loop") }; idle() }
            shot(a, "spot-ask"); tab(a, "Fill a spot"); idle(); assertEquals(1, v.drawing); circle(.45f, .5f, .001f); assertEquals("a tap is not enough", 1, layers().size); assertEquals(1, v.drawing); circle(.45f, .5f, .17f)
            assertEquals(2, layers().size); assertEquals(0, v.drawing); assertEquals(1, layers()[1].spot); assertEquals(layers()[0].subject, layers()[1].subject); assertEquals(.45f, layers()[1].cx, .01f); assertEquals(.17f, layers()[1].ry, .01f); assertTrue(words(), "This spot adds to mask 1" in words()); assertFalse(page(), "Exposure" in page())
            service.get().onStartCommand(null, 0, 2); until("the spot follows") { "Goes along through the whole clip." in words() }; shot(a, "spot-fill"); assertTrue(layers()[1].track != 0); tab(a, "All of the loop"); idle(); assertEquals(0f, layers()[1].refine); tab(a, "Only the subject's colors"); idle()
            tab(a, "Back to mask 1"); idle(); assertTrue(page(), "Exposure" in page()); tab(a, "Cut a spot"); idle(); circle(.3f, .5f, .1f); assertEquals(-1, layers()[2].spot); shot(a, "spot-cut"); tab(a, "Delete spot"); idle(); assertEquals(2, layers().size); app.frame.media.Jobs.cancel { it is app.frame.media.Trace }
            tab(a, "1"); idle(); val kept = p.document; tab(a, "Delete mask"); idle(); assertEquals("the spot goes with its mask", 0, layers().size); find(a, "Undo").performClick(); idle(); assertEquals(kept, p.document); tab(a, "1 fill"); idle(); tab(a, "Delete spot"); idle(); tab(a, "1"); idle(); app.frame.motion.Watch.look = looked
            // A frame further on is corrected with one tap that starts from the mask that is there.
            MainActivity::class.java.getDeclaredMethod(MainActivity::class.java.declaredMethods.first { it.name.startsWith("seekTo") }.name, Long::class.java).apply { isAccessible = true }.invoke(a, 2_000_000L); idle(); assertTrue(v.dots.isEmpty()); shot(a, "subject-later")
            tap(.6f, .5f); until("corrected") { "Track the rest" in words() }; assertEquals(2, subject()!!.marks.size); assertEquals(listOf(false), subject()!!.marks[1].taps.map { it.on }); assertNotNull(subject()!!.marks[1].base); assertNotNull("the old masks stay until then", p.matte(p.media[0], subject()!!.id, 1_000_000)); shot(a, "subject-corrected")
            tab(a, "Go to the tapped frame"); idle(); assertEquals(3, v.dots.size)
            // A second mask on the same subject, turned around, needs no tracking of its own.
            tab(a, "+ Mask"); idle(); tab(a, "Subject"); idle(); tab(a, "Subject 1"); idle(); assertEquals(subject()!!.id, s0().nodes[0].grade.layers[1].subject); shot(a, "subject-second")
            find(a, "Undo").performClick(); idle(); val saved = p.document; assertEquals(saved, Document.fromJson(org.json.JSONObject(saved.toJson().toString())))
            service.destroy(); app.frame.ai.Subjects.release()
        }
        @Suppress("UNCHECKED_CAST") app.frame.ai.Subjects.run { known = was[0] as () -> Boolean; ready = was[1] as (android.content.Context) -> Boolean; open = was[2] as (android.content.Context) -> app.frame.ai.Subjects.Brain; look = was[3] as (Project, Media) -> app.frame.ai.Walk }
    }

    /** The disc of [MotionTest] wanders to the right and is hidden from frame 50 on. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun windowsThatFollowAndSteadyClips() {
        val was = app.frame.motion.Watch.look
        fun front(n: Int) = app.frame.motion.Warp.of(.004 * n, 0.0)
        fun hand(n: Int) = app.frame.motion.Warp.of(.01 * sin(n * 1.7), .008 * sin(n * 2.3))
        var shaky = false; var gone = 50
        app.frame.motion.Watch.look = { _, _ -> MotionTest.Film(75) { n -> if (shaky) MotionTest.frame(hand(n), null, n) else MotionTest.frame(app.frame.motion.Warp.NONE, if (n < gone) front(n) else null, n) } }
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a)
            fun words() = all(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.joinToString("\n") { it.text }
            fun until(what: String, f: () -> Boolean) { val t = System.currentTimeMillis(); while (!f() && System.currentTimeMillis() - t < 20_000) { Thread.sleep(10); idle() }; assertTrue(what + "\n" + words(), f()) }
            fun press(s: String) { press(a, s); idle() }
            fun go(us: Long) { MainActivity::class.java.getDeclaredMethod(MainActivity::class.java.declaredMethods.first { it.name.startsWith("seekTo") }.name, Long::class.java).apply { isAccessible = true }.invoke(a, us); idle() }
            fun layer() = p.segments[0].nodes[0].gradeAt(0).layers[0]
            val v = all(a.window.decorView).filterIsInstance<ShapeView>().single()
            fun window(us: Long) = p.document.timeline.recipe(p.segments[0], p.media[0], us, p.motions::get) { null }.nodes[0].grade.layers[0]
            fun shownAt(l: Layer) = v.picture.left + l.cx * v.picture.width() to v.picture.top + l.cy * v.picture.height()
            press("Masks"); press("+ Mask")
            p.change { d -> d.withTimeline(d.timeline.change(p.segments[0].id) { q -> q.copy(nodes = q.nodes.map { n -> n.mask(0) { it.copy(rx = .17f, ry = .17f) } }) }) }; idle()
            // Onto the disc, which is at .8 of the height from the left,.
            val r = v.picture; drag(v, r.centerX(), r.centerY(), r.left + .8f * r.height(), r.centerY()); idle(); assertEquals(.45f, layer().cx, .01f)
            shot(a, "track-new"); press("Track"); val service = Robolectric.buildService(JobService::class.java).create(); assertTrue(words(), "Waiting for other work" in words() && "Stop" in words()); shot(a, "track-waiting")
            service.get().onStartCommand(null, 0, 1); until("progress") { Regex("Tracking, [1-9]").containsMatchIn(words()) }; until("tracked") { "Not tracked after" in words() }; shot(a, "track-lost")
            assertTrue(words(), "after 2.0 s" in words()); assertEquals(layer().cx + .004f * 25 * 9 / 16, window(1_000_000).cx, .003f)
            // The outline goes along, and a drag moves the whole track.
            go(1_000_000); val before = layer(); val (x, y) = shownAt(window(1_000_000)); drag(v, x, y, x, y + 20); idle(); assertEquals(before.cy + 20 / r.height(), layer().cy, .002f); assertEquals(before.cx, layer().cx, .002f); assertTrue(p.segments[0].nodes[0].keys.isEmpty())
            find(a, "Undo").performClick(); idle(); assertEquals(before, layer())
            // Where it ends, the window is put back in place, which leaves the tracked part alone, and tracked on.
            press("Go to where it ends"); assertTrue(a.window.decorView.let { "From here on" in words() }); shot(a, "track-end"); val end = window(2_000_000); val (ex, ey) = shownAt(end); drag(v, ex, ey, ex + r.height() * .03f, ey); idle()
            assertEquals(end.cx + .03f * 9 / 16, window(2_000_000).cx, .003f); assertEquals(before.cx + .004f * 25 * 9 / 16, window(1_000_000).cx, .003f); assertEquals(setOf("mask0"), p.segments[0].nodes[0].keys.keys)
            // Its other settings stay the same all the time.
            all(a.window.decorView).filterIsInstance<Slider>().first { it.isShown && it.contentDescription.startsWith("Exposure") }.let { q -> drag(q, q.width * .5f, q.height * .7f, q.width * .7f, q.height * .7f) }; idle(); val e = window(0).exposure; assertTrue("$e", e > .3f); assertEquals(e, window(2_900_000).exposure)
            gone = 99; tab(a, "Track on from here"); idle(); service.get().onStartCommand(null, 0, 2); until("tracked on") { "Goes along through the whole clip." in words() }; shot(a, "track-whole")
            assertEquals("along with the disc again", window(2_000_000).cx + .004f * 22 * 9 / 16, window(2_900_000).cx, .004f); assertEquals(before.cx + .004f * 25 * 9 / 16, window(1_000_000).cx, .003f)
            press("Left, right"); assertEquals(app.frame.motion.Motion.FLAT and 1.inv(), layer().use); assertEquals(window(0).cx, window(1_000_000).cx, .001f); press("Perspective"); assertTrue(window(1_000_000).shape in listOf(Shape.ELLIPSE, Shape.CURVE)); press("Perspective"); press("Left, right")
            val here = window(2_000_000); go(2_000_000); press("Stop following"); assertEquals(0, layer().track); assertEquals(here.cx, window(0).cx, .002f); find(a, "Undo").performClick(); idle(); assertTrue(layer().track != 0)
            val saved = p.document; assertEquals(saved, Document.fromJson(org.json.JSONObject(saved.toJson().toString())))
            // The stabilizer.
            shaky = true; press("Stabilize"); shot(a, "steady-new"); press("Stabilize this clip"); service.get().onStartCommand(null, 0, 3); until("steadied") { "Enlarged by" in words() }; shot(a, "steady-done")
            val s = p.segments[0]; val w = p.steadied(s, p.media[0], true)!!; assertTrue("${w.zoom}", w.zoom in 1.01..1.1); assertTrue(p.document.covers(s))
            press("Hold the camera still"); until("still") { "Smoothness" !in all(a.window.decorView).filterIsInstance<Slider>().filter { it.isShown }.joinToString { it.contentDescription } }; press("Hold the camera still"); press("Also tilt"); assertEquals(app.frame.motion.Calm.LEAN, p.segments[0].steady!!.how)
            press("Stabilizer on"); shot(a, "steady-off"); assertNull(p.steadied(p.segments[0], p.media[0], true)); press("Stabilizer off")
            // Picking and dragging still mean the place under the finger, although the picture is moved on the screen.
            until("ready") { p.steadied(p.segments[0], p.media[0]) != null }; go(1_000_000); press("Masks"); val z = window(1_000_000); val q = p.steadied(p.segments[0], p.media[0])!!.at(1_000_000).inverse(); val k = 16 / 9.0
            val sx = v.picture.left + (q.x(z.cx * k, z.cy.toDouble()) * v.picture.height()).toFloat(); val sy = v.picture.top + (q.y(z.cx * k, z.cy.toDouble()) * v.picture.height()).toFloat(); shot(a, "steady-mask")
            // A drag of the handle on the right makes it wider.
            press("The whole track"); val rx = layer().rx; val hx = (q.x(z.cx * k + z.rx, z.cy.toDouble()) * v.picture.height()).toFloat() + v.picture.left; drag(v, hx, sy, hx + 40, sy); idle(); assertEquals(rx + 40 / v.picture.height() / q.scaleAt(k / 2, .5).toFloat(), layer().rx, .004f); assertTrue(sx > 0)
            service.destroy()
        }
        app.frame.motion.Watch.look = was
    }

    /** Builds composites by finger: from a start, with a mask, along with a tracker, painted, with keyframes, and as a template on another clip. */
    @Test @Config(qualifiers = "w384dp-h832dp-port-560dpi") fun compositePage() {
        val was = app.frame.motion.Watch.look
        app.frame.motion.Watch.look = { _, _ -> MotionTest.Film(75) { n -> MotionTest.frame(app.frame.motion.Warp.NONE, app.frame.motion.Warp.of(.004 * n, 0.0), n) } }
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle()
            fun top() = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView ?: a.window.decorView
            fun words() = all(top()).filterIsInstance<TextView>().filter { it.isShown }.joinToString("\n") { it.text }
            fun until(what: String, f: () -> Boolean) { val t = System.currentTimeMillis(); while (!f() && System.currentTimeMillis() - t < 20_000) { Thread.sleep(10); idle() }; assertTrue(what + "\n" + words(), f()) }
            fun press(s: String) { val v = if (top() === a.window.decorView) reach(a, s) else all(top()).firstOrNull { (it is TextView && it.text.toString() == s || it.contentDescription == s) && it.isShown }; assertNotNull("$s in\n${words()}", v); generateSequence(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle() }
            fun go(us: Long) { MainActivity::class.java.getDeclaredMethod(MainActivity::class.java.declaredMethods.first { it.name.startsWith("seekTo") }.name, Long::class.java).apply { isAccessible = true }.invoke(a, us); idle() }
            fun comp() = p.segments[0].comp!!
            fun tile(k: app.frame.comp.Kind) = comp().tiles.first { it.kind == k }
            val board = all(a.window.decorView).filterIsInstance<BoardView>().single(); val v = all(a.window.decorView).filterIsInstance<ShapeView>().single()
            fun box(t: app.frame.comp.Tile): android.graphics.RectF { fun f(n: String) = BoardView::class.java.getDeclaredField(n).apply { isAccessible = true }.getFloat(board)
                val d = a.resources.displayMetrics.density; val z = f("zoom")
                return android.graphics.RectF(f("left") + t.x * 126 * d * z, f("top") + t.y * 78 * d * z, f("left") + (t.x * 126 + 96) * d * z, f("top") + (t.y * 78 + if (t.kind.ins.size > 2) 68 else 44) * d * z) }
            fun touch(t: app.frame.comp.Tile) { shot(a, "comp-now"); val b = box(t); drag(board, b.centerX(), b.centerY(), b.centerX(), b.centerY()); idle() }
            press("Composite page"); shot(a, "comp-start"); assertTrue(words(), "Green screen" in words())
            press("Green screen"); shot(a, "comp-green"); assertEquals(4, comp().tiles.size)
            // A garbage mask goes into the input for what to leave out.
            press("+ Tile"); assertTrue("Oval mask" in words()); press("Oval mask"); press("Leave out what is inside"); shot(a, "comp-mask")
            val key = tile(app.frame.comp.Kind.CHROMA); val mask = tile(app.frame.comp.Kind.MASK); assertEquals(mask.id, key.input(2)); assertEquals(Shape.ELLIPSE, v.layer?.shape)
            val r = v.picture; drag(v, r.centerX(), r.centerY(), r.centerX() + r.width() * .2f, r.centerY()); idle(); assertEquals(.7f, tile(app.frame.comp.Kind.MASK).layer(0).cx, .01f)
            // Keyframes for the area: another frame, another place.
            press("◇  Let the area change over time"); go(1_000_000); drag(v, r.left + .7f * r.width(), r.centerY(), r.left + .5f * r.width(), r.centerY()); idle()
            val keys = tile(app.frame.comp.Kind.MASK).keys.getValue("shape").keys; assertEquals(2, keys.size); assertEquals(1_000_000L, keys[1].us); assertEquals(.6f, tile(app.frame.comp.Kind.MASK).layer(500_000).cx, .02f); shot(a, "comp-roto")
            // Wires by finger: taken off the input and led back.
            press("More for the composite"); press("Tidy up"); shot(a, "comp-tidy"); run { val m = box(tile(app.frame.comp.Kind.MASK)); val k = box(tile(app.frame.comp.Kind.CHROMA)); val y = k.top + k.height() * 3 / 5
                drag(board, k.left - 2, y, k.left - 2, k.top - 400); idle(); assertNull(tile(app.frame.comp.Kind.CHROMA).input(2)); drag(board, m.right + 2, m.centerY(), k.left, y); idle(); org.robolectric.shadows.ShadowAlertDialog.getLatestDialog().let { d -> Shadows.shadowOf(d as android.app.AlertDialog).clickOnItem(2) }; idle(); assertEquals(mask.id, tile(app.frame.comp.Kind.CHROMA).input(2)) }
            // A label that goes along with a tracker.
            touch(comp().out); press("+ Tile"); press("Text"); press("Over the picture"); shot(a, "comp-text"); assertEquals(app.frame.comp.Kind.MERGE, comp()[comp().out.input(0)]!!.kind)
            press("A new tracker"); assertEquals(tile(app.frame.comp.Kind.TRACK).id, tile(app.frame.comp.Kind.TEXT).along?.tile); shot(a, "comp-tracker")
            go(0); val u = v.picture; val l = v.layer!!; drag(v, u.left + l.cx * u.width(), u.top + l.cy * u.height(), u.left + .8f * u.height(), u.centerY()); idle(); press("Track")
            val service = Robolectric.buildService(JobService::class.java).create(); service.get().onStartCommand(null, 0, 1); until("tracked") { "Tracked through the whole clip." in words() }; shot(a, "comp-tracked")
            assertTrue(tile(app.frame.comp.Kind.TRACK).track != 0); go(1_000_000); assertEquals("the box goes along", .1, a.comps.move().m[2], .01)
            // Paint, only in this frame.
            press("+ Tile"); press("Paint"); press("Only in this one"); press("Draw in the picture"); val n = v.picture; drag(v, n.left + n.width() * .2f, n.centerY(), n.left + n.width() * .8f, n.centerY()); idle(); shot(a, "comp-paint")
            tile(app.frame.comp.Kind.PAINT).strokes.single().let { q -> assertEquals(1_000_000L, q.from); assertTrue(q.to in 1_030_000..1_050_000); assertEquals(.2f, q.points[0], .01f); assertEquals(.8f, q.points[q.points.size - 2], .01f) }; press("Drawing. Tap here to stop")
            // A transform with a keyframe on its size and the curve of it.
            press("+ Tile"); press("Transform"); press("Keyframe for Size"); go(2_000_000); val z = all(a.window.decorView).filterIsInstance<Slider>().first { it.contentDescription.startsWith("Size") && it.isShown }; drag(z, z.width * .2f, z.height * .7f, z.width * .5f, z.height * .7f); idle()
            assertEquals(2, tile(app.frame.comp.Kind.MOVE).keys.getValue("size").keys.size); shot(a, "comp-curve"); assertTrue(all(a.window.decorView).filterIsInstance<KeysView>().any { it.contentDescription?.startsWith("Curve of Size") == true })
            // Kept as a template and used on the second clip.
            val saved = p.document; assertEquals(saved, Document.fromJson(org.json.JSONObject(saved.toJson().toString())))
            press("Templates…"); press("This composite as a template…"); press("OK"); assertEquals(1, p.comps.size)
            val second = p.segments[1]; go(second.startUs + 10_000); assertNull(second.comp); shot(a, "comp-second"); press("Composite 1"); val new = p.segments[1].comp!!; shot(a, "comp-used")
            assertEquals(comp().tiles.map { it.kind }, new.tiles.map { it.kind }); assertEquals(0, new.tiles.sumOf { it.track }); assertEquals(second.mediaTime(second.startUs), new.tiles.first { it.kind == app.frame.comp.Kind.MASK }.keys.getValue("shape").keys[0].us - p.segments[0].let { keys[0].us - it.mediaTime(it.startUs) })
            press("Remove…"); press("Take off"); assertNull(p.segments[1].comp)
            service.destroy()
        }
        app.frame.motion.Watch.look = was
    }
}
