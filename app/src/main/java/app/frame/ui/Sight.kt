package app.frame.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.PopupMenu
import app.frame.color.Master
import app.frame.gl.Exposure
import app.frame.gl.Meter
import app.frame.gl.Watch

/** What helps to judge the picture on the Color page and in full screen. It is a matter of this phone, not of the project, and never reaches an export. */
class Sight(private val a: Activity, private val changed: () -> Unit) {
    private val kept = a.getSharedPreferences("sight", Context.MODE_PRIVATE)
    private fun flag(n: String, on: Boolean = false) = kept.getBoolean(n, on)
    private fun flip(n: String, on: Boolean = false) = kept.edit().putBoolean(n, !flag(n, on)).apply()

    val falseColor get() = flag("false")
    val safe get() = flag("safe")
    val large get() = flag("large")
    val outside get() = flag("outside", true)
    /** Which step of [steps] the stripes start at, or -1. */
    private val zebra get() = kept.getInt("zebra", -1)
    /** The shape whose edges are drawn, as in [SHAPES]. */
    val shape get() = SHAPES.firstOrNull { it.first == kept.getString("shape", null) }
    val any get() = falseColor || safe || zebra >= 0 || shape != null
    fun meter(i: Int) = Meter.entries.firstOrNull { it.name == kept.getString("meter$i", null) } ?: if (i == 0) Meter.PARADE else Meter.VECTOR
    fun choose(i: Int, m: Meter) { kept.edit().putString("meter$i", m.name).apply(); changed() }

    /** Where stripes can start: a share of the signal in normal video, and nits in HDR. */
    private fun steps(m: Master, peak: Int) = if (!m.hdr) listOf(.7f to "70%", .9f to "90%", .95f to "95%", .995f to "Clipped only") else listOf(203f to "203 nits, white paper", 400f to "400 nits", 600f to "600 nits", peak * .97f to "The peak, $peak nits")
    /** [hdr] says whether the screen shows HDR now. Otherwise everything goes by the normal picture. */
    fun watch(m: Master, peak: Int, hdr: Boolean): Watch { val now = if (hdr) m else Master.SDR
        return Watch(if (falseColor) bands(now, peak) else emptyList(), steps(now, peak).getOrNull(zebra)?.first ?: 0f) }
    fun bands(m: Master, peak: Int) = if (m.hdr) Exposure.hdr(peak) else Exposure.NORMAL

    fun menu(at: View, m: Master, peak: Int) = PopupMenu(a, at).apply {
        fun android.view.Menu.tick(s: String, on: Boolean, f: () -> Unit) = add(s).apply { isCheckable = true; isChecked = on }.setOnMenuItemClickListener { f(); changed(); true }
        menu.tick("False color", falseColor) { flip("false") }
        menu.addSubMenu("Stripes on highlights").apply { tick("Off", zebra < 0) { kept.edit().remove("zebra").apply() }; steps(m, peak).forEachIndexed { i, (_, n) -> tick(if (m.hdr || i == 3) n else "From $n", zebra == i) { kept.edit().putInt("zebra", i).apply() } } }
        menu.addSubMenu("Frame lines").apply { tick("Off", shape == null) { kept.edit().remove("shape").apply() }; for ((n, _) in SHAPES) tick(n, shape?.first == n) { kept.edit().putString("shape", n).apply() } }
        menu.tick("Safe areas", safe) { flip("safe") }
        menu.tick("Larger scopes", large) { flip("large") }
        menu.tick("Picture alone on a connected screen", outside) { flip("outside", true) }
        show()
    }

    companion object { val SHAPES = listOf("2.39:1" to 2.39f, "2:1" to 2f, "1.85:1" to 1.85f, "16:9" to 16 / 9f, "1:1" to 1f, "4:5" to .8f, "9:16" to 9 / 16f) }
}

/** Lines over the picture for what other screens and shapes may cut off, and what false colors stand for. */
@SuppressLint("ViewConstructor")
class GuideView(c: Context) : Control(c) {
    /** Where the picture is in the view. */
    var picture = RectF()
        set(v) { if (field != v) { field = v; invalidate() } }
    var safe = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var shape: Float? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    var bands: List<Exposure.Band> = emptyList()
        set(v) { if (field !== v) { field = v; invalidate() } }
    /** The corners of a picture that fingers can move, one after another around it, or null. */
    var outline: FloatArray? = null
        set(v) { if (!field.contentEquals(v)) { field = v; invalidate() } }
    private val box = RectF()

    override fun onDraw(c: Canvas) {
        if (picture.isEmpty) return
        outline?.let { o -> line.color = Ui.ACCENT; line.strokeWidth = 1.5f * d; for (i in 0..3) c.drawLine(o[i * 2], o[i * 2 + 1], o[(i * 2 + 2) % 8], o[(i * 2 + 3) % 8], line); fill.color = Ui.ACCENT; for (i in 0..3) c.drawCircle(o[i * 2], o[i * 2 + 1], 4 * d, fill) }
        fun frame(w: Float, h: Float, color: Int) { box.set(picture.centerX() - w / 2, picture.centerY() - h / 2, picture.centerX() + w / 2, picture.centerY() + h / 2)
            line.color = 0x90000000.toInt(); line.strokeWidth = 3 * d; c.drawRect(box, line); line.color = color; line.strokeWidth = d; c.drawRect(box, line) }
        if (safe) { // SMPTE ST 2046-1
            frame(picture.width() * .93f, picture.height() * .93f, 0xC0FFFFFF.toInt()); frame(picture.width() * .9f, picture.height() * .9f, 0x80FFFFFF.toInt())
        }
        shape?.let { s -> val k = minOf(picture.width() / s, picture.height()); frame(k * s, k, Ui.ACCENT) }
        val l = bands.filter { it.color != null }
        if (l.isEmpty()) return
        // The colors that are explained, in columns along the top.
        text.textSize = 10 * d
        val step = 14 * d; val rows = 4; val wide = l.maxOf { text.measureText(it.label) } + 20 * d
        fill.color = 0xA0101012.toInt(); c.drawRoundRect(6 * d, 6 * d, 6 * d + wide * ((l.size + rows - 1) / rows) + 6 * d, 6 * d + rows * step + 6 * d, 6 * d, 6 * d, fill)
        l.forEachIndexed { i, b -> val x = 12 * d + i / rows * wide; val y = 10 * d + i % rows * step
            fill.color = b.color!! or (255 shl 24); c.drawRect(x, y + d, x + 9 * d, y + 10 * d, fill); label(c, b.label, x + 13 * d, y + 9.5f * d, Ui.TEXT) }
    }
}

/** Shows the picture without any controls on a screen that is connected to the phone. */
class Outside(private val a: Activity, private val preview: Preview) : DisplayManager.DisplayListener {
    private val screens = a.getSystemService(DisplayManager::class.java)
    private var shown: Presentation? = null
    var wanted = true
        set(v) { if (field != v) { field = v; look() } }
    private var here = false

    fun start() { here = true; screens.registerDisplayListener(this, null); look() }
    fun stop() { here = false; screens.unregisterDisplayListener(this); look() }

    private fun look() {
        val to = if (here && wanted) screens.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull() else null
        if (shown?.display?.displayId == to?.displayId && (shown == null) == (to == null)) return
        shown?.dismiss(); shown = null
        if (to != null) shown = Screen(to).also { s -> s.setOnDismissListener { if (shown === s) shown = null }; try { s.show() } catch (e: android.view.WindowManager.InvalidDisplayException) { shown = null } }
    }
    override fun onDisplayAdded(id: Int) = look()
    override fun onDisplayRemoved(id: Int) = look()
    override fun onDisplayChanged(id: Int) = look()

    private inner class Screen(private val on: Display) : Presentation(a, on), SurfaceHolder.Callback {
        override fun onCreate(state: Bundle?) { super.onCreate(state)
            setContentView(SurfaceView(context).apply { holder.setFormat(PixelFormat.RGBA_1010102); holder.addCallback(this@Screen) }) }
        override fun surfaceCreated(h: SurfaceHolder) = Unit
        override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, t: Int) = preview.showOutside(h.surface, w, t, on.showsHdr())
        override fun surfaceDestroyed(h: SurfaceHolder) = preview.hideOutside()
    }
}
