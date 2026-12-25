package app.frame.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.text.Editable
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import app.frame.Bin
import app.frame.Document
import app.frame.Filter
import app.frame.Media
import app.frame.Project
import app.frame.R
import app.frame.Take
import app.frame.color.Log
import app.frame.media.CopyCard
import app.frame.media.Export
import app.frame.media.Jobs
import app.frame.media.Prepare
import app.frame.media.STRIP
import app.frame.media.STRIP_ROW
import app.frame.media.Strip
import app.frame.media.Sync
import app.frame.newId
import kotlin.math.abs

/** One clip in the pool. Dragging across the thumbnail runs through the clip. */
@SuppressLint("ViewConstructor")
class ClipTile(c: Context) : Control(c) {
    var media: Media? = null
    var chosen = false
    var wide = false
    var problem = ""
    /** The phone cannot play it smoothly as it is, and it has no proxy. */
    var bare = false
    var picture: Bitmap? = null
    /** Reads the small frames when a drag begins. */
    var frames: () -> Bitmap? = { null }
    /** Follows a drag with how far through the clip it is, and null at its end. */
    var onScrub: (Float?) -> Unit = {}
    private var strip: Bitmap? = null
    private var at = -1f
    private var downX = 0f; private var downY = 0f
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val photo = Paint(Paint.FILTER_BITMAP_FLAG)
    private val icon = c.getDrawable(R.drawable.ic_audio)!!
    private val box = RectF()
    private val round = Path()

    init { isClickable = true; isLongClickable = true }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, if (wide) (64 * d).toInt() else (width * 9 / 16 + 40 * d).toInt())
    }

    /** Thumbnails reach the edges of the screen, where Android would take a sideways drag for its back gesture. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); systemGestureExclusionRects = listOf(Rect(0, 0, width, height)) }

    private fun write(c: Canvas, s: String, x: Float, y: Float, room: Float, size: Float, color: Int, bold: Boolean = false) {
        ink.textSize = size * resources.displayMetrics.scaledDensity; ink.color = color; ink.isFakeBoldText = bold
        c.drawText(TextUtils.ellipsize(s, ink, room, TextUtils.TruncateAt.MIDDLE).toString(), x, y, ink)
    }

    override fun onDraw(c: Canvas) {
        val m = media ?: return
        val pad = 3 * d
        if (wide) box.set(pad, pad, pad + (height - 2 * pad) * 16 / 9, height - pad) else box.set(pad, pad, width - pad, pad + (width - 2 * pad) * 9 / 16)
        round.reset(); round.addRoundRect(box, 6 * d, 6 * d, Path.Direction.CW)
        c.save(); c.clipPath(round)
        fill.color = Ui.RAISED; c.drawRect(box, fill)
        val s = strip
        val b = if (s != null && at >= 0) s else picture
        if (b != null) {
            val rows = if (b === s) STRIP / STRIP_ROW else 1
            val w = if (b === s) b.width / STRIP_ROW else b.width
            val h = b.height / rows
            val k = minOf(box.width() / w, box.height() / h)
            val n = if (b === s) (at * STRIP).toInt().coerceIn(0, STRIP - 1) else 0
            c.drawBitmap(b, Rect(n % STRIP_ROW * w, n / STRIP_ROW * h, (n % STRIP_ROW + 1) * w, (n / STRIP_ROW + 1) * h), RectF(box.centerX() - w * k / 2, box.centerY() - h * k / 2, box.centerX() + w * k / 2, box.centerY() + h * k / 2), photo)
        } else if (m.soundOnly) {
            val r = (14 * d).toInt()
            icon.setTint(Ui.DIM); icon.setBounds(box.centerX().toInt() - r, box.centerY().toInt() - r, box.centerX().toInt() + r, box.centerY().toInt() + r); icon.draw(c)
        }
        if (m.take == Take.REJECTED) { fill.color = Color.argb(150, 0, 0, 0); c.drawRect(box, fill) }
        if (bare && at < 0) {
            ink.textSize = 10 * resources.displayMetrics.scaledDensity; ink.isFakeBoldText = false
            val w = ink.measureText("No proxy")
            fill.color = Color.argb(190, 16, 16, 18); c.drawRoundRect(box.right - w - 16 * d, box.top + 5 * d, box.right - 5 * d, box.top + 22 * d, 5 * d, 5 * d, fill)
            write(c, "No proxy", box.right - w - 10.5f * d, box.top + 17 * d, w + d, 10f, Ui.TEXT)
        }
        if (at >= 0) { fill.color = Ui.ACCENT; c.drawRect(box.left + at * box.width() - d, box.top, box.left + at * box.width() + d, box.bottom, fill)
            if (s == null) write(c, "Reading frames…", box.left + 8 * d, box.bottom - 8 * d, box.width(), 11f, Ui.TEXT) }
        c.restore()
        if (chosen) { line.color = Ui.ACCENT; line.strokeWidth = 2 * d; c.drawRoundRect(box, 6 * d, 6 * d, line) }
        val info = m.info
        val length = info?.let { timecode(it.durationUs, it.fps).let { t -> if (m.soundOnly) t.substringBeforeLast(':') else t } } ?: ""
        val x = if (wide) box.right + 10 * d else box.left + d
        val room = width - x - pad
        val stars = "★".repeat(m.rating)
        val tag = when (m.take) { Take.GOOD -> "Good"; Take.REJECTED -> "Rejected"; else -> "" }
        val state = problem.ifEmpty { listOf(length, stars, tag).filter { it.isNotEmpty() }.joinToString("  ") }
        val stateColor = if (problem.isNotEmpty()) Ui.ACCENT else Ui.DIM
        if (wide) {
            write(c, m.name, x, 21 * d, room, 13f, Ui.TEXT, true)
            write(c, listOfNotNull(info?.takeIf { !m.soundOnly }?.summary ?: info?.codec, m.notes?.get("Camera")).joinToString(" · "), x, 38 * d, room, 11f, Ui.DIM)
            write(c, state, x, 55 * d, room, 11f, stateColor)
        } else {
            write(c, m.name, x, box.bottom + 15 * d, room, 12f, Ui.TEXT)
            write(c, state, x, box.bottom + 30 * d, room, 11f, stateColor)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; at = -1f }
            MotionEvent.ACTION_MOVE -> if (at >= 0 || (abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY) && media?.soundOnly == false)) {
                if (at < 0) {
                    // Give up the press, so that lifting the finger does not also open the clip.
                    super.onTouchEvent(MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL })
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (strip == null) strip = frames()
                at = ((e.x - box.left) / box.width()).coerceIn(0f, 1f)
                onScrub(at)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (at >= 0) { at = -1f; strip = null; invalidate(); onScrub(null); return true }
        }
        return super.onTouchEvent(e)
    }
}

/** The media pool: every clip of the project, in bins. */
@SuppressLint("ViewConstructor")
class MediaPage(
    private val a: MainActivity, private val project: Project, private val thumb: (String) -> Bitmap?,
    private val open: (String?) -> Unit, private val toTimeline: (Placing, List<String>) -> Unit, private val seek: (Float) -> Unit,
    /** Sets the in point, the out point, or with null clears both. */
    private val mark: (Boolean?) -> Unit,
) : LinearLayout(a) {
    private var bin: String? = null
    private var filter = Filter()
    private var wide = a.getPreferences(Context.MODE_PRIVATE).getBoolean("list", false)
    private val chosen = LinkedHashSet<String>()
    private var shown: List<Media> = emptyList()
    /** Clips whose file cannot be opened now. */
    private var missing = emptySet<String>()

    private fun dp(v: Int) = a.dp(v)
    private val bins = LinearLayout(a)
    private val search = EditText(a).apply {
        hint = "Search"; textSize = 14f; setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); isSingleLine = true
        background = a.shape(Ui.RAISED); setPadding(dp(12), 0, dp(12), 0)
        contentDescription = "Search clips"
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable) { filter = filter.copy(text = e.toString()); redraw() }
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
        })
    }
    private val filterButton = a.icon(R.drawable.ic_filter, "Filter") { filterMenu(it) }
    private val wayButton = a.icon(R.drawable.ic_list, "Show as a list") { wide = !wide; a.getPreferences(Context.MODE_PRIVATE).edit().putBoolean("list", wide).apply(); redraw() }
    private val stars = List(5) { i -> a.words("★", 22f).apply { gravity = Gravity.CENTER; contentDescription = "Rate ${i + 1}"; setOnClickListener { rate(i + 1) } } }
    private val good = a.button("Good") { take(Take.GOOD) }
    private val rejected = a.button("Reject") { take(Take.REJECTED) }
    private val bar = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(4), 0)
        stars.forEach { addView(it, dp(30), MATCH_PARENT) }
        addView(View(a), LayoutParams(0, 1, 1f))
        for (b in listOf(good, rejected)) addView(b.apply { textSize = 13f; setPadding(dp(10), 0, dp(10), 0) }, LayoutParams(WRAP_CONTENT, dp(34)).apply { marginEnd = dp(5) })
        addView(a.icon(R.drawable.ic_append, "Add to the timeline") { toTimeline(Placing.APPEND, chosen.toList()) })
        addView(a.icon(R.drawable.ic_more, "More for this clip") { clipMenu(it) })
    }
    /** Moves through the clip being looked at. */
    private val place = android.widget.SeekBar(a).apply {
        max = 10_000; contentDescription = "Position in the clip"; visibility = GONE
        progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT); thumbTintList = progressTintList
        setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: android.widget.SeekBar, v: Int, person: Boolean) { if (person) seek(v / 10_000f) }
            override fun onStartTrackingTouch(s: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(s: android.widget.SeekBar) {}
        })
    }
    private val inButton = a.button("In") { mark(true) }
    private val outButton = a.button("Out") { mark(false) }
    private val clearButton = a.button("✕") { mark(null) }.apply { contentDescription = "Clear the in and out points" }
    /** The part of the open clip to use, and the ways to put it on the timeline. */
    private val source = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(10), 0)
        for (b in listOf(inButton, outButton, clearButton) + Placing.entries.map { p -> a.button(p.label) { toTimeline(p, chosen.toList()) } })
            addView(b.apply { textSize = 13f; setPadding(dp(11), 0, dp(11), 0) }, LayoutParams(WRAP_CONTENT, dp(34)).apply { marginEnd = dp(5) })
    }
    private val sourceBar = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(source, WRAP_CONTENT, MATCH_PARENT) }
    /** Null when no clip is open. */
    fun at(share: Float?) { place.visibility = if (share == null) GONE else VISIBLE; if (share != null && !place.isPressed) place.progress = (share * 10_000).toInt() }
    private val empty = a.words("", 14f, Ui.DIM).apply { gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), 0) }
    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = shown[i].id.hashCode().toLong()
        override fun hasStableIds() = true
        override fun getView(i: Int, old: View?, parent: ViewGroup) = (old as? ClipTile ?: ClipTile(a)).apply {
            val m = shown[i]
            if (wide != this@MediaPage.wide) requestLayout()
            media = m; wide = this@MediaPage.wide; chosen = m.id in this@MediaPage.chosen; problem = problem(m); bare = m.bare && problem.isEmpty()
            picture = thumb(m.id)
            frames = { project.stripFile(m.id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }.also { if (it == null) { Jobs.urgent = m.id; Jobs.tidy(a, project) } } }
            onScrub = { t -> scrubbed(m.id, t) }
            contentDescription = listOf(m.name, if (chosen) "chosen" else "", problem, if (bare) "No proxy" else "", if (m.rating > 0) "${m.rating} stars" else "", if (m.take == Take.NONE) "" else m.take.label).filter { it.isNotEmpty() }.joinToString(", ")
            setOnClickListener { choose(m.id, this@MediaPage.chosen.size > 1) }
            setOnLongClickListener { choose(m.id, true); true }
            invalidate()
        }
    }
    private val grid = GridView(a).apply { adapter = this@MediaPage.adapter; stretchMode = GridView.STRETCH_COLUMN_WIDTH; setPadding(dp(7), 0, dp(7), 0); selector = android.graphics.drawable.ColorDrawable(0); isVerticalFadingEdgeEnabled = true
        setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScroll(v: android.widget.AbsListView, first: Int, count: Int, all: Int) {}
            override fun onScrollStateChanged(v: android.widget.AbsListView, state: Int) { if (state == android.widget.AbsListView.OnScrollListener.SCROLL_STATE_IDLE) look() }
        })
    }

    /** Lets the clips in view get the small pictures that scrubbing shows. */
    private fun look() {
        if (!isShown) return
        val first = grid.firstVisiblePosition
        Jobs.look(if (shown.isEmpty()) emptySet() else (first..grid.lastVisiblePosition.coerceAtLeast(first)).mapNotNullTo(HashSet()) { shown.getOrNull(it)?.id })
        Jobs.tidy(a, project)
    }
    override fun onVisibilityChanged(v: View, state: Int) { super.onVisibilityChanged(v, state); if (!isShown) Jobs.look(emptySet()) }

    private val proxyText = a.words("", 13f, Ui.DIM).apply { maxLines = 2 }
    private val proxyButton = a.button("") {
        if (proxyWork().isNotEmpty()) { Jobs.stop(a); redraw() } else Jobs.make(a, bare(), 1080)
    }
    private val autoButton = a.button("Automatic") {
        val on = !Jobs.automatic(a)
        Jobs.setAutomatic(a, project, on)
        redraw()
    }
    /** Who makes proxies, what is missing, and a way to stop. */
    private val proxyBar = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(10), 0)
        addView(proxyText, LayoutParams(0, WRAP_CONTENT, 1f))
        for (b in listOf(proxyButton, autoButton)) addView(b.apply { textSize = 13f; setPadding(dp(11), 0, dp(11), 0) }, LayoutParams(WRAP_CONTENT, dp(34)).apply { marginStart = dp(6) })
    }
    private fun proxyWork() = Jobs.all().filterIsInstance<Prepare>().filter { !it.cancelled }
    /** The chosen clips without a proxy, or all of them when none is chosen. */
    private fun bare() = (if (chosen.isEmpty()) project.media else project.media.filter { it.id in chosen }).filter { it.bare }
    private fun fillProxies() {
        val work = proxyWork(); val auto = Jobs.automatic(a); val all = project.media.count { it.bare }; val part = bare().size
        proxyBar.visibility = if (work.isEmpty() && all == 0 && !auto) GONE else VISIBLE
        a.mark(autoButton, auto)
        autoButton.contentDescription = "Automatic proxies ${if (auto) "on" else "off"}"
        val now = work.firstOrNull { it === Jobs.current }
        proxyText.text = when {
            work.isNotEmpty() -> "Making ${if (work.size == 1) "1 proxy" else "${work.size} proxies"}" + (now?.let { ", ${(it.progress * 100).toInt()}%" } ?: "")
            all == 0 -> "Every clip plays smoothly"
            else -> if (all == 1) "1 clip has no proxy" else "$all clips have no proxy"
        }
        proxyButton.text = if (work.isNotEmpty()) "Stop" else if (chosen.isEmpty()) "Make all" else if (part == 1) "Make 1" else "Make $part"
        proxyButton.contentDescription = if (work.isNotEmpty()) "Stop making proxies" else "Make proxies"
        proxyButton.visibility = if (work.isEmpty() && part == 0) GONE else VISIBLE
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true // keeps the keyboard down until someone taps the search field
        addView(place, MATCH_PARENT, dp(32))
        addView(sourceBar, MATCH_PARENT, dp(42))
        addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(bins.apply { setPadding(dp(10), dp(6), dp(10), 0) }) }, MATCH_PARENT, dp(44))
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(4), dp(4), dp(2))
            addView(search, LayoutParams(0, dp(38), 1f)); addView(filterButton); addView(wayButton); addView(a.icon(R.drawable.ic_add, "Add media") { addMenu(it) })
        })
        addView(proxyBar, MATCH_PARENT, dp(42))
        addView(bar, MATCH_PARENT, dp(42))
        addView(empty, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(grid, LayoutParams(MATCH_PARENT, 0, 1f))
    }

    private fun problem(m: Media): String {
        val p = Jobs.of(m.id).firstOrNull { it is Prepare }
        return when {
            m.id in missing -> "File missing"
            m.info == null -> "Reading…"
            p != null -> if (p === Jobs.current) "Proxy ${(p.progress * 100).toInt()}%" else "Proxy waiting"
            else -> ""
        }
    }

    private var binsShown: Any? = null

    /** News about clips that came while a finger was on the page. */
    private var stale = false
    private var touched = false
    /** Drawing the list anew takes a drag away from the finger, so news waits until every finger is up. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) touched = true
        val taken = super.dispatchTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { touched = false; if (stale) post { refresh() } }
        return taken
    }

    private fun scrubbed(id: String, at: Float?) { if (at != null && chosen.singleOrNull() == id && place.visibility == VISIBLE) seek(at) }

    /** Something about the clips may have changed. */
    fun refresh() { if (touched) stale = true else redraw() }

    private fun redraw() {
        stale = false
        val d = project.document
        if (d.bins.none { it.id == bin }) bin = null
        chosen.retainAll(d.media.mapTo(HashSet()) { it.id })
        val used = d.used()
        val b = d.bins.firstOrNull { it.id == bin }
        shown = d.media.filter { m -> (b == null || (if (b.filter != null) b.filter.shows(m, used) else m.bin == b.id)) && filter.shows(m, used) }
        val key = listOf(d.bins, bin)
        if (key != binsShown) {
            binsShown = key
            bins.removeAllViews()
            for (x in listOf<Bin?>(null) + d.bins) bins.addView(a.button((if (x?.filter != null) "✦ " else "") + (x?.name ?: "All clips")) { bin = x?.id; redraw() }.apply {
                a.mark(this, x?.id == bin); textSize = 13f; setPadding(dp(12), 0, dp(12), 0)
                if (x != null) setOnLongClickListener { binMenu(it, x); true }
            }, LayoutParams(WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
            bins.addView(a.button("+ Bin") { a.ask("New bin", "") { n -> newId().let { id -> project.change { it.copy(bins = it.bins + Bin(id, n)) }; bin = id }; redraw() } }.apply { textSize = 13f; setPadding(dp(12), 0, dp(12), 0) }, LayoutParams(WRAP_CONTENT, dp(34)))
        }
        val sel = chosen.mapNotNull { d[it] }
        val one = sel.singleOrNull()?.takeIf { it.info != null }
        sourceBar.visibility = if (one == null) GONE else VISIBLE
        if (one != null) {
            val fps = one.info!!.fps
            inButton.text = if (one.markIn >= 0) "In ${timecode(one.markIn, fps)}" else "In"; a.mark(inButton, one.markIn >= 0)
            outButton.text = if (one.markOut >= 0) "Out ${timecode(one.markOut, fps)}" else "Out"; a.mark(outButton, one.markOut >= 0)
            clearButton.visibility = if (one.markIn >= 0 || one.markOut >= 0) VISIBLE else GONE
        }
        bar.visibility = if (sel.isEmpty()) GONE else VISIBLE
        fillProxies()
        val most = if (sel.isEmpty()) 0 else sel.minOf { it.rating }
        stars.forEachIndexed { i, s -> s.setTextColor(if (i < most) Ui.ACCENT else Ui.LINE) }
        a.mark(good, sel.isNotEmpty() && sel.all { it.take == Take.GOOD }); a.mark(rejected, sel.isNotEmpty() && sel.all { it.take == Take.REJECTED })
        filterButton.setColorFilter(if (filter.copy(text = "") != Filter()) Ui.ACCENT else Ui.TEXT)
        wayButton.setImageResource(if (wide) R.drawable.ic_grid else R.drawable.ic_list)
        wayButton.contentDescription = if (wide) "Show as thumbnails" else "Show as a list"
        val across = if (wide) 1 else maxOf(2, (if (width > 0) width else dp(400)) / dp(165))
        if (grid.numColumns != across) grid.numColumns = across
        empty.visibility = if (shown.isEmpty()) VISIBLE else GONE
        grid.visibility = if (shown.isEmpty()) GONE else VISIBLE
        empty.text = when {
            d.media.isEmpty() -> "Add clips, sound recordings or a whole folder with +.\n\nHold a clip to choose several."
            b != null && b.filter == null && filter == Filter() -> "This bin is empty. Choose clips, then use ⋮ to move them here."
            else -> "No clips match."
        }
        post(::look)
        adapter.notifyDataSetChanged()
    }

    override fun onSizeChanged(w: Int, h: Int, x: Int, y: Int) { super.onSizeChanged(w, h, x, y); if (w != x) post { refresh() } }

    /** Looks for files that were moved, deleted or are on a card that is out. */
    fun findMissing() {
        val all = project.media
        Thread {
            val gone = all.filter { m -> runCatching { a.contentResolver.openFileDescriptor(Uri.parse(m.uri), "r")!!.close() }.isFailure }.mapTo(HashSet()) { it.id }
            a.runOnUiThread { if (gone != missing) { missing = gone; refresh() } }
        }.start()
    }

    private fun choose(id: String, many: Boolean) {
        if (many) { if (!chosen.remove(id)) chosen += id } else { chosen.clear(); chosen += id }
        open(chosen.singleOrNull())
        redraw()
    }

    private fun edit(f: (Media) -> Media) { val ids = chosen.toSet(); project.change { d -> d.copy(media = d.media.map { if (it.id in ids) f(it) else it }) }; redraw() }
    /** Tapping the rating a clip already has takes it away. */
    private fun rate(n: Int) { val same = chosen.all { project[it]?.rating == n }; edit { it.copy(rating = if (same) 0 else n) } }
    private fun take(t: Take) { val same = chosen.all { project[it]?.take == t }; edit { it.copy(take = if (same) Take.NONE else t) } }

    // ---- Menus ----

    private fun android.view.Menu.item(s: String, on: Boolean = true, checked: Boolean? = null, f: () -> Unit) =
        add(s).apply { isEnabled = on; if (checked != null) { isCheckable = true; isChecked = checked } }.setOnMenuItemClickListener { f(); true }

    private fun addMenu(at: View) = PopupMenu(a, at).apply {
        menu.item("Clips and sound files…") { a.pickMedia(bin.takeIf { b -> project.document.bins.any { it.id == b && it.filter == null } }) }
        menu.item("A whole folder…") { a.pickFolder { Jobs.add(a, app.frame.media.AddFolder(it.toString())) } }
        menu.item("Copy a card safely…", Jobs.all().none { it is CopyCard }) { copyCard() }
        show()
    }

    private fun copyCard() = AlertDialog.Builder(a).setTitle("Copy a card")
        .setMessage("Choose the card or folder to copy, then where to put the copy. Frame copies every file, reads each copy back and compares it with the card. Your card is never changed.")
        .setPositiveButton("Choose the card") { _, _ -> a.pickFolder { from -> a.pickFolder(true) { to ->
            if (to.toString().startsWith(from.toString())) a.say("Choose a place outside the card.") else Jobs.add(a, CopyCard(from.toString(), to.toString()))
        } } }.setNegativeButton("Cancel", null).show().let { }

    private fun filterMenu(at: View) = PopupMenu(a, at).apply {
        fun set(f: Filter) { filter = f; redraw() }
        menu.addSubMenu("Rating" + if (filter.rating > 0) ": ${filter.rating} or more" else "").apply { for (n in 0..5) item(if (n == 0) "Any" else "★".repeat(n) + if (n < 5) " or more" else "", checked = filter.rating == n) { set(filter.copy(rating = n)) } }
        menu.addSubMenu("Tag" + (filter.take?.let { ": ${it.label}" } ?: "")).apply { for (t in listOf(null) + Take.entries) item(t?.label ?: "Any", checked = filter.take == t) { set(filter.copy(take = t)) } }
        menu.addSubMenu("Recorded as" + (filter.log?.let { ": ${it.label}" } ?: "")).apply { for (l in listOf(null) + project.media.filter { !it.soundOnly }.map { it.log }.distinct().sorted()) item(l?.label ?: "Any", checked = filter.log == l) { set(filter.copy(log = l)) } }
        menu.item("Not on the timeline", checked = filter.unused) { set(filter.copy(unused = !filter.unused)) }
        menu.item("Save as smart bin…", filter != Filter()) { a.ask("New smart bin", filter.text) { n ->
            val id = newId(); val f = filter
            project.change { it.copy(bins = it.bins + Bin(id, n, f)) }
            bin = id; clearFilter()
        } }
        menu.item("Clear", filter != Filter()) { clearFilter() }
        show()
    }

    private fun clearFilter() { filter = Filter(); if (search.text.isNotEmpty()) search.setText("") else redraw() }

    private fun binMenu(at: View, b: Bin) = PopupMenu(a, at).apply {
        fun change(f: (Document) -> Document) { project.change(f); redraw() }
        menu.item("Rename…") { a.ask("Rename bin", b.name) { n -> change { d -> d.copy(bins = d.bins.map { if (it.id == b.id) it.copy(name = n) else it }) } } }
        // The clips themselves stay in the project.
        menu.item("Delete bin") { change { d -> d.copy(bins = d.bins.filter { it.id != b.id }) } }
        show()
    }

    private fun clipMenu(at: View) = PopupMenu(a, at).apply {
        val sel = chosen.mapNotNull { project[it] }
        val clips = sel.filter { !it.soundOnly && it.info != null }
        val one = sel.singleOrNull()
        if (one != null) menu.item("Details") { details(one) }
        if (clips.isNotEmpty()) menu.item("Recorded as…") {
            AlertDialog.Builder(a).setTitle("Recorded as").setSingleChoiceItems(Log.choices.map { it.label }.toTypedArray(), clips.map { it.log }.distinct().singleOrNull()?.ordinal ?: -1) { d, i ->
                edit { if (it.soundOnly) it else it.copy(log = Log.choices[i]) }; d.dismiss()
            }.setNeutralButton("Read from the files") { _, _ -> a.readLogs(clips) }.setNegativeButton("Cancel", null).show()
        }
        val places = project.document.bins.filter { it.filter == null }
        if (places.isNotEmpty()) menu.addSubMenu("Move to bin").apply {
            for (b in places) item(b.name) { edit { it.copy(bin = b.id) } }
            item("No bin") { edit { it.copy(bin = null) } }
        }
        if (clips.isNotEmpty()) {
            menu.item("Match with a sound recording", project.media.any { it.soundOnly }) { Jobs.add(a, Sync(clips.map { it.id })) }
            if (clips.any { it.sound != null }) menu.item("Use the clip's own sound") { edit { it.copy(sound = null) } }
            menu.addSubMenu("Proxy").apply {
                fun make(side: Int) = Jobs.make(a, clips, side)
                item("Make 1080p, for speed") { make(1080) }
                item("Make full size, for detail") { make(0) }
                item("Play the original file", clips.any { it.proxy && it.info!!.chroma == "4:2:0" }) { original(clips) }
            }
        }
        if (one != null) menu.item("Find its file…") { a.pickFile { relink(one, it) } }
        menu.item("Remove from the project") { remove(sel) }
        show()
    }

    /** Only for clips the phone can play by itself. The proxy file goes when nothing can need it any more. */
    private fun original(clips: List<Media>) = Thread {
        for (m in clips.filter { it.proxy }) {
            val can = runCatching { a.contentResolver.openFileDescriptor(Uri.parse(m.uri), "r")!!.use { app.frame.media.Player.canPlayDirectly(it.fileDescriptor, m.info!!) } }.getOrDefault(false)
            if (can) project.amendMedia(m.id) { it.copy(proxy = false, ready = true) } else a.runOnUiThread { a.say("This phone cannot play ${m.name} without a proxy.") }
        }
    }.start()

    private fun relink(m: Media, u: Uri) {
        val name = a.nameOf(u)
        fun go() { Jobs.retry(m.id); project.change { it.withMedia(m.id) { x -> x.copy(uri = u.toString(), name = name) } }; findMissing(); redraw() }
        if (name == m.name) go() else AlertDialog.Builder(a).setMessage("This file is called $name, not ${m.name}. Use it anyway?").setPositiveButton("Use it") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
    }

    private fun remove(l: List<Media>) {
        val ids = l.map { it.id }.toSet()
        fun go() { open(null); chosen.clear(); project.change { d -> d.copy(media = d.media.filter { it.id !in ids }) }; redraw() }
        val used = project.document.used().count { it in ids }
        if (used == 0) go() else AlertDialog.Builder(a).setMessage("${if (used == 1) "One of these clips is" else "$used of these clips are"} on the timeline and will go from there too. Your files stay where they are.")
            .setPositiveButton("Remove") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
    }

    private fun details(m: Media) {
        val i = m.info
        val rows = listOfNotNull(
            i?.let { "Format" to if (m.soundOnly) it.codec else it.summary }, i?.let { "Length" to timecode(it.durationUs, it.fps) },
            if (m.soundOnly || i == null) null else "Recorded as" to m.log.label,
        ) + (m.notes ?: emptyMap()).toList() + listOfNotNull(
            "Bin" to (project.document.bins.firstOrNull { it.id == m.bin }?.name ?: "None"),
            m.info?.takeIf { !m.soundOnly }?.let { "Levels in the file" to if (it.fullRange) "full range" else "video range" },
            if (m.soundOnly) null else "Plays from" to if (m.proxy) "a proxy, " + (if (m.proxySide == 0) "full size" else "${m.proxySide}p") else if (m.ready) "the original file" else "the original file, decoded by Frame. A proxy makes it smooth",
            m.sound?.let { s -> "Sound" to "${project[s.media]?.name}, shifted ${"%+.2f".format(s.offsetUs / 1e6)} s" },
            if (m.id in missing) "File" to "missing" else null,
        )
        AlertDialog.Builder(a).setTitle(m.name).setMessage(android.text.SpannableStringBuilder().apply {
            for ((k, v) in rows) { append(k, android.text.style.ForegroundColorSpan(Ui.DIM), 0); append("\n$v\n\n") }
        }.trim()).setPositiveButton("Close", null).show()
    }
}
