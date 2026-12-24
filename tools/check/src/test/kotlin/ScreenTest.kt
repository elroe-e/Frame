import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.frame.Clip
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
    private fun seed(p: Project) = p.edit { listOf(
        Clip("a", "content://x/1", "C0042.MP4", VideoInfo(3840, 2160, 23.976, 42_500_000, "H.265", 10, "4:2:2", true, false, 0, true), proxy = true, ready = true),
        Clip("b", "content://x/2", "C0043.MP4", VideoInfo(3840, 2160, 50.0, 12_000_000, "H.264", 10, "4:2:2", true, false, 0, true), error = "No frames could be read from this clip.", ready = false)) }

    private fun fakeScopes(a: MainActivity) {
        val px = ByteArray(256 * 144 * 4)
        for (y in 0 until 144) for (x in 0 until 256) { val i = (y * 256 + x) * 4; val t = .15 + .6 * x / 256 + .1 * sin(y / 9.0)
            px[i] = (t * 270).coerceIn(0.0, 255.0).toInt().toByte(); px[i + 1] = (t * 220).coerceIn(0.0, 255.0).toInt().toByte(); px[i + 2] = (t * 170 + y / 4).coerceIn(0.0, 255.0).toInt().toByte(); px[i + 3] = -1 }
        all(a.window.decorView).filterIsInstance<ScopeView>().forEach { it.update(px, 256, 144) }
    }

    @Test fun portrait() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); shot(a, "empty")
            val p = Project.get(a); seed(p)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            all(a.window.decorView).first { it.contentDescription == "C0042.MP4" }.performClick()
            fakeScopes(a)
            val w = all(a.window.decorView).filterIsInstance<WheelView>()
            assertEquals(4, w.size); assertTrue("wheels are on screen", w.all { it.width > 200 && it.height > 200 })
            drag(w[2], w[2].width / 2f, w[2].height / 2f, w[2].width / 2f + 90, w[2].height / 2f - 60)
            drag(w[0], w[0].width / 2f, w[0].height - 20f, w[0].width / 2f - 90, w[0].height - 20f)
            assertTrue(p["a"]!!.grade.gain.x > .05f && p["a"]!!.grade.gain.y > .05f); assertTrue(p["a"]!!.grade.lift.master < -.05f)
            shot(a, "wheels")
            all(a.window.decorView).first { it.contentDescription == "Undo" }.performClick()
            assertEquals(0f, p["a"]!!.grade.lift.master); assertTrue(p["a"]!!.grade.gain.x > 0)
            all(a.window.decorView).first { it.contentDescription == "Redo" }.performClick()
            assertTrue(p["a"]!!.grade.lift.master < 0)
            tab(a, "Adjust"); shot(a, "adjust0")
            val s = all(a.window.decorView).filterIsInstance<Slider>().first(); drag(s, 300f, 90f, 500f, 92f)
            assertTrue(p["a"]!!.grade.exposure > .5f); shot(a, "adjust")
            tab(a, "Curves"); shot(a, "curves0")
            val v = all(a.window.decorView).filterIsInstance<CurveView>().first()
            drag(v, v.width * .7f, v.height * .5f, v.width * .7f, v.height * .2f)
            assertEquals(3, p["a"]!!.grade.curves[0].points.size); shot(a, "curves")
            tab(a, "Look"); shot(a, "look")
            tab(a, "S-Gamut3"); assertEquals(Gamut.S_GAMUT3, p["a"]!!.grade.gamut)
            // Saved to disk and read back the same.
            val g = p["a"]!!.grade; assertEquals(g, Grade.fromJson(org.json.JSONObject(g.toJson().toString())))
            all(a.window.decorView).first { it.contentDescription == "C0043.MP4" }.performClick(); shot(a, "error")
        }
    }

    @Test @Config(qualifiers = "w891dp-h412dp-land-420dpi") fun landscape() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); seed(Project.get(a)); shadowOf(android.os.Looper.getMainLooper()).idle()
            all(a.window.decorView).first { it.contentDescription == "C0042.MP4" }.performClick(); fakeScopes(a); shot(a, "land-wheels")
            tab(a, "Curves"); shot(a, "land-curves0"); shot(a, "land-curves")
        }
    }
}
