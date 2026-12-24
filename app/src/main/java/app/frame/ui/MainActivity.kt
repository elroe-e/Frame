package app.frame.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import app.frame.Clip
import app.frame.Project
import app.frame.R
import app.frame.color.Gamut
import app.frame.color.Grade
import app.frame.color.Look
import app.frame.color.SLog3
import app.frame.color.YuvToCode
import app.frame.media.Export
import app.frame.media.Jobs
import app.frame.media.PROXY_YUV
import app.frame.media.Player
import app.frame.media.Prepare
import app.frame.media.cameraYuv
import app.frame.media.phoneCheck
import java.util.UUID

class MainActivity : Activity() {
    private lateinit var project: Project
    private var selected: String? = null
    private var grade = Grade()
    private var copied: Grade? = null
    private val undo = HashMap<String, ArrayDeque<Grade>>()
    private val redo = HashMap<String, ArrayDeque<Grade>>()
    private var tab = 0
    private var channel = 0
    private var playing = false
    private var comparing = false
    private var opened: String? = null
    private var player: Player? = null

    private lateinit var root: LinearLayout
    private lateinit var picture: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var preview: Preview
    private lateinit var viewer: FrameLayout
    private lateinit var status: TextView
    private lateinit var importButton: TextView
    private lateinit var title: TextView
    private lateinit var facts: TextView
    private lateinit var exportButton: TextView
    private lateinit var undoButton: View
    private lateinit var redoButton: View
    private lateinit var playButton: ImageButton
    private lateinit var timeline: Timeline
    private lateinit var strip: LinearLayout
    private lateinit var scopes: List<ScopeView>
    private lateinit var tabs: List<TextView>
    private lateinit var panel: FrameLayout
    private lateinit var wheels: List<WheelView>
    private lateinit var sliders: List<Pair<Slider, (Grade) -> Float>>
    private lateinit var curve: CurveView
    private lateinit var curveTabs: List<TextView>
    private lateinit var lookPage: LinearLayout

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val refresh: () -> Unit = { if (!isDestroyed) refreshClips() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        project = Project.get(this)
        preview = Preview(this, { s -> runOnUiThread { surfaceReady(s) } }, { runOnUiThread { say(it) } }, { b, w, h -> scopes.forEach { it.update(b, w, h) } })
        build()
        layoutFor(resources.configuration)
        project.listen(refresh)
        Jobs.onChange = { runOnUiThread { refreshJobs() } }
        // Pick up any clip whose preparation was cut off.
        project.clips.filter { !it.ready && it.error == null && Jobs.forClip(it.id).isEmpty() }.forEach { Jobs.add(this, Prepare(it.id)) }
        select(state?.getString("clip") ?: project.clips.firstOrNull()?.id)
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("clip", selected) }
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
            undoButton, redoButton, compare, icon(R.drawable.ic_more, "More") { menu(it) }, exportButton,
        ).apply { setPadding(dp(12), dp(4), dp(10), dp(4)) }

        status = words("", 14f).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(8), dp(24), dp(8)) }
        importButton = button("Import clips", true) { pickClips() }
        viewer = FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            addView(preview, MATCH_PARENT, MATCH_PARENT)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                addView(status, WRAP_CONTENT, WRAP_CONTENT); addView(importButton, WRAP_CONTENT, dp(44))
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        playButton = icon(R.drawable.ic_play, "Play") { setPlaying(!playing) }
        timeline = Timeline(this) { t, _ -> if (playing) setPlaying(false); player?.seek(t) }
        val transport = row(playButton, timeline.apply { layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f) }).apply { setPadding(dp(4), 0, dp(4), 0) }
        strip = row().apply { setPadding(dp(8), dp(4), dp(8), dp(6)) }
        picture = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top, MATCH_PARENT, dp(52))
            addView(viewer, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(transport, MATCH_PARENT, dp(48))
            addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(strip) }, MATCH_PARENT, dp(62))
        }

        scopes = listOf(ScopeView(this, "Parade", "Waveform", "Histogram"), ScopeView(this, "Vectorscope"))
        tabs = listOf("Wheels", "Adjust", "Curves", "Look").mapIndexed { i, s ->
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
        curve = CurveView(this) { c, end -> change(grade.copy(curves = grade.curves.mapIndexed { i, o -> if (i == channel) c else o }), end) }
        curveTabs = listOf("Master", "Red", "Green", "Blue").mapIndexed { i, s -> button(s) { channel = i; show() }.apply { minimumHeight = dp(34); textSize = 12f } }
        lookPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)) }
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
            WheelGrid(this).apply { wheels.forEach { addView(it) } },
            ScrollView(this).apply { addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; sliders.dropLast(1).forEach { addView(it.first, MATCH_PARENT, WRAP_CONTENT) } }) },
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(row(*curveTabs.toTypedArray()).apply {
                    setPadding(dp(12), dp(4), dp(12), 0)
                    curveTabs.forEach { it.layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginStart = dp(3); marginEnd = dp(3) } }
                })
                addView(curve, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            },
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
        openTab(0)
    }

    private lateinit var pages: List<View>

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
    }

    private fun section(s: String) = lookPage.addView(words(s, 12f, Ui.DIM).apply { setPadding(0, dp(10), 0, dp(6)) })

    private fun options(items: List<Triple<String, Boolean, () -> Unit>>) = items.chunked(2).forEach { pair ->
        lookPage.addView(LinearLayout(this).apply {
            (pair + List(2 - pair.size) { null }).forEach { o ->
                val v = if (o == null) View(context) else button(o.first) { o.third() }.apply { mark(this, o.second); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
                addView(v, LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
        })
    }

    private var lookShown: Any? = null

    private fun fillLook() {
        val luts = project.luts()
        val key = listOf(grade.look, grade.lut, grade.gamut, grade.expandLevels, luts)
        if (key == lookShown) return
        lookShown = key
        lookPage.removeAllViews()
        section("Output")
        options(listOf(
            Triple("Rec.709", grade.look == Look.REC709) { change(grade.copy(look = Look.REC709), true) },
            Triple("S-Log3 (no conversion)", grade.look == Look.LOG) { change(grade.copy(look = Look.LOG), true) },
        ) + luts.map { n -> Triple(n, grade.look == Look.LUT && grade.lut == n) { change(grade.copy(look = Look.LUT, lut = n), true) } }
            + Triple("Import LUT…", false) { pick(PICK_LUT, "*/*", false) })
        lookPage.addView(words("LUTs replace the Rec.709 conversion, so use ones made for S-Log3 / S-Gamut3.Cine.", 12f, Ui.DIM).apply { setPadding(dp(3), dp(6), 0, 0) })
        if (grade.look == Look.LUT) lookPage.addView(sliders.last().first.also { (it.parent as? ViewGroup)?.removeView(it) }, MATCH_PARENT, WRAP_CONTENT)
        section("Recorded color space")
        options(listOf(Gamut.S_GAMUT3_CINE, Gamut.S_GAMUT3).map { g -> Triple(g.label, grade.gamut == g) { change(grade.copy(gamut = g), true) } })
        section("Levels")
        options(listOf(
            Triple("As recorded", !grade.expandLevels) { change(grade.copy(expandLevels = false), true) },
            Triple("Expand video range", grade.expandLevels) { change(grade.copy(expandLevels = true), true) },
        ))
    }

    // ---- Grade ----

    private fun change(g: Grade, done: Boolean) {
        grade = g
        if (done) project[selected]?.let { c ->
            if (c.grade != g) {
                undo.getOrPut(c.id) { ArrayDeque() }.apply { addLast(c.grade); if (size > 100) removeFirst() }
                redo.remove(c.id)
                project.update(c.id) { it.copy(grade = g) }
            }
        }
        show()
    }

    private fun step(from: HashMap<String, ArrayDeque<Grade>>, to: HashMap<String, ArrayDeque<Grade>>) {
        val c = project[selected] ?: return
        val g = from[c.id]?.removeLastOrNull() ?: return
        to.getOrPut(c.id) { ArrayDeque() }.addLast(c.grade)
        project.update(c.id) { it.copy(grade = g) }
        grade = g
        show()
    }

    /** Puts the current grade on the picture and on every control. */
    private fun show() {
        val g = if (comparing) grade.neutral() else grade
        preview.setGrade(g, if (g.look == Look.LUT) project.cube(g.lut) else null)
        listOf(grade.lift, grade.gamma, grade.gain, grade.offset).forEachIndexed { i, w -> if (wheels[i].value != w) wheels[i].value = w }
        sliders.forEach { (s, get) -> if (s.value != get(grade)) s.value = get(grade) }
        curve.tint = Ui.CHANNELS[channel]
        if (curve.value != grade.curves[channel]) curve.value = grade.curves[channel]
        curveTabs.forEachIndexed { i, t -> mark(t, i == channel) }
        fillLook()
        for ((v, h) in listOf(undoButton to undo, redoButton to redo)) { v.isEnabled = !h[selected].isNullOrEmpty(); v.alpha = if (v.isEnabled) 1f else .35f }
    }

    // ---- Clips ----

    private fun select(id: String?) {
        if (id != selected || id == null) {
            setPlaying(false)
            opened = null
            timeline.timeUs = 0
            preview.clear()
            scopes.forEach { it.clear() }
        }
        selected = id
        grade = project[id]?.grade ?: Grade()
        show()
        refreshClips()
    }

    private fun surfaceReady(s: Surface) {
        player?.release()
        player = Player(s, { t -> runOnUiThread { if (opened != null) timeline.timeUs = t } }, { runOnUiThread { say(it) } })
        opened = null
        openSelected()
    }

    private fun openSelected() {
        val c = project[selected] ?: return
        val p = player ?: return
        val i = c.info ?: return
        if (!c.ready || opened == c.id) return
        val fd: ParcelFileDescriptor = try {
            if (c.proxy) ParcelFileDescriptor.open(project.proxyFile(c.id), ParcelFileDescriptor.MODE_READ_ONLY)
            else contentResolver.openFileDescriptor(Uri.parse(c.uri), "r")!!
        } catch (e: Exception) {
            status.text = "This clip cannot be opened. It may have been moved or deleted."
            return
        }
        opened = c.id
        val yuv: YuvToCode = if (c.proxy) PROXY_YUV else cameraYuv(i)
        preview.setSource(i.width, i.height, yuv, !c.proxy && !i.fullRange, i.rotation)
        timeline.durationUs = i.durationUs; timeline.fps = i.fps
        p.open(fd.fileDescriptor, timeline.timeUs, playing) { fd.close() }
    }

    private fun setPlaying(on: Boolean) {
        playing = on && opened != null
        player?.play(playing)
        playButton.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        playButton.contentDescription = if (playing) "Pause" else "Play"
        if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun refreshClips() {
        val clips = project.clips
        if (selected != null && project[selected] == null) { select(clips.firstOrNull()?.id); return }
        strip.removeAllViews()
        for (c in clips) strip.addView(ImageView(this).apply {
            contentDescription = c.name
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = shape(Ui.RAISED, 6)
            val f = project.thumbFile(c.id)
            if (f.exists()) setImageBitmap(BitmapFactory.decodeFile(f.path))
            foreground = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); if (c.id == selected) setStroke(dp(2), Ui.ACCENT) }
            setOnClickListener { select(c.id) }
            layoutParams = LinearLayout.LayoutParams(dp(82), dp(48)).apply { marginEnd = dp(6) }
        })
        if (clips.isNotEmpty()) strip.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_add); contentDescription = "Import clips"
            background = ripple(Ui.RAISED)
            setOnClickListener { pickClips() }
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(48))
        })
        val c = project[selected]
        title.text = c?.name ?: "Frame"
        facts.text = c?.let { it.info?.let { i -> i.summary + if (it.proxy) " · proxy" else "" } ?: "Reading…" } ?: "Color"
        openSelected()
        refreshJobs()
    }

    private fun refreshJobs() {
        val c = project[selected]
        val jobs = c?.let { Jobs.forClip(it.id) } ?: emptyList()
        val p = jobs.firstOrNull { it is Prepare }
        importButton.visibility = if (c == null) View.VISIBLE else View.GONE
        status.text = when {
            c == null -> "Grade 10-bit S-Log3 clips from your phone's storage or a card reader."
            c.error != null -> "This clip could not be imported.\n${c.error}"
            c.ready -> ""
            p != null && p === Jobs.current -> "Preparing for smooth playback, ${(p.progress * 100).toInt()}%"
            else -> "Waiting to be prepared"
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        val e = (Jobs.current as? Export)
        exportButton.text = if (e != null) "${(e.progress * 100).toInt()}%" else "Export"
        exportButton.alpha = if (e != null || c?.ready == true) 1f else .4f
        Jobs.message?.let { if (!isFinishing && hasWindowFocus()) { Jobs.message = null; say(it) } }
    }

    override fun onWindowFocusChanged(focus: Boolean) { super.onWindowFocusChanged(focus); if (focus) refreshJobs() }

    // ---- Actions ----

    private fun say(s: String) { if (!isFinishing) AlertDialog.Builder(this).setMessage(s).setPositiveButton("OK", null).show() }

    private fun menu(at: View) = PopupMenu(this, at).apply {
        val has = selected != null
        fun item(s: String, on: Boolean, f: () -> Unit) = menu.add(s).apply { isEnabled = on }.setOnMenuItemClickListener { f(); true }
        item("Copy grade", has) { copied = grade }
        item("Paste grade", has && copied != null) { copied?.let { change(it.copy(gamut = grade.gamut, expandLevels = grade.expandLevels), true) } }
        item("Reset grade", has) { change(grade.neutral(), true) }
        item("Remove clip", has) {
            AlertDialog.Builder(this@MainActivity).setMessage("Remove this clip and its grade from Frame? Your original file stays where it is.")
                .setPositiveButton("Remove") { _, _ -> selected?.let { id -> Jobs.cancel { it.clip == id }; project.remove(id) } }
                .setNegativeButton("Cancel", null).show()
        }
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
        val c = project[selected]?.takeIf { it.ready } ?: return
        val h = c.info!!.height
        val sizes = listOf(h, 1080).filter { it <= h }.distinct()
        AlertDialog.Builder(this).setTitle("Export from the original clip")
            .setItems(sizes.map { if (it == h) "Full size, ${c.info.width}×$h" else "${it}p" }.toTypedArray()) { _, i -> Jobs.add(this, Export(c.id, sizes[i])) }
            .setNegativeButton("Cancel", null).show()
    }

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
                .onSuccess { lookShown = null; if (selected != null) change(grade.copy(look = Look.LUT, lut = it), true) else show() }
                .onFailure { say("That LUT could not be read. ${it.message ?: ""}") }
            return
        }
        val added = uris.map { u ->
            // Keep access after a restart. Some providers do not offer it; the clip still works until then.
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Clip(UUID.randomUUID().toString(), u.toString(), nameOf(u))
        }
        project.edit { it + added }
        added.forEach { Jobs.add(this, Prepare(it.id)) }
        added.firstOrNull()?.let { select(it.id) }
    }

    private fun nameOf(u: Uri) = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: u.lastPathSegment ?: "Clip"

    private companion object { const val PICK_CLIPS = 1; const val PICK_LUT = 2 }
}
