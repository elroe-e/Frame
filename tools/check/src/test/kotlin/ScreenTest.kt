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
import app.frame.media.*
import app.frame.Bin
import app.frame.Filter
import app.frame.Take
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
            // Every page gives the clip all the room there is, and two fingers enlarge it without touching the mask.
            find(a, "Edit page").performClick(); idle(); shot(a, "upright-edit"); assertEquals(m.height.toFloat(), m.picture.height(), 2f); find(a, "Color page").performClick(); idle()
            val v = all(a.window.decorView).filterIsInstance<Viewer>().first(); val before = p.segments[1].grade; val w0 = m.picture.width()
            pinch(v, 240f, 520f); idle(); assertTrue("${m.picture.width()} from $w0", m.picture.width() > w0 * 1.6f); assertEquals(before, p.segments[1].grade); shot(a, "upright-zoom")
            assertTrue(m.picture.left <= 0 && m.picture.right >= m.width)
            all(a.window.decorView).first { it.contentDescription?.startsWith("Zoomed in") == true }.performClick(); idle(); assertEquals(w0, m.picture.width(), 1f)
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

    @Test fun mediaPageHoldsFiftyClips() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a); disk(); val names = listOf("Sony ZV-E1", "Sony ILCE-7M4")
            find(a, "Media page").performClick(); idle(); shot(a, "media-empty")
            val clips = List(50) { i -> Media("m$i", if (i == 4) "content://disk/document/%2Fgone" else "content://disk/document/%2Ftmp%2Fclips%2Fr.mov", "C10${10 + i}.MP4", info(3840, 2160, 25.0, 3.0 + i, "H.265", if (i % 2 == 0) "4:2:2" else "4:2:0", true, if (i == 3) 90 else 0), ready = i % 2 == 1, notes = mapOf("Camera" to names[i % 2], "Lens" to "FE 24-70mm F2.8 GM II"), log = if (i % 5 == 0) Log.SAMSUNG else Log.SLOG3_CINE) } +
                Media("w", "content://disk/document/%2Ftmp%2Fclips%2Fr.mov", "ZOOM0001.WAV", VideoInfo(0, 0, 25.0, 60_000_000, "pcm_s24le 48.0 kHz", 0, "", false, false, 0, true), ready = true, soundOnly = true, notes = emptyMap())
            for (i in 0 until 50) { val w = if (i == 3) 180 else 320; val b = Bitmap.createBitmap(w, if (i == 3) 320 else 180, Bitmap.Config.ARGB_8888); b.eraseColor(android.graphics.Color.HSVToColor(floatArrayOf(i * 7f, .4f, .5f))); p.thumbFile("m$i").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
            Bitmap.createBitmap(2400, 134, Bitmap.Config.ARGB_8888).let { b -> val q = Canvas(b); for (k in 0 until 10) { q.save(); q.clipRect(k * 240, 0, k * 240 + 240, 134); q.drawColor(android.graphics.Color.HSVToColor(floatArrayOf(k * 36f, .9f, .9f))); q.restore() }; p.stripFile("m1").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
            p.change { it.copy(media = clips).withSegments(listOf(Segment("s", "m1"))) }; idle(); idle()
            fun tiles() = all(a.window.decorView).filterIsInstance<ClipTile>().filter { it.isShown }
            val grid = all(a.window.decorView).filterIsInstance<android.widget.GridView>().first()
            assertEquals(51, grid.adapter.count); assertTrue("${tiles().size}", tiles().size in 4..20)
            find(a, "Media page").performClick(); Thread.sleep(400); idle(); assertEquals(listOf("", "", "", "", "File missing"), tiles().map { it.problem }.take(5)); shot(a, "media")

            // Tap, rate, tag.
            tiles()[1].performClick(); idle(); find(a, "Rate 4").performClick(); tab(a, "Good"); idle(); assertTrue(find(a, "Position in the clip").isShown)
            assertEquals(4, p["m1"]!!.rating); assertEquals(Take.GOOD, p["m1"]!!.take); shot(a, "media-chosen")
            assertFalse("the timeline makes room", all(a.window.decorView).filterIsInstance<Track>().first().isShown)
            find(a, "Rate 4").performClick(); idle(); assertEquals(0, p["m1"]!!.rating); find(a, "Undo").performClick(); idle(); assertEquals(4, p["m1"]!!.rating)
            // Drag across a thumbnail.
            val t = tiles()[1]; val opened = t.chosen
            for ((n, act) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE).withIndex()) t.dispatchTouchEvent(MotionEvent.obtain(0L, n * 16L, act, t.width * (.1f + .3f * n), 60f, 0))
            shot(a, "media-scrub"); t.dispatchTouchEvent(MotionEvent.obtain(0L, 60L, MotionEvent.ACTION_UP, t.width * .7f, 60f, 0)); idle(); assertEquals(opened, t.chosen)
            // Several at once, onto the timeline.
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
            assertFalse(find(a, "Position in the clip").isShown); find(a, "Color page").performClick(); idle(); assertTrue(all(a.window.decorView).filterIsInstance<Track>().first().isShown); assertEquals(3, p.segments.size)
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
}
