import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.frame.*
import app.frame.color.*
import app.frame.ui.MainActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Goes through every page at the size of a phone and keeps a picture of each. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [36], qualifiers = "w384dp-h832dp-port-560dpi")
class PagesTest {
    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun shot(a: MainActivity, n: String) { val w = a.window.decorView; val b = Bitmap.createBitmap(w.width, w.height, Bitmap.Config.ARGB_8888); w.draw(Canvas(b)); File("/tmp/shots").mkdirs(); File("/tmp/shots/page-$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    @Test fun everyPage() {
        Robolectric.buildActivity(MainActivity::class.java).setup().visible().use { c ->
            val a = c.get(); val p = Project.get(a)
            for ((id, k) in listOf("a" to 0xff8a6a4a.toInt(), "b" to 0xff4a6a8a.toInt())) { val b = Bitmap.createBitmap(200, 112, Bitmap.Config.ARGB_8888); b.eraseColor(k); p.thumbFile(id).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
            p.change { Document(listOf(Media("a", "content://x/1", "C1070.MP4", app.frame.media.VideoInfo(3840, 2160, 25.0, 3_000_000, "H.265", 10, "4:2:2", true, false, 0, true), proxy = true, ready = true),
                Media("b", "content://x/2", "20261224_1201.mp4", app.frame.media.VideoInfo(3840, 2160, 30.0, 6_000_000, "H.265", 10, "4:2:0", false, true, 0, true), ready = true, log = Log.SAMSUNG))).withSegments(listOf(Segment("s1", "a"), Segment("s2", "b"))) }
            idle()
            fun press(s: String) { val v = all(a.window.decorView).lastOrNull { it.isShown && (it.contentDescription?.toString() == s || (it as? TextView)?.text?.toString() == s) }; checkNotNull(v) { "$s in ${all(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text }}" }; generateSequence(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle() }
            press("Media page"); shot(a, "media"); press("Bins"); shot(a, "media-bins"); press("Close"); all(a.window.decorView).first { it.isShown && it.contentDescription?.startsWith("C1070.MP4") == true }.performClick(); idle(); shot(a, "media-clip"); press("More for this clip"); shot(a, "media-more"); press("Close"); press("Edit page"); shot(a, "edit"); press("Add"); shot(a, "edit-add"); press("Close"); a.chosen = setOf("s1", "s1.a"); a.show(); idle(); shot(a, "edit-clip")
            press("Motion"); shot(a, "edit-motion"); press("Speed"); shot(a, "edit-speed"); press("Sound"); shot(a, "edit-sound"); press("Effects"); shot(a, "edit-effects"); press("Effects"); press("More for this clip"); shot(a, "edit-more"); press("Close")
            press("Color page"); shot(a, "color-wheels"); press("Nodes"); shot(a, "color-nodes"); press("Adjust"); shot(a, "color-adjust"); press("Curves"); shot(a, "color-curves"); press("Masks"); press("+ Mask"); shot(a, "color-masks"); press("More color tools"); shot(a, "color-more"); press("Look"); shot(a, "color-look")
            press("Scopes off"); press("Wheels"); shot(a, "color-scopes"); press("Scopes on"); press("View"); shot(a, "color-view"); press("Close")
            press("Composite page"); shot(a, "comp"); press("Label that goes along"); shot(a, "comp-label"); press("+ Tile"); org.robolectric.shadows.ShadowDialog.getLatestDialog().dismiss(); press("More for the composite"); press("Close"); press("Audio page"); shot(a, "audio"); press("Effects of A1"); shot(a, "audio-track"); press("Deliver page"); shot(a, "deliver")
        }
    }
}
