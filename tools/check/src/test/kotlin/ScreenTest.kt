import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.frame.Document
import app.frame.Media
import app.frame.Segment
import app.frame.Project
import app.frame.color.*
import app.frame.media.VideoInfo
import app.frame.ui.*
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
    private fun tab(a: MainActivity, s: String) = all(a.window.decorView).first { it is TextView && it.text == s }.performClick()
    private fun drag(v: View, x0: Float, y0: Float, x1: Float, y1: Float) {
        for ((i, act) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).withIndex()) {
            val k = min(i, 2) / 2f
            v.dispatchTouchEvent(MotionEvent.obtain(0L, i * 16L, act, x0 + (x1 - x0) * k, y0 + (y1 - y0) * k, 0))
        }
    }
    private fun info(w: Int, h: Int, fps: Double, sec: Double, codec: String, chroma: String, full: Boolean, rot: Int = 0) =
        VideoInfo(w, h, fps, (sec * 1e6).toLong(), codec, 10, chroma, full, !full, rot, true)
    private fun seed(p: Project) = p.change { Document(listOf(
        Media("a", "content://x/1", "C1070.MP4", info(3840, 2160, 25.0, 3.0, "H.265", "4:2:2", true), proxy = true, ready = true),
        Media("b", "content://x/2", "20261224_1201.mp4", info(3840, 2160, 30.0, 6.0, "H.265", "4:2:0", false), ready = true, log = Log.SAMSUNG))).withSegments(
        listOf(Segment("s1", "a"), Segment("s2", "b"))) }
    private fun find(a: MainActivity, d: String) = all(a.window.decorView).first { it.contentDescription == d }
    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()
    private fun fakeScopes(a: MainActivity) {
        val px = ByteArray(256 * 144 * 4)
        for (y in 0 until 144) for (x in 0 until 256) { val i = (y * 256 + x) * 4; val t = .15 + .6 * x / 256 + .1 * sin(y / 9.0)
            px[i] = (t * 270).coerceIn(0.0, 255.0).toInt().toByte(); px[i + 1] = (t * 220).coerceIn(0.0, 255.0).toInt().toByte(); px[i + 2] = (t * 170 + y / 4).coerceIn(0.0, 255.0).toInt().toByte(); px[i + 3] = -1 }
        all(a.window.decorView).filterIsInstance<ScopeView>().forEach { it.update(px, 256, 144) }
    }

    private fun thumbs(p: Project) { for ((id, c) in listOf("a" to 0xff8a6a4a.toInt(), "b" to 0xff4a6a8a.toInt())) { val b = Bitmap.createBitmap(200, 112, Bitmap.Config.ARGB_8888); b.eraseColor(c); p.thumbFile(id).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) } } }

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

            // Timeline: move the playhead 1 s in, split, and both halves keep the grade.
            val t = all(a.window.decorView).filterIsInstance<Track>().first(); val s = 60 * a.resources.displayMetrics.density
            drag(t, t.width * .7f, 80f, t.width * .7f - s, 80f)
            find(a, "Split at the playhead").performClick(); idle()
            assertEquals(3, p.segments.size); assertEquals(1_000_000.0, p.segments[0].outUs.toDouble(), 41_000.0); assertEquals(p.segments[0].outUs, p.segments[1].inUs); assertEquals(g(0), g(1))
            find(a, "Edit page").performClick(); idle(); shot(a, "edit")
            // The playhead now selects the second half. Pull its end in by half a second.
            val edge = t.width / 2f + 2 * s
            drag(t, edge, 80f, edge - s / 2, 80f); idle()
            assertEquals(2_500_000.0, p.segments[1].outUs.toDouble(), 41_000.0); assertEquals(1_000_000.0, p.segments[1].inUs.toDouble(), 41_000.0)
            tab(a, "Move later"); idle(); assertEquals(listOf("a", "b", "a"), p.segments.map { it.media })
            find(a, "Delete this piece").performClick(); idle(); assertEquals(listOf("a", "b"), p.segments.map { it.media })
            find(a, "Undo").performClick(); idle(); assertEquals(3, p.segments.size)
            find(a, "Undo").performClick(); idle(); assertEquals(listOf("a", "a", "b"), p.segments.map { it.media })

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
            tab(a, "Limit to that color"); idle(); shot(a, "masks3")
            tab(a, "Look"); idle(); shot(a, "look")
            for (n in listOf("Media", "Cut", "Audio", "Deliver")) { find(a, "$n page").performClick(); idle(); shot(a, "page-$n") }
            assertTrue(all(a.window.decorView).any { it is TextView && it.isShown && it.text == "Full size, 3840×2160" })
            for (x in p.segments) assertEquals(x.grade, Grade.fromJson(org.json.JSONObject(x.grade.toJson().toString())))
        }
    }

    @Test fun readsVersion01Projects() {
        val dir = File(org.robolectric.RuntimeEnvironment.getApplication().filesDir, "project").apply { mkdirs() }
        val g = """{"lift":[0.1,0.2,0.3],"exposure":0.5,"gamut":"S_GAMUT3","expandLevels":true,"look":"LUT","lut":"x","curves":[[0,0,1,1],[0,0,1,1],[0,0.1,1,1],[0,0,1,1]]}"""
        File(dir, "project.json").writeText("""{"clips":[{"id":"q","uri":"content://1","name":"C1070.MP4","info":${info(3840, 2160, 25.0, 3.0, "H.265", "4:2:2", true).toJson()},"proxy":true,"ready":true,"grade":$g}]}""")
        File(dir, "q.mp4").writeText("proxy")
        val k = open(dir)
        assertEquals(Log.SLOG3, k.media[0].log); assertEquals(Levels.EXPAND, k.media[0].levels); assertTrue(k.media[0].proxy)
        assertEquals(3_000_000L, k.segments[0].outUs); assertEquals(.3f, k.segments[0].grade.lift.master); assertEquals(.1f, k.segments[0].grade.curves[2].points[0].second); assertTrue(k.segments[0].grade.lutSLog3)
    }

    /** The Samsung clip that looked tiny in 0.2: shot upright, second on a timeline that starts with a wide clip. */
    @Test fun uprightClipsGetABigPicture() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p)
            p.change { Document(listOf(Media("a", "u", "C1070.MP4", info(3840, 2160, 25.0, 3.0, "H.265", "4:2:2", true), ready = true),
                Media("b", "u", "20261219_081917.mp4", info(3840, 2160, 24.0, 6.0, "H.265", "4:2:0", false, 90), ready = true, log = Log.SAMSUNG))).withSegments(listOf(Segment("s1", "a"), Segment("s2", "b"))) }
            idle(); fakeScopes(a)
            val t = all(a.window.decorView).filterIsInstance<Track>().first(); val s = 60 * a.resources.displayMetrics.density
            val m = all(a.window.decorView).filterIsInstance<ShapeView>().first()
            tab(a, "Masks"); tab(a, "+ Mask"); idle(); val wide = m.picture.width()
            assertEquals("a wide clip spans the screen", m.width.toFloat(), wide, 2f)
            drag(t, t.width * .7f, 80f, t.width * .7f - 4 * s, 80f); idle(); tab(a, "+ Mask"); idle(); shot(a, "upright")
            assertTrue("${m.picture} in ${m.width}x${m.height}", m.picture.width() > m.width * .5f); assertTrue("the timeline stays in reach", t.isShown); tab(a, "Wheels"); idle(); shot(a, "upright-wheels"); tab(a, "Masks"); idle()
            find(a, "Grade on").performClick(); idle(); shot(a, "upright-off"); assertTrue(find(a, "Grade off").isShown); assertEquals("only the view changes", 1, p.segments[1].grade.layers.size); find(a, "Grade off").performClick()
            find(a, "Full screen").performClick(); idle(); shot(a, "upright-full"); assertFalse(find(a, "Edit page").isShown); assertTrue(m.height > 1900)
            find(a, "Leave full screen").performClick(); idle(); find(a, "Scopes off").performClick(); idle(); assertTrue(t.isShown); shot(a, "upright-scopes")
        }
    }

    private fun open(dir: File) = Project::class.java.getDeclaredConstructor(File::class.java).also { it.isAccessible = true }.newInstance(dir)

    @Test fun nothingIsLostWhenTheAppDies() {
        val dir = File(org.robolectric.RuntimeEnvironment.getApplication().filesDir, "p2").apply { mkdirs() }; val file = File(dir, "project.json")
        val one = open(dir); seed(one); File(dir, "a.mp4").writeText("proxy"); one.flush()
        val two = open(dir); assertEquals(one.document, two.document); assertNull(two.notice); assertFalse(two.canUndo)
        // An edit is on disk without anyone asking.
        two.change { d -> d.withSegments(d.segments.map { it.with(Grade(exposure = 1f)) }) }
        val until = System.currentTimeMillis() + 5000; while (!file.readText().contains("\"exposure\":1") && System.currentTimeMillis() < until) Thread.sleep(5)
        val three = open(dir); assertEquals(two.document, three.document)
        // A file cut short goes back to the last one that opened well, and is kept.
        val whole = file.readBytes(); file.writeBytes(whole.copyOf(whole.size / 2))
        val four = open(dir); assertEquals(three.document, four.document); assertTrue(four.notice!!.contains("went back")); assertTrue(dir.list()!!.any { it.startsWith("project-unreadable") })
        // A missing proxy is made again, and files nobody uses are cleared away.
        four.flush(); four.change { it.withSegments(it.segments) }; File(dir, "a.mp4").delete(); File(dir, "old.mp4").writeText("x")
        file.writeText(four.document.toJson().toString()); val five = open(dir); assertFalse(five["a"]!!.ready); assertTrue(five["b"]!!.ready); assertFalse(File(dir, "old.mp4").exists())
        file.writeText("""{"version":99}"""); assertTrue(open(dir).notice!!.contains("newer version"))
    }

    @Test @Config(qualifiers = "w891dp-h412dp-land-420dpi") fun landscape() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); thumbs(p); seed(p); idle(); fakeScopes(a); shot(a, "land-wheels")
            tab(a, "Masks"); idle(); tab(a, "+ Mask"); idle(); shot(a, "land-masks")
        }
    }
}
