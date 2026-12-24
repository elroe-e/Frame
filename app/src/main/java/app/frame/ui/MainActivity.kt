package app.frame.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import app.frame.Media
import app.frame.Project
import app.frame.R
import app.frame.Segment
import app.frame.at
import app.frame.newId
import app.frame.replace
import app.frame.snap
import app.frame.split
import app.frame.starts
import app.frame.color.Footage
import app.frame.color.Grade
import app.frame.color.FLAT
import app.frame.color.Layer
import app.frame.color.Levels
import app.frame.color.Log
import app.frame.color.Look
import app.frame.color.Shape
import app.frame.color.SLog3
import app.frame.media.Export
import app.frame.media.Jobs
import app.frame.media.PROXY_YUV
import app.frame.media.Playable
import app.frame.media.Player
import app.frame.media.Prepare
import app.frame.media.cameraYuv
import app.frame.media.canvas
import app.frame.media.phoneCheck

class MainActivity : Activity() {
    private lateinit var project: Project
    /** The timeline as shown, which runs ahead of the saved one while a finger is dragging. */
    private var segs: List<Segment> = emptyList()
    private var posUs = 0L
    private var copied: Grade? = null
    private val undo = ArrayDeque<List<Segment>>()
    private val redo = ArrayDeque<List<Segment>>()
    private var tab = 0
    private var channel = 0
    private var layerAt = 0
    private var showMask = false
    private var comparing = false
    private var trimFrom: Segment? = null
    private var player: Player? = null
    private var loaded: List<String> = emptyList()
    private val thumbs = HashMap<String, Bitmap>()

    private val seg get() = segs.getOrNull(segs.at(posUs))
    private val media get() = project.of(seg)
    private val grade get() = seg?.grade ?: Grade()

    private lateinit var root: LinearLayout
    private lateinit var picture: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var preview: Preview
    private lateinit var viewer: FrameLayout
    private lateinit var shape: ShapeView
    private lateinit var clock: TextView
    private lateinit var volume: Slider
    private lateinit var maskBar: LinearLayout
    private lateinit var maskPage: LinearLayout
    private lateinit var maskWheel: WheelView
    private lateinit var maskSliders: List<Triple<Slider, (Layer) -> Float, (Layer) -> Boolean>>
    private lateinit var splitButton: View
    private lateinit var deleteButton: View
    private lateinit var status: TextView
    private lateinit var importButton: TextView
    private lateinit var title: TextView
    private lateinit var facts: TextView
    private lateinit var exportButton: TextView
    private lateinit var undoButton: View
    private lateinit var redoButton: View
    private lateinit var playButton: ImageButton
    private lateinit var track: Track
    private lateinit var scopes: List<ScopeView>
    private lateinit var tabs: List<TextView>
    private lateinit var panel: FrameLayout
    private lateinit var wheels: List<WheelView>
    private lateinit var sliders: List<Pair<Slider, (Grade) -> Float>>
    private lateinit var curve: CurveView
    private lateinit var curveTabs: List<TextView>
    private lateinit var lookPage: LinearLayout

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val refresh: () -> Unit = { if (!isDestroyed) projectChanged() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        project = Project.get(this)
        if (state == null) project.sweep()
        segs = project.segments
        posUs = state?.getLong("pos") ?: 0
        preview = Preview(this, { s -> runOnUiThread { surfacesReady(s) } }, { runOnUiThread { say(it) } }, { b, w, h -> scopes.forEach { it.update(b, w, h) } })
        build()
        layoutFor(resources.configuration)
        project.listen(refresh)
        Jobs.onChange = { runOnUiThread { refreshJobs() } }
        projectChanged()
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putLong("pos", posUs) }
    override fun onResume() { super.onResume(); preview.onResume(); refreshJobs() }
    override fun onPause() { setPlaying(false); preview.onPause(); super.onPause() }
    override fun onDestroy() {
        project.unlisten(refresh)
        Jobs.onChange = {}
        player?.release()
        super.onDestroy()
    }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); layoutFor(c) }

    // ---- Views ----

    private fun shape(color: Int, radius: Int = 8) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun ripple(color: Int) = RippleDrawable(ColorStateList.valueOf(Ui.LINE), shape(color), shape(-1))

    private fun words(s: String, size: Float = 14f, color: Int = Ui.TEXT) = TextView(this).apply { text = s; textSize = size; setTextColor(color) }

    private fun button(s: String, strong: Boolean = false, onClick: (View) -> Unit) = words(s).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        minimumHeight = dp(40)
        background = ripple(if (strong) Ui.ACCENT else Ui.RAISED)
        if (strong) { setTextColor(Ui.BG); typeface = Typeface.DEFAULT_BOLD }
        setOnClickListener(onClick)
    }

    private fun icon(id: Int, name: String, onClick: (View) -> Unit) = ImageButton(this).apply {
        setImageResource(id); contentDescription = name; tooltipText = name
        background = RippleDrawable(ColorStateList.valueOf(Ui.LINE), null, null)
        setOnClickListener(onClick)
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(44))
    }

    private fun mark(t: TextView, on: Boolean) {
        t.background = ripple(if (on) Ui.TEXT else Ui.RAISED)
        t.setTextColor(if (on) Ui.BG else Ui.TEXT)
        t.isSelected = on
    }

    private fun row(vararg v: View) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; v.forEach { addView(it) } }

    @SuppressLint("ClickableViewAccessibility")
    private fun build() {
        title = words("Frame", 15f).apply { typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        facts = words("Color", 11f, Ui.DIM).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        undoButton = icon(R.drawable.ic_undo, "Undo") { step(undo, redo) }
        redoButton = icon(R.drawable.ic_redo, "Redo") { step(redo, undo) }
        val compare = icon(R.drawable.ic_compare, "Hold to see the ungraded picture") {}
        compare.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) comparing = true
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) comparing = false
            show(); v.isPressed = comparing; true
        }
        exportButton = button("Export", true) { exportPressed() }
        val top = row(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(title); addView(facts)
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            },
            compare, icon(R.drawable.ic_more, "More") { menu(it) }, exportButton,
        ).apply { setPadding(dp(12), dp(4), dp(10), dp(4)) }

        status = words("", 14f).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(8), dp(24), dp(8)) }
        importButton = button("Import clips", true) { pickClips() }
        viewer = FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            addView(preview, MATCH_PARENT, MATCH_PARENT)
            shape = ShapeView(context, { l, end -> layer(end) { l } }, ::picked)
            addView(shape, MATCH_PARENT, MATCH_PARENT)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeShape() }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                addView(status, WRAP_CONTENT, WRAP_CONTENT); addView(importButton, WRAP_CONTENT, dp(44))
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        playButton = icon(R.drawable.ic_play, "Play") { setPlaying(player?.playing != true) }
        clock = words("", 12f, Ui.DIM).apply { typeface = Typeface.MONOSPACE; maxLines = 1; layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
        splitButton = icon(R.drawable.ic_split, "Split at the playhead") { splitHere() }
        deleteButton = icon(R.drawable.ic_delete, "Delete this piece") { deleteHere() }
        val transport = row(playButton, clock, undoButton, redoButton, splitButton, deleteButton, icon(R.drawable.ic_add, "Import clips") { pickClips() })
            .apply { setPadding(dp(4), 0, dp(4), 0) }
        track = Track(this, { s -> thumb(s.media) }, { s -> project[s.media]?.name ?: "" }, { t -> seekTo(t) }, ::trim)
        picture = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top, MATCH_PARENT, dp(52))
            addView(viewer, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(transport, MATCH_PARENT, dp(44))
            addView(track, MATCH_PARENT, dp(64))
        }

        scopes = listOf(ScopeView(this, "Parade", "Waveform", "Histogram"), ScopeView(this, "Vectorscope"))
        tabs = listOf("Edit", "Wheels", "Adjust", "Curves", "Masks", "Look").mapIndexed { i, s ->
            words(s, 13f).apply {
                gravity = Gravity.CENTER
                background = RippleDrawable(ColorStateList.valueOf(Ui.LINE), null, shape(-1, 0))
                setOnClickListener { openTab(i) }
            }
        }
        wheels = listOf("Lift", "Gamma", "Gain", "Offset").mapIndexed { i, n ->
            WheelView(this, n) { w, end ->
                change(when (i) { 0 -> grade.copy(lift = w); 1 -> grade.copy(gamma = w); 2 -> grade.copy(gain = w); else -> grade.copy(offset = w) }, end)
            }
        }
        fun slider(n: String, lo: Float, hi: Float, rest: Float, show: (Float) -> String, get: (Grade) -> Float, set: Grade.(Float) -> Grade) =
            Slider(this, n, lo, hi, rest, show) { v, end -> change(grade.set(v), end) } to get
        val whole = { v: Float -> "%+.0f".format(v * 100) }
        sliders = listOf(
            slider("Exposure", -4f, 4f, 0f, { "%+.2f stops".format(it) }, { it.exposure }) { copy(exposure = it) },
            slider("Temperature", -60f, 60f, 0f, { "%+.0f".format(it) }, { it.temp }) { copy(temp = it) },
            slider("Tint", -.03f, .03f, 0f, { "%+.0f".format(it * 2000) }, { it.tint }) { copy(tint = it) },
            slider("Contrast", .5f, 2f, 1f, { "%.2f".format(it) }, { it.contrast }) { copy(contrast = it) },
            slider("Pivot", .2f, .7f, SLog3.GREY, { "%.3f".format(it) }, { it.pivot }) { copy(pivot = it) },
            slider("Saturation", 0f, 2f, 1f, { "%.2f".format(it) }, { it.saturation }) { copy(saturation = it) },
            slider("Shadows", -1f, 1f, 0f, whole, { it.shadows }) { copy(shadows = it) },
            slider("Highlights", -1f, 1f, 0f, whole, { it.highlights }) { copy(highlights = it) },
            slider("LUT strength", 0f, 1f, 1f, { "%.0f%%".format(it * 100) }, { it.lutMix }) { copy(lutMix = it) },
        )
        curve = CurveView(this) { c, end ->
            change(if (channel < 4) grade.copy(curves = grade.curves.mapIndexed { i, o -> if (i == channel) c else o })
            else grade.copy(hueCurves = grade.hueCurves.mapIndexed { i, o -> if (i == channel - 4) c else o }), end)
        }
        curveTabs = listOf("Master", "Red", "Green", "Blue", "Hue by hue", "Sat by hue", "Light by hue").mapIndexed { i, s -> button(s) { channel = i; show() }.apply { minimumHeight = dp(34); textSize = 12f; setPadding(0, 0, 0, 0) } }
        lookPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)) }
        volume = Slider(this, "Volume", 0f, 2f, 1f, { "%.0f%%".format(it * 100) }) { v, end -> seg?.let { s -> apply(segs.replace(s.id) { listOf(it.copy(volume = v)) }, end) } }
        fun mask(n: String, lo: Float, hi: Float, rest: Float, show: (Float) -> String, get: (Layer) -> Float, on: (Layer) -> Boolean, set: Layer.(Float) -> Layer) =
            Triple(Slider(this, n, lo, hi, rest, show) { v, end -> layer(end) { it.set(v) } }, get, on)
        val percent = { v: Float -> "%.0f%%".format(v * 100) }
        val degrees = { v: Float -> "%.0f°".format(v * 360) }
        val keyed = { l: Layer -> l.key }
        val always = { _: Layer -> true }
        maskSliders = listOf(
            mask("Hue", 0f, 1f, .3f, degrees, { it.hue }, keyed) { copy(hue = it) },
            mask("Hue range", .005f, .5f, .06f, degrees, { it.hueWidth }, keyed) { copy(hueWidth = it) },
            mask("Saturation from", 0f, 1f, .02f, percent, { it.satLo }, keyed) { copy(satLo = it) },
            mask("Saturation to", 0f, 1f, 1f, percent, { it.satHi }, keyed) { copy(satHi = it) },
            mask("Brightness from", 0f, 1f, 0f, percent, { it.lumLo }, keyed) { copy(lumLo = it) },
            mask("Brightness to", 0f, 1f, 1f, percent, { it.lumHi }, keyed) { copy(lumHi = it) },
            mask("Key softness", 0f, 1f, .3f, percent, { it.soft }, keyed) { copy(soft = it) },
            mask("Edge softness", 0f, 1f, .3f, percent, { it.feather }, { it.shape == Shape.ELLIPSE || it.shape == Shape.RECT }) { copy(feather = it) },
            mask("Angle", -.5f, .5f, 0f, degrees, { it.angle }, { it.shape != Shape.NONE }) { copy(angle = it) },
            mask("Exposure", -4f, 4f, 0f, { "%+.2f stops".format(it) }, { it.exposure }, always) { copy(exposure = it) },
            mask("Contrast", .5f, 2f, 1f, { "%.2f".format(it) }, { it.contrast }, always) { copy(contrast = it) },
            mask("Saturation", 0f, 2f, 1f, { "%.2f".format(it) }, { it.saturation }, always) { copy(saturation = it) },
            mask("Hue turn", -.5f, .5f, 0f, degrees, { it.hueShift }, always) { copy(hueShift = it) },
        )
        maskWheel = WheelView(this, "Color") { w, end -> layer(end) { it.copy(push = w) } }
        maskBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(4), dp(13), 0) }
        maskPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            maskSliders.forEach { addView(it.first, MATCH_PARENT, WRAP_CONTENT) }
            addView(maskWheel, MATCH_PARENT, dp(190))
        }
        panel = FrameLayout(this)
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.PANEL)
            addView(row(*scopes.toTypedArray()).apply {
                setPadding(dp(4), dp(4), dp(4), 0)
                scopes[0].layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1.9f)
                scopes[1].layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(118)))
            addView(row(*tabs.toTypedArray()).apply { tabs.forEach { it.layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f) } }, MATCH_PARENT, dp(44))
            addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        pages = listOf(
            ScrollView(this).apply { addView(editPage()) },
            WheelGrid(this).apply { wheels.forEach { addView(it) } },
            ScrollView(this).apply { addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; sliders.dropLast(1).forEach { addView(it.first, MATCH_PARENT, WRAP_CONTENT) } }) },
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                for (part in listOf(curveTabs.take(4), curveTabs.drop(4))) addView(row(*part.toTypedArray()).apply {
                    setPadding(dp(12), dp(4), dp(12), 0)
                    part.forEach { it.layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginStart = dp(3); marginEnd = dp(3) } }
                })
                addView(curve, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            },
            ScrollView(this).apply { addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(maskBar); addView(maskPage) }) },
            ScrollView(this).apply { addView(lookPage) },
        )
        pages.forEach { panel.addView(it, MATCH_PARENT, MATCH_PARENT) }

        root = LinearLayout(this).apply {
            setBackgroundColor(Ui.BG)
            setOnApplyWindowInsetsListener { v, i ->
                val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(s.left, s.top, s.right, s.bottom)
                WindowInsets.CONSUMED
            }
            addView(picture); addView(controls)
        }
        setContentView(root)
        openTab(1)
    }

    private lateinit var pages: List<View>

    private fun editPage() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(13), dp(8), dp(13), dp(16))
        for (pair in listOf(
            listOf("Start here" to { cutEdge(true) }, "End here" to { cutEdge(false) }),
            listOf("Move earlier" to { move(-1) }, "Move later" to { move(1) }),
            listOf("Duplicate" to { seg?.let { s -> apply(segs.replace(s.id) { listOf(it, it.copy(id = newId())) }, true) }; Unit }, "Grade all like this" to { gradeAll() }),
        )) addView(LinearLayout(context).apply {
            pair.forEach { (n, f) -> addView(button(n) { f() }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) }
        })
        addView(volume, MATCH_PARENT, WRAP_CONTENT)
        addView(words("Drag the edges of the selected clip to trim it. Pinch the timeline to zoom.", 12f, Ui.DIM).apply { setPadding(dp(3), dp(6), dp(3), 0) })
    }

    private fun layoutFor(c: Configuration) {
        val wide = c.orientation == Configuration.ORIENTATION_LANDSCAPE
        root.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        picture.layoutParams = if (wide) LinearLayout.LayoutParams(0, MATCH_PARENT, 1.15f) else LinearLayout.LayoutParams(MATCH_PARENT, 0, .92f)
        controls.layoutParams = if (wide) LinearLayout.LayoutParams(0, MATCH_PARENT, 1f) else LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
    }

    private fun openTab(i: Int) {
        tab = i
        tabs.forEachIndexed { k, t ->
            t.setTextColor(if (k == i) Ui.ACCENT else Ui.DIM)
            t.typeface = if (k == i) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            t.isSelected = k == i
        }
        pages.forEachIndexed { k, p -> p.visibility = if (k == i) View.VISIBLE else View.GONE }
        shape.picking = false
        show()
    }

    private fun section(s: String, to: LinearLayout = lookPage) = to.addView(words(s, 12f, Ui.DIM).apply { setPadding(0, dp(10), 0, dp(6)) })

    private fun options(items: List<Triple<String, Boolean, () -> Unit>>, to: LinearLayout = lookPage, across: Int = 2) = items.chunked(across).forEach { pair ->
        to.addView(LinearLayout(this).apply {
            (pair + List(across - pair.size) { null }).forEach { o ->
                val v = if (o == null) View(context) else button(o.first) { o.third() }.apply { mark(this, o.second); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE; setPadding(dp(6), 0, dp(6), 0); textSize = 13f }
                addView(v, LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
        })
    }

    private var lookShown: Any? = null

    private fun fillLook() {
        val luts = project.luts()
        val m = media
        val key = listOf(grade.look, grade.lut, grade.lutSLog3, m?.id, m?.log, m?.levels, luts)
        if (key == lookShown) return
        lookShown = key
        lookPage.removeAllViews()
        if (m != null) {
            section("Recorded as")
            lookPage.addView(button("${m.log.label}  ▾") { chooseLog(m) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)).apply { setMargins(dp(3), 0, dp(3), 0) })
            lookPage.addView(words("Frame makes a first guess from the file. Change it if the picture looks far too flat or too harsh.", 12f, Ui.DIM).apply { setPadding(dp(3), dp(6), 0, 0) })
        }
        section("Output")
        options(listOf(
            Triple("Rec.709", grade.look == Look.REC709) { change(grade.copy(look = Look.REC709), true) },
            Triple("S-Log3 (no conversion)", grade.look == Look.LOG) { change(grade.copy(look = Look.LOG), true) },
        ) + luts.map { n -> Triple(n, grade.look == Look.LUT && grade.lut == n) { change(grade.copy(look = Look.LUT, lut = n), true) } }
            + Triple("Import LUT…", false) { pick(PICK_LUT, "*/*", false) })
        if (grade.look == Look.LUT) {
            section("This LUT was made for")
            options(listOf(
                Triple(m?.log?.label ?: "The clip's log", !grade.lutSLog3) { change(grade.copy(lutSLog3 = false), true) },
                Triple("S-Log3 / S-Gamut3.Cine", grade.lutSLog3) { change(grade.copy(lutSLog3 = true), true) },
            ))
            lookPage.addView(sliders.last().first.also { (it.parent as? ViewGroup)?.removeView(it) }, MATCH_PARENT, WRAP_CONTENT)
        }
        if (m != null) {
            section("Levels")
            options(Levels.entries.map { l -> Triple(l.label, m.levels == l) { project.updateMedia(m.id) { it.copy(levels = l) } } })
        }
    }

    private fun chooseLog(m: Media) = AlertDialog.Builder(this).setTitle("Recorded as")
        .setSingleChoiceItems(Log.entries.map { it.label }.toTypedArray(), m.log.ordinal) { d, i -> project.updateMedia(m.id) { it.copy(log = Log.entries[i]) }; d.dismiss() }
        .setNegativeButton("Cancel", null).show()

    private var maskShown: Any? = null

    private fun fillMasks() {
        val g = grade
        layerAt = layerAt.coerceIn(0, maxOf(0, g.layers.size - 1))
        val l = g.layers.getOrNull(layerAt)
        maskPage.visibility = if (l == null) View.GONE else View.VISIBLE
        if (l != null) {
            maskSliders.forEach { (s, get, on) -> s.visibility = if (on(l)) View.VISIBLE else View.GONE; if (s.value != get(l)) s.value = get(l) }
            if (maskWheel.value != l.push) maskWheel.value = l.push
        }
        shape.layer = if (tab == MASKS && !comparing) l else null
        placeShape()
        val key = listOf(g.layers.size, layerAt, l?.key, l?.shape, l?.invert, showMask, shape.picking)
        if (key == maskShown) return
        maskShown = key
        maskBar.removeAllViews()
        options(g.layers.indices.map { i -> Triple("${i + 1}", i == layerAt) { layerAt = i; show() } } +
            (if (g.layers.size < Layer.MAX) listOf(Triple("+ Mask", false) { layerAt = g.layers.size; change(g.copy(layers = g.layers + Layer()), true) }) else emptyList()), maskBar, 5)
        if (l == null) {
            maskBar.addView(words("A mask limits a correction to one color, one area, or both. Add one to start.", 13f, Ui.DIM).apply { setPadding(dp(3), dp(10), dp(3), 0) })
            return
        }
        section("Area", maskBar)
        options(Shape.entries.map { s -> Triple(s.label, l.shape == s) { layer(true) { it.copy(shape = s) } } }, maskBar)
        section("Color", maskBar)
        options(listOf(
            Triple(if (shape.picking) "Tap the picture…" else "Pick a color", shape.picking) { shape.picking = !shape.picking; show() },
            Triple("Limit to that color", l.key) { layer(true) { it.copy(key = !it.key) } },
            Triple("Show mask", showMask) { showMask = !showMask; show() },
            Triple("Invert", l.invert) { layer(true) { it.copy(invert = !it.invert) } },
            Triple("Delete mask", false) { change(g.copy(layers = g.layers.filterIndexed { i, _ -> i != layerAt }), true) },
        ), maskBar)
    }

    private fun placeShape() {
        val i = media?.info ?: return
        shape.picture = fit(viewer.width, viewer.height, frameSize(), canvas(i))
    }

    private fun picked(x: Float, y: Float) = preview.pick(x, y) { (h, s, v) ->
        shape.picking = false
        layer(true) { it.copy(key = true, hue = h, hueWidth = .05f, satLo = (s * .5f).coerceIn(0f, 1f), satHi = (s * 1.8f + .05f).coerceIn(0f, 1f), lumLo = (v - .2f).coerceIn(0f, 1f), lumHi = (v + .2f).coerceIn(0f, 1f)) }
    }

    private fun layer(done: Boolean, f: (Layer) -> Layer) {
        val at = layerAt
        if (at in grade.layers.indices) change(grade.copy(layers = grade.layers.mapIndexed { i, l -> if (i == at) f(l) else l }), done)
    }

    // ---- Grade ----

    private fun change(g: Grade, done: Boolean) { seg?.let { s -> apply(segs.replace(s.id) { listOf(it.copy(grade = g)) }, done) } }

    /** Every edit goes through here: shown at once, and saved with an undo step when it is [done]. */
    private fun apply(l: List<Segment>, done: Boolean) {
        segs = l
        if (done && l != project.segments) {
            undo.addLast(project.segments)
            if (undo.size > 100) undo.removeFirst()
            redo.clear()
            project.editSegments { l }
            segs = project.segments
        }
        posUs = posUs.coerceIn(0, total())
        syncPlayer()
        show()
    }

    private fun step(from: ArrayDeque<List<Segment>>, to: ArrayDeque<List<Segment>>) {
        val l = from.removeLastOrNull() ?: return
        to.addLast(project.segments)
        project.editSegments { l }
        segs = project.segments
        posUs = posUs.coerceIn(0, total())
        syncPlayer()
        show()
    }

    private fun total() = segs.sumOf { it.lengthUs }
    private fun frameSize() = project.of(segs.firstOrNull())?.info?.let(::canvas) ?: (16 to 9)

    /** Puts the current grade on the picture and on every control. */
    private fun show() {
        val pieces = HashMap<String, PieceView>()
        for (s in segs) {
            val m = project.of(s) ?: continue
            val i = m.info ?: continue
            val g = if (comparing) s.grade.neutral() else s.grade
            pieces[s.id] = PieceView(i.width, i.height, if (m.proxy) PROXY_YUV else cameraYuv(i), !m.proxy && !i.fullRange, i.rotation, m.footage, g,
                if (g.look == Look.LUT) project.cube(g.lut) else null)
        }
        preview.setPieces(pieces, frameSize(), if (tab == MASKS && showMask && grade.layers.isNotEmpty() && !comparing) layerAt else -1)
        listOf(grade.lift, grade.gamma, grade.gain, grade.offset).forEachIndexed { i, w -> if (wheels[i].value != w) wheels[i].value = w }
        sliders.forEach { (s, get) -> if (s.value != get(grade)) s.value = get(grade) }
        curve.tint = if (channel < 4) Ui.CHANNELS[channel] else Ui.TEXT
        curve.around = channel >= 4
        val c = if (channel < 4) grade.curves[channel] else grade.hueCurves[channel - 4]
        if (curve.value != c) curve.value = c
        curveTabs.forEachIndexed { i, t -> mark(t, i == channel) }
        fillLook()
        fillMasks()
        if (seg != null && volume.value != seg!!.volume) volume.value = seg!!.volume
        for ((v, on) in listOf(undoButton to undo.isNotEmpty(), redoButton to redo.isNotEmpty(), splitButton to (seg != null), deleteButton to (seg != null))) { v.isEnabled = on; v.alpha = if (on) 1f else .35f }
        if (track.pieces != segs) track.pieces = segs
        track.timeUs = posUs
        showTime()
    }

    private fun showTime() {
        val fps = project.of(segs.firstOrNull())?.info?.fps ?: 25.0
        clock.text = if (segs.isEmpty()) "" else "${timecode(posUs, fps)} / ${timecode(total(), fps)}"
        title.text = media?.name ?: "Frame"
        val p = Jobs.current as? Prepare
        facts.text = if (p != null && media?.ready == true) "Preparing ${project[p.media]?.name}, ${(p.progress * 100).toInt()}%" else media?.info?.summary ?: if (media != null) "Reading…" else "Color and edit"
    }

    // ---- Clips ----

    /** The project changed underneath: a file was read, a proxy finished, or an edit was saved. */
    private fun projectChanged() {
        if (trimFrom == null) segs = project.segments
        for (m in project.media.filter { it.error != null }) {
            say("${m.name} could not be imported.\n${m.error}")
            project.edit { l, s -> l.filter { it.id != m.id } to s.filter { it.media != m.id } }
        }
        val used = segs.map { it.media }.toSet()
        project.media.filter { it.id in used && !it.ready && it.error == null && Jobs.of(it.id).isEmpty() }.forEach { Jobs.add(this, Prepare(it.id)) }
        syncPlayer()
        show()
        refreshJobs()
    }

    private fun thumb(id: String): Bitmap? = thumbs[id] ?: project.thumbFile(id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }?.also { thumbs[id] = it }

    private fun surfacesReady(s: List<Surface>) {
        player?.release()
        player = Player(s, preview::setSlot, preview::setActive, { t -> moveTo(t) }, { setPlaying(false) }, { say(it) })
        loaded = emptyList()
        syncPlayer()
    }

    /** Pieces up to the first one that is still being prepared can play. */
    private fun playables(): List<Playable> {
        val ready = segs.takeWhile { project.of(it)?.ready == true }.map { it.id }.toSet()
        return project.playables(this, segs).filter { it.id in ready }
    }

    private fun syncPlayer() {
        val p = player ?: return
        val l = playables()
        val key = l.map { "${it.id} ${it.file} ${it.inUs} ${it.outUs} ${it.volume}" }
        if (key == loaded) return
        loaded = key
        p.load(l, posUs)
    }

    private fun seekTo(us: Long) {
        if (player?.playing == true) setPlaying(false)
        player?.seek(us)
        moveTo(us)
    }

    /** The playhead moved, which can change the selected piece. */
    private fun moveTo(us: Long) {
        val before = seg?.id
        posUs = us
        if (seg?.id != before) show() else { track.timeUs = us; showTime() }
    }

    private fun setPlaying(on: Boolean) {
        val p = player
        if (on) p?.play() else p?.pause()
        val now = p?.playing == true
        playButton.setImageResource(if (now) R.drawable.ic_pause else R.drawable.ic_play)
        playButton.contentDescription = if (now) "Pause" else "Play"
        if (now) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ---- Editing ----

    private fun splitHere() { setPlaying(false); media?.info?.let { i -> apply(segs.split(posUs, i.fps), true) } }

    private fun deleteHere() { setPlaying(false); seg?.let { s -> apply(segs.filter { it.id != s.id }, true) } }

    private fun move(by: Int) {
        val i = segs.at(posUs)
        if (i < 0 || i + by !in segs.indices) return
        setPlaying(false)
        val l = segs.toMutableList().apply { add(i + by, removeAt(i)) }
        posUs = l.starts()[i + by] // stay on the piece that moved
        apply(l, true)
    }

    private fun cutEdge(start: Boolean) {
        val s = seg ?: return
        val fps = media?.info?.fps ?: return
        setPlaying(false)
        val begin = segs.starts()[segs.at(posUs)]
        val here = snap(s.inUs + posUs - begin, fps)
        val frame = (1_000_000 / fps).toLong()
        if (start) { if (here > s.outUs - frame) return; posUs = begin } else if (here < s.inUs + frame) return
        apply(segs.replace(s.id) { listOf(if (start) it.copy(inUs = here) else it.copy(outUs = here)) }, true)
        player?.seek(posUs)
    }

    private fun trim(id: String, start: Boolean, byUs: Long, done: Boolean) {
        val s = trimFrom ?: segs.firstOrNull { it.id == id }?.also { trimFrom = it; setPlaying(false) } ?: return
        val i = project.of(s)?.info ?: return
        val frame = (1_000_000 / i.fps).toLong()
        val n = if (start) s.copy(inUs = snap(s.inUs + byUs, i.fps).coerceIn(0, s.outUs - frame)) else s.copy(outUs = snap(s.outUs + byUs, i.fps).coerceIn(s.inUs + frame, maxOf(s.outUs, i.durationUs)))
        val l = segs.replace(id) { listOf(n) }
        val begin = l.starts()[l.indexOfFirst { it.id == id }]
        // Show the frame at the edge being dragged.
        posUs = if (start) begin else begin + n.lengthUs - frame
        if (done) trimFrom = null
        apply(l, done)
        player?.seek(posUs)
    }

    private fun gradeAll() {
        val g = grade
        AlertDialog.Builder(this).setMessage("Give every clip on the timeline this clip's grade?")
            .setPositiveButton("Apply to all") { _, _ -> apply(segs.map { it.copy(grade = g) }, true) }.setNegativeButton("Cancel", null).show()
    }

    private fun refreshJobs() {
        val waiting = project.media.filter { !it.ready }
        val p = Jobs.current as? Prepare
        importButton.visibility = if (segs.isEmpty()) View.VISIBLE else View.GONE
        status.text = when {
            segs.isEmpty() -> "Import log footage from your phone's storage or a card reader."
            waiting.isEmpty() || media?.ready == true -> ""
            p != null -> "Preparing ${project[p.media]?.name ?: "clip"} for smooth playback, ${(p.progress * 100).toInt()}%"
            else -> "Waiting to be prepared"
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        showTime()
        val e = (Jobs.current as? Export)
        exportButton.text = if (e != null) "${(e.progress * 100).toInt()}%" else "Export"
        exportButton.alpha = if (e != null || canExport()) 1f else .4f
        Jobs.message?.let { if (!isFinishing && hasWindowFocus()) { Jobs.message = null; say(it) } }
    }

    override fun onWindowFocusChanged(focus: Boolean) { super.onWindowFocusChanged(focus); if (focus) refreshJobs() }

    // ---- Actions ----

    private fun say(s: String) { if (!isFinishing) AlertDialog.Builder(this).setMessage(s).setPositiveButton("OK", null).show() }

    private fun menu(at: View) = PopupMenu(this, at).apply {
        val has = seg != null
        fun item(s: String, on: Boolean, f: () -> Unit) = menu.add(s).apply { isEnabled = on }.setOnMenuItemClickListener { f(); true }
        item("Copy grade", has) { copied = grade }
        item("Paste grade", has && copied != null) { copied?.let { change(it, true) } }
        item("Reset grade", has) { change(grade.neutral(), true) }
        item("Check this phone", Jobs.current == null) { checkPhone() }
        show()
    }

    private fun checkPhone() {
        val wait = AlertDialog.Builder(this).setMessage("Checking…").setCancelable(false).show()
        Thread {
            val report = runCatching { phoneCheck(this) }.getOrElse { "The check failed: ${it.message}" }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                wait.dismiss()
                AlertDialog.Builder(this).setTitle("This phone").setMessage(report).setPositiveButton("Close", null)
                    .setNeutralButton("Share") { _, _ -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), null)) }.show()
            }
        }.start()
    }

    private fun exportPressed() {
        val e = Jobs.current as? Export
        if (e != null) {
            AlertDialog.Builder(this).setMessage("Stop this export?").setPositiveButton("Stop") { _, _ -> e.cancelled = true }.setNegativeButton("Keep going", null).show()
            return
        }
        if (!canExport()) return
        setPlaying(false)
        val (w, h) = frameSize()
        val full = minOf(w, h)
        val sizes = listOf(full, 1080).filter { it <= full }.distinct()
        AlertDialog.Builder(this).setTitle("Export the timeline")
            .setItems(sizes.map { if (it == full) "Full size, $w×$h" else "${it}p" }.toTypedArray()) { _, i -> Jobs.add(this, Export(sizes[i])) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun canExport() = segs.isNotEmpty() && segs.all { project.of(it)?.ready == true }

    private fun pickClips() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED && !asked) {
            asked = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        } else pick(PICK_CLIPS, "video/*", true)
    }
    private var asked = false
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) = pick(PICK_CLIPS, "video/*", true)

    private fun pick(code: Int, type: String, many: Boolean) = try {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many), code)
    } catch (e: android.content.ActivityNotFoundException) { say("This phone has no file picker.") }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null) return
        val uris = data.clipData?.let { c -> List(c.itemCount) { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        if (code == PICK_LUT) {
            val u = uris.firstOrNull() ?: return
            runCatching { project.addLut(this, u, nameOf(u)) }
                .onSuccess { lookShown = null; if (seg != null) change(grade.copy(look = Look.LUT, lut = it, lutSLog3 = false), true) else show() }
                .onFailure { say("That LUT could not be read. ${it.message ?: ""}") }
            return
        }
        val added = uris.map { u ->
            // Keep access after a restart. Some providers do not offer it; the clip still works until then.
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Media(newId(), u.toString(), nameOf(u))
        }
        val before = segs
        project.edit { m, s -> m + added to s + added.map { Segment(newId(), it.id) } }
        undo.addLast(before); redo.clear()
        projectChanged()
    }

    private fun nameOf(u: Uri) = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: u.lastPathSegment ?: "Clip"

    private companion object { const val PICK_CLIPS = 1; const val PICK_LUT = 2; const val MASKS = 4 }
}
