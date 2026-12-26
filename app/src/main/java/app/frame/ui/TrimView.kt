package app.frame.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.frame.Media
import app.frame.Segment
import app.frame.adjusts
import app.frame.line
import app.frame.made
import app.frame.seen
import app.frame.sheets
import app.frame.Timeline
import app.frame.color.YuvToCode
import app.frame.media.FfmpegSource
import app.frame.media.PROXY_YUV
import app.frame.media.Playable
import app.frame.media.cameraYuv
import java.util.concurrent.Executors

/** The two frames that a trim is about, side by side: usually the last one before the cut and the first one after it. */
@SuppressLint("ViewConstructor")
class TrimView(private val a: MainActivity) : LinearLayout(a) {
    /** A frame to show: a piece at a time of the timeline. */
    data class Side(val s: Segment, val us: Long, val what: String)
    private class Cell(val picture: ImageView, val label: TextView)
    private class Open(val media: String, val file: android.os.ParcelFileDescriptor, val src: FfmpegSource, val yuv: YuvToCode) { fun close() { src.close(); file.close() } }
    private val reader = Executors.newSingleThreadExecutor()
    /** Clips that were read last. Only used by the thread that reads. */
    private val open = ArrayList<Open>()
    @Volatile private var ticket = 0
    private val cells = List(2) { i -> Cell(ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(0xFF000000.toInt()) }, a.words("", 12f).apply { gravity = Gravity.CENTER; maxLines = 1 }).also { c ->
        addView(LinearLayout(a).apply { orientation = VERTICAL; addView(c.picture, LayoutParams(MATCH_PARENT, 0, 1f)); addView(c.label, MATCH_PARENT, WRAP_CONTENT); setPadding(a.dp(2), a.dp(44), a.dp(2), a.dp(6)) }, LayoutParams(0, MATCH_PARENT, 1f)) } }
    init { setBackgroundColor(0xFF000000.toInt()); visibility = View.GONE; contentDescription = "Frames at the cut" }

    fun show(t: Timeline, sides: List<Side?>) {
        val mine = ++ticket
        removeCallbacks(leave)
        visibility = View.VISIBLE
        sides.forEachIndexed { i, s -> cells[i].label.text = if (s == null) "No clip here" else "${s.what}  ${timecode(s.s.mediaTime(s.us), a.project.of(s.s)?.info?.fps ?: 25.0)}"; if (s == null) cells[i].picture.setImageBitmap(null) }
        reader.execute {
            sides.forEachIndexed { i, s ->
                if (mine != ticket) return@execute
                val m = s?.let { a.project.of(it.s) } ?: return@forEachIndexed
                val b = runCatching { read(t, s, m) }.getOrNull() ?: return@forEachIndexed
                a.runOnUiThread { if (mine == ticket) cells[i].picture.setImageBitmap(b) }
            }
        }
    }

    private fun read(t: Timeline, s: Side, m: Media): Bitmap? {
        if (s.s.made) {
            // What is on top inside of a compound clip.
            fun top(l: List<app.frame.Sheet>): app.frame.Sheet? = l.seen(s.us).lastOrNull { !it.s.adjusts }?.let { if (it.s.line == null) it else top(it.inside) }
            val x = a.project.document.sheets(t).firstOrNull { it.s.id == s.s.id }?.let { top(it.inside) }?.takeIf { !it.s.made } ?: return null
            return read(x.s, x.m, s.us) { file -> x.recipe(s.us, a.project.motions::get, file, cube = a.project::cube) }
        }
        return read(s.s, m, s.us) { file -> t.recipe(s.s, m, s.us, a.project.motions::get, file, cube = a.project::cube) }
    }

    private fun read(s: Segment, m: Media, us: Long, recipe: (Long) -> app.frame.color.Recipe): Bitmap? {
        val key = "${m.id} ${m.proxy} ${m.proxySide}"
        val o = open.firstOrNull { it.media == key } ?: run {
            val fd = a.project.picture(m); val src = try { FfmpegSource("", fd.fd) } catch (e: Throwable) { fd.close(); throw e }
            Open(key, fd, src, if (m.proxy) PROXY_YUV else cameraYuv(src.info))
        }
        open.remove(o); open += o; while (open.size > 2) open.removeAt(0).close()
        o.src.seek(Playable.aim(s, us, m.info!!.fps))
        val f = o.src.next() ?: return null
        val (w, h) = m.shape; val k = 640f / maxOf(w, h)
        return a.preview.develop(f, o.yuv, recipe(f.timeUs), m.info.rotation, (w * k).toInt(), (h * k).toInt())
    }

    private val leave = Runnable { visibility = View.GONE; cells.forEach { it.picture.setImageBitmap(null) }; val mine = ++ticket; reader.execute { if (mine == ticket) { open.forEach { it.close() }; open.clear() } } }
    /** Stays for a moment after the finger is gone, to see where the cut ended up. */
    fun hide() { removeCallbacks(leave); if (visibility == View.VISIBLE) postDelayed(leave, 700) }
    fun release() { ticket++; reader.execute { open.forEach { it.close() }; open.clear() }; reader.shutdown() }
}
