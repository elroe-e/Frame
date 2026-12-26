package app.frame.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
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
import android.view.WindowInsetsController
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import app.frame.Media
import app.frame.Project
import app.frame.Blend
import app.frame.Document
import app.frame.Kind
import app.frame.Lane
import app.frame.Marker
import app.frame.R
import app.frame.Rate
import app.frame.Refused
import app.frame.Timeline
import app.frame.Segment
import app.frame.Sheet
import app.frame.adjusts
import app.frame.Made
import app.frame.apart
import app.frame.colored
import app.frame.compound
import app.frame.finished
import app.frame.holds
import app.frame.lay
import app.frame.loose
import app.frame.nested
import app.frame.line
import app.frame.made
import app.frame.sheets
import app.frame.newId
import app.frame.addLane
import app.frame.aim
import app.frame.append
import app.frame.at
import app.frame.chosen
import app.frame.closeGap
import app.frame.cut
import app.frame.duplicate
import app.frame.insert
import app.frame.lift
import app.frame.link
import app.frame.linked
import app.frame.move
import app.frame.nameOf
import app.frame.near
import app.frame.before
import app.frame.met
import app.frame.pass
import app.frame.passing
import app.frame.onTop
import app.frame.overwrite
import app.frame.removeLane
import app.frame.replace
import app.frame.rippleDelete
import app.frame.roll
import app.frame.set
import app.frame.slide
import app.frame.slip
import app.frame.swap
import app.frame.Posed
import app.frame.Prop
import app.frame.posed
import app.frame.value
import app.frame.titled
import app.frame.trim
import app.frame.visible
import app.frame.color.Effects
import app.frame.color.Corner
import app.frame.color.Footage
import app.frame.color.Grade
import app.frame.color.TEMP_RANGE
import app.frame.color.TINT_RANGE
import app.frame.color.neutralize
import app.frame.color.FLAT
import app.frame.color.KeyKind
import app.frame.color.Layer
import app.frame.color.Tapped
import app.frame.color.Levels
import app.frame.color.Log
import app.frame.color.Look
import app.frame.color.Hdr
import app.frame.color.Management
import app.frame.color.Master
import app.frame.color.Node
import app.frame.color.Output
import app.frame.color.Recipe
import app.frame.color.Shape
import app.frame.color.Tool
import app.frame.color.SLog3
import app.frame.comp.Scene
import app.frame.gl.Compositor
import app.frame.gl.Meter
import app.frame.motion.Warp
import app.frame.motion.middle
import app.frame.media.Export
import app.frame.media.FfmpegSource
import app.frame.media.Jobs
import app.frame.media.PROXY_YUV
import app.frame.media.Playable
import app.frame.media.Player
import app.frame.media.Prepare
import app.frame.media.cameraYuv
import app.frame.media.phoneCheck

/** The pages, in the order the work usually goes. [later] says what a page that is still empty will hold. */
private enum class Page(val label: String, val icon: Int, val later: String = "") {
    MEDIA("Media", R.drawable.ic_media),
    CUT("Cut", R.drawable.ic_cut, "Fast assembly and multicam arrive in version 0.17.\n\nFor now, cut and trim on the Edit page."),
    EDIT("Edit", R.drawable.ic_edit),
    COMP("Composite", R.drawable.ic_comp),
    COLOR("Color", R.drawable.ic_color),
    AUDIO("Audio", R.drawable.ic_audio),
    DELIVER("Deliver", R.drawable.ic_deliver),
}

/** What dragging does to the chosen clip on the Edit page. */
private enum class Trimming(val label: String, val says: String) {
    TRIM("Trim", "Trim: drag an end of the clip"), ROLL("Roll", "Roll: drag an end, the clip beside it makes up for it"),
    SLIP("Slip", "Slip: drag the clip to show another part of it"), SLIDE("Slide", "Slide: drag the clip along between its neighbours")
}

/** Ways to put a clip on the timeline. */
enum class Placing(val label: String, val done: String) { INSERT("Insert", "Inserted"), OVER("Overwrite", "Placed"), REPLACE("Replace", "Replaced"), TOP("On top", "Placed on top"), APPEND("Append", "Added") }

class MainActivity : Activity() {
    internal lateinit var project: Project
        private set
    /** The timeline as shown, which runs ahead of the saved one while a finger is dragging. */
    internal var line = Timeline.empty("", "")
        private set
    /** Pieces chosen on the Edit page. */
    internal var chosen: Set<String> = emptySet()
    /** How the tools on the Edit page behave. */
    private var snapping = true
    private var linking = true
    internal var rippling = true
    private var trimming = Trimming.TRIM
    internal var posUs = 0L
        private set
    /** The pool clip being looked at on the Media page, in place of the timeline. */
    private var peek: String? = null
    /** Where the timeline was before that. */
    private var linePos = 0L
    private var page = Page.COLOR
    private var tab = WHEELS
    private var channel = 0
    private var layerAt = 0
    internal var showMask = false
    private var comparing = false
    /** What the picture shows. These only change the view: the project and exports stay as they are. */
    private var gradeOn = true
    internal var transformOn = true
    private val prefs by lazy { getSharedPreferences("screen", MODE_PRIVATE) }
    /** Scopes take room from the picture, so they show once they are asked for, and from then on. */
    private var scopesOn = false
    private var full = false
    /** The timeline has made another kind of video since the app was opened, so there may be differences to trim. */
    internal var trims = false
        private set
    private lateinit var sight: Sight
    private lateinit var outside: Outside
    private lateinit var guides: GuideView
    private lateinit var viewButton: ImageButton
    private lateinit var scopesButton: ImageButton
    private lateinit var compare: ImageButton
    internal lateinit var tray: Tray
        private set
    /** The timeline as it was when a finger began to drag a piece. */
    private var dragFrom: Timeline? = null
    /** Trimming while it plays: the edge of a piece, and the timeline with it as far as it is now. */
    private class Jog(val id: String, val ids: Set<String>, val base: Timeline, var start: Boolean) {
        var now = base
        /** The clip by itself while it plays, and how fast. */
        var run: Timeline? = null
        var times = 0
        /** The frame at the edge. */
        val edge get() = now[id]!!.let { if (start) it.startUs else it.endUs - now.rate.us(1) }
    }
    private var jog: Jog? = null
    internal val jogging get() = jog != null
    private var player: Player? = null
    private var loaded: List<String> = emptyList()
    private val thumbs = HashMap<String, Bitmap>()

    /** What the picture shows: the timeline, or the one clip opened on the Media page. */
    private fun current(): Timeline {
        jog?.let { return it.run ?: it.now }
        val m = project[peek] ?: return project.document.timeline
        val i = m.info ?: return Timeline.empty("peek", m.name)
        val main = project.document.timeline
        val used = main.video.flatMap { it.items }.firstOrNull { it.media == m.id }
        val s = Segment("peek ${m.id}", m.id, 0, i.durationUs).copy(nodes = used?.nodes ?: listOf(Node("1")), out = used?.out, group = used?.group, trims = used?.trims ?: emptyMap())
        return Timeline("peek", m.name, listOf(Lane("v1", items = listOf(s).filter { !m.soundOnly }), Lane("a1", Kind.AUDIO, listOf(s.copy(id = "peek a")).filter { m.hasSound })), m.shape.first, m.shape.second, Rate.of(i.fps), color = main.color, groups = main.groups, nodes = main.nodes)
    }

    private fun openClip(id: String?) {
        val next = id?.takeIf { page == Page.MEDIA && project[it] != null }
        if (next == peek) return
        endJog(false); setPlaying(false)
        if (peek == null) linePos = posUs
        peek = next
        line = current()
        posUs = if (next == null) linePos else maxOf(0, project[next]!!.markIn)
        syncPlayer()
        player?.seek(posUs)
        show()
        refreshJobs()
    }

    /** The piece that the color controls work on: a chosen one if the playhead is on it, or else the topmost picture. */
    internal val seg: Segment? get() {
        val l = project.document.visible(posUs, line)
        return l.lastOrNull { it.id in chosen } ?: l.lastOrNull { !it.titled } ?: l.lastOrNull()
    }
    internal val media get() = project.of(seg)
    private val grading by lazy { Grading(this) }
    private val subjects by lazy { SubjectPanel(this, { grade.layers.getOrNull(layerAt) }, { id -> grading.follow(layerAt, id) }) }
    private val tracking by lazy { TrackPanel(this, grading) { layerAt } }
    internal val comps by lazy { CompPage(this) }
    /** Whether fingers on the picture work on a composite. */
    internal val composing get() = page == Page.COMP && !full && !comparing && peek == null
    internal fun frame() = frameSize()
    private val steady by lazy { SteadyPanel(this) }
    internal val playing get() = player?.playing == true
    /** The time in the file of the frame on the screen. */
    internal fun shownUs(): Long { val s = seg ?: return 0; return preview.shownUs(s.id) ?: s.mediaTime(line.rate.floor(posUs.coerceIn(s.startUs, maxOf(s.startUs, s.endUs - 1)))) }
    /** How many times as wide as high the clip's picture is. */
    internal fun shapeOf() = media!!.shape.let { (w, h) -> w / h.toDouble() }
    /** The settings of the chosen node at the playhead. */
    internal val grade get() = grading.grade
    private val out get() = seg?.out ?: line.color.output
    /** What makes the picture under the playhead, whatever the switches say. */
    internal fun recipe(): Recipe? = seg?.let { s -> media?.let { line.recipe(s, it, posUs, project.motions::get, cube = project::cube) } }

    private lateinit var root: LinearLayout
    private lateinit var picture: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var controls: FrameLayout
    private lateinit var pageBar: LinearLayout
    private val deliver by lazy { DeliverPage(this) }
    private lateinit var mediaPage: MediaPage
    private lateinit var tracks: TimelineView
    private lateinit var tools: LinearLayout
    private lateinit var inspector: LinearLayout
    private lateinit var opacity: Slider
    private lateinit var clipPanel: ClipPanel
    private lateinit var cutView: TrimView
    internal lateinit var preview: Preview
        private set
    private lateinit var viewer: Viewer
    private lateinit var zoomed: TextView
    internal lateinit var shape: ShapeView
    private lateinit var clock: TextView
    private lateinit var volume: Slider
    private lateinit var maskBar: LinearLayout
    private lateinit var maskWheel: WheelView
    private lateinit var maskSliders: List<Triple<Slider, (Layer) -> Float, (Layer) -> Boolean>>
    private lateinit var status: TextView
    private lateinit var topBar: View
    private lateinit var scopeRow: View
    private lateinit var switches: List<TextView>
    private lateinit var fullButton: ImageButton
    private lateinit var importButton: TextView
    private lateinit var title: TextView
    private lateinit var facts: TextView
    private lateinit var exportButton: TextView
    private lateinit var undoButton: View
    private lateinit var redoButton: View
    private lateinit var playButton: ImageButton
    private lateinit var track: TimelineView
    private lateinit var scopes: List<ScopeView>
    private lateinit var tabs: List<TextView>
    private lateinit var panel: FrameLayout
    private lateinit var wheels: List<WheelView>
    private lateinit var sliders: List<Pair<Slider, (Grade) -> Float>>
    private lateinit var lutMix: Slider
    private lateinit var curve: CurveView
    private lateinit var curveTabs: List<TextView>
    private lateinit var lookPage: LinearLayout

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val refresh: () -> Unit = { if (!isDestroyed) projectChanged() }

    override fun onCreate(state: Bundle?) {
        scopesOn = prefs.getBoolean("scopes", false)
        super.onCreate(state)
        project = Project.get(this)
        Jobs.gone = false
        line = current()
        posUs = state?.getLong("pos") ?: 0
        page = Page.entries[state?.getInt("page", page.ordinal) ?: page.ordinal]
        preview = Preview(this, { s -> runOnUiThread { surfacesReady(s) } }, { runOnUiThread { say(it) } }, { i, m, k, b -> scopes.getOrNull(i)?.update(m, k, b) })
        preview.onHdr = { show() }
        sight = Sight(this) { show() }
        outside = Outside(this, preview)
        build()
        layoutFor(resources.configuration)
        project.listen(refresh)
        Jobs.onChange = { runOnUiThread { refreshJobs() } }
        projectChanged()
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putLong("pos", if (peek == null) posUs else linePos); o.putInt("page", page.ordinal) }
    override fun onResume() { super.onResume(); preview.onResume(); outside.start(); Jobs.gone = false; Jobs.tidy(this, project); Jobs.start(this); refreshJobs(); if (page == Page.MEDIA) { mediaPage.findMissing(); mediaPage.refresh() } }
    override fun onPause() { setPlaying(false); outside.stop(); preview.onPause(); super.onPause() }
    override fun onStop() { Jobs.look(emptySet()); super.onStop() }
    override fun onDestroy() {
        project.unlisten(refresh)
        Jobs.onChange = {}
        player?.release()
        reader.shutdown(); waveReader.shutdown(); cutView.release()
        super.onDestroy()
    }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); layoutFor(c) }

    // ---- Views ----

    internal fun shape(color: Int, radius: Int = 8) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun ripple(color: Int) = RippleDrawable(ColorStateList.valueOf(Ui.LINE), shape(color), shape(-1))

    internal fun words(s: String, size: Float = 14f, color: Int = Ui.TEXT) = TextView(this).apply { text = s; textSize = size; setTextColor(color) }

    internal fun button(s: String, strong: Boolean = false, onClick: (View) -> Unit) = words(s).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        minimumHeight = dp(40)
        background = ripple(if (strong) Ui.ACCENT else Ui.RAISED)
        if (strong) { setTextColor(Ui.BG); typeface = Typeface.DEFAULT_BOLD }
        setOnClickListener(onClick)
    }

    internal fun icon(id: Int, name: String, onClick: (View) -> Unit) = ImageButton(this).apply {
        setImageResource(id); contentDescription = name; tooltipText = name
        background = RippleDrawable(ColorStateList.valueOf(Ui.LINE), null, null)
        setOnClickListener(onClick)
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(44))
    }

    internal fun mark(t: TextView, on: Boolean) {
        t.background = ripple(if (on) Ui.CHOSEN else Ui.RAISED)
        t.setTextColor(if (on) Ui.ACCENT else Ui.TEXT)
        t.isSelected = on
    }

    private fun row(vararg v: View) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; v.forEach { addView(it) } }

    @SuppressLint("ClickableViewAccessibility")
    private fun build() {
        title = words("Frame", 15f).apply { typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        facts = words("Color", 11f, Ui.DIM).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        undoButton = icon(R.drawable.ic_undo, "Undo") { step { undo() } }
        redoButton = icon(R.drawable.ic_redo, "Redo") { step { redo() } }
        compare = icon(R.drawable.ic_compare, "Hold to see the ungraded picture") {}
        compare.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) comparing = true
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) comparing = false
            show(); v.isPressed = comparing; true
        }
        // Making files is what the Deliver page is for. Up here it only says how far it is.
        exportButton = button("") { openPage(Page.DELIVER) }.apply { textSize = 13f; setTextColor(Ui.ACCENT); contentDescription = "Export under way"; visibility = View.GONE }
        topBar = row(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(title); addView(facts)
                setOnClickListener { if (page == Page.EDIT) timelineMenu() }
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            },
            exportButton, undoButton, redoButton, icon(R.drawable.ic_more, "More") { menu() },
        ).apply { setPadding(dp(16), 0, dp(6), 0) }

        status = words("", 14f).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(8), dp(24), dp(8)) }
        importButton = button("Import clips", true) { pickClips() }
        // Only what is out of the ordinary shows over the picture. Tapping it puts it right.
        switches = listOf<Pair<String, () -> Unit>>("Grade off" to { gradeOn = true }, "Transform off" to { transformOn = true }).map { (n, f) ->
            words(n, 12f, Ui.ACCENT).apply {
                gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0); background = shape(0xD0101012.toInt(), 17)
                setOnClickListener { f(); show() }
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) }
            }
        }
        scopesButton = icon(R.drawable.ic_scopes, "Scopes") { scopesOn = !scopesOn; prefs.edit().putBoolean("scopes", scopesOn).apply(); show() }
        viewButton = icon(R.drawable.ic_eye, "View") { viewMenu() }
        guides = GuideView(this)
        fullButton = icon(R.drawable.ic_full, "Full screen") { showFull(!full) }
        zoomed = words("", 12f).apply {
            gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); background = ripple(Ui.ACCENT); visibility = View.GONE
            setTextColor(Ui.BG); typeface = Typeface.DEFAULT_BOLD; textSize = 13f
            setOnClickListener { zoomTo(Zoom()) }
        }
        viewer = Viewer(this, { x, y -> if (!onText(x, y) && seg != null) showFull(!full) }, { x, y -> if (preview.zoom.scale > 1f) zoomTo(Zoom()) else zoomBy(3f, x, y, 0f, 0f) }, ::zoomBy).apply {
            setBackgroundColor(0xFF000000.toInt())
            addView(preview, MATCH_PARENT, MATCH_PARENT)
            shape = ShapeView(context, { l, end -> if (page == Page.COMP) comps.shaped(l, end) else layer(end, true) { l } }, { f -> if (page == Page.COMP) comps.cornered(f) else grading.mask(layerAt, f = f) }, ::picked)
            shape.onLoop = { if (page == Page.COMP) comps.drawn(it) else circled(it) }
            shape.onDot = { x, y, near -> if (player?.playing == true) setPlaying(false) else subjects.tapped(x, y, near) }
            addView(guides, MATCH_PARENT, MATCH_PARENT)
            addView(shape, MATCH_PARENT, MATCH_PARENT)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeShape() }
            addView(zoomed, FrameLayout.LayoutParams(WRAP_CONTENT, dp(40), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6), dp(6), 0) })
            addView(row(*switches.toTypedArray()), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8), 0, 0, dp(8)) })
            cutView = TrimView(this@MainActivity); addView(cutView, MATCH_PARENT, MATCH_PARENT)
            addView(voice.cover, MATCH_PARENT, MATCH_PARENT)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                addView(status, WRAP_CONTENT, WRAP_CONTENT); addView(importButton, WRAP_CONTENT, dp(44))
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        playButton = icon(R.drawable.ic_play, "Play") { setPlaying(player?.playing != true) }
        clock = words("", 12f, Ui.DIM).apply { typeface = Typeface.MONOSPACE; maxLines = 2; layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
        val transport = row(playButton, clock, compare, scopesButton, viewButton, fullButton).apply { setPadding(dp(6), 0, dp(6), 0) }
        val name = { s: Segment -> (s.speed?.let { v -> (if (v.back > 0) "◀ " else "") + (if (v.turns.size == 1) ClipPanel.percent(v.turns[0].speed) else "Speed changes") + "  " } ?: "") + (s.paint?.fill?.label ?: s.title?.name ?: project[s.media]?.name ?: "") }
        track = TimelineView(this, true, ::thumb, name, object : TimelineView.Hands { override fun seek(us: Long) = seekTo(us) })
        tracks = TimelineView(this, false, ::thumb, name, hands)
        picture = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar, MATCH_PARENT, dp(48))
            addView(viewer, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(transport, MATCH_PARENT, dp(44))
            addView(track, MATCH_PARENT, dp(64))
        }

        scopes = List(2) { i -> ScopeView(this) { v -> PopupMenu(this, v).apply { for (m in Meter.entries) menu.add(m.label).apply { isCheckable = true; isChecked = m == sight.meter(i) }.setOnMenuItemClickListener { sight.choose(i, m); true }; show() } } }
        tabs = listOf("Nodes", "Wheels", "Adjust", "Curves", "Warper", "Effects", "Masks", "Look", "Stabilize", "Gallery").mapIndexed { i, s ->
            words(s, 13f).apply {
                gravity = Gravity.CENTER; maxLines = 1; setPadding(dp(12), 0, dp(12), 0)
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
            slider("Temperature", TEMP_RANGE.start.toFloat(), TEMP_RANGE.endInclusive.toFloat(), 0f, { "%+.0f".format(it) }, { it.temp }) { copy(temp = it) },
            slider("Tint", TINT_RANGE.start.toFloat(), TINT_RANGE.endInclusive.toFloat(), 0f, { "%+.0f".format(it * 2000) }, { it.tint }) { copy(tint = it) },
            slider("Contrast", .5f, 2f, 1f, { "%.2f".format(it) }, { it.contrast }) { copy(contrast = it) },
            slider("Pivot", .2f, .7f, SLog3.GREY, { "%.3f".format(it) }, { it.pivot }) { copy(pivot = it) },
            slider("Saturation", 0f, 2f, 1f, { "%.2f".format(it) }, { it.saturation }) { copy(saturation = it) },
            slider("Shadows", -1f, 1f, 0f, whole, { it.shadows }) { copy(shadows = it) },
            slider("Highlights", -1f, 1f, 0f, whole, { it.highlights }) { copy(highlights = it) },
        )
        lutMix = Slider(this, "LUT strength", 0f, 1f, 1f, { "%.0f%%".format(it * 100) }) { v, end -> output(out.copy(lutMix = v), end) }
        curve = CurveView(this) { c, end ->
            change(if (channel < 4) grade.copy(curves = grade.curves.mapIndexed { i, o -> if (i == channel) c else o })
            else if (channel >= 7) grade.copy(more = grade.more.copy(satCurves = grade.more.satCurves.mapIndexed { i, o -> if (i == channel - 7) c else o }))
            else grade.copy(hueCurves = grade.hueCurves.mapIndexed { i, o -> if (i == channel - 4) c else o }), end)
        }
        curveTabs = listOf("Master", "Red", "Green", "Blue", "Hue by hue", "Sat by hue", "Light by hue", "Sat by light", "Sat by sat").mapIndexed { i, s -> button(s) { channel = i; show() }.apply { minimumHeight = dp(34); textSize = 12f; setPadding(dp(12), 0, dp(12), 0) } }
        lookPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)) }
        volume = Slider(this, "Volume", 0f, 2f, 1f, { "%.0f%%".format(it * 100) }) { v, end -> val ids = sounds().map { it.id }; apply(line.map { if (it.id in ids) it.copy(volume = v) else it }, end) }
        opacity = Slider(this, "Opacity", 0f, 1f, 1f, { "%.0f%%".format(it * 100) }) { v, end -> val ids = pictures().map { it.id }; apply(line.map { if (it.id in ids) it.set(Prop.OPACITY, v, line.rate.floor(posUs.coerceIn(it.startUs, maxOf(it.startUs, it.endUs - 1)))) else it }, end) }
        fun mask(n: String, lo: Float, hi: Float, rest: Float, show: (Float) -> String, get: (Layer) -> Float, on: (Layer) -> Boolean, set: Layer.(Float) -> Layer) =
            Triple(Slider(this, n, lo, hi, rest, show) { v, end -> layer(end) { it.set(v) } }, get, on)
        val percent = { v: Float -> "%.0f%%".format(v * 100) }
        val degrees = { v: Float -> "%.0f°".format(v * 360) }
        val keyed = { l: Layer -> l.key }
        val hsl = { l: Layer -> l.key && l.kind == KeyKind.HSL }
        val rgb = { l: Layer -> l.key && l.kind == KeyKind.RGB }
        val edged = { l: Layer -> l.shape != Shape.NONE && l.shape != Shape.GRADIENT && l.shape != Shape.SUBJECT }
        val following = { l: Layer -> l.shape == Shape.SUBJECT }
        val always = { l: Layer -> l.spot == 0 }
        maskSliders = listOf(
            mask("Take in unsure places", -1f, 1f, .25f, { "%+.0f".format(it * 100) }, { it.more }, following) { copy(more = it) },
            mask("Keep to the picture's edges", 0f, 1f, 1f, percent, { it.refine }, following) { copy(refine = it) },
            mask("Loose hair", 0f, 1f, .5f, percent, { it.hair }, { it.shape == Shape.SUBJECT && it.refine > 0 }) { copy(hair = it) },
            mask("Shrink or grow the mask", -1f, 1f, 0f, { "%+.0f".format(it * 100) }, { it.swell }, following) { copy(swell = it) },
            mask("Soften the edge", 0f, 1f, 0f, percent, { it.soften }, following) { copy(soften = it) },
            mask("Calm a flickering edge", 0f, 1f, 0f, percent, { it.steady }, following) { copy(steady = it) },
            mask("Hue", 0f, 1f, .3f, degrees, { it.hue }, hsl) { copy(hue = it) },
            mask("Hue range", .005f, .5f, .06f, degrees, { it.hueWidth }, hsl) { copy(hueWidth = it) },
            mask("Saturation from", 0f, 1f, .02f, percent, { it.satLo }, hsl) { copy(satLo = it) },
            mask("Saturation to", 0f, 1f, 1f, percent, { it.satHi }, hsl) { copy(satHi = it) },
            mask("Brightness from", 0f, 1f, 0f, percent, { it.lumLo }, hsl) { copy(lumLo = it) },
            mask("Brightness to", 0f, 1f, 1f, percent, { it.lumHi }, hsl) { copy(lumHi = it) },
            *listOf("Red", "Green", "Blue").flatMapIndexed { i, n -> listOf("from", "to").mapIndexed { k, w -> mask("$n $w", 0f, 1f, k.toFloat(), percent, { it.rgb[i * 2 + k] }, rgb) { v -> copy(rgb = this.rgb.mapIndexed { q, o -> if (q == i * 2 + k) v else o }) } } }.toTypedArray(),
            mask("How close", 0f, 1f, .3f, percent, { it.reach }, { it.key && it.kind == KeyKind.COLORS }) { copy(reach = it) },
            mask("Key softness", 0f, 1f, .3f, percent, { it.soft }, keyed) { copy(soft = it) },
            mask("Clean the outside", 0f, 1f, 0f, percent, { it.cleanBlack }, keyed) { copy(cleanBlack = it) },
            mask("Clean the inside", 0f, 1f, 0f, percent, { it.cleanWhite }, keyed) { copy(cleanWhite = it) },
            mask("Remove specks", 0f, 1f, 0f, percent, { it.denoise }, keyed) { copy(denoise = it) },
            mask("Shrink or grow", -1f, 1f, 0f, { "%+.0f".format(it * 100) }, { it.grow }, keyed) { copy(grow = it) },
            mask("Blur the key", 0f, 1f, 0f, percent, { it.blur }, keyed) { copy(blur = it) },
            mask("Edge softness inside", 0f, 1f, .3f, percent, { it.feather }, edged) { copy(feather = it) },
            mask("Edge softness outside", 0f, 1f, .3f, percent, { it.outer }, edged) { copy(outer = it) },
            mask("Angle", -.5f, .5f, 0f, degrees, { it.angle }, { it.shape != Shape.NONE && it.shape != Shape.SUBJECT && it.spot == 0 }) { copy(angle = it) },
            mask("Exposure", -4f, 4f, 0f, { "%+.2f stops".format(it) }, { it.exposure }, always) { copy(exposure = it) },
            mask("Contrast", .5f, 2f, 1f, { "%.2f".format(it) }, { it.contrast }, always) { copy(contrast = it) },
            mask("Saturation", 0f, 2f, 1f, { "%.2f".format(it) }, { it.saturation }, always) { copy(saturation = it) },
            mask("Hue turn", -.5f, .5f, 0f, degrees, { it.hueShift }, always) { copy(hueShift = it) },
        )
        maskWheel = WheelView(this, "Color") { w, end -> layer(end) { it.copy(push = w) } }
        maskBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(4), dp(13), 0) }
        panel = FrameLayout(this)
        val colorPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            scopeRow = row(*scopes.toTypedArray()).apply {
                setPadding(dp(4), dp(4), dp(4), 0)
                scopes[0].layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1.9f)
                scopes[1].layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
            }
            addView(scopeRow, LinearLayout.LayoutParams(MATCH_PARENT, dp(118)))
            // Five that are used all the time, and the rest behind the last one.
            moreTabs = words("More", 13f).apply { gravity = Gravity.CENTER; maxLines = 1; contentDescription = "More color tools"; background = RippleDrawable(ColorStateList.valueOf(Ui.LINE), null, shape(-1, 0)); setOnClickListener { moreTray() } }
            addView(row(*(MAIN_TABS.map { tabs[it] } + moreTabs).toTypedArray()).apply { setPadding(dp(4), 0, dp(4), 0); for (i in 0 until childCount) getChildAt(i).apply { setPadding(0, 0, 0, 0); layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f) } }, MATCH_PARENT, dp(46))
            grading.bar.addView(extras.wayButton, 1, LinearLayout.LayoutParams(dp(84), dp(36)).apply { marginEnd = dp(4) })
            addView(grading.bar, MATCH_PARENT, dp(40))
            addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        mediaPage = MediaPage(this, project, ::thumb, ::openClip, ::place, seek = { seekTo((it * total()).toLong()) }, mark = ::markSource)
        controls = FrameLayout(this).apply {
            setBackgroundColor(Ui.PANEL)
            Page.entries.forEach { p ->
                addView(when (p) {
                    Page.EDIT -> editPage()
                    Page.COLOR -> colorPage
                    Page.MEDIA -> mediaPage
                    Page.DELIVER -> ScrollView(context).apply { addView(deliver.root) }
                    Page.AUDIO -> mixer.root
                    Page.COMP -> comps.root
                    else -> words(p.later, 14f, Ui.DIM).apply { gravity = Gravity.CENTER; setPadding(dp(32), dp(16), dp(32), dp(16)) }
                }, MATCH_PARENT, MATCH_PARENT)
            }
        }
        pageBar = row(*Page.entries.map { p ->
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = RippleDrawable(ColorStateList.valueOf(Ui.LINE), null, null)
                addView(android.widget.ImageView(context).apply { setImageResource(p.icon) }, dp(22), dp(22))
                addView(words(p.label, 11f, Ui.DIM), WRAP_CONTENT, WRAP_CONTENT)
                contentDescription = "${p.label} page"
                setOnClickListener { openPage(p) }
                layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
            }
        }.toTypedArray())
        tabPages = listOf(
            ScrollView(this).apply { addView(grading.nodesPage) },
            extras.wheels(WheelGrid(this).apply { wheels.forEach { addView(it) } }),
            ScrollView(this).apply { addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(whiteButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)).apply { setMargins(dp(16), dp(8), dp(16), dp(4)) }); sliders.forEach { addView(it.first, MATCH_PARENT, WRAP_CONTENT) }; addView(extras.adjust) }) },
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24))
                    addView(row(*curveTabs.toTypedArray()).apply { setPadding(dp(12), dp(4), dp(12), 0); curveTabs.forEach { it.layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) } } }) })
                addView(curve, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            },
            extras.warpPage,
            ScrollView(this).apply { addView(extras.effectsPage) },
            ScrollView(this).apply { addView(maskBar) },
            ScrollView(this).apply { addView(lookPage) },
            ScrollView(this).apply { addView(steady.page) },
            ScrollView(this).apply { addView(grading.galleryPage) },
        )
        tabPages.forEach { panel.addView(it, MATCH_PARENT, MATCH_PARENT) }

        body = LinearLayout(this).apply { addView(picture); addView(controls) }
        root = LinearLayout(this).apply {
            setBackgroundColor(Ui.BG)
            setOnApplyWindowInsetsListener { v, i ->
                val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(s.left, s.top, s.right, s.bottom); tray.setPadding(s.left, s.top, s.right, s.bottom)
                WindowInsets.CONSUMED
            }
            orientation = LinearLayout.VERTICAL
            addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)); addView(pageBar, MATCH_PARENT, dp(50))
        }
        pageBar.getChildAt(Page.CUT.ordinal).visibility = View.GONE // until there is something on it
        tray = Tray(this)
        setContentView(FrameLayout(this).apply { addView(root, MATCH_PARENT, MATCH_PARENT); addView(tray, MATCH_PARENT, MATCH_PARENT) })
        openTab(WHEELS)
        openPage(page)
    }

    /** Finds the temperature and tint from something in the picture that should be white or grey. */
    private val whiteButton by lazy { button("Pick white") { pickWhite(!(shape.picking && forWhite)) } }
    internal fun pickWhite(on: Boolean) { grading.settle(); reading = false; warping = false; forWhite = on; shape.picking = on; shape.asks = "Tap something white or grey"; show() }
    private var forWhite = false
    private lateinit var tabPages: List<View>
    private lateinit var moreTabs: TextView
    private val extras by lazy { Tools(this) }
    /** The next tap on the picture finds a color for the warper. */
    internal var warping = false
        private set
    internal fun pickForWarper() { grading.settle(); reading = false; forWhite = false; warping = !(shape.picking && warping); shape.picking = warping; shape.asks = "Tap a color to find it in the warper"; show() }

    private fun openPage(p: Page) {
        endJog(false)
        page = p
        if (p != Page.MEDIA) openClip(null) else mediaPage.findMissing()
        Page.entries.forEach { q ->
            val on = q == p
            controls.getChildAt(q.ordinal).visibility = if (on) View.VISIBLE else View.GONE
            (pageBar.getChildAt(q.ordinal) as LinearLayout).let { b ->
                b.isSelected = on
                (b.getChildAt(0) as android.widget.ImageView).setColorFilter(if (on) Ui.ACCENT else Ui.DIM)
                (b.getChildAt(1) as TextView).setTextColor(if (on) Ui.ACCENT else Ui.DIM)
            }
        }
        shape.picking = false; pointing = null
        if (p != Page.COMP) shape.drawing = 0
        show()
        refreshJobs()
    }

    private fun editPage() = object : LinearLayout(this@MainActivity) {
        override fun onMeasure(w: Int, h: Int) { clipPanel.room = View.MeasureSpec.getSize(h); super.onMeasure(w, h) }
    }.apply {
        orientation = LinearLayout.VERTICAL
        addView(tracks, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        tools = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        addView(tools, MATCH_PARENT, dp(52))
        inspector = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(8), 0) }
        clipPanel = ClipPanel(this@MainActivity, inspector)
        addView(clipPanel.root, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun tool(s: String, on: Boolean? = null, f: () -> Unit) = tools.addView(button(s) { f() }.apply {
        textSize = 13f; dp(if (jogging) 8 else 11).let { setPadding(it, 0, it, 0) }
        if (on != null) mark(this, on)
    }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(36)).apply { marginEnd = dp(if (jogging) 3 else 5) })

    private var toolsShown: Any? = null

    /** The buttons under the tracks, and the settings of what is chosen. */
    private fun fillTools() {
        val v = pictures(); val a = sounds()
        val one = v.singleOrNull()
        val all = line.items.filter { it.id in chosen }
        val linked = all.any { s -> s.link != null && line.items.count { it.link == s.link } > 1 }
        jog?.let { return jogTools(it) }
        val up = project.document.timeline.nest; val parts = clipPanel.parts(); val any = line.items.isNotEmpty()
        val key = listOf(one?.media, one?.paint, up, trimming, any, chosen, linked, all.all { it.on }, one?.blend, one?.fill, a.isEmpty(), v.isEmpty(), parts, clipPanel.part)
        if (key == toolsShown) return
        toolsShown = key
        tools.removeAllViews()
        if (up) step(R.drawable.ic_back, "Back", "Back to ${parent()?.first?.name ?: "the timeline"}") { leaveInside() }
        step(R.drawable.ic_add, "Add") { addTray() }
        step(R.drawable.ic_split, "Split", "Split at the playhead", able = any) { splitHere() }
        if (all.isEmpty()) {
            step(R.drawable.ic_flag, "Marker", able = any) { addMarker() }
            step(R.drawable.ic_options, "Options", on = trimming != Trimming.TRIM) { optionsTray() }
        } else {
            step(R.drawable.ic_delete, "Delete", "Delete this piece") { deleteHere() }
            for (p in parts) if (p != ClipPanel.Part.PASS) step(p.icon, p.label, on = clipPanel.part == p) { clipPanel.part = if (clipPanel.part == p) ClipPanel.Part.NONE else p; show() }
            step(R.drawable.ic_more, "More", "More for this clip", on = trimming != Trimming.TRIM || clipPanel.part == ClipPanel.Part.PASS) { clipTray(one, all, linked) }
        }
        inspector.removeAllViews()
        one?.paint?.let { fillPaint(one, it) }
        if (one?.adjusts == true) inspector.addView(words("Its grade works on everything below it. Set it up on the Color page.", 12f, Ui.DIM).apply { setPadding(dp(8), dp(6), dp(8), dp(4)) })
        // The volume stands with the rest of the sound, and how the picture lies over others with its motion.
        volume.leave(); opacity.leave(); clipPanel.soundTop.removeAllViews(); clipPanel.motionTop.removeAllViews()
        val single = clipPanel.piece != null
        if (a.isNotEmpty()) (if (single) clipPanel.soundTop else inspector).addView(volume, MATCH_PARENT, WRAP_CONTENT)
        if (v.isNotEmpty()) {
            if (!single) inspector.addView(opacity, MATCH_PARENT, WRAP_CONTENT)
            options(listOfNotNull(
                Triple("Blend: ${one?.blend?.label ?: "…"}", false) {
                    val ids = v.map { it.id }
                    AlertDialog.Builder(this).setTitle("Blend with the tracks below").setSingleChoiceItems(Blend.entries.map { it.label }.toTypedArray(), one?.blend?.ordinal ?: -1) { d, i -> edit { map { if (it.id in ids) it.copy(blend = Blend.entries[i]) else it } }; d.dismiss() }.setNegativeButton("Cancel", null).show().let { }
                },
                if (v.all { it.adjusts || it.paint != null || it.titled }) null else Triple("Fill the frame", v.all { it.fill }) { val on = !v.all { it.fill }; val ids = v.map { it.id }; edit { map { if (it.id in ids) it.copy(fill = on) else it } } },
            ), if (single) clipPanel.motionTop else inspector)
        }
    }
    private fun View.leave() { (parent as? ViewGroup)?.removeView(this) }

    /** A tool under the tracks: a picture with a word below it. */
    internal fun step(icon: Int, label: String, name: String = label, on: Boolean = false, able: Boolean = true, to: LinearLayout = tools, f: () -> Unit) = to.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = RippleDrawable(ColorStateList.valueOf(Ui.LINE), null, null)
        addView(android.widget.ImageView(context).apply { setImageResource(icon); setColorFilter(if (on) Ui.ACCENT else Ui.TEXT) }, dp(21), dp(21))
        addView(words(label, 11f, if (on) Ui.ACCENT else Ui.DIM).apply { maxLines = 1; setPadding(0, dp(2), 0, 0) }, WRAP_CONTENT, WRAP_CONTENT)
        contentDescription = name; tooltipText = name; isSelected = on; isEnabled = able; alpha = if (able) 1f else .35f
        setOnClickListener { f() }
    }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

    private fun addTray() = tray.show("Add at the playhead",
        Tray.Group("", listOf(
            Tray.Item("Clips…", name = "Import clips") { pickClips() },
            Tray.Item("Title") { TextPanel.templates(this) { t -> lay(Segment(newId(), Made.TITLE, nodes = listOf(Node("1")), title = t)) } },
            Tray.Item("Transition") { addPass() },
            Tray.Item("Subtitle") { addSubtitle() },
            Tray.Item("Adjustment") { lay(Segment(newId(), Made.ADJUST, nodes = listOf(Node("1")))) },
            Tray.Item("Plain color") { lay(Segment(newId(), Made.PAINT, nodes = listOf(Node("1")), paint = app.frame.Paint())) },
            Tray.Item("Video track") { edit { addLane(Kind.VIDEO) } },
            Tray.Item("Audio track") { edit { addLane(Kind.AUDIO) } },
            Tray.Item("Marker") { addMarker() },
            Tray.Item("Subtitle files…") { subtitleFiles() })))

    private fun trims() = Tray.Group("Dragging a clip", Trimming.entries.map { t -> Tray.Item(t.label, trimming == t) { setTrimming(t) } })
    private fun habits() = Tray.Group("While editing", listOf(Tray.Item("Snap", snapping) { snapping = !snapping; show() }, Tray.Item("Linked", linking) { linking = !linking; show() }, Tray.Item("Close gaps", rippling) { rippling = !rippling; show() }))
    private fun optionsTray() = tray.show("Options", habits(), trims())

    /** What is done to a clip less often than what stands in the row. */
    private fun clipTray(one: Segment?, all: List<Segment>, linked: Boolean) {
        val a = sounds(); val v = pictures(); val alone = one ?: a.singleOrNull()?.takeIf { v.isEmpty() }
        tray.show(if (all.size > 2 || alone == null) "The chosen clips" else "This clip",
            Tray.Group("Cut", listOfNotNull(Tray.Item("Start here") { cutEdge(true) }, Tray.Item("End here") { cutEdge(false) },
                if (alone?.let { it.paint == null && !it.adjusts && !it.titled } == true) Tray.Item("Trim while playing") { startJog() } else null,
                if (ClipPanel.Part.PASS in clipPanel.parts()) Tray.Item("Transitions") { clipPanel.part = ClipPanel.Part.PASS; show() } else null)),
            Tray.Group("Arrange", listOfNotNull(
                if (v.size <= 1) Tray.Item("Earlier") { edit { swap(all[0].id, -1) } } else null, if (v.size <= 1) Tray.Item("Later") { edit { swap(all[0].id, 1) } } else null,
                Tray.Item("Duplicate") { edit { duplicate(chosen) } }, Tray.Item("Lift") { edit { lift(chosen) } },
                if (linked) Tray.Item("Unlink") { edit { link(chosen, false) } } else if (all.size > 1) Tray.Item("Link") { edit { link(chosen, true) } } else null,
                Tray.Item(if (all.all { it.on }) "Turn off" else "Turn on") { val on = !all.all { it.on }; edit { map { if (it.id in chosen) it.copy(on = on) else it } } })),
            Tray.Group("Put together", listOfNotNull(
                if (one?.line != null) Tray.Item("Open") { openInside(one) } else null, if (one?.line != null) Tray.Item("Take apart") { takeApart(one) } else null,
                Tray.Item("Make compound") { compound() }, Tray.Item(if (one?.comp != null) "Open composite" else "Make composite") { composite() },
                if (one != null && !one.made) Tray.Item("Grade all like this") { gradeAll(one) } else null)),
            trims(), habits())
    }

    private fun fillPaint(s: Segment, p: app.frame.Paint) {
        fun set(done: Boolean, f: (app.frame.Paint) -> app.frame.Paint) = apply(line.change(s.id) { x -> x.copy(paint = f(x.paint ?: p)) }, done)
        options(app.frame.Fill.entries.map { k -> Triple(k.label, p.fill == k) { set(true) { it.copy(fill = k) } } }, inspector, 3)
        if (p.fill.colors > 0) inspector.addView(LinearLayout(this).apply {
            for (i in 0 until p.fill.colors) { val c = if (i == 0) p.a else p.b; val n = if (p.fill.colors == 1) "Color" else if (i == 0) "From" else "To"
                addView(button("$n  #%06X".format(c)) { colorDialog(this@MainActivity, n, c) { v, done -> if (line[s.id] != null) set(done) { if (i == 0) it.copy(a = v) else it.copy(b = v) } } }.apply { textSize = 13f; background = shape(c or 0xFF000000.toInt()); setTextColor(if ((c shr 8 and 255) + (c shr 16 and 255) / 2 > 190) Ui.BG else Ui.TEXT) }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) }
        })
        if (p.fill == app.frame.Fill.LINEAR) options(listOf(0f to "→", 90f to "↓", 180f to "←", 270f to "↑", 45f to "↘", 135f to "↙").map { (v, n) -> Triple(n, p.angle == v) { set(true) { it.copy(angle = v) } } }, inspector, 6)
    }

    // ---- Clips that Frame makes ----

    /** An edit of more than one timeline, from a button. */
    private fun act(f: (Document) -> Document) { endJog(false); setPlaying(false); try { document(f) } catch (e: Refused) { toast(e.message!!) } }

    /** Lays an adjustment or a color over what is chosen, or for five seconds from the playhead on. */
    private fun lay(s: Segment) {
        if (s.adjusts && line.video.all { it.items.isEmpty() }) return toast("An adjustment works on the clips below it. Add some first.")
        val all = pictures(); val from = all.minOfOrNull { it.startUs } ?: line.rate.floor(posUs); val to = all.maxOfOrNull { it.endUs } ?: (from + 5_000_000)
        edit { lay(s, from, to) }
        if (line[s.id] == null) return
        chosen = setOf(s.id)
        // What was just made is what is set up next.
        clipPanel.part = if (s.titled) ClipPanel.Part.TEXT else if (s.paint != null) ClipPanel.Part.CLIP else clipPanel.part
        // Text that is still on its way in cannot be seen.
        val see = from + (s.title?.come?.lengthUs ?: 0).coerceAtMost((to - from) / 2)
        if (posUs !in from until to || s.title != null && posUs < see) seekTo(line.rate.snap(see))
        show()
        if (s.titled) clipPanel.text.write()
    }

    // ---- Text and transitions ----

    private fun addSubtitle() {
        val at = line.rate.floor(posUs); var id = ""
        edit { app.frame.text.Subtitles.put(this, at, "Subtitle").let { (t, i) -> id = i; t } }
        if (line[id] == null) return
        chosen = setOf(id); clipPanel.part = ClipPanel.Part.TEXT; show(); clipPanel.text.write()
    }

    private fun subtitleFiles() {
        val l = line.video.filter { it.caps != null && it.items.isNotEmpty() }
        fun save(vtt: Boolean) {
            fun go(x: Lane) { val lines = app.frame.text.Subtitles.of(line, x); val name = "${line.name}${if (l.size > 1) " " + line.nameOf(x) else ""}.${if (vtt) "vtt" else "srt"}"
                runCatching { app.frame.text.Subtitles.save(this, name, if (vtt) app.frame.text.Subtitles.vtt(lines) else app.frame.text.Subtitles.srt(lines)) }.onSuccess { say("Saved to Download/Frame as $it.") }.onFailure { say("The file could not be written. ${it.message ?: ""}") } }
            if (l.isEmpty()) toast("There are no subtitles on this timeline yet.") else if (l.size == 1) go(l[0])
            else AlertDialog.Builder(this).setTitle("Which track?").setItems(l.map { "${line.nameOf(it)}, ${it.items.size} lines" }.toTypedArray()) { _, i -> go(l[i]) }.setNegativeButton("Cancel", null).show()
        }
        AlertDialog.Builder(this).setTitle("Subtitle files").setItems(arrayOf("Import an .srt or .vtt file…", "Save as .srt", "Save as .vtt")) { _, i -> when (i) {
            0 -> pickAny { u -> runCatching { contentResolver.openInputStream(u)!!.use { it.readBytes() }.let { b -> if (b.size > 20_000_000) throw java.io.IOException("It is too large for subtitles.") else app.frame.text.Subtitles.read(decoded(b)) } }
                .onSuccess { x -> edit { app.frame.text.Subtitles.add(this, x) }; if (x.isNotEmpty()) toast("${x.size} lines added") }.onFailure { say("That file could not be read. ${it.message ?: ""}") } }
            else -> save(i == 2)
        } }.setNegativeButton("Cancel", null).show()
    }
    /** Older files are often not in UTF-8. */
    private fun decoded(b: ByteArray): String = when {
        b.size > 1 && b[0] == (-1).toByte() && b[1] == (-2).toByte() || b.size > 1 && b[0] == (-2).toByte() && b[1] == (-1).toByte() -> String(b, Charsets.UTF_16)
        else -> try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() } catch (e: java.nio.charset.CharacterCodingException) { String(b, charset("windows-1252")) }
    }

    /** Puts a dissolve on the end of the chosen piece that is nearer, or on the cut nearest to the playhead, and opens its settings. */
    private fun addPass() {
        val one = (pictures().singleOrNull() ?: sounds().singleOrNull()?.takeIf { pictures().isEmpty() })?.takeIf { !it.adjusts && line.laneOf(it.id)?.caps == null }
        val near = one ?: line.video.filter { it.caps == null && it.on && !it.locked }.flatMap { it.items }.filter { s -> !s.adjusts && line.before(s) != null }.minByOrNull { kotlin.math.abs(it.startUs - posUs) } ?: return toast("Choose a clip first, or put two clips next to each other.")
        val start = one == null || kotlin.math.abs(one.startUs - posUs) <= kotlin.math.abs(one.endUs - posUs)
        openPass(near.id, start)
        if (line.passing(near, start) == null) edit { pass(group(near.id), start, app.frame.Passing()) }
    }
    private fun openPass(id: String, start: Boolean) { endJog(false); chosen = group(id); clipPanel.passes.start = start; clipPanel.part = ClipPanel.Part.PASS; show() }

    /** A tap on the picture while a title is being set up. */
    private fun onText(x: Float, y: Float): Boolean {
        if (page == Page.COMP) { val (u, v) = onClip(x, y) ?: return false; return comps.tapped(u, v) }
        if (page != Page.EDIT || full || !clipPanel.writing) return false
        val s = clipPanel.piece ?: return false; val us = line.rate.floor(posUs); if (us !in s.startUs until s.endUs) return false
        val f = preview.zoom.place(viewer.width, viewer.height, viewSize()); val m = Matrix().apply { setValues((s.posed(us) ?: Posed.REST).forth(Compositor.place(viewSize(), viewSize(), false), viewSize()).even().m.let { FloatArray(9) { i -> it[i].toFloat() } }) }
        val p = floatArrayOf((x - f.left) / f.width(), (y - f.top) / f.height()); Matrix().also { m.invert(it) }.mapPoints(p)
        return clipPanel.text.tapped(p[0], p[1])
    }

    private fun compound() {
        val n = project.document.timelines.count { it.nest } + 1; val ids = chosen
        ask("Make one clip of these", "Compound $n") { name ->
            val piece = newId()
            act { it.compound(ids, newId(), name, piece) }
            chosen = setOf(piece, "$piece.a").filter { line[it] != null }.toSet(); show()
        }
    }

    /** Opens the Composite page for the chosen clip. Several are made into one first, whose tracks all come into the composite. */
    private fun composite() {
        val v = pictures(); if (v.isEmpty()) return toast("Choose a clip with a picture.")
        val one = v.singleOrNull()
        if (one == null) {
            val n = project.document.timelines.count { it.nest } + 1; val ids = chosen; val piece = newId()
            act { d -> val c = d.compound(ids, newId(), "Composite $n", piece); val rows = c.timelines.first { it.nest && "*" + it.id == c.timeline[piece]?.media || it.id == c.timeline[piece]?.line }.video.indices.toList()
                c.withTimeline(c.timeline.change(piece) { it.copy(comp = app.frame.comp.Comp.layers(rows)) }) }
            if (line[piece] == null) return
            chosen = setOf(piece, "$piece.a").filter { line[it] != null }.toSet()
        }
        val s = line[(one?.id ?: chosen.first())] ?: return
        if (posUs !in s.startUs until s.endUs) seekTo(s.startUs)
        openPage(Page.COMP)
    }

    private fun takeApart(s: Segment) {
        val plain = s.nodes == listOf(Node("1")) && s.pose.plain && s.opacity == 1f && s.blend == Blend.NORMAL && !s.fill && s.trims.isEmpty()
        val go = { act { it.apart(line.linked(setOf(s.id))) }; chosen = emptySet(); show() }
        if (plain) go() else AlertDialog.Builder(this).setMessage("The clips inside come back with their own grades. What you did to the compound clip as a whole, such as its grade or motion, is lost.")
            .setPositiveButton("Take apart") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
    }

    /** The clips that were opened to get here. */
    private val trail = ArrayList<String>()

    private fun goTo(timeline: String, us: Long) {
        endJog(false); setPlaying(false); chosen = emptySet(); posUs = maxOf(0, us)
        project.change { it.copy(open = timeline) }; projectChanged(); seekTo(posUs.coerceIn(0, total()))
    }

    private fun openInside(s: Segment) { trail += s.id; goTo(s.line!!, if (posUs in s.startUs until s.endUs) s.clock(posUs) else s.inUs) }

    /** Where the open timeline is used as a clip: by the clip it was opened with, if there are several. */
    private fun parent(): Pair<Timeline, Segment?>? {
        val d = project.document; val all = d.timelines.flatMap { t -> t.items.filter { it.line == d.open }.map { t to it } }
        return all.firstOrNull { it.second.id == trail.lastOrNull() } ?: all.firstOrNull() ?: d.timelines.firstOrNull { !it.nest }?.let { it to null }
    }

    private fun leaveInside() {
        val (t, s) = parent() ?: return; val at = posUs
        trail.removeLastOrNull()
        goTo(t.id, if (s == null) 0 else (s.startUs + at - s.inUs).coerceIn(s.startUs, s.endUs - 1))
        s?.let { chosen = group(it.id); show() }
    }
    private val leaveClip = OnBackInvokedCallback { leaveInside() }
    private var inClip = false
    private fun watchBack() {
        val now = project.document.timeline.nest && peek == null
        if (now == inClip) return
        inClip = now
        if (now) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, leaveClip) else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(leaveClip)
    }

    // ---- Trimming while it plays ----

    private fun startJog() {
        val s = pictures().singleOrNull() ?: sounds().singleOrNull() ?: return
        setPlaying(false)
        val j = Jog(s.id, group(s.id), line, posUs - s.startUs < s.endUs - posUs)
        jog = j; line = current(); seekTo(j.edge); show()
    }

    private fun jogTools(j: Jog) {
        val key = listOf(j.start, j.times)
        if (key == toolsShown) return
        toolsShown = key
        tools.removeAllViews()
        fun step(by: Int) { if (j.run != null) setPlaying(false); jogTo(j, j.edge + line.rate.us(1) * by); line = current(); syncPlayer(); seekTo(j.edge); show() }
        tool(if (j.start) "Start ⇄" else "End ⇄") { setPlaying(false); j.start = !j.start; seekTo(j.edge); show() }
        tool("−1") { step(-1) }
        tool(if (j.times < 0) "◀ ${-j.times}×" else "◀ J", j.times < 0) { runJog(-1) }
        tool("■ K") { setPlaying(false) }
        tool(if (j.times > 0) "▶ ${j.times}×" else "▶ L", j.times > 0) { runJog(1) }
        tool("+1") { step(1) }
        tool("Set", true) { endJog(true) }
        tool("Cancel") { endJog(false) }
    }

    /** Plays the clip on from its edge, past where it ends now. Again in the same direction is twice as fast. */
    private fun runJog(way: Int) {
        val j = jog ?: return; val s = j.now[j.id] ?: return
        val times = if (j.times * way > 0) (j.times * 2).coerceIn(-4, 4) else way
        if (times != 1 && (s.speed != null || s.made)) return toast("This clip can only play forwards while you trim, because it ${if (s.made) "is a compound clip" else "has a speed of its own"}.")
        val at = s.clock(j.edge)
        val run = try { j.now.loose(j.ids, times, fileLength, project.of(s)?.info?.fps ?: 25.0) } catch (e: Refused) { return toast(e.message!!) }
        val x = run[j.id]!!
        j.run = run; j.times = times; line = run
        posUs = run.rate.floor((if (s.speed != null || s.made) x.startUs + at - x.inUs else x.timeOf(at)).coerceIn(0, maxOf(0, run.endUs - 1)))
        syncPlayer(); player?.seek(posUs)
        setPlaying(true)
        show()
    }

    /** Puts the edge at a frame of the timeline, as far as the clip and its neighbours allow. */
    private fun jogTo(j: Jog, frame: Long) {
        val by = frame - j.edge
        if (by == 0L) return
        j.now = try { if (trimming == Trimming.ROLL) j.now.roll(j.ids, j.start, by, fileLength) else j.now.trim(j.ids, j.start, by, rippling, fileLength) } catch (e: Refused) { return }
    }

    /** The clip played on to [us], and its edge goes along. */
    private fun jogged(j: Jog, us: Long) {
        val x = j.run!![j.id]!!; val s = j.now[j.id]!!
        val t = x.startUs + (us - x.startUs).coerceIn(0, x.lengthUs - 1)
        jogTo(j, j.now.rate.snap(s.startUs - s.inUs + if (s.speed != null || s.made) x.clock(t) else x.mediaTime(t)))
        tracks.shown = j.now; tracks.timeUs = j.edge
    }

    private fun endJog(keep: Boolean) {
        val j = jog ?: return
        setPlaying(false)
        jog = null; line = current()
        val same = line == j.base
        if (keep && !same) toast("The timeline changed in the meantime, so the clip stayed as it was.")
        val at = j.edge
        if (keep && same && j.now != j.base) apply(j.now, true)
        toolsShown = null
        seekTo((if (keep && same) at else posUs).coerceIn(0, maxOf(0, line.endUs - 1)))
        syncPlayer(); show()
    }

    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean {
        val way = when (e.keyCode) { android.view.KeyEvent.KEYCODE_J -> -1; android.view.KeyEvent.KEYCODE_K -> 0; android.view.KeyEvent.KEYCODE_L -> 1; else -> null }
        if (jog == null || way == null) return super.dispatchKeyEvent(e)
        if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) { if (way == 0) setPlaying(false) else runJog(way) }
        return true
    }

    internal fun pictures() = line.video.flatMap { it.items }.filter { it.id in chosen }
    internal fun sounds() = line.audio.flatMap { it.items }.filter { it.id in chosen }

    private val hands = object : TimelineView.Hands {
        override fun seek(us: Long) = seekTo(us)
        override fun choose(id: String?, more: Boolean) {
            endJog(false)
            val ids = if (id == null) emptySet() else group(id)
            chosen = if (!more) ids else if (id in chosen) chosen - ids else chosen + ids
            show()
        }
        override fun trim(id: String, start: Boolean, byUs: Long, done: Boolean) = drag(done) { from ->
            val s = from[id] ?: return@drag from
            val edge = if (start) s.startUs else s.endUs
            // With gaps closed, the start of a piece stays where it is on the timeline, so there is nothing to snap it to.
            val to = if (snapping && !(start && rippling)) from.near(edge + byUs, tracks.reachUs, group(id, from), posUs) ?: (edge + byUs) else edge + byUs
            (if (trimming == Trimming.ROLL) from.roll(group(id, from), start, to - edge, fileLength) else from.trim(group(id, from), start, to - edge, rippling, fileLength))
                .also { t -> showCut(t, id, start, done); t[id]?.let { edgeAt = if (start) it.startUs else it.endUs - t.rate.us(1) } }
        }
        override fun shift(id: String, byUs: Long, done: Boolean) = drag(done) { from ->
            val ids = group(id, from); val s = from[id] ?: return@drag from
            if (trimming == Trimming.SLIP) from.slip(ids, -byUs, fileLength) // the picture goes along with the finger
            else {
                val to = if (!snapping) byUs else listOfNotNull(from.near(s.startUs + byUs, tracks.reachUs, ids, posUs)?.minus(s.startUs), from.near(s.endUs + byUs, tracks.reachUs, ids, posUs)?.minus(s.endUs)).minByOrNull { kotlin.math.abs(it - byUs) } ?: byUs
                from.slide(ids, to, fileLength)
            }.also { showCut(it, id, true, done) }
        }
        override fun move(id: String, byUs: Long, up: Int, done: Boolean) = drag(done) { from ->
            val ids = if (id in chosen) chosen else group(id, from)
            val all = from.items.filter { it.id in ids }
            var by = byUs
            if (snapping && all.isNotEmpty()) {
                val a = all.minOf { it.startUs }; val b = all.maxOf { it.endUs }
                listOfNotNull(from.near(a + by, tracks.reachUs, ids, posUs)?.minus(a), from.near(b + by, tracks.reachUs, ids, posUs)?.minus(b)).minByOrNull { kotlin.math.abs(it - byUs) }?.let { by = it }
            }
            from.move(ids, by, up, from.laneOf(id)?.kind)
        }
        override fun lane(l: Lane, x: Float, y: Float) = laneMenu(l, x, y)
        override fun marker(m: Marker) = markerMenu(m)
        override fun met(t: Timeline, l: Lane) = project.document.met(t, l)
        override fun wave(s: Segment) = waves(s)
        override fun pass(id: String, start: Boolean) = openPass(id, start)
        override fun gap(l: Lane, us: Long) {
            if (l.caps != null) { chosen = emptySet(); return show() } // there is always room between subtitles
            chosen = emptySet(); show()
            AlertDialog.Builder(this@MainActivity).setMessage("Close this gap on ${line.nameOf(l)}? Everything after it moves earlier.")
                .setPositiveButton("Close gap") { _, _ -> edit { closeGap(l.id, us) } }.setNegativeButton("Cancel", null).show()
        }
    }
    /** A piece with its partners, unless linking is off. */
    internal fun group(id: String, t: Timeline = line) = if (linking) t.linked(setOf(id)) else setOf(id)

    private fun setTrimming(t: Trimming) {
        trimming = t; tracks.whole = t == Trimming.SLIP || t == Trimming.SLIDE; show()
        if (t != Trimming.TRIM) toast(t.says)
    }
    private val fileLength: (Segment) -> Long = { s -> project.of(s)?.info?.durationUs ?: s.toUs }
    /** Whether a piece plays together with others, such as its sound. */
    internal fun linked(s: Segment) = linking && s.link != null

    /** Shows the frames on both sides of a cut while it is being dragged. */
    private fun showCut(t: Timeline, id: String, start: Boolean, done: Boolean) {
        if (done) return cutView.hide()
        val s = t.items.firstOrNull { it.id in group(id, t) && t.laneOf(it.id)?.kind == Kind.VIDEO } ?: return
        if (s.adjusts || s.paint != null || s.titled) return // nothing in it changes from frame to frame
        val l = t.laneOf(s.id)!!.items; val i = l.indexOf(s); val frame = t.rate.us(1)
        fun first(x: Segment?, what: String = "In") = x?.let { TrimView.Side(it, it.startUs, what) }
        fun last(x: Segment?, what: String = "Out") = x?.let { TrimView.Side(it, it.endUs - frame, what) }
        val before = l.getOrNull(i - 1)?.takeIf { it.endUs == s.startUs }; val after = l.getOrNull(i + 1)?.takeIf { it.startUs == s.endUs }
        cutView.show(t, when (trimming) { Trimming.SLIP -> listOf(first(s, "First"), last(s, "Last")); Trimming.SLIDE -> listOf(last(before), first(after)); else -> if (start) listOf(last(before), first(s)) else listOf(last(s), first(after)) })
    }

    private var edgeAt = -1L

    /** Shows an edit while the finger is still moving. The whole drag becomes one step for undo. */
    private fun drag(done: Boolean, f: (Timeline) -> Timeline) {
        endJog(false)
        val from = dragFrom ?: line.also { dragFrom = it; setPlaying(false) }
        edgeAt = -1
        val next = try { f(from) } catch (e: Refused) { if (done) { toast(e.message!!); cutView.hide() }; from }
        if (done) dragFrom = null
        val edge = edgeAt
        apply(next, done)
        player?.seek(if (done || edge < 0) posUs else edge)
    }

    internal fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()

    /** One edit from a button. */
    internal fun edit(f: Timeline.() -> Timeline) {
        endJog(false)
        setPlaying(false)
        try { apply(line.f(), true) } catch (e: Refused) { toast(e.message!!) }
    }

    private fun laneMenu(l: Lane, x: Float, y: Float) {
        // Menus open next to a view, so an empty one stands where the finger was.
        val at = View(this)
        (window.decorView as ViewGroup).let { w -> val o = IntArray(2); tracks.getLocationInWindow(o); w.addView(at, FrameLayout.LayoutParams(1, 1).apply { leftMargin = o[0] + x.toInt(); topMargin = o[1] + y.toInt() }) }
        PopupMenu(this, at).apply {
            fun item(s: String, checked: Boolean?, f: () -> Unit) = menu.add(s).apply { if (checked != null) { isCheckable = true; isChecked = checked } }.setOnMenuItemClickListener { f(); true }
            fun set(f: (Lane) -> Lane) = edit { copy(lanes = lanes.map { if (it.id == l.id) f(it) else it }) }
            if (l.caps == null) item("New clips go here", l.target) { edit { aim(l.id) } }
            if (l.kind == Kind.VIDEO) item("Show this track", l.on) { set { it.copy(on = !it.on) } }
            else { item("Mute", !l.on) { set { it.copy(on = !it.on) } }; item("Solo", l.solo) { set { it.copy(solo = !it.solo) } } }
            item("Lock", l.locked) { set { it.copy(locked = !it.locked) } }
            item("Choose everything on it", null) { chosen = l.items.flatMap { group(it.id) }.toSet(); show() }
            item("Delete track", null) { edit { removeLane(l.id) } }
            setOnDismissListener { (at.parent as? ViewGroup)?.removeView(at) }
            show()
        }
    }

    private fun addMarker() {
        val m = Marker(newId(), line.rate.snap(posUs))
        edit { copy(markers = (markers.filter { it.us != m.us } + m).sortedBy { it.us }) }
    }

    private fun markerMenu(m: Marker) {
        fun set(f: (Marker) -> Marker?) = edit { copy(markers = markers.mapNotNull { if (it.id == m.id) f(it) else it }) }
        val note = android.widget.EditText(this).apply { setText(m.note); hint = "Note" }
        var color = m.color
        AlertDialog.Builder(this).setTitle("Marker at ${timecode(m.us, line.rate.fps)}")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(note)
                val dots = TimelineView.MARKS.mapIndexed { i, c -> View(context).apply { contentDescription = TimelineView.MARK_NAMES[i]; background = shape(c, 16) } }
                fun ring() = dots.forEachIndexed { i, v -> v.alpha = if (i == color) 1f else .35f; v.isSelected = i == color }
                addView(LinearLayout(context).apply { dots.forEachIndexed { i, v -> v.setOnClickListener { color = i; ring() }; addView(v, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10); topMargin = dp(10) }) } })
                ring()
            })
            .setPositiveButton("Save") { _, _ -> set { it.copy(note = note.text.toString().trim(), color = color) } }
            .setNeutralButton("Delete") { _, _ -> set { null } }
            .setNegativeButton("Go there") { _, _ -> seekTo(m.us) }.show()
    }

    private fun timelineMenu() {
        val d = project.document
        val all = d.timelines.filter { !it.nest }
        fun change(f: (Document) -> Document) { endJog(false); trail.clear(); setPlaying(false); chosen = emptySet(); posUs = 0; project.change(f); projectChanged(); seekTo(0) }
        fun added(t: Timeline) = change { it.copy(timelines = it.timelines + t, open = t.id) }
        val others = all.filter { it.id != d.open && it.endUs > 0 && !d.holds(it.id, d.open) }
        tray.show("${line.name}  ·  ${if (line.width > 0) "${line.width}×${line.height}, ${line.rate.label} fps" else "no size yet"}",
            Tray.Group("", if (all.size > 1 || d.timeline.nest) all.map { t -> Tray.Item(t.name, t.id == d.open) { change { it.copy(open = t.id) } } } else emptyList()),
            Tray.Group("This timeline", listOfNotNull(
                Tray.Item("Size, frame rate…") { settings() },
                Tray.Item("Rename…") { ask("Rename timeline", d.timeline.name) { n -> project.change { it.withTimeline(it.timeline.copy(name = n)) } } },
                Tray.Item("Duplicate timeline") { added(d.timeline.copy(id = newId(), name = "${d.timeline.name} copy", nest = false)) },
                if (all.size > 1 && !d.timeline.nest) Tray.Item("Delete timeline") {
                    val used = d.timelines.firstOrNull { t -> t.items.any { it.line == d.open } }
                    if (used != null) toast("\"${used.name}\" shows this timeline as a clip. Delete that clip first.")
                    else change { x -> x.copy(timelines = x.timelines.filter { it.id != x.open }, open = all.first { it.id != x.open }.id) }
                } else null)),
            Tray.Group("Another one", listOfNotNull(Tray.Item("New timeline…") { ask("New timeline", "Timeline ${all.size + 1}") { n -> added(Timeline.empty(newId(), n)) } },
                if (others.isNotEmpty()) Tray.Item("Put one in here…", name = "Put another timeline in here") { AlertDialog.Builder(this).setTitle("Show as a clip at the playhead").setItems(others.map { it.name }.toTypedArray()) { _, i -> act { it.nested(others[i].id, posUs) } }.setNegativeButton("Cancel", null).show() } else null)))
    }

    internal fun ask(title: String, start: String, empty: Boolean = false, done: (String) -> Unit) {
        val field = android.widget.EditText(this).apply { setText(start); isSingleLine = true; setSelection(start.length) }
        AlertDialog.Builder(this).setTitle(title).setView(FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) })
            .setPositiveButton("OK") { _, _ -> field.text.toString().trim().let { if (empty || it.isNotEmpty()) done(it) } }.setNegativeButton("Cancel", null).show()
        field.requestFocus()
    }

    private fun settings() {
        val t = project.document.timeline
        fun <T> choose(title: String, l: List<Pair<String, T>>, now: T, then: (T) -> Unit) = AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(l.map { it.first }.toTypedArray(), l.indexOfFirst { it.second == now }) { d, i -> d.dismiss(); then(l[i].second) }.setNegativeButton("Cancel", null).show().let { }
        val sizes = listOf("Wide 4K" to (3840 to 2160), "Wide 1080p" to (1920 to 1080), "Vertical 4K, 9:16" to (2160 to 3840), "Vertical 1080p, 9:16" to (1080 to 1920), "Portrait, 4:5" to (1080 to 1350), "Square 4K" to (2160 to 2160), "Square 1080p" to (1080 to 1080))
            .let { l -> if (t.width == 0 || l.any { it.second == t.width to t.height }) l else listOf("Like now" to (t.width to t.height)) + l }
        choose("Frame size", sizes.map { (n, s) -> "$n (${s.first}×${s.second})" to s }, t.width to t.height) { s ->
            choose("Frame rate", Rate.ALL.map { "${it.label} fps" to it }, t.rate) { f -> edit { at(f).copy(width = s.first, height = s.second) } }
        }
    }

    /** Puts clips from the pool on the timeline, at its playhead. */
    private fun place(how: Placing, ids: List<String>) {
        val l = ids.mapNotNull { project[it] }
        l.firstOrNull { it.info == null }?.let { return say("${it.name} is still being read. Try again in a moment.") }
        try {
            var at = linePos
            project.change { d -> d.withTimeline(l.fold(d.timeline) { t, m -> when (how) {
                Placing.APPEND -> t.append(m)
                Placing.INSERT -> t.insert(m, at).also { at = it.rate.floor(at + m.chosen().last - m.chosen().first + 1) }
                Placing.OVER -> t.overwrite(m, at).also { at = it.rate.floor(at + m.chosen().last - m.chosen().first + 1) }
                Placing.REPLACE -> t.replace(m, at)
                Placing.TOP -> t.onTop(m, at)
            } }) }
            val r = project.document.timeline.rate
            toast(if (how == Placing.APPEND) (if (l.size == 1) "Added to the end of the timeline" else "Added ${l.size} clips to the end of the timeline") else "${how.done} at ${timecode(linePos, r.fps)}")
            linePos = at
        } catch (e: Refused) { toast(e.message!!) }
    }

    /** Sets where the chosen part of the open clip starts or ends, or clears both. */
    private fun markSource(start: Boolean?) {
        val m = project[peek] ?: return
        val t = line.rate.snap(posUs)
        project.amendMedia(m.id) {
            if (start == null) it.copy(markIn = -1, markOut = -1)
            else if (start) it.copy(markIn = t, markOut = if (it.markOut in 0..t) -1 else it.markOut)
            // The frame in view still belongs to the part.
            else (t + line.rate.us(1)).coerceAtMost(it.info?.durationUs ?: Long.MAX_VALUE).let { o -> it.copy(markOut = o, markIn = if (it.markIn >= o) -1 else it.markIn) }
        }
    }

    private fun upright() = viewSize().let { it.second > it.first }
    private fun scopesShown() = scopesOn

    private fun showFull(on: Boolean) {
        if (on == full) return
        full = on
        window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (on) it.hide(WindowInsets.Type.systemBars()) else it.show(WindowInsets.Type.systemBars())
        }
        if (on) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, leaveFull)
        else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(leaveFull)
        show()
    }
    private val leaveFull = OnBackInvokedCallback { showFull(false) }

    private var arranged: Any? = null
    private fun layoutFor(c: Configuration) { arranged = null; arrange(c.orientation == Configuration.ORIENTATION_LANDSCAPE) }

    /** Shares the screen between the picture and the controls. */
    private fun arrange(wide: Boolean = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        val color = page == Page.COLOR
        val roomy = color && !scopesShown()
        val (pw, ph) = viewSize(); val screen = resources.displayMetrics
        val key = listOf(wide, page, roomy, full, pw to ph, sight.large, clipPanel.part != ClipPanel.Part.NONE, screen.widthPixels, screen.heightPixels)
        if (key == arranged) return
        arranged = key
        fun View.shown(on: Boolean) { visibility = if (on) View.VISIBLE else View.GONE }
        body.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        // The picture takes what it can fill and no more, so that nothing is lost to black bars. Upright ones get a share of the height.
        val most = when (page) { Page.COLOR -> if (roomy) .46f else .32f; Page.EDIT -> if (clipPanel.part != ClipPanel.Part.NONE) .34f else .42f; Page.MEDIA -> .34f; Page.COMP -> .3f; else -> .27f }
        val high = minOf(screen.widthPixels.toFloat() * ph / maxOf(1, pw), screen.heightPixels * most).toInt()
        picture.layoutParams = if (wide) LinearLayout.LayoutParams(0, MATCH_PARENT, 1.15f) else if (full) LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f) else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        viewer.layoutParams = if (wide || full) LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f) else LinearLayout.LayoutParams(MATCH_PARENT, high)
        controls.layoutParams = if (wide) LinearLayout.LayoutParams(0, MATCH_PARENT, 1f) else LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        // Little height to spare in landscape, so the page names go without their icons there.
        pageBar.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(if (wide) 32 else 50))
        for (i in Page.entries.indices) (pageBar.getChildAt(i) as LinearLayout).getChildAt(0).shown(!wide)
        topBar.shown(!full); controls.shown(!full); pageBar.shown(!full)
        track.shown(!full && page != Page.MEDIA && page != Page.EDIT && page != Page.DELIVER)
        track.layoutParams = track.layoutParams.apply { height = dp(48) }
        scopeRow.shown(!roomy)
        scopeRow.layoutParams = scopeRow.layoutParams.apply { height = dp(if (sight.large && !wide) 236 else if (sight.large) 170 else 118) }
        fullButton.setImageResource(if (full) R.drawable.ic_unfull else R.drawable.ic_full)
        fullButton.contentDescription = if (full) "Leave full screen" else "Full screen"
    }

    private fun showSwitches() {
        val any = line.items.isNotEmpty(); val judging = page == Page.COLOR || page == Page.COMP || full
        fun View.shown(on: Boolean) { visibility = if (on) View.VISIBLE else View.GONE }
        fullButton.shown(any); compare.shown(any && judging && !full); viewButton.shown(any && judging); scopesButton.shown(any && page == Page.COLOR && !full)
        switches[0].shown(any && judging && !gradeOn); switches[1].shown(any && judging && !transformOn)
        scopesButton.setColorFilter(if (scopesShown()) Ui.ACCENT else Ui.TEXT); scopesButton.contentDescription = "Scopes ${if (scopesShown()) "on" else "off"}"
        viewButton.setColorFilter(if (sight.any) Ui.ACCENT else Ui.TEXT)
    }

    private fun viewMenu() = tray.show("What the picture shows", listOf(Tray.Group("", listOf(
        Tray.Item("Grade", gradeOn) { gradeOn = !gradeOn; show() }, Tray.Item("Color transform", transformOn) { transformOn = !transformOn; show() }))) + if (page == Page.COLOR || full) sight.groups(line.color.master, line.color.peak) else emptyList())

    /** Passes on what the person wants to see besides the picture. */
    private fun showSight() {
        val c = line.color; val working = line.items.isNotEmpty() && (page == Page.COLOR || full)
        preview.master = c.master
        val hdr = c.master.hdr && preview.canHdr && preview.compare == null
        preview.watch = if (working) sight.watch(c.master, c.peak, hdr) else app.frame.gl.Watch()
        guides.visibility = if (working) View.VISIBLE else View.GONE
        guides.safe = sight.safe; guides.shape = sight.shape?.second; guides.bands = if (sight.falseColor) sight.bands(if (hdr) c.master else Master.SDR, c.peak) else emptyList()
        scopes.forEachIndexed { i, s -> s.meter = sight.meter(i) }
        preview.meters = if (page == Page.COLOR && !full && scopesShown()) List(2, sight::meter) else emptyList()
        outside.wanted = sight.outside
    }

    private fun moreTray() = tray.show("More color tools", Tray.Group("", tabs.indices.filter { it !in MAIN_TABS }.map { i -> Tray.Item(tabs[i].text.toString(), i == tab) { openTab(i) } }))

    internal fun openTab(i: Int) {
        tab = i
        tabs.forEachIndexed { k, t ->
            t.setTextColor(if (k == i) Ui.ACCENT else Ui.DIM)
            t.typeface = if (k == i) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            t.isSelected = k == i
        }
        tabPages.forEachIndexed { k, p -> p.visibility = if (k == i) View.VISIBLE else View.GONE }
        grading.bar.visibility = if (i < LOOK) View.VISIBLE else View.GONE
        shape.picking = false; reading = false; warping = false
        val rest = i !in MAIN_TABS
        moreTabs.text = if (rest) "${tabs[i].text} ▾" else "More ▾"; moreTabs.setTextColor(if (rest) Ui.ACCENT else Ui.DIM); moreTabs.typeface = if (rest) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        show()
    }

    internal fun section(s: String, to: LinearLayout = lookPage) = to.addView(words(s, 12f, Ui.DIM).apply { setPadding(0, dp(10), 0, dp(6)) })

    /** Which parts of the pages are open. */
    private val unfolded = hashSetOf("Area", "Correction")
    /** A heading that opens and closes what is below it, with [now] saying how it is set. Says whether it is open, and [again] has the page filled anew. */
    internal fun fold(s: String, now: String, to: LinearLayout, again: () -> Unit): Boolean {
        val open = s in unfolded
        to.addView(row(words(s, 14f).apply { layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT) }, words(if (open) "" else now, 13f, Ui.DIM).apply { gravity = Gravity.END; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(12), 0, dp(10), 0); layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }, words(if (open) "▴" else "▾", 14f, Ui.DIM)).apply {
            setPadding(dp(4), 0, dp(6), 0); contentDescription = s; stateDescription = if (open) "open" else "closed"; background = RippleDrawable(ColorStateList.valueOf(Ui.LINE), null, shape(-1))
            setOnClickListener { if (!unfolded.remove(s)) unfolded += s; again(); show() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(2) })
        return open
    }

    internal fun options(items: List<Triple<String, Boolean, () -> Unit>>, to: LinearLayout = lookPage, across: Int = 2) = items.chunked(across).forEach { pair ->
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
        val m = media; val s = seg; val o = out
        if (lutMix.value != o.lutMix) lutMix.value = o.lutMix
        val key = listOf(preview.canHdr, o.copy(lutMix = 1f), s?.id, s?.out == null, line.color, m?.id, m?.log, m?.levels, luts, reading && shape.picking, readout, tagsOf[m?.id], recipe()?.finished)
        if (key == lookShown) return
        lookShown = key
        lookPage.removeAllViews()
        fun wide(t: String, f: () -> Unit) = lookPage.addView(button(t) { f() }, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        fun note(t: String) = lookPage.addView(words(t, 12f, Ui.DIM).apply { setPadding(dp(3), dp(6), 0, 0) })
        if (m != null && !m.made) {
            section("Recorded as")
            wide("${m.log.label}  ▾") { chooseLog(m) }
            note("Frame reads this from the file when it can. Change it if the picture looks far too flat or too harsh.")
        }
        fun name(o: Output) = if (o.on) o.title() else "Off"
        fun own(l: Look) = s?.out?.let { it.on && it.look == l } == true
        val finished = recipe()?.finished == true
        if (s?.finished == true) note("This works on a picture that is finished already, so it has no color space transform of its own.")
        else { section("Color space transform of this clip, the last step on the Nodes tab")
        options(listOf(
            Triple("As the timeline", s?.out == null) { output(null, true) },
            Triple("Rec.709", own(Look.SCREEN)) { output(Output(), true) },
            Triple("Rec.709, before 0.9.5", own(Look.REC709)) { output(Output(Look.REC709), true) },
            Triple("Rec.709, before 0.5.2", own(Look.FILMIC)) { output(Output(Look.FILMIC), true) },
            Triple("Off", s?.out?.converts == false) { output(Output(Look.LOG), true) },
        ) + luts.map { n -> Triple(n, own(Look.LUT) && s?.out?.lut == n) { output(o.copy(look = Look.LUT, lut = n, on = true), true) } }
            + Triple("Import LUT…", false) { pick(PICK_LUT, "*/*", false) })
        if (finished && s?.finished != true) note("Not used right now: a Color space node already makes the finished picture.")
        }
        if (o.look == Look.LUT && s?.finished != true) {
            section("This LUT was made for")
            options(listOf(
                Triple(m?.log?.label ?: "The clip's log", !o.lutSLog3) { output(o.copy(lutSLog3 = false), true) },
                Triple("S-Log3 / S-Gamut3.Cine", o.lutSLog3) { output(o.copy(lutSLog3 = true), true) },
            ))
            lookPage.addView(lutMix.also { (it.parent as? ViewGroup)?.removeView(it) }, MATCH_PARENT, WRAP_CONTENT)
        }
        if (fold("The whole timeline", name(line.color.output), lookPage) { lookShown = null }) {
            wide("Nodes work in ${line.color.working?.label ?: "each clip's own colors"}  ▾") {
                val all = listOf<Log?>(null) + (Log.choices - Log.REC709)
                AlertDialog.Builder(this).setTitle("Nodes work in").setSingleChoiceItems(all.map { it?.label ?: "Each clip's own colors, no conversion" }.toTypedArray(), all.indexOf(line.color.working)) { d, i ->
                    // Without management the nodes do every conversion themselves.
                    val w = all[i]; apply(line.copy(color = line.color.copy(working = w, output = if (w == null) Output(Look.LOG) else if (line.color.working == null) Output() else line.color.output)), true); d.dismiss()
                }.setNegativeButton("Cancel", null).show()
            }
            wide("Usual transform: to ${name(line.color.output)}  ▾") {
                val all = listOf(Output(), Output(Look.REC709), Output(Look.FILMIC), Output(Look.LOG)) + luts.map { Output(Look.LUT, it) }
                AlertDialog.Builder(this).setTitle("Usual color space transform to").setSingleChoiceItems(all.map(::name).toTypedArray(), all.indexOfFirst { (if (line.color.output.on) it.look == line.color.output.look else it.look == Look.LOG) && it.lut == line.color.output.lut }) { d, i -> apply(line.copy(color = line.color.copy(output = all[i])), true); d.dismiss() }.setNegativeButton("Cancel", null).show()
            }
            note("Every clip is converted to the space the nodes work in. Changing it changes what existing grades look like.")
        }
        if (fold("Graded for", line.color.master.label, lookPage) { lookShown = null }) {
            fun make(m: Master, peak: Int = line.color.peak) = Triple(m.label, line.color.master == m) { trims = true; apply(line.copy(color = line.color.copy(master = m, peak = peak)), true) }
            options(Master.entries.map { make(it) }, across = 3)
            if (line.color.master == Master.HDR10) { note("Brightest highlights"); options(Hdr.PEAKS.map { p -> Triple("$p nits", line.color.peak == p) { apply(line.copy(color = line.color.copy(peak = p)), true) } }, across = 4) }
            if (line.color.master.hdr) {
                note((if (preview.canHdr) "" else "This screen cannot show HDR to Frame, so the picture is shown as normal video. The scopes and exports are HDR.\n") + "Highlights of log and HDR clips go up to the peak. Normal video, LUTs and pictures without a transform are laid in with their white at 203 nits.")
                note("The same grade makes normal video too. For differences, choose \"This clip, only in ${line.color.master.short}\" on the Nodes tab.")
            }
        }
        if (m != null && !m.made && fold("Levels", m.levels.label, lookPage) { lookShown = null })
            options(Levels.entries.map { l -> Triple(l.label, m.levels == l) { describe(m) { it.copy(levels = l) } } })
        if (m != null && !m.made && fold("What the camera recorded", tagsOf[m.id]?.take(28) ?: "", lookPage) { lookShown = null }) {
            options(listOf(Triple(if (reading && shape.picking) "Tap the picture…" else "Read a color", reading && shape.picking) {
                reading = !(reading && shape.picking); shape.picking = reading; forWhite = false; warping = false; shape.asks = "Tap the picture to read the camera's own values"; if (reading) readTags(m); show() }), across = 1)
            readout?.let { lookPage.addView(words(it, 14f).apply { setPadding(dp(3), dp(6), 0, 0) }) }
            note("In the file: " + (tagsOf[m.id] ?: "tap Read a color to see its color tags"))
        }
    }

    private fun output(o: Output?, done: Boolean) { seg?.let { s -> apply(line.change(s.id) { it.copy(out = o) }, done, s.id) } }

    /** Shows the camera's own code values under a finger, before anything is done to them. */
    private var reading = false
    private var readout: String? = null
    private val tagsOf = HashMap<String, String>()
    private fun readTags(m: Media) {
        if (m.id in tagsOf) return
        reader.execute {
            val t = runCatching { contentResolver.openFileDescriptor(Uri.parse(m.uri), "r")!!.use { fd -> FfmpegSource("", fd.fd).use { it.tags } } }.getOrElse { "could not be read" }
            runOnUiThread { tagsOf[m.id] = t; if (!isDestroyed) show() }
        }
    }

    /** [codes] are the camera's, from 0 to 1. */
    internal fun read(codes: FloatArray) {
        val (r, g, b) = codes.map { Math.round(it * 1023) }
        val l = media?.log ?: Log.SLOG3_CINE
        val stops = kotlin.math.log2((l.decode(codes[1].toDouble()) / .18).coerceAtLeast(1e-4))
        val cast = if (maxOf(kotlin.math.abs(r - g), kotlin.math.abs(b - g)) <= 4) "neutral" else listOfNotNull(
            if (kotlin.math.abs(r - g) > 4) "red ${if (r > g) "+" else "−"}${kotlin.math.abs(r - g)}" else null, if (kotlin.math.abs(b - g) > 4) "blue ${if (b > g) "+" else "−"}${kotlin.math.abs(b - g)}" else null).joinToString(", ") + " against green"
        shape.asks = "R $r  G $g  B $b   $cast"
        readout = "R $r  G $g  B $b, of 1023\n${cast.replaceFirstChar { it.uppercase() }}. ${"%+.1f".format(stops)} stops from mid grey."
        show()
    }

    private fun chooseLog(m: Media) = AlertDialog.Builder(this).setTitle("Recorded as")
        .setSingleChoiceItems(Log.choices.map { it.label }.toTypedArray(), m.log.ordinal) { d, i -> describe(m) { it.copy(log = Log.choices[i]) }; d.dismiss() }
        .setNeutralButton("Read from the file") { _, _ -> readLogs(listOf(m)) }
        .setNegativeButton("Cancel", null).show()

    /** Sets each clip to what its file says, as one step to undo. */
    internal fun readLogs(clips: List<Media>) = reader.execute {
        val found = clips.mapNotNull { m -> runCatching { m.id to app.frame.media.recordedAs(this, m) }.getOrNull() }.toMap()
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (project.change { d -> d.copy(media = d.media.map { m -> found[m.id]?.let { m.copy(log = it) } ?: m }) }) show()
            toast(if (found.size < clips.size) "${clips.size - found.size} of ${clips.size} files could not be read." else found.values.distinct().singleOrNull()?.let { "Recorded as ${it.label}" } ?: "${found.size} clips set")
        }
    }

    /** A change to how a file is read, which holds for every piece of it. */
    private fun describe(m: Media, f: (Media) -> Media) { if (project.change { it.withMedia(m.id, f) }) show() }

    private var maskShown: Any? = null
    /** Tapped colors are taken out of the key instead of into it. */
    private var leaveOut = false

    private fun fillMasks() {
        val g = grade
        if (page == Page.COMP) return
        if (l0(g)?.shape != Shape.SUBJECT) shape.drawing = 0
        val l = g.layers.getOrNull(layerAt)
        if (l != null) {
            maskSliders.forEach { (s, get, _) -> if (s.value != get(l)) s.value = get(l) }
            if (maskWheel.value != l.push) maskWheel.value = l.push
        }
        mark(whiteButton, shape.picking && forWhite)
        shape.layer = if (page == Page.COLOR && tab == MASKS && !comparing && gradeOn && !full && preview.compare == null) l else null
        placeShape()
        shape.dots = if (l?.shape == Shape.SUBJECT) subjects.taps else emptyList()
        shape.asked = if (l?.shape == Shape.SUBJECT) subjects.asked else emptyList()
        val key = listOf(g.layers.size, layerAt, l?.key, l?.kind, l?.colors?.size, leaveOut, l?.shape, l?.invert, shape.drawing, g.layers.map { it.spot to it.subject }, l?.refine, showMask, shape.picking, if (l?.shape == Shape.SUBJECT) subjects.key() to l.subject else if (l != null && l.shape != Shape.NONE) tracking.key() else null)
        if (key == maskShown) return
        maskShown = key
        maskBar.removeAllViews()
        fun put(which: List<Int>) { if (l != null) for (i in which) maskSliders[i].let { (v, _, on) -> if (on(l)) maskBar.addView(v, MATCH_PARENT, WRAP_CONTENT) } }
        options(g.layers.indices.map { i -> Triple(g.layers[i].let { x -> if (x.spot == 0) "${i + 1}" else "${maskOf(g, x) + 1} ${if (x.spot > 0) "fill" else "cut"}" }, i == layerAt) { layerAt = i; show() } } +
            (if (g.layers.size < Layer.MAX) listOf(Triple("+ Mask", false) { layerAt = g.layers.size; change(g.copy(layers = g.layers + Layer()), true) }) else emptyList()), maskBar, 5)
        if (l == null) {
            maskBar.addView(words("A mask limits a correction to one color, one area, or both. Add one to start.", 13f, Ui.DIM).apply { setPadding(dp(3), dp(10), dp(3), 0) })
            return
        }
        if (l.spot != 0) { fillSpot(g, l); return put(maskSliders.indices.toList()) }
        // Tapping and tracking come first, so that nothing has to be scrolled to while working on a subject.
        val own = seg?.made != true
        if (!own) {} else if (l.shape == Shape.SUBJECT) { section("Subject", maskBar); subjects.fill(maskBar); if (subjects.tracked) spots(l) }
        else if (l.shape != Shape.NONE) { section("Follow motion", maskBar); tracking.fill(maskBar) }
        // Seeing it and turning it round belong to every mask, so they stay in reach.
        options(listOf(
            Triple("Show mask", showMask) { showMask = !showMask; show() },
            Triple("Invert", l.invert) { grading.mask(layerAt) { it.copy(invert = !l.invert) } },
            Triple("Delete mask", false) { deleteMask(g) },
        ), maskBar, 3)
        if (fold("Area", l.shape.label, maskBar) { maskShown = null }) {
            options((listOf(Shape.NONE, Shape.SUBJECT) + Shape.entries).distinct().filter { own || it != Shape.SUBJECT }.map { s -> Triple(s.label, l.shape == s) {
                // Seeing the mask is half the work with a subject, so it shows from the start.
                if (s == Shape.SUBJECT) showMask = true
                grading.mask(layerAt) { o -> o.shaped(s).let { if (s == Shape.SUBJECT && it.subject == 0) it.copy(subject = app.frame.Subject.newId()) else it } }
            } }, maskBar, 4)
            if (l.shape.free) maskBar.addView(words("Drag corners in the picture. Double-tap the line to add one, or a corner to remove it." + if (l.shape == Shape.CURVE) " Tap a corner to see the handles that bend the line." else "", 12f, Ui.DIM).apply { setPadding(dp(3), dp(4), dp(3), 0) })
            val hint = if (own && l.shape != Shape.NONE && l.shape != Shape.SUBJECT) tracking.hint else null
            if (hint != null) maskBar.addView(words(hint, 12f, Ui.DIM).apply { setPadding(dp(3), dp(4), dp(3), 0) })
        }
        if (l.shape != Shape.NONE && fold("Edge", "", maskBar) { maskShown = null }) put(EDGE)
        if (fold("Color key", if (l.key) l.kind.label else "Off", maskBar) { maskShown = null }) {
            options(KeyKind.entries.map { k -> Triple(k.label, l.kind == k) { grading.mask(layerAt) { it.copy(kind = k) } } }, maskBar, 3)
            if (l.kind == KeyKind.COLORS) options(listOf(Triple("Leave out", leaveOut) { leaveOut = !leaveOut; show() }, Triple("Forget last (${l.colors.size})", false) { grading.mask(layerAt) { it.copy(colors = it.colors.dropLast(1)) } }), maskBar)
            options(listOf(
                Triple(if (shape.picking && !forWhite) "Tap the picture…" else "Pick a color", shape.picking && !forWhite) { reading = false; warping = false; shape.picking = !shape.picking || forWhite; forWhite = false; shape.asks = "Tap a color in the picture"; show() },
                Triple("Use the key", l.key) { grading.mask(layerAt) { it.copy(key = !l.key) } },
            ), maskBar)
            put(KEYS)
        }
        if (fold("Correction", "", maskBar) { maskShown = null }) { put(CORRECT); if (l.spot == 0) maskBar.addView(maskWheel, MATCH_PARENT, dp(190)) }
    }

    private fun l0(g: Grade): Layer? { layerAt = layerAt.coerceIn(0, maxOf(0, g.layers.size - 1)); return g.layers.getOrNull(layerAt) }
    /** The first mask that the spot [x] belongs to, or -1. */
    private fun maskOf(g: Grade, x: Layer) = g.layers.indexOfFirst { it.has(x) }
    /** A subject's mask takes its spots with it, unless another mask still uses them. */
    private fun deleteMask(g: Grade) { val rest = g.layers.filterIndexed { i, _ -> i != layerAt }; val gone = g.layers[layerAt]
        change(g.copy(layers = rest.filter { x -> !gone.has(x) || rest.any { it.has(x) } }), true) }

    private fun spots(l: Layer) {
        section("Mend the mask", maskBar)
        maskBar.addView(words(if (shape.drawing != 0) "Now draw a loop around it in the picture. Two fingers still zoom." else "For a hole or a piece of background that taps do not mend: go to a frame that shows it, press one of these and circle it in the picture. The spot then follows the subject.", 12f, Ui.DIM).apply { setPadding(dp(3), dp(2), dp(3), dp(4)) })
        fun way(n: String, how: Int) = Triple(n, shape.drawing == how) {
            if (shape.drawing == how) shape.drawing = 0
            else if (grade.layers.size >= Layer.MAX) toast("A node holds ${Layer.MAX} masks and spots together. Delete one first, or go on in a new node.")
            else { setPlaying(false); shape.picking = false; showMask = true; shape.drawing = how }
            show() }
        options(listOf(way("Fill a spot", 1), way("Cut a spot", -1)), maskBar)
    }

    /** A finger drew a loop on the picture. */
    private fun circled(way: List<Pair<Float, Float>>) {
        val how = shape.drawing; val g = grade; val l = g.layers.getOrNull(layerAt)?.takeIf { it.shape == Shape.SUBJECT } ?: return
        val spot = Layer.loop(way, shapeOf(), l.subject, how) ?: return toast("Draw a loop around the whole place.")
        shape.drawing = 0; layerAt = g.layers.size
        change(g.copy(layers = g.layers + spot), true)
        if (grading.scope == Scope.CLIP) tracking.trace(true, true)
        show()
    }

    /** The Masks tab for a spot, which has no correction of its own. */
    private fun fillSpot(g: Grade, l: Layer) {
        val of = maskOf(g, l)
        section(if (l.spot > 0) "Filled spot" else "Cut spot", maskBar)
        maskBar.addView(words(if (of < 0) "The mask of this spot follows another subject now, so the spot does nothing." else "This spot ${if (l.spot > 0) "adds to" else "is cut out of"} mask ${of + 1}. Drag it or its corners where it slips.", 13f).apply { setPadding(dp(3), 0, dp(3), dp(6)) })
        options(listOfNotNull(if (of < 0) null else Triple("Back to mask ${of + 1}", false) { layerAt = of; show() }, Triple("Delete spot", false) { deleteMask(g) }), maskBar)
        section("Follow motion", maskBar); tracking.fill(maskBar)
        section(if (l.spot > 0) "What it adds" else "What it cuts", maskBar)
        options(listOf(Triple(if (l.spot > 0) "Only the subject's colors" else "Only background colors", l.refine > 0) { grading.mask(layerAt) { it.copy(refine = 1f) } }, Triple("All of the loop", l.refine == 0f) { grading.mask(layerAt) { it.copy(refine = 0f) } }), maskBar)
        options(listOf(Triple("Show mask", showMask) { showMask = !showMask; show() }), maskBar)
    }

    internal fun toTop() { (maskBar.parent as ScrollView).smoothScrollTo(0, 0) }

    private fun showOpacity(s: Segment) { val v = s.value(Prop.OPACITY, line.rate.floor(posUs.coerceIn(s.startUs, maxOf(s.startUs, s.endUs - 1)))); if (opacity.value != v) opacity.value = v }

    /** Draws a line around the picture that fingers can move on the Edit page. */
    private fun placeOutline() {
        if (page == Page.COMP) return placeComp()
        val s = clipPanel.piece?.takeIf { page == Page.EDIT && !full && clipPanel.placing && it.on }; val m = project.of(s); val text = clipPanel.writing
        viewer.onPlace = if (s == null || m == null) null else { k, x, y, turn, done -> preview.zoom.place(viewer.width, viewer.height, viewSize()).let { if (text) clipPanel.text.placed(k, x / it.width(), y / it.height(), turn, done) else clipPanel.placed(k, x / it.width(), y / it.height(), turn, done) } }
        val us = line.rate.floor(posUs)
        if (s == null || m == null || us !in s.startUs until s.endUs) { guides.outline = null; return }
        val f = preview.zoom.place(viewer.width, viewer.height, viewSize()); guides.picture = f
        val q = s.posed(us) ?: Posed.REST; val w = q.forth(Compositor.place(if (s.titled) viewSize() else m.shape, viewSize(), s.fill), viewSize())
        guides.outline = (if (text) (clipPanel.text.outline() ?: run { guides.outline = null; return }).toList().chunked(2) { it[0] to it[1] } else if (clipPanel.part == ClipPanel.Part.EFFECTS) clipPanel.effects.outline() ?: run { guides.outline = null; return } else listOf(q.left to q.top, 1 - q.right to q.top, 1 - q.right to 1 - q.bottom, q.left to 1 - q.bottom)).flatMap { (x, y) -> listOf(f.left + w.x(x.toDouble(), y.toDouble()).toFloat() * f.width(), f.top + w.y(x.toDouble(), y.toDouble()).toFloat() * f.height()) }.toFloatArray()
    }

    /** Takes places in the picture of the clip, whose edges are [ShapeView.picture], to the screen. */
    private var seenBy = Matrix()
    /** A place on the screen in shares of the clip's picture. */
    private fun onClip(x: Float, y: Float): Pair<Float, Float>? { val r = shape.picture; if (r.isEmpty) return null; val p = floatArrayOf(x, y); Matrix().also { seenBy.invert(it) }.mapPoints(p); return (p[0] - r.left) / r.width() to (p[1] - r.top) / r.height() }
    /** The outline of what fingers move on the Composite page. */
    private fun placeComp() {
        val r = shape.picture; val l = if (r.isEmpty) null else comps.outline(); guides.picture = preview.zoom.place(viewer.width, viewer.height, viewSize())
        viewer.onPlace = if (l == null) null else { k, x, y, turn, done -> val by = seenBy.mapRadius(1f).coerceAtLeast(.01f); comps.placed(k, x / by / r.width(), y / by / r.height(), turn, done) }
        guides.outline = l?.flatMap { (x, y) -> listOf(r.left + x * r.width(), r.top + y * r.height()) }?.toFloatArray()?.also { seenBy.mapPoints(it) }
    }

    internal fun placeShape() {
        if (page != Page.COMP) placeOutline()
        val f = preview.zoom.place(viewer.width, viewer.height, viewSize())
        guides.picture = f
        val m = media ?: return
        val b = Compositor.place(m.shape, viewSize(), seg!!.fill)
        val r = android.graphics.RectF(f.left + b.x * f.width(), f.top + b.y * f.height(), f.left + (b.x + b.w) * f.width(), f.top + (b.y + b.h) * f.height())
        shape.picture = r
        if (page != Page.COLOR && page != Page.COMP || r.isEmpty) return
        // A steadied picture is moved on the screen, and a tracked window along with what it follows.
        val us = shownUs(); val w = shapeOf()
        val back = project.steadied(seg!!, m)?.at(us)?.inverse() ?: Warp.NONE
        val l = shape.layer; val along = if (page == Page.COMP) comps.move() else if (l == null || l.shape == Shape.SUBJECT || tracking.motion == null) Warp.NONE else l.middle(w).let { (x, y) -> tracking.motion!!.at(us, l.use, x, y) }
        // A picture that was put somewhere else on the Edit page: from where it would lie by itself to where it is.
        val moved = Matrix(); seg?.posed(line.rate.floor(posUs))?.let { q ->
            val t = q.forth(b, viewSize()).even().m; val to = Matrix().apply { setValues(FloatArray(9) { t[it].toFloat() }) }
            moved.setRectToRect(r, android.graphics.RectF(0f, 0f, 1f, 1f), Matrix.ScaleToFit.FILL); moved.postConcat(to); moved.postScale(f.width(), f.height()); moved.postTranslate(f.left, f.top)
        }
        fun onScreen(q: Warp) = Matrix().apply { setValues((Warp(doubleArrayOf(r.height().toDouble(), 0.0, r.left.toDouble(), 0.0, r.height().toDouble(), r.top.toDouble(), 0.0, 0.0, 1.0)) * q *
            Warp(doubleArrayOf(r.height().toDouble(), 0.0, r.left.toDouble(), 0.0, r.height().toDouble(), r.top.toDouble(), 0.0, 0.0, 1.0)).inverse()).even().m.let { FloatArray(9) { i -> it[i].toFloat() } }); postConcat(moved) }
        seenBy = onScreen(back); shape.place(seenBy, onScreen(back * along))
        if (page == Page.COMP) placeComp()
    }

    private fun zoomBy(by: Float, x: Float, y: Float, dx: Float, dy: Float) {
        val c = preview.compare
        if (by == 1f && c != null && c.how != Wipe.SPLIT) { // one finger moves the line
            val f = preview.zoom.place(viewer.width, viewer.height, viewSize())
            preview.compare = c.copy(at = (c.at + if (c.how == Wipe.SIDE) dx / f.width() else dy / f.height()).coerceIn(0f, 1f))
            return
        }
        if (line.items.isNotEmpty()) zoomTo(preview.zoom.change(by, x, y, dx, dy, viewer.width, viewer.height, viewSize()))
    }

    private fun zoomTo(z: Zoom) {
        if (z == preview.zoom) return
        preview.zoom = z
        zoomed.visibility = if (z.scale > 1f) View.VISIBLE else View.GONE
        zoomed.text = "Reset zoom  %.1f×".format(z.scale)
        placeShape()
        wantDetail()
    }

    private val closeUp = Runnable { showDetail() }
    private val reader = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var detailFor = 0

    /** Proxies hold less detail than the camera file, so a paused close-up is read from the original after a moment. */
    private fun wantDetail() {
        detailFor++
        viewer.removeCallbacks(closeUp)
        if (preview.zoom.scale > 1.2f && player?.playing != true) viewer.postDelayed(closeUp, 350)
    }

    private fun showDetail() {
        val s = seg ?: return
        val m = media ?: return
        val i = m.info ?: return
        if (m.made || (m.ready && !m.proxy) || detailShown == s.id to posUs) return
        val ticket = detailFor
        val frameAt = line.rate.floor(posUs.coerceIn(s.startUs, maxOf(s.startUs, s.endUs - 1)))
        val at = Playable.aim(s, if (s.speed == null) posUs else frameAt, i.fps)
        val here = s.id to posUs
        reader.execute {
            runCatching {
                contentResolver.openFileDescriptor(Uri.parse(m.uri), "r")!!.use { fd -> FfmpegSource("", fd.fd).use { src ->
                    if (ticket != detailFor) return@execute
                    src.seek(at)
                    val f = src.next() ?: return@execute
                    if (ticket != detailFor) return@execute
                    if (preview.still(s.id, f, cameraYuv(i))) runOnUiThread { if (ticket == detailFor) detailShown = here }
                } }
            }
        }
    }
    private var detailShown: Pair<String, Long>? = null

    /** Lays a still over the picture, or takes it away. */
    internal fun comparing(c: Compare?) { preview.compare = c; show() }

    internal fun addEffect() { if (seg != null) chooseEffect(this) { grading.effect(it); openTab(0) } }

    private var pointing: ((Float, Float) -> Unit)? = null
    /** Asks for a place in the picture. */
    internal fun point(asks: String = PLACE, f: (Float, Float) -> Unit) { if (page == Page.COLOR) grading.settle(); reading = false; warping = false; forWhite = false; pointing = f; shape.picking = true; shape.asks = asks; pointed = asks; show() }
    private var pointed = ""

    private fun picked(x: Float, y: Float): Unit = pointing.takeIf { shape.asks == pointed }.let { f -> pointing = null; if (f != null) { shape.picking = false; f(x, y) } else color(x, y) }
    private fun color(x: Float, y: Float) = if (reading) preview.pick(seg?.id ?: "", Node.START, x, y, plain = true) { read(it) } else if (warping) preview.pick(seg?.id ?: "", nodePath(), x, y, warper = true) { (h, s, v) -> shape.picking = false; warping = false; extras.found(h, s, v) } else if (forWhite) preview.pick(seg?.id ?: "", nodePath(), x, y, plain = true) { white(it) } else preview.pick(seg?.id ?: "", nodePath(), x, y) { (h, s, v) ->
        val l = grade.layers.getOrNull(layerAt) ?: return@pick
        // Several colors can be tapped one after another.
        if (l.kind != KeyKind.COLORS) shape.picking = false
        val a = h * 2 * Math.PI; val cx = s * kotlin.math.cos(a).toFloat(); val cy = s * kotlin.math.sin(a).toFloat()
        val r = v + cy / 3 * 1.5748f; val b = v + cx / 3 * 1.8556f; val g = (v - .2126f * r - .0722f * b) / .7152f
        grading.mask(layerAt) { o -> when (l.kind) {
            KeyKind.HSL -> o.copy(key = true, hue = h, hueWidth = .05f, satLo = (s * .5f).coerceIn(0f, 1f), satHi = (s * 1.8f + .05f).coerceIn(0f, 1f), lumLo = (v - .2f).coerceIn(0f, 1f), lumHi = (v + .2f).coerceIn(0f, 1f))
            KeyKind.RGB -> o.copy(key = true, rgb = listOf(r, g, b).flatMap { listOf((it - .06f).coerceIn(0f, 1f), (it + .06f).coerceIn(0f, 1f)) })
            KeyKind.COLORS -> o.copy(key = true, colors = (o.colors + Tapped(v, cx, cy, !leaveOut)).takeLast(Layer.COLORS))
        } }
    }

    /** The chosen node in the picture's recipe. */
    private fun nodePath() = grading.path

    /** [codes] is what reaches the node at the place that should be neutral. */
    internal fun white(codes: FloatArray) {
        shape.picking = false; forWhite = false
        val space = recipe()?.spaces?.get(nodePath()) ?: Log.SLOG3_CINE
        val b = if (codes.any { it > .93f }) null else neutralize(DoubleArray(3) { space.decode(codes[it].toDouble()) }, space.gamut)
        if (b == null) { toast("That spot is too ${if (codes.any { it > .93f }) "bright" else "dark"} to measure. Tap another one."); show(); return }
        change(grade.copy(temp = b.first.toFloat(), tint = b.second.toFloat()), true)
    }

    private fun layer(done: Boolean, moved: Boolean = false, f: (Layer) -> Layer) {
        val at = layerAt
        val old = grade.layers.getOrNull(at) ?: return
        val new = f(old)
        fun place(l: Layer) = listOf(l.cx, l.cy, l.rx, l.ry, l.angle, l.corners)
        // Only the place of a tracked window has keys. Its other settings are the same all the time, unless the whole node has keys.
        if (tracking.motion != null && grading.placesOnly) {
            if (!moved && place(new) == place(old)) return grading.mask(at, done, f)
            if (tracking.here) return grading.pin(at, new, tracking.anchor(), done)
            return grading.mask(at, done) { l -> l.copy(cx = l.cx + new.cx - old.cx, cy = l.cy + new.cy - old.cy, rx = l.rx * new.rx / old.rx, ry = l.ry * new.ry / old.ry, angle = l.angle + new.angle - old.angle,
                corners = if (l.corners.size != new.corners.size) l.corners else l.corners.mapIndexed { i, c -> val n = new.corners[i]; val o = old.corners[i]; Corner(c.x + n.x - o.x, c.y + n.y - o.y, c.hx + n.hx - o.hx, c.hy + n.hy - o.hy) }) }
        }
        change(grade.copy(layers = grade.layers.mapIndexed { i, l -> if (i == at) new else l }), done)
    }

    // ---- Grade ----

    internal fun change(g: Grade, done: Boolean) = grading.change(g, done)

    /** Every edit goes through here: shown at once, and saved with an undo step when it is [done]. [graded] is a piece whose grade changed. */
    internal fun apply(t: Timeline, done: Boolean, graded: String? = null) {
        line = t
        if (done) {
            if (peek == null) project.change { d -> d.withTimeline(t).let { if (t.color == d.timeline.color) it else it.colored(t.color) }.let { if (graded != null) it.synced(graded) else it } }
            line = current()
        }
        posUs = posUs.coerceIn(0, total())
        syncPlayer()
        show()
    }

    /** An edit of more than the timeline. */
    internal fun document(f: (Document) -> Document) = step { change(f) }

    private fun step(f: Project.() -> Boolean) {
        endJog(false)
        if (!project.f()) return
        line = current()
        posUs = posUs.coerceIn(0, total())
        syncPlayer()
        show()
    }

    private fun total() = line.endUs
    private fun frameSize() = if (line.width > 0) line.width to line.height else 16 to 9
    /** What the viewer shows. On the Color page a clip that is alone fills it, without the timeline's black bars, to judge color as large as possible. */
    private var shownSize = 16 to 9
    private fun viewSize(): Pair<Int, Int> {
        val s = if (page == Page.COLOR || page == Page.COMP) project.document.visible(posUs, line).singleOrNull() else null
        return s?.takeIf { !it.fill && it.opacity == 1f && it.pose.plain && it.blend == Blend.NORMAL }?.let { project.of(it)?.shape } ?: frameSize()
    }

    /** What is left when every transform is off. Ordinary video is a finished picture already, and would turn flat as a log. */
    internal fun recorded(m: Media) = if (m.log == Log.REC709) Output() else Output(Look.LOG)

    /** Laying out text takes a moment, so what stays the same is kept. */
    private var texts: Map<String, Pair<Any, app.frame.text.Letters>> = emptyMap()
    private var textsNow = HashMap<String, Pair<Any, app.frame.text.Letters>>()
    private fun letters(id: String, key: Triple<Pair<Int, Int>, app.frame.Title, Pair<Long, Long>>) = (texts[id]?.takeIf { it.first == key } ?: (key to app.frame.text.Letters(key.first, key.second, key.third.first, key.third.second))).also { textsNow[id] = it }.second

    /** Puts the current grade on the picture and on every control. */
    internal fun show() {
        val plain = comparing || !gradeOn; val log = !transformOn
        fun view(x: Sheet): PieceView {
            val s = x.s; val m = x.m; val i = m.info!!; val t = line
            // Fixed here, because the drawing thread reads them later.
            val steady = if (s.made) null else project.steadied(s, m)
            val (w, h) = if (s.made) x.shape else i.width to i.height
            return PieceView(s.id, w, h, if (m.proxy) PROXY_YUV else cameraYuv(i), !m.proxy && !i.fullRange, i.rotation, s.fill, { us -> s.value(Prop.OPACITY, us) }, { us -> s.posed(us) }, s.speed != null, s.pose.keys.isNotEmpty() || (s.nodes + s.effects + if (s.made) x.t.nodes else emptyList()).any { it.keys.isNotEmpty() || it.use?.let { u -> Effects[u.type]?.moves } == true } || s.comp?.let { c -> c.on && c.tiles.any { it.moves } } == true || x.title?.let { it.come != null || it.go != null || it.roll } == true, s.startUs, maxOf(s.startUs, s.endUs - 1), s.blend,
                { at -> t.rate.snap(s.timeOf(at).coerceIn(s.startUs, maxOf(s.startUs, s.endUs - 1))) }, { id, us -> project.matte(m, id, us) }, { id, us -> project.motions.spot(id, us, i.fps) }, { us -> steady?.at(us) },
                s.paint, s.adjusts, if (s.line == null) null else x.inside.map(::view), x::hides, { at, us ->
                x.recipe(at, project.motions::get, us, cube = project::cube).let { r -> if (!plain && !log) r else r.copy(nodes = r.nodes.map { n -> if (plain && (n.tool == Tool.GRADE || n.tool == Tool.EFFECT) || log && n.tool == Tool.SPACE) n.copy(on = false) else n }, out = if (!log || r.done) r.out else recorded(m)) }
            }, x.title?.let { w -> letters(s.id, Triple(x.canvas, w, x.ownFrom to x.ownTo)) }, x::turning,
                // Holding the button to compare shows the clip as it was before its composite.
                s.comp?.takeIf { it.on && !(comparing && page == Page.COMP) }?.let { c ->
                    val (tile, alpha) = if (composing) comps.view(s.id) else null to false; val step = t.rate.us(1); val from = x.ownFrom; val to = x.ownTo; val size = x.shape
                    { at, composer -> Scene(c, composer, s.mediaTime(at), step, at, from, to, size, project.motions::get, tile, alpha) } }, x.row, m.id)
        }
        textsNow = HashMap(); val pieces = project.document.sheets(line).map(::view); texts = textsNow
        arrange()
        showSwitches()
        showSight()
        shownSize = viewSize()
        preview.setPieces(pieces, shownSize, if (page == Page.COLOR && tab == MASKS && showMask && grade.layers.isNotEmpty() && !comparing && gradeOn && grading.node.on) Triple(seg!!.id, nodePath(), layerAt) else null)
        fillControls()
        fillLook()
        fillMasks()
        if (page == Page.COLOR && tab == STABILIZE) steady.fill()
        if (jog == null) chosen = chosen.filterTo(LinkedHashSet()) { line[it] != null }
        watchBack()
        sounds().firstOrNull()?.let { if (volume.value != it.volume) volume.value = it.volume }
        pictures().firstOrNull()?.let { showOpacity(it) }
        fillTools()
        if (page == Page.EDIT) clipPanel.fill()
        if (page == Page.AUDIO) mixer.fill()
        if (page == Page.COMP) { placeShape(); comps.fill() }
        placeOutline()
        for ((v, on) in listOf(undoButton to project.canUndo, redoButton to project.canRedo, compare to (seg != null))) { v.isEnabled = on; v.alpha = if (on) 1f else .35f }
        for (t in listOf(track, tracks)) { t.shown = jog?.now ?: if (peek == null) line else project.document.timeline; t.timeUs = jog?.takeIf { it.run != null }?.edge ?: if (peek == null) posUs else linePos }
        tracks.chosen = chosen
        showTime()
    }

    /** Sets the controls to the chosen node. Its settings can change with the playhead. */
    private fun fillControls() {
        val grade = grade
        preview.stillAt = if (player?.playing == true) -1 else line.rate.floor(posUs.coerceIn(0, maxOf(0, line.endUs - 1)))
        listOf(grade.lift, grade.gamma, grade.gain, grade.offset).forEachIndexed { i, w -> if (wheels[i].value != w) wheels[i].value = w }
        sliders.forEach { (s, get) -> if (s.value != get(grade)) s.value = get(grade) }
        curve.tint = if (channel < 4) Ui.CHANNELS[channel] else Ui.TEXT
        curve.around = channel in 4..6; curve.level = channel >= 7
        val c = if (channel < 4) grade.curves[channel] else if (channel >= 7) grade.more.satCurves[channel - 7] else grade.hueCurves[channel - 4]
        if (curve.value != c) curve.value = c
        curveTabs.forEachIndexed { i, t -> mark(t, i == channel) }
        if (page == Page.COLOR) { grading.fill(); extras.fill(tab, WHEELS) }
        track.marks = if (page == Page.COLOR) grading.marks else emptyList()
    }

    private fun showTime() {
        val fps = line.rate.fps
        val j = jog
        clock.text = if (line.items.isEmpty()) "" else if (j != null) "${if (j.start) "Starts" else "Ends"} at ${timecode(if (j.start) j.edge else j.edge + line.rate.us(1), fps)}" else "${timecode(posUs, fps)} / ${timecode(total(), fps)}"
        title.text = if (page == Page.EDIT) "${line.name}  ▾" else project[peek]?.name ?: media?.name ?: "Frame"
        mediaPage.at(if (peek != null && total() > 0 && project[peek]?.info != null) posUs.toFloat() / total() else null)
        val p = Jobs.current as? Prepare
        facts.text = if (p != null) "Making a proxy of ${project[p.media]?.name}, ${(p.progress * 100).toInt()}%" else if (seg?.made == true) seg!!.let { if (it.adjusts) "Works on everything below it" else if (it.line != null) "Compound clip" else if (it.titled) "Title" else "Made by Frame" } else media?.let { m -> m.info?.summary?.plus(if (m.bare) " · No proxy" else "") } ?: if (media != null) "Reading…" else "Color and edit"
        facts.visibility = if (page == Page.MEDIA || p != null || page != Page.EDIT && media?.info == null) View.VISIBLE else View.GONE
    }

    // ---- Clips ----

    /** The project changed underneath: a file was read, a proxy finished, or an edit was saved. */
    private fun projectChanged() {
        if (dragFrom == null) line = current()
        project.media.filter { it.error != null }.let { bad ->
            if (bad.isEmpty()) return@let
            say((if (bad.size == 1) "One file could not be imported." else "${bad.size} files could not be imported.") + bad.take(8).joinToString("") { "\n\n${it.name}\n${it.error}" })
            project.amend { d -> d.copy(media = d.media.filter { it.error == null }) }
        }
        if (peek != null && project[peek] == null) openClip(null)
        if (dragFrom == null) line = current()
        project.notice?.let { project.notice = null; say(it) }
        Jobs.tidy(this, project)
        mediaPage.refresh()
        syncPlayer()
        show()
        refreshJobs()
    }

    /** What a piece shows small on the timeline. */
    private fun thumb(s: Segment): Bitmap? {
        if (!s.made) return thumb(s.media)
        s.paint?.let { p -> return paints.getOrPut(p) { p.small() } }
        fun first(id: String?): Bitmap? = project.document.timelines.firstOrNull { it.id == id }?.video?.flatMap { it.items }?.firstNotNullOfOrNull { if (it.line != null) first(it.line) else thumb(it) }
        return s.line?.let(::first)
    }
    private val paints = HashMap<app.frame.Paint, Bitmap>()
    private fun app.frame.Paint.small(): Bitmap {
        val w = 32; val h = 18; val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); val p = Paint()
        val x = a or 0xFF000000.toInt(); val y = this.b or 0xFF000000.toInt()
        when (fill) {
            app.frame.Fill.SOLID -> c.drawColor(x)
            app.frame.Fill.LINEAR -> { val t = Math.toRadians(angle.toDouble()); val dx = (Math.cos(t) * w / 2).toFloat(); val dy = (Math.sin(t) * h / 2).toFloat(); p.shader = android.graphics.LinearGradient(w / 2 - dx, h / 2 - dy, w / 2 + dx, h / 2 + dy, x, y, android.graphics.Shader.TileMode.CLAMP); c.drawPaint(p) }
            app.frame.Fill.ROUND -> { p.shader = android.graphics.RadialGradient(w / 2f, h / 2f, w * .57f, x, y, android.graphics.Shader.TileMode.CLAMP); c.drawPaint(p) }
            app.frame.Fill.BARS -> listOf(0xBFBFBF, 0xBFBF00, 0x00BFBF, 0x00BF00, 0xBF00BF, 0xBF0000, 0x0000BF).forEachIndexed { i, v -> p.color = v or 0xFF000000.toInt(); c.drawRect(i * w / 7f, 0f, (i + 1) * w / 7f, h.toFloat(), p) }
            app.frame.Fill.STEPS -> for (i in 0..10) { val v = i * 255 / 10; p.color = android.graphics.Color.rgb(v, v, v); c.drawRect(i * w / 11f, 0f, (i + 1) * w / 11f, h.toFloat(), p) }
        }
        return b
    }

    private fun thumb(id: String): Bitmap? = thumbs[id] ?: project.thumbFile(id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }?.also { thumbs[id] = it }

    private fun surfacesReady(s: List<Surface>) {
        player?.release()
        // What was tapped belongs to the frame that shows, not to the one that is still on its way.
        preview.onFrame = { if (player?.playing != true && page == Page.COLOR && tab == MASKS && !isDestroyed) fillMasks() }
        player = Player(s, preview::setSlot, preview::setShown, { i, p, f -> preview.frame(i, p.id, f, p.soft!!) }, { t -> moveTo(t) }, { ending = true; setPlaying(false); ending = false }, { say(it) })
        loaded = emptyList()
        syncPlayer()
    }

    private fun syncPlayer() {
        val p = player ?: return
        val (v, a, desk) = project.playables(this, line)
        // Loudness and most effects change while it plays on. Only what needs another plan starts over.
        val key = (v + a).map { "${it.id} ${it.file} ${it.startUs} ${it.inUs} ${it.outUs} ${it.soundShiftUs} ${it.lane} ${it.covers} ${it.bare} ${it.ramps} ${it.speed} ${it.to?.key} ${it.strip?.slow}" + if (it.strip == null) "" else " ${a.indexOfFirst { o -> o.strip == it.strip }}" } +
            (desk + a.flatMap { x -> generateSequence(x.to) { it.to } }).distinct().map { "${it.key} ${it.to?.key} ${it.strip.slow}" } + "${total()}"
        if (key == loaded) return p.tune(project.tuning(line))
        loaded = key
        p.load(v, a, total(), posUs, desk)
        detailShown = null
        wantDetail()
    }

    /** Goes to where a moment of a piece's file is shown. */
    internal fun seekFile(s: Segment, us: Long) = seekTo((s.timeOf(us) + if (s.speed != null) line.rate.us(1) - 1 else 0).coerceIn(s.startUs, s.endUs - 1))

    internal fun seekTo(us: Long) {
        if (player?.playing == true) setPlaying(false)
        player?.seek(us)
        moveTo(us)
        detailShown = null
        wantDetail()
    }

    /** The playhead moved, which can change the selected piece. */
    private fun moveTo(us: Long) {
        val before = seg?.id
        preview.playAt = line.rate.floor(us.coerceIn(0, maxOf(0, line.endUs - 1)))
        posUs = us
        jog?.let { if (it.run != null) { jogged(it, us); showTime(); return } }
        if (seg?.id != before || viewSize() != shownSize) show() else { if (peek == null) { track.timeUs = us; tracks.timeUs = us }; showTime(); if (page == Page.COLOR) { fillControls(); if (tab == MASKS) fillMasks() } else { if (page == Page.COMP) comps.moved(); if (page == Page.EDIT && chosen.isNotEmpty()) { clipPanel.moved(); pictures().firstOrNull()?.let(::showOpacity); if (clipPanel.placing) placeOutline() }; preview.stillAt = if (player?.playing == true) -1 else line.rate.floor(us.coerceIn(0, maxOf(0, line.endUs - 1))) } }
    }

    private fun setPlaying(on: Boolean) {
        val j = jog
        if (on && j != null && j.run == null) return runJog(1)
        val p = player
        // Speaking may go on after the end of the timeline.
        if (!on && voice.on && !ending) voice.stop()
        if (on) p?.play() else p?.pause()
        mixer.beat()
        val now = p?.playing == true
        preview.stillAt = if (now) -1 else line.rate.floor(posUs.coerceIn(0, maxOf(0, line.endUs - 1)))
        detailShown = null
        wantDetail()
        playButton.setImageResource(if (now) R.drawable.ic_pause else R.drawable.ic_play)
        playButton.contentDescription = if (now) "Pause" else "Play"
        if (now) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!now && j?.run != null) { j.run = null; j.times = 0; line = j.now; syncPlayer(); seekTo(j.edge); show() }
    }

    // ---- Sound ----

    private val waves = HashMap<String, app.frame.media.Waves?>()
    /** How loud a piece's sound is. Read from its file in the background the first time. */
    private fun waves(s: Segment): Pair<app.frame.media.Waves, Long>? {
        val m = if (s.made) return null else project.of(s) ?: return null; val id = m.sound?.media ?: m.id
        if (id !in waves) { waves[id] = null; waveReader.execute { val w = runCatching { app.frame.media.Waves.read(project.waveFile(id)) }.getOrNull(); runOnUiThread { if (w == null) waves -= id else { waves[id] = w; tracks.invalidate() } } } }
        return waves[id]?.let { it to (m.sound?.offsetUs ?: 0) }
    }
    private val waveReader = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val mixer by lazy { MixerPage(this) }
    internal val voice by lazy { Voice(this) }
    /** The timeline ended by itself. */
    private var ending = false
    /** How loud it is right now, or null while nothing plays. */
    internal fun reading() = player?.takeIf { it.playing }?.clock?.reading()
    internal fun heardAt(nano: Long) = player?.clock?.heardAt(nano)
    internal fun quiet(on: Boolean) { player?.clock?.volume = if (on) 0f else 1f }
    internal fun settle() { endJog(false); setPlaying(false) }
    internal fun roll() { if (total() - posUs > 50_000) setPlaying(true) }
    /** A new recording lies on the timeline. */
    internal fun recorded(id: String) { chosen = setOf(id); line[id]?.let { seekTo(it.startUs) }; show(); toast("The recording is on the timeline, and in Recordings/Frame.") }

    /** Finds out how loud the whole timeline is, faster than it plays, and offers to bring it to what a service asks for. */
    internal fun loudness() {
        if (line.endUs == 0L) return toast("There is nothing on the timeline yet.")
        settle()
        val (_, a, desk) = project.playables(this, line); val end = line.endUs; val t = line
        var stop = false
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { setPadding(dp(24), dp(16), dp(24), 0) }
        val box = AlertDialog.Builder(this).setTitle("Listening to all of it…").setView(bar).setNegativeButton("Cancel") { _, _ -> stop = true }.setOnCancelListener { stop = true }.show()
        Thread({
            val l = runCatching { app.frame.media.Mixdown(a, 0, end, true, desk).use { m -> var done = 0L; while (!stop && m.next { _, n -> done += n }) { val p = (done * 100_000_000L / app.frame.sound.RATE / end).toInt(); if (p != bar.progress) bar.post { bar.progress = p } }; m.loudness!! } }
            runOnUiThread { if (isDestroyed || stop) return@runOnUiThread; box.dismiss(); l.onSuccess { heard(t, it) }.onFailure { say("The sound could not be measured. ${it.message ?: ""}") } }
        }, "measure").start()
    }
    private fun heard(t: Timeline, l: app.frame.sound.Loudness) {
        val now = l.whole
        if (now < -99) return say("The timeline is silent.")
        val to = listOf("YouTube, Spotify" to -14f, "Podcasts, Apple Music" to -16f, "TV in Europe" to -23f, "TV in the USA" to -24f)
        AlertDialog.Builder(this).setTitle("%.1f LUFS, highest peak %.1f dBTP".format(now, l.truePeak)).setItems(to.map { (n, v) -> "Bring it to %.0f  ($n)".format(v) }.toTypedArray()) { _, i ->
            if (line !== t) return@setItems toast("The timeline has changed. Measure it again.")
            apply(t.copy(main = t.main.toward(now, l.truePeak, to[i].second)), true)
            toast(if (line.main[app.frame.sound.Fx.LIMIT]?.on == true) "Done, with a limiter on the main mix that holds the peaks. Measure again to check." else "Done, with the fader of the main mix.")
        }.setNegativeButton("Close", null).show()
    }

    // ---- Editing ----

    /** Cuts the chosen pieces under the playhead, or everything there if none is chosen. */
    private fun splitHere() = edit { cut(posUs, chosen.filter { id -> this[id]!!.let { posUs > it.startUs && posUs < it.endUs } }.toSet().ifEmpty { null }) }

    private fun deleteHere() {
        val ids = chosen.ifEmpty { seg?.let { group(it.id) } ?: return }
        edit { if (rippling) rippleDelete(ids) else lift(ids) }
    }

    /** Moves the start or the end of what is chosen to the playhead. */
    private fun cutEdge(start: Boolean) {
        val all = line.items.filter { it.id in chosen }
        val at = line.rate.snap(posUs)
        val edge = if (start) all.minOfOrNull { it.startUs } ?: return else all.maxOfOrNull { it.endUs } ?: return
        if (all.none { at > it.startUs && at < it.endUs }) return toast("Put the playhead on the chosen clip first.")
        // With gaps closed the rest of the piece moves up to where it started, and the playhead stays on its frame.
        if (start && rippling) posUs = edge
        edit { trim(chosen, start, at - edge, rippling, fileLength) }
        player?.seek(posUs)
    }

    private fun gradeAll(from: Segment) {
        AlertDialog.Builder(this).setMessage("Give every clip on the timeline this clip's grade?")
            .setPositiveButton("Apply to all") { _, _ -> edit { copy(lanes = lanes.map { l -> if (l.kind != Kind.VIDEO) l else l.copy(items = l.items.map {
                // A shared version belongs to other pieces too. This grade is each piece's own.
                if (it.made) it else it.copy(nodes = from.nodes, out = from.out).let { s -> if (s.shared) s.copy(shared = false, version = null, versions = emptyList()) else s } }) }) } }.setNegativeButton("Cancel", null).show()
    }

    internal fun refreshJobs() {
        val none = line.items.isEmpty()
        importButton.visibility = if (none && page != Page.MEDIA) View.VISIBLE else View.GONE
        status.text = when {
            none && page == Page.MEDIA -> if (project.media.isEmpty() || peek != null) "" else "Tap a clip to look at it."
            none && project.media.any { it.place } -> "Reading the clips…"
            none -> "Import log footage from your phone's storage or a card reader."
            else -> ""
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        showTime()
        val e = (Jobs.current as? Export)
        val c = Jobs.current as? app.frame.media.CopyCard
        if (c != null && page == Page.MEDIA) { status.text = "Copying the card, ${(c.progress * 100).toInt()}%"; status.visibility = View.VISIBLE }
        exportButton.visibility = if (e != null) View.VISIBLE else View.GONE
        if (e != null) exportButton.text = "Export ${(e.progress * 100).toInt()}%"
        deliver.fill()
        if (page == Page.COLOR && tab == MASKS && grade.layers.getOrNull(layerAt)?.shape == Shape.SUBJECT) { fillMasks(); subjects.tick(); preview.requestRender() }
        if (page == Page.COLOR && tab == MASKS) { fillMasks(); tracking.tick() }
        if (page == Page.COMP) comps.tick()
        if (page == Page.COLOR && tab == STABILIZE) { steady.fill(); steady.tick() }
        if (page == Page.MEDIA) mediaPage.refresh()
        Jobs.message?.let { if (!isFinishing && hasWindowFocus()) {
            Jobs.message = null; val k = Jobs.finished; Jobs.finished = null
            if (k == null || k.order.format.series || k.files.isEmpty()) say(it)
            else AlertDialog.Builder(this).setMessage(it).setPositiveButton("Close", null).setNeutralButton("Share") { _, _ -> deliver.share(k) }.setNegativeButton("Play") { _, _ -> deliver.play(k) }.show()
        } }
    }

    override fun onWindowFocusChanged(focus: Boolean) { super.onWindowFocusChanged(focus); if (focus) refreshJobs() }

    // ---- Actions ----

    internal fun say(s: String) { if (!isFinishing) AlertDialog.Builder(this).setMessage(s).setPositiveButton("OK", null).show() }

    private fun menu() {
        val has = seg != null && peek == null; val quiet = Jobs.current == null
        val models = app.frame.ai.Model.size(this@MainActivity)
        tray.show("More",
            Tray.Group("Grade of this clip", listOf(
                Tray.Item("Copy grade", able = has) { grading.copy() },
                Tray.Item("Paste grade", able = has && grading.copied != null) { grading.paste() },
                Tray.Item("Paste after this one", able = has && grading.copied != null, name = "Add copied grade after this one") { grading.append() },
                Tray.Item("Reset grade", able = has) { grading.reset() })),
            Tray.Group("This phone", listOfNotNull(
                Tray.Item("Check this phone", able = quiet) { checkPhone() },
                Tray.Item("Mask speed test", able = has && seg?.made == false && quiet, name = "Subject mask speed test") { testMasks() },
                if (models > 0) Tray.Item("Delete the mask model (${models / 1_000_000} MB)", able = quiet) { app.frame.ai.Subjects.release(); app.frame.ai.Model.delete(this@MainActivity); show() } else null)))
    }

    private fun testMasks() {
        val s = seg ?: return
        val m = project.of(s) ?: return
        val p = project.playables(this, line).first.firstOrNull { it.id == s.id } ?: return say("This clip is not ready yet.")
        setPlaying(false)
        MaskTest(this, m, p.picture, MaskSpeed.from(s, posUs, m.info!!.fps)).show()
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

    /** Masks that follow a subject have to know where it is in every frame before the video is made. What is left to do for that goes to [then]. */
    internal fun tracked(t: Timeline, picture: Boolean, then: (List<app.frame.media.Job>) -> Unit) {
        val todo = if (!picture) emptyList() else project.unfollowed(t).distinctBy { (s, x) -> Triple(s.media, x.id, s.fromUs) }
        if (todo.isEmpty()) return then(emptyList())
        val can = app.frame.ai.Subjects.known() && app.frame.ai.Subjects.ready(this)
        AlertDialog.Builder(this).setMessage("${if (todo.size == 1) "The subject of a mask has" else "The subjects of ${todo.size} masks have"} not been tracked all the way through ${todo.mapNotNull { project[it.first.media]?.name }.distinct().joinToString(", ")}. Without that the mask is empty in those frames.")
            .setPositiveButton(if (can) "Track, then export" else "Export anyway") { _, _ -> then(if (can) todo.map { (s, x) -> app.frame.media.Follow(s.media, x.id, s.fromUs, s.toUs) } else emptyList()) }
            .apply { if (can) setNeutralButton("Export anyway") { _, _ -> then(emptyList()) } }.setNegativeButton("Cancel", null).show()
    }
    internal fun halt() = setPlaying(false)

    private fun pickClips() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED && !asked) {
            asked = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        } else pick(PICK_CLIPS, "*/*", true, CLIPS)
    }
    private var asked = false
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) = if (code == Voice.ASK) voice.allowed(r.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) else pick(PICK_CLIPS, "*/*", true, CLIPS)

    private fun pick(code: Int, type: String, many: Boolean, types: Array<String>? = null) = try {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many).apply { if (types != null) putExtra(Intent.EXTRA_MIME_TYPES, types) }, code)
    } catch (e: android.content.ActivityNotFoundException) { say("This phone has no file picker.") }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null) return
        if (code == PICK_FOLDER) {
            val u = data.data ?: return
            runCatching { contentResolver.takePersistableUriPermission(u, data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) }
            picked.also { picked = null }?.invoke(u)
            return
        }
        val uris = data.clipData?.let { c -> List(c.itemCount) { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        if (code == PICK_LUT) {
            val u = uris.firstOrNull() ?: return
            runCatching { project.addLut(this, u, nameOf(u)) }
                .onSuccess { lookShown = null; if (seg != null) output(Output(Look.LUT, it), true) else show() }
                .onFailure { say("That LUT could not be read. ${it.message ?: ""}") }
            return
        }
        val added = uris.map { u ->
            // Keep access after a restart. Some providers do not offer it; the clip still works until then.
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Media(newId(), u.toString(), nameOf(u), soundOnly = contentResolver.getType(u)?.startsWith("audio/") == true)
        }
        if (code == PICK_FILE) { picked.also { picked = null }?.invoke(Uri.parse(added.single().uri)); return }
        if (code == PICK_POOL) { project.change { d -> d.copy(media = d.media + added.map { it.copy(bin = poolBin) }) }; projectChanged(); return }
        project.change { d -> d.copy(media = d.media + added.map { it.copy(place = true) }) }
        projectChanged()
    }

    /** What to do with the file or folder being picked. */
    private var picked: ((Uri) -> Unit)? = null
    private var poolBin: String? = null

    internal fun pickMedia(bin: String?) { poolBin = bin; pick(PICK_POOL, "*/*", true, CLIPS) }
    /** Any file: fonts and subtitles have no kind that every phone knows. */
    internal fun pickAny(f: (Uri) -> Unit) { picked = f; pick(PICK_FILE, "*/*", false) }
    internal fun play(on: Boolean) = setPlaying(on)
    internal fun pickFile(f: (Uri) -> Unit) { picked = f; pick(PICK_FILE, "*/*", false, CLIPS) }
    internal fun pickFolder(write: Boolean = false, f: (Uri) -> Unit) {
        picked = f
        if (write) android.widget.Toast.makeText(this, "Now choose where to put the copy", android.widget.Toast.LENGTH_LONG).show()
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), PICK_FOLDER)
        } catch (e: android.content.ActivityNotFoundException) { say("This phone has no file picker.") }
    }

    internal fun nameOf(u: Uri) = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: u.lastPathSegment ?: "Clip"

    private val CLIPS = arrayOf("video/*", "audio/*")

    private companion object { const val PLACE = "Tap the place in the picture"; const val PICK_CLIPS = 1; const val PICK_LUT = 2; const val PICK_POOL = 3; const val PICK_FILE = 4; const val PICK_FOLDER = 5; const val WHEELS = 1; const val WARPER = 4; const val MASKS = 6; const val LOOK = 7; const val STABILIZE = 8; val EDGE = (0..5) + (25..27); val KEYS = (6..24).toList(); val CORRECT = (28..31).toList(); val MAIN_TABS = listOf(0, WHEELS, 2, 3, MASKS) }
}
