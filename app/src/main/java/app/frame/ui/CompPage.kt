package app.frame.ui

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.frame.Media
import app.frame.R
import app.frame.Segment
import app.frame.Title
import app.frame.color.Anim
import app.frame.color.Corner
import app.frame.color.Knob
import app.frame.color.Layer
import app.frame.color.Shape
import app.frame.comp.Along
import app.frame.comp.Brush
import app.frame.comp.Comp
import app.frame.comp.Composer
import app.frame.comp.Kind
import app.frame.comp.Knot
import app.frame.comp.STARTS
import app.frame.comp.Stroke
import app.frame.comp.Tile
import app.frame.gl.Compositor
import app.frame.line
import app.frame.made
import app.frame.media.Jobs
import app.frame.media.Trace
import app.frame.motion.Motion
import app.frame.motion.Warp
import app.frame.motion.moved
import app.frame.posed
import app.frame.sheets
import kotlin.math.abs

/** The Composite page: the tiles of the clip under the playhead, and the settings of the chosen one. */
internal class CompPage(private val a: MainActivity) {
    private val s: Segment? get() = a.seg
    private val comp: Comp? get() = s?.comp
    private var at: String? = null
    val tile: Tile? get() = comp?.get(at)
    /** The time of the timeline that the settings are for, and that of the file, by which keyframes count. */
    private val us: Long get() { val s = s ?: return 0; return a.line.rate.floor(a.posUs.coerceIn(s.startUs, maxOf(s.startUs, s.endUs - 1))) }
    private val file: Long get() = s?.mediaTime(us) ?: 0
    /** The size of the composite's picture. */
    private val size: Pair<Int, Int> get() = sheet?.shape ?: a.frame()
    private val aspect get() = size.let { (w, h) -> w / h.toDouble() }
    private val sheet get() = s?.let { x -> a.project.document.sheets(a.line).firstOrNull { it.s.id == x.id } }

    // ---- What is shown ----

    /** Shows the tile that is chosen in place of the result, and how much of every place is there. */
    private var single = false
    private var alpha = false
    fun view(piece: String): Pair<String?, Boolean> = if (piece != s?.id) null to false else at?.takeIf { single && comp?.get(it) != null } to alpha

    // ---- Changes ----

    private fun put(done: Boolean = true, f: (Comp) -> Comp) { val s = s ?: return; val c = s.comp ?: return
        val n = try { f(c) } catch (e: Knot) { return a.toast(e.message!!) }; a.apply(a.line.change(s.id) { it.copy(comp = n) }, done) }
    private fun begin(c: Comp) { val s = s ?: return; at = c.tiles.firstOrNull { it.kind == Kind.CHROMA || it.kind == Kind.TRACK || it.kind == Kind.TEXT }?.id ?: c.out.id; a.apply(a.line.change(s.id) { it.copy(comp = c) }, true); board.fit() }
    /** Changes the chosen tile. A setting with keyframes changes in the frame on the screen, so that has to stand still. */
    private fun edit(done: Boolean = true, f: (Tile) -> Tile) { val t = tile ?: return
        if (t.keys.isNotEmpty() && (a.playing || a.posUs != us)) a.seekTo(us)
        put(done) { it.change(t.id, f) } }

    // ---- The board ----

    private val board = BoardView(a, object : BoardView.Hands {
        override fun choose(id: String?) { stop(); at = id; a.show() }
        override fun flip(id: String) { if (comp?.get(id)?.kind != Kind.OUT) put { c -> c.change(id) { it.copy(on = !it.on) } } }
        override fun hold(id: String) { stop(); at = id; a.show(); more() }
        override fun move(id: String, x: Float, y: Float, done: Boolean) = put(done) { c -> c.change(id) { it.copy(x = x, y = y) } }
        override fun link(from: String?, to: String, slot: Int) {
            if (slot >= 0) return put { it.link(from, to, slot) }
            val t = comp?.get(to) ?: return
            AlertDialog.Builder(a).setTitle("Into which input of ${t.label}?").setItems(t.kind.slots.mapIndexed { i, n -> n + (comp?.get(t.input(i))?.let { " (now ${it.label})" } ?: "") }.toTypedArray()) { _, i -> put { it.link(from, to, i) } }.setNegativeButton("Cancel", null).show() }
    })
    private val tools = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(8), 0, a.dp(8), 0) }
    private val start = column().apply { setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(16)) }
    private val starting = ScrollView(a).apply { addView(start) }
    private val page = column().apply { setPadding(0, 0, 0, a.dp(16)) }
    private val scroll = ScrollView(a).apply { addView(page) }
    private val work = object : LinearLayout(a) {
        /** Beside each other where there is little height. */
        override fun onMeasure(w: Int, h: Int) {
            val high = MeasureSpec.getSize(h)
            board.layoutParams.height = if (high < a.dp(330)) a.dp(120) else (high * .4f).toInt()
            super.onMeasure(w, h)
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        addView(tools, MATCH_PARENT, a.dp(52))
        addView(board, LinearLayout.LayoutParams(MATCH_PARENT, 0)); addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
    val root = column().apply { addView(starting, MATCH_PARENT, MATCH_PARENT); addView(work, MATCH_PARENT, MATCH_PARENT) }

    private fun column() = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private fun note(s: String, to: LinearLayout = body, bright: Boolean = false) = a.words(s, if (bright) 13f else 12f, if (bright) Ui.TEXT else Ui.DIM).also { it.setPadding(a.dp(16), a.dp(6), a.dp(16), a.dp(4)); to.addView(it) }
    private fun head(s: String) = a.words(s, 12f, Ui.ACCENT).also { it.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(2)); body.addView(it) }
    private fun fold(n: String, now: String): Boolean { val x = column().apply { setPadding(a.dp(12), 0, a.dp(10), 0) }; body.addView(x); return a.fold(n, now, x) { shown = null } }
    private fun choices(vararg l: Triple<String, Boolean, () -> Unit>?, across: Int = 2, to: LinearLayout = body) = column().apply { setPadding(a.dp(10), 0, a.dp(10), 0); to.addView(this); a.options(l.filterNotNull(), this, across) }

    private var shownTools: Any? = null
    private var shownStart: Any? = null
    fun fill() {
        val s = s; val c = comp
        starting.visibility = if (c == null) View.VISIBLE else View.GONE; work.visibility = if (c == null) View.GONE else View.VISIBLE
        if (c == null) { shape(); return begin(s) }
        if (c[at] == null) { at = c.out.id; stop() }
        board.comp = c; board.chosen = at; board.seen = if (single) at else null
        if (shownFor != s!!.id) { shownFor = s.id; board.fit() }
        val key = listOf(c.on, single, alpha)
        if (key != shownTools) { shownTools = key; tools.removeAllViews()
            a.step(R.drawable.ic_add, "Tile", "+ Tile", to = tools) { add() }
            a.step(R.drawable.ic_eye, "This tile", "See this tile", on = single, to = tools) { single = !single; a.show() }
            a.step(R.drawable.ic_mask, "Alpha", "See alpha", on = alpha, to = tools) { alpha = !alpha; a.show() }
            a.step(R.drawable.ic_grid, "Templates", "Templates…", to = tools) { templates() }
            a.step(R.drawable.ic_more, "More", "More for the composite", on = !c.on, to = tools) { a.tray.show("This composite", Tray.Group("", listOf(
                Tray.Item("Tidy up") { put { it.tidy() }; board.fit() }, Tray.Item(if (comp?.on == false) "Switch it on" else "Switch it off", name = "Composite on or off") { put { it.copy(on = !it.on) } },
                Tray.Item("Remove…") { AlertDialog.Builder(a).setMessage("Take the whole composite off this clip? Undo brings it back.").setPositiveButton("Take off") { _, _ -> val x = this.s ?: return@setPositiveButton; stop(); single = false; alpha = false; a.apply(a.line.change(x.id) { it.copy(comp = null) }, true) }.setNegativeButton("Cancel", null).show() }))) }
        }
        build(); moved()
    }
    private var shownFor: String? = null

    /** What to begin with on a clip that has no composite. */
    private fun begin(s: Segment?) {
        val rows = s?.takeIf { it.line != null }?.let { sheet?.inside?.map { x -> x.row }?.distinct()?.sorted() } ?: emptyList()
        val key = listOf(s?.id, rows, a.project.comps.map { it.first }); if (key == shownStart) return; shownStart = key
        start.removeAllViews()
        if (s == null) { note("Move the playhead onto a clip to build a composite for it.", start); return }
        note("A composite puts pictures together inside of one clip: green screens, masks, text that goes along with something. What comes out goes on to the Color page. Begin with one of these:", start)
        fun one(n: String, f: () -> Unit) = Triple(n, false, f)
        a.options(listOf(one("Only the clip") { begin(Comp.plain()) }) + (if (rows.size > 1) listOf(one("Its ${rows.size} tracks") { begin(Comp.layers(rows)) }) else emptyList()) + STARTS.map { (n, c) -> one(n) { begin(c) } }, start)
        val own = a.project.comps.filter { it.second.whole }
        if (own.isNotEmpty()) { note("Your templates", start); a.options(own.map { (n, c) -> one(n) { begin(c.of(s.mediaTime(s.startUs))) } }, start) }
        note(if (s.line != null) "Every track of this compound clip can come in by itself." else "To put several clips together, such as a green screen over a background, lay them over each other on the Edit page, choose them and press More, Make composite.", start)
    }
    private val Comp.whole get() = tiles.any { it.kind == Kind.OUT }

    // ---- New tiles ----

    private fun list(title: String, rows: List<Triple<String?, Pair<String, String>, () -> Unit>>, extra: AlertDialog.Builder.() -> Unit = {}) {
        val l = column().apply { setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(12)) }
        val d = AlertDialog.Builder(a).setTitle(title).setView(ScrollView(a).apply { addView(l) }).setNegativeButton("Cancel", null).apply(extra).create()
        for ((group, what, f) in rows) {
            if (group != null) l.addView(a.words(group, 13f, Ui.ACCENT).apply { setPadding(0, a.dp(12), 0, a.dp(2)) })
            l.addView(column().apply { setPadding(a.dp(8), a.dp(7), a.dp(8), a.dp(7)); contentDescription = what.first; background = a.shape(Ui.RAISED); addView(a.words(what.first, 14f)); if (what.second.isNotEmpty()) addView(a.words(what.second, 12f, Ui.DIM)); setOnClickListener { d.dismiss(); f() } },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = a.dp(4) })
        }
        d.show()
    }

    private fun add() {
        val c = comp ?: return; stop(); var last = ""
        fun group(n: String) = n.takeIf { it != last }.also { last = n }
        val own = a.project.comps.filter { !it.second.whole }
        list("Add a tile", Kind.entries.filter { it != Kind.OUT }.groupBy { it.group }.values.flatten().flatMap { k -> when (k) {
            Kind.IN -> (listOf(-1) + (if (s?.line != null) sheet?.inside?.map { it.row }?.distinct()?.sorted() ?: emptyList() else emptyList())).map { r -> Triple(group(k.group), (if (r < 0) "Clip" else "Track ${r + 1} of the compound clip") to (if (r < 0) k.says else ""), { fresh(Tile.of(c.free(), k).copy(v = if (r < 0) emptyMap() else mapOf("row" to listOf(r.toFloat())))) }) }
            Kind.MASK -> Kind.SHAPES.mapIndexed { i, (x, n) -> Triple(group(k.group), n to if (i == 0) k.says else "", { fresh(Tile.of(c.free(), k, x.name)) }) }
            Kind.EFFECT -> listOf(Triple(group(k.group), "Effect…" to k.says, { chooseEffect(a) { e -> fresh(Tile.of(c.free(), k, e.id)) } }))
            else -> listOf(Triple(group(k.group), k.label to k.says, { fresh(Tile.of(c.free(), k)) }))
        } } + own.map { (n, p) -> Triple(group("Your groups"), n to "${p.tiles.size} tiles", { group(p) }) })
    }
    private fun group(p: Comp) { val s = s ?: return; put { c -> val (n, new) = c.insert(p.of(s.mediaTime(s.startUs)), at); at = new.lastOrNull(); n }; board.fit() }

    /** Puts a new tile in where it is of use, and asks when that is not clear. */
    private fun fresh(t: Tile) {
        val c = comp ?: return; val near = tile
        fun use(n: Comp, id: String = t.id) { at = id; put { n.settled(c) }; board.reveal(id) }
        val on = near?.let { if (it.kind == Kind.OUT) c[it.input(0)] else it }?.takeIf { it.kind != Kind.MASK && it.kind != Kind.TRACK } ?: c[c.out.input(0)]
        if (t.kind == Kind.MASK) {
            val open = listOfNotNull(near, on).distinct().flatMap { x -> x.kind.slots.mapIndexedNotNull { i, n -> if (x.input(i) == null && (i >= x.kind.ins.size || n == "Mask" || n == "Leave out" || n == "Keep")) Triple(x, i, n) else null } }
            val rows = open.map { (x, i, n) -> Triple<String?, Pair<String, String>, () -> Unit>(null, when (n) { "Leave out" -> "Leave out what is inside"; "Keep" -> "Keep what is inside"; else -> "Limit ${x.label} to it" } to when (n) { "Leave out" -> "${x.label} makes everything in this area empty, such as lamps and stands."; "Keep" -> "${x.label} leaves this area as it is."; else -> "${x.label} works only inside of this area." }) { use(c.add(t).link(t.id, x.id, i)) } } +
                listOfNotNull(on?.let { x -> Triple<String?, Pair<String, String>, () -> Unit>(null, "Cut the picture out with it" to "Only what is inside of the area stays of ${x.label}.") { val k = (t.id.toInt() + 1).toString(); use(c.add(Tile.of(k, Kind.CUT), x.id).add(t).link(t.id, k, 1)) } }) +
                Triple(null, "Nothing yet" to "Connect it on the board: draw a wire from its right side.") { use(c.add(t)) }
            return list("What should the mask do?", rows)
        }
        if (t.kind.ins.isEmpty() && on != null) return list("Where does ${t.label} go?", listOf(
            Triple(null, "Over the picture" to "A Merge lays it on top.") { c.lay(t, on.id, true).let { (n) -> use(n) } },
            Triple(null, "Behind the picture" to "It shows wherever the picture is empty, such as after a key.") { c.lay(t, on.id, false).let { (n) -> use(n) } },
            Triple(null, "Nowhere yet" to "Connect it on the board: draw a wire from its right side.") { use(c.add(t)) }))
        if (t.kind == Kind.TRACK) { val src = c.order((near ?: c.out).id).firstOrNull { it.kind == Kind.IN } ?: c.tiles.firstOrNull { it.kind == Kind.IN }; return use(c.add(t, src?.id)) }
        use(c.add(t, on?.id))
    }

    // ---- Templates ----

    private fun templates() {
        val s = s ?: return; val c = comp ?: return; stop(); val own = a.project.comps; val from = s.mediaTime(s.startUs)
        fun keep(what: String, start: String, p: Comp) = a.ask(what, start) { n -> a.project.keepComp(n, p); a.toast("Kept. It is there in every project clip that you open here."); a.show() }
        val rows = ArrayList<Triple<String?, Pair<String, String>, () -> Unit>>()
        rows += Triple("Keep", "This composite as a template…" to "With all settings and keyframes, for other clips.") { keep("Name of the template", "Composite ${own.size + 1}", c.template(from)) }
        tile?.takeIf { it.kind != Kind.OUT }?.let { t -> val ids = c.order(t.id).filter { it.kind != Kind.IN }.map { it.id }.toSet()
            if (ids.isNotEmpty()) rows += Triple(null, "${t.label} and what leads into it as a group…" to "${ids.size} ${if (ids.size == 1) "tile" else "tiles"}. It is in the list of + Tile then.") { keep("Name of the group", t.label, c.part(ids).template(from)) } }
        rows += own.mapIndexed { i, (n, p) -> Triple(if (i == 0) "Yours" else null, n to if (p.whole) "Template, replaces this composite" else "Group, goes in behind ${tile?.label ?: "the last tile"}") { if (p.whole) begin(p.of(from)) else group(p) } }
        rows += STARTS.mapIndexed { i, (n, p) -> Triple(if (i == 0) "Frame's, replace this composite" else null, n to "") { begin(p) } }
        list("Templates", rows) { if (own.isNotEmpty()) setNeutralButton("Delete one…") { _, _ -> AlertDialog.Builder(a).setTitle("Delete which one?").setItems(own.map { it.first }.toTypedArray()) { _, i -> a.project.dropComp(own[i].first); a.show() }.setNegativeButton("Cancel", null).show() } }
    }

    // ---- The chosen tile ----

    private fun more() { val t = tile ?: return; if (t.kind == Kind.OUT) return
        val l = listOf<Pair<String, () -> Unit>>((if (t.on) "Turn off" else "Turn on") to { edit { it.copy(on = !it.on) } }, "Rename…" to { rename() }, "Duplicate" to { double() }, "Take off all wires" to { put { c -> c.copy(tiles = c.tiles.map { x -> if (x.id == t.id) x.copy(ins = x.ins.map { null }) else x.copy(ins = x.ins.map { i -> i.takeIf { it != t.id } }) }) } }, "Delete" to { drop() })
a.tray.show(t.label, Tray.Group("", l.map { (n, f) -> Tray.Item(n) { f() } })) }
    private fun rename() { val t = tile ?: return; a.ask("Name of the tile", t.label, true) { n -> put { c -> c.change(t.id) { it.copy(name = n.take(40)) } } } }
    private fun double() { val t = tile ?: return; put { c -> val id = c.free(); at = id; c.copy(tiles = c.tiles + t.copy(id = id, x = t.x + .3f, y = t.y + .8f)) } }
    private fun drop() { val t = tile ?: return; stop(); val next = t.input(0) ?: comp?.users(t.id)?.firstOrNull()?.first?.id; at = next; put { it.without(setOf(t.id)) } }

    private val body = column()
    private val rows = EffectRows(a, { k -> a.point { x, y -> edit { it.set(k.name, listOf(x, y), file) } } }, object : EffectRows.Keys {
        override fun at(knob: Knob) = state(knob.name)
        override fun press(knob: Knob, view: View) = key(knob.name)
    }) { n, v, end -> edit(end) { it.set(n, v, file) } }
    private fun state(n: String): Int { val t = tile ?: return 0; return if (n !in t.keys) 0 else if (t.keyAt(n, file) != null && a.posUs in s!!.startUs until s!!.endUs) 2 else 1 }
    private fun key(n: String) { val t = file; edit { it.keyed(n, t) }; open = if (tile?.keys?.containsKey(n) == true) n to 0 else null; a.show() }

    private val text = TextPanel(a, object : TextPanel.Other {
        override val piece get() = s
        override val title get() = tile?.title
        override val size get() = this@CompPage.size
        override fun change(done: Boolean, f: (Title) -> Title) = put(done) { c -> c.change(at!!) { it.copy(title = it.title?.let(f)) } }
    })

    private val title = a.words("", 15f)
    private val switch = small("On", "Turn this tile on or off") { edit { it.copy(on = !it.on) } }
    private val dots = small("⋮", "More for this tile") { more() }
    private val top = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(16), a.dp(6), a.dp(12), a.dp(2)); addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); addView(switch, LinearLayout.LayoutParams(a.dp(48), a.dp(34)).apply { marginEnd = a.dp(6) }); addView(dots, a.dp(40), a.dp(34)) }
    private var shown: Any? = null
    private var progress: TextView? = null
    init { page.addView(top); page.addView(body) }

    /** Sets the page up for the chosen tile. What changes while a slider moves is left to [moved]. */
    private fun build() {
        val c = comp ?: return; val t = tile ?: return; val src = if (t.kind == Kind.TRACK) source(t) else null; val job = job()
        if (open?.first !in t.keys.keys) open = t.keys.keys.firstOrNull()?.let { it to 0 }
        val key = listOf(s?.id, t.id, t.kind, t.what, t.on, t.ins, t.label, c.tiles.map { it.id to it.label }, t.along, t.track, t.keys.keys, open, t.strokes.size, painting, brush, job != null, single, src?.media?.id, src == null, a.shape.picking, t.layer(0).corners.size, t.row, rest())
        if (key == shown) return
        val same = (shown as? List<*>)?.let { it[0] == s?.id && it[1] == t.id } == true; shown = key; progress = null
        body.removeAllViews(); (rows.view.parent as? LinearLayout)?.removeView(rows.view); (text.page.parent as? LinearLayout)?.removeView(text.page); (curveBox.parent as? LinearLayout)?.removeView(curveBox)
        title.text = t.label
        for (v in listOf(switch, dots)) v.visibility = if (t.kind == Kind.OUT) View.GONE else View.VISIBLE; switch.text = if (t.on) "On" else "Off"; a.mark(switch, t.on)
        when (t.kind) {
            Kind.IN -> if (s?.line != null) { head("Which track"); val r = sheet?.inside?.map { it.row }?.distinct()?.sorted() ?: emptyList(); choices(*(listOf(-1) + r).map { n -> Triple(if (n < 0) "All together" else "Track ${n + 1}", t.row == n) { edit { it.copy(v = if (n < 0) it.v - "row" else it.v + ("row" to listOf(n.toFloat()))) } } }.toTypedArray(), across = 3) }
            Kind.CHROMA, Kind.PLATE -> { choices(Triple(if (a.shape.picking) "Now tap the screen in the picture" else "Pick the screen's color in the picture", a.shape.picking) { screen() }, across = 1)
                if (t.kind == Kind.CHROMA && t.input(1) == null) choices(Triple("Even out the screen first", false) { plate() }, across = 1) }
            Kind.MASK -> mask(t)
            Kind.TRACK -> tracker(t, src, job)
            Kind.PAINT -> paint(t)
            Kind.PIN -> note("Drag the four corners in the picture.")
            Kind.MERGE, Kind.MOVE -> note("Drag the picture with one finger. Two fingers size and turn it.")
            else -> {}
        }
        if (t.kind == Kind.TEXT) { head("The text"); body.addView(text.page, MATCH_PARENT, WRAP_CONTENT) }
        val shownRows = knobs(t)
        if (shownRows.isNotEmpty()) { body.addView(rows.view, MATCH_PARENT, WRAP_CONTENT) }
        else if (t.kind == Kind.EFFECT) note(if (t.effect == null) "This effect is not on this phone." else t.effect!!.says)
        if (t.keys.isNotEmpty()) curves(t)
        if (t.kind.follows) along(t)
        if (t.kind.slots.isNotEmpty()) wires(c, t)
        if (t.kind.says.isNotEmpty() && t.kind != Kind.EFFECT && fold("What this tile does", "")) note(t.kind.says)
        if (!same) scroll.scrollTo(0, 0)
    }
    /** The screen's color is a camera code, so it is picked from the picture and not mixed. */
    private fun knobs(t: Tile) = t.knobs.filter { it.name != "screen" && !(t.kind == Kind.MASK && it.name == "round" && t.shape != Shape.RECT) && !(t.kind == Kind.MASK && it.name == "join" && t.mask == null) && !(it.name == "shutter" && !t.moves) }

    /** Where its pictures come from, which can be set here too. */
    private fun wires(c: Comp, t: Tile) {
        if (!fold("What comes in", t.kind.slots.indices.map { c[t.input(it)]?.label ?: "nothing" }.joinToString(", "))) return
        choices(*t.kind.slots.mapIndexed { i, n -> Triple("$n: ${c[t.input(i)]?.label ?: "nothing"}", false) {
            val l = c.tiles.filter { x -> x.kind != Kind.OUT && c.order(x.id).none { it.id == t.id } }
            AlertDialog.Builder(a).setTitle("$n of ${t.label}").setItems((listOf("Nothing") + l.map { it.label }).toTypedArray()) { _, k -> put { it.link(l.getOrNull(k - 1)?.id, t.id, i) } }.setNegativeButton("Cancel", null).show(); Unit
        } }.toTypedArray(), across = 1)
    }

    /** The playhead or a setting moved. */
    fun moved() {
        val t = tile ?: return
        rows.fill(t.id to (t.effect ?: t.kind), knobs(t), if (t.kind == Kind.EFFECT) t.effect?.says ?: "" else "", t.values(file))
        if (t.kind == Kind.TEXT) text.fill()
        curve(t)
        // Whether there is more to track depends on where the playhead is.
        if (t.kind == Kind.TRACK && shown.let { (it as? List<*>)?.last() } != rest()) build()
        shape()
    }

    // ---- Keyframes ----

    /** The setting whose curve is shown, and which of its numbers. */
    private var open: Pair<String, Int>? = null
    private fun small(s: String, name: String, f: () -> Unit) = a.button(s) { f() }.apply { textSize = 13f; minimumHeight = 0; minimumWidth = 0; setPadding(0, 0, 0, 0); contentDescription = name }
    private val names = LinearLayout(a)
    private val curve = KeysView(a, { x, end -> clocked(x, end) }, { t -> a.seekTo(t.coerceIn(0, maxOf(0, a.line.endUs - 1))) }) { a.show() }
    private val ease = small("Ease", "How this keyframe leads on") { val n = open?.first ?: return@small; val t = tile ?: return@small; val k = here(t, n) ?: return@small
        easeDialog(a, k.ease) { e -> edit { it.copy(keys = it.keys + (n to it.keys.getValue(n).with(k.us, k.value, e))) } } }
    private val dot = small("◇", "Keyframe here") { open?.let { key(it.first) } }
    private val curveBar = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(2))
        for ((v, w) in listOf(small("‹", "Keyframe before") { step(-1) } to 38, dot to 38, small("›", "Keyframe after") { step(1) } to 38, ease to 84, small("Without keyframes", "Remove all keyframes of this setting") { val n = open?.first; if (n != null) { val t = file; edit { it.unkeyed(n, t) } } } to 140)) addView(v, LinearLayout.LayoutParams(a.dp(w), a.dp(34)).apply { marginEnd = a.dp(5) }) }
    private val curveBox = column().apply { addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(names) }, MATCH_PARENT, WRAP_CONTENT); addView(curveBar); addView(curve, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(120)).apply { setMargins(a.dp(12), a.dp(4), a.dp(12), a.dp(4)) }) }

    /** The keyframe at the playhead. */
    private fun here(t: Tile, n: String) = t.keyAt(n, file)?.let { u -> t.keys.getValue(n).keys.first { it.us == u } }
    private fun step(by: Int) { val s = s ?: return; val l = tile?.keys?.get(open?.first)?.keys?.map { s.timeOf(it.us) }?.filter { it in s.startUs until s.endUs }?.sorted() ?: return; val t = us
        (if (by < 0) l.lastOrNull { it < t - Tile.NEAR } else l.firstOrNull { it > t + Tile.NEAR })?.let { a.seekTo(it); a.show() } }

    private fun curves(t: Tile) {
        head("Keyframes"); body.addView(curveBox, MATCH_PARENT, WRAP_CONTENT); names.removeAllViews(); names.setPadding(a.dp(12), 0, a.dp(12), 0)
        for ((n, _) in t.keys) { val k = t.knob(n)
            val each = if (n == Tile.SHAPE) listOf("Area" to 0) else if (k?.kind == Knob.Kind.POINT) listOf("${k.label}, across" to 0, "${k.label}, down" to 1) else if (k?.kind == Knob.Kind.COLOR) listOf("${k.label}, red" to 0, "green" to 1, "blue" to 2) else listOf((k?.label ?: n) to 0)
            for ((l, i) in each) names.addView(a.button(l) { open = n to i; a.show() }.apply { textSize = 13f; minimumHeight = 0; setPadding(a.dp(10), 0, a.dp(10), 0); a.mark(this, open == n to i) }, LinearLayout.LayoutParams(WRAP_CONTENT, a.dp(32)).apply { marginEnd = a.dp(5) }) }
    }

    /** Curves are drawn over the length of the clip as it runs, while keyframes count by the file. */
    private fun clock(s: Segment, t: Long) = s.speed?.clockOf(t) ?: t
    private fun curve(t: Tile) {
        val s = s ?: return; val (n, i) = open ?: return; val x = t.keys[n] ?: return; val k = t.knob(n)
        val h = here(t, n); val c = if (h != null) "◆" else "◇"; if (dot.text.toString() != c) dot.text = c
        ease.text = h?.let { easeName(it.ease) } ?: "Ease"; ease.alpha = if (h != null) 1f else .4f; ease.isEnabled = h != null
        curve.visibility = if (k == null) View.GONE else View.VISIBLE; if (k == null) return
        curve.set(s, KeysView.Scale(k.label, k.start[i], if (k.kind == Knob.Kind.POINT) Kind.FREE.start else k.from, if (k.kind == Knob.Kind.POINT) Kind.FREE.endInclusive else k.to, i) { v -> if (k.to >= 45) "%.0f°".format(v) else "%.1f%%".format(v * 100) },
            if (s.speed == null) x else Anim(x.keys.map { it.copy(us = clock(s, it.us)) }.sortedBy { it.us }), a.posUs)
    }
    private fun clocked(x: Anim, end: Boolean) {
        val s = s ?: return; val t = tile ?: return; val n = open?.first ?: return; val old = t.keys[n] ?: return
        val back = if (s.speed == null) emptyMap() else old.keys.associate { clock(s, it.us) to it.us }
        val new = if (s.speed == null) x else Anim(x.keys.map { it.copy(us = back[it.us] ?: s.speed!!.file(it.us)) }.distinctBy { it.us }.sortedBy { it.us })
        put(end) { c -> c.change(t.id) { it.copy(keys = it.keys + (n to new)) } }
    }

    // ---- Keys ----

    private fun screen() {
        val t = tile ?: return; val s = s ?: return; val from = t.input(0) ?: return a.toast("Connect a picture to it first.")
        if (a.shape.picking) { a.shape.picking = false; return a.show() }
        a.point("Tap the screen, close to the person") { x, y -> a.preview.look(s.id, from, x, y) { v ->
            if (v == null) a.toast("There is nothing at that place.") else {
                // A clean plate that leads into the key looks for the same color, and the other way round.
                val both = setOfNotNull(t.id, if (t.kind == Kind.CHROMA) comp?.get(t.input(1))?.takeIf { it.kind == Kind.PLATE }?.id else null) + if (t.kind == Kind.PLATE) comp?.users(t.id)?.map { it.first }?.filter { it.kind == Kind.CHROMA }?.map { it.id } ?: emptyList() else emptyList()
                put { c -> both.fold(c) { m, id -> m.change(id) { it.set("screen", v.toList(), file) } } } } } }
    }
    private fun plate() { val t = tile ?: return; val c = comp ?: return; val from = t.input(0) ?: return
        val p = Tile.of(c.free(), Kind.PLATE).copy(ins = listOf(from), v = t.v.filterKeys { it == "screen" }); put { it.copy(tiles = it.tiles + p).link(p.id, t.id, 1).settled(c) } }

    // ---- Areas ----

    private fun mask(t: Tile) {
        choices(*Kind.SHAPES.map { (x, n) -> Triple(n, t.shape == x) { if (t.shape != x) edit { o -> val l = o.layer(file); o.copy(what = x.name, keys = o.keys - Tile.SHAPE).let { r -> r.copy(v = r.v + (Tile.SHAPE to Tile.numbers(l.shaped(x)))) } } } }.toTypedArray())
        note(if (t.shape.free) "Drag the corners in the picture. Double-tap the line to add one, or a corner to remove it." + if (t.shape == Shape.CURVE) " Tap a corner for the handles that bend the line." else "" else "Drag it in the picture, or its dots to change its size.")
        choices(Triple(when (state(Tile.SHAPE)) { 0 -> "◇  Let the area change over time"; else -> "◆  Keyframe for the area here" }, Tile.SHAPE in t.keys) { key(Tile.SHAPE) }, across = 1)
        if (Tile.SHAPE in t.keys) note("Every change to the area in another frame makes a keyframe there. In between it moves by itself.")
    }

    /** The area that the picture shows for the chosen tile. */
    private fun layer(): Layer? { val t = tile ?: return null; return when { t.kind.shaped -> t.layer(file); t.kind == Kind.PIN -> pinned(t); else -> null } }
    private fun pinned(t: Tile): Layer { val w = aspect.toFloat(); return Layer(shape = Shape.POLYGON, cx = .5f, cy = .5f, rx = .5f, ry = .5f, corners = PINS.map { p -> t.at(p, file).let { Corner((it[0] - .5f) * w / .5f, (it[1] - .5f) / .5f, 0f, 0f) } }) }
    fun shaped(l: Layer, done: Boolean) { val t = tile ?: return
        if (t.kind == Kind.PIN) { val w = aspect.toFloat(); edit(done) { o -> l.corners.foldIndexed(o) { i, x, c -> x.set(PINS[i], listOf(l.cx + c.x * l.rx / w, l.cy + c.y * l.ry), file) } } } else if (t.kind.shaped) edit(done) { it.layered(l, file) } }
    fun cornered(f: (Layer) -> Layer) { if (tile?.kind == Kind.MASK) edit { it.cornered(file, f) } }

    /** Tells the picture what can be moved in it. */
    private fun shape() {
        val on = a.composing && comp?.on == true && tile?.on == true
        a.shape.drawing = if (on && painting && tile?.kind == Kind.PAINT) 2 else 0
        a.shape.layer = if (on) layer() else null
        a.placeShape()
    }
    /** From where the area was put to where it is in this frame, in heights of the picture. */
    fun move(): Warp { val t = tile ?: return Warp.NONE
        if (t.kind == Kind.TRACK) { val x = source(t) ?: return Warp.NONE; val m = a.project.motions[t.track]?.takeIf { it.media == x.media.id } ?: return Warp.NONE; return (x.lies * m.at(x.now, Motion.FLAT, 0.0, 0.0) * x.lies.inverse()).even() }
        return Composer.way(comp ?: return Warp.NONE, t, a.project.motions::get, aspect) { m -> sources().firstOrNull { it.media.id == m }?.let { it.now to it.lies } } ?: Warp.NONE }

    // ---- Tracking ----

    /** A file that can be followed: its [piece] as it is on the timeline shown, the time in the file that is on the screen, and how its picture lies in that of the composite. */
    private class Source(val media: Media, val piece: Segment, val row: Int, val now: Long, val lies: Warp)
    private fun sources(): List<Source> { val s = s ?: return emptyList(); val t = us
        if (!s.made) return listOfNotNull(a.project.of(s)?.let { Source(it, s, -1, a.shownUs(), Warp.NONE) })
        val x = sheet ?: return emptyList()
        return x.inside.filter { !it.s.made && t in it.s.startUs until it.s.endUs }.map { i -> Source(i.m, i.s, i.row, i.s.mediaTime(t), Compositor.lies(i.shape, x.shape, i.s.fill, i.s.posed(t))) } }
    private fun source(t: Tile): Source? { val row = comp?.order(t.id)?.firstOrNull { it.kind == Kind.IN }?.row ?: -1; return sources().lastOrNull { row < 0 || it.row < 0 || it.row == row } }
    private fun job(): Trace? { val s = s ?: return null; val t = at; return Jobs.all().filterIsInstance<Trace>().firstOrNull { it.piece == s.id && it.tile == t && !it.cancelled } }
    fun tick() { if (tile?.kind == Kind.TRACK) { val j = job(); if ((j == null) != (progress == null)) build() else if (j != null) progress!!.text = if (Jobs.current !== j) "Waiting for other work to finish…" else "Tracking, ${(j.progress * 100).toInt()}%" } }

    /** Where the tracked frames end before the clip does, and whether the playhead is out there. */
    private fun rest(): List<Long?> { val t = tile?.takeIf { it.kind == Kind.TRACK && it.track != 0 } ?: return emptyList(); val x = source(t) ?: return emptyList(); val m = a.project.motions[t.track]?.takeIf { it.media == x.media.id } ?: return emptyList(); val f = frame(x) * 3 / 2
        return listOf(m.from.takeIf { it > x.piece.fromUs + f }, m.to.takeIf { it < x.piece.toUs - f }) }
    private fun frame(x: Source) = (1_000_000 / (x.media.info?.fps ?: 25.0)).toLong()

    private fun tracker(t: Tile, x: Source?, job: Trace?) {
        if (x == null) { note("There is no file to follow here. Connect it to a Clip tile that shows one, and move the playhead onto it.", bright = true); return }
        if (job != null) { progress = note("", bright = true); choices(Triple("Stop", false) { Jobs.cancel { it === job }; a.show() }, across = 1); tick(); return }
        val m = a.project.motions[t.track]?.takeIf { it.media == x.media.id }
        if (m == null) {
            note("Put the box around something with edges that can be seen well, then press Track.")
            choices(Triple("Track", true) { trace(true, true, true) }, Triple("Only back", false) { trace(false, true, true) }, Triple("Only ahead", false) { trace(true, false, true) }, across = 3)
        } else {
            val (before, after) = rest(); fun time(u: Long) = "%.1f s".format((u - x.piece.fromUs) / 1e6)
            if (before == null && after == null) note("Tracked through the whole clip.", bright = true)
            else { note("Not tracked ${listOfNotNull(before?.let { "before ${time(it)}" }, after?.let { "after ${time(it)}" }).joinToString(" and ")}. Go there, move the box back onto its place, and track on.", bright = true)
                choices(before?.let { Triple("Go to the start", false) { a.seekFile(x.piece, it - frame(x)) } }, after?.let { Triple("Go to where it ends", false) { a.seekFile(x.piece, it + frame(x)) } }) }
            choices(Triple("Track back from here", false) { trace(false, true, false) }, Triple("Track on from here", false) { trace(true, false, false) }, Triple("Track all again from here", false) { trace(true, true, true) })
        }
        val users = comp!!.tiles.filter { it.along?.tile == t.id }
        note(if (users.isEmpty()) "To make something go along with it, choose a Text, Merge, Transform, Corner pin, Mask or Paint tile and set \"Goes along with\"." else "Goes along with it: ${users.joinToString(", ") { it.label }}.")
    }

    private fun trace(ahead: Boolean, back: Boolean, new: Boolean) {
        val s = s ?: return; val t = tile ?: return; val x = source(t) ?: return
        if (a.playing) return a.toast("Stop playing first, at the frame to track from.")
        val now = t.layer(file).moved(move(), aspect); val wide = x.media.shape.let { (w, h) -> w / h.toDouble() }
        val own = now.moved(x.lies.inverse(), aspect).let { it.copy(cx = (it.cx * aspect / wide).toFloat()) }
        // A new track counts from where the box is now.
        if (new) edit { o -> o.copy(track = 0, keys = o.keys - Tile.SHAPE).let { it.copy(v = it.v + (Tile.SHAPE to Tile.numbers(now))) } }
        Jobs.add(a, Trace(x.media.id, s.id, "", 0, own, x.now, x.piece.fromUs, x.piece.toUs - 1, ahead, back, if (new) 0 else t.track, t.id)); a.show()
    }

    private fun along(t: Tile) {
        val c = comp ?: return; val l = c.tiles.filter { it.kind == Kind.TRACK }; val now = t.along
        if (!fold("Goes along with", c[now?.tile]?.label ?: "nothing")) return
        choices(Triple("Nothing", now == null) { edit { it.copy(along = null) } }, *l.map { k -> Triple(k.label + if (k.track == 0) " (not tracked yet)" else "", now?.tile == k.id) {
            val x = source(k); edit { it.copy(along = Along(k.id, now?.use ?: if (t.kind == Kind.PIN) Motion.FLAT or Motion.DEEP else Motion.FLAT, x?.now ?: 0, now?.still ?: false)) } } }.toTypedArray(),
            if (l.isEmpty()) Triple("A new tracker", false) { val src = c.tiles.firstOrNull { it.kind == Kind.IN }; val k = Tile.of(c.free(), Kind.TRACK); val id = t.id; val since = c.tiles.firstOrNull { it.kind == Kind.IN }?.let { source(it)?.now } ?: 0
                put { m -> m.add(k, src?.id).settled(m).change(id) { it.copy(along = Along(k.id, if (t.kind == Kind.PIN) Motion.FLAT or Motion.DEEP else Motion.FLAT, since)) } }; at = k.id; a.show(); board.reveal(k.id) } else null)
        if (now == null) return
        fun turn(n: String, bit: Int) = Triple(n, now.use and bit != 0) { edit { it.copy(along = it.along?.copy(use = it.along.use xor bit)) } }
        choices(turn("Left, right", Motion.X), turn("Up, down", Motion.Y), turn("Zoom", Motion.ZOOM), turn("Turn", Motion.TURN), turn("Perspective", Motion.DEEP), if (t.kind == Kind.MOVE) Triple("Hold it still", now.still) { edit { it.copy(along = it.along?.copy(still = !it.along.still)) } } else null, across = 3)
        choices(Triple("It is in the right place in this frame", false) { val x = c[now.tile]?.let(::source); if (x != null) edit { it.copy(along = it.along?.copy(since = x.now)) } }, across = 1)
        note("It keeps to the place that it has in one frame, and moves from there. That is the frame in which this was set.")
    }

    // ---- Paint ----

    /** What the finger draws with. */
    private data class Pen(val how: Brush = Brush.COLOR, val size: Float = .03f, val soft: Float = .5f, val strength: Float = 1f, val color: Int = 0xFFFFFF, val span: Int = 0)
    private var pen = Pen()
    private val brush: Any get() = listOf(pen.how, pen.color, pen.span, from != null)
    private var painting = false
    /** The place that a clone copies from, and how far that is from the brush once it touched the picture. */
    private var from: Pair<Float, Float>? = null
    private var away: Pair<Float, Float>? = null
    private fun stop() { painting = false; a.shape.picking = false }
    private val percent = { v: Float -> "%.1f%%".format(v * 100) }
    private val pens = listOf(Slider(a, "Size of the brush", .002f, .25f, .03f, percent) { v, _ -> pen = pen.copy(size = v); a.shape.brush = v }, Slider(a, "Softness", 0f, 1f, .5f, percent) { v, _ -> pen = pen.copy(soft = v) }, Slider(a, "Strength of the brush", .05f, 1f, 1f, percent) { v, _ -> pen = pen.copy(strength = v) })

    private fun paint(t: Tile) {
        choices(*Brush.entries.map { b -> Triple(b.label, pen.how == b) { pen = pen.copy(how = b); a.show() } }.toTypedArray(), across = 3)
        if (pen.how == Brush.CLONE) choices(Triple(if (from == null) "Tap where to copy from" else "Copy from another place", from == null) { clone() }, across = 1)
        choices(Triple(if (painting) "Drawing. Tap here to stop" else "Draw in the picture", painting) { if (!painting && pen.how == Brush.CLONE && from == null) clone() else { painting = !painting; if (painting) { a.play(false); a.shape.brush = pen.size }; a.show() } }, across = 1)
        if (pen.how == Brush.COLOR) column().apply { setPadding(a.dp(13), a.dp(3), a.dp(13), a.dp(3)); body.addView(this); addView(a.button("Color  #%06X".format(pen.color)) { colorDialog(a, "Color of the brush", pen.color) { v, done -> pen = pen.copy(color = v); if (done) a.show() } }.apply { textSize = 13f; background = a.shape(pen.color or 0xFF000000.toInt()); setTextColor(if ((pen.color shr 8 and 255) + (pen.color shr 16 and 255) / 2 > 190) Ui.BG else Ui.TEXT) }, MATCH_PARENT, a.dp(40)) }
        for (p in pens) { (p.parent as? LinearLayout)?.removeView(p); body.addView(p, MATCH_PARENT, WRAP_CONTENT) }
        head("New strokes are there"); choices(*listOf("In all frames", "Only in this one", "From here on").mapIndexed { i, n -> Triple(n, pen.span == i) { pen = pen.copy(span = i); a.show() } }.toTypedArray(), across = 3)
        if (t.strokes.isNotEmpty()) choices(Triple("Take back the last of ${t.strokes.size}", false) { edit { it.copy(strokes = it.strokes.dropLast(1)) } }, Triple("Clear all", false) { edit { it.copy(strokes = emptyList()) } })
    }
    private fun clone() = a.point("Tap where to copy from") { x, y -> from = x to y; away = null; painting = true; a.shape.brush = pen.size; a.show() }

    /** A finger drew this on the picture, in shares of it. */
    fun drawn(way: List<Pair<Float, Float>>) {
        val t = tile?.takeIf { it.kind == Kind.PAINT } ?: return; val s = s ?: return; if (way.isEmpty()) return
        val back = move().inverse(); val w = aspect
        fun own(p: Pair<Float, Float>): Pair<Float, Float> { val x = p.first * w; val y = p.second.toDouble(); return (back.x(x, y) / w).toFloat() to back.y(x, y).toFloat() }
        val l = way.map(::own).let { l -> if (l.size <= Stroke.MOST) l else List(Stroke.MOST) { l[it * (l.size - 1) / (Stroke.MOST - 1)] } }
        val src = if (pen.how == Brush.CLONE) from?.let(::own) ?: return clone() else null; val go = if (src == null) 0f to 0f else away ?: (src.first - l[0].first to src.second - l[0].second).also { away = it }
        val here = file; val next = s.mediaTime(us + a.line.rate.us(1)); val k = move().scaleAt(way[0].first * w, way[0].second.toDouble()).toFloat().takeIf { it > 0 && it.isFinite() } ?: 1f
        edit { it.copy(strokes = it.strokes + Stroke(pen.how, l.flatMap { p -> listOf(p.first, p.second) }, pen.size / k, pen.soft, pen.strength, pen.color, go.first, go.second,
            if (pen.span == 0) Long.MIN_VALUE else here, if (pen.span == 1) maxOf(next, here + 1 + Tile.NEAR) else Long.MAX_VALUE)) }
    }

    // ---- Moving pictures by finger ----

    val placing get() = a.composing && comp?.on == true && tile?.let { it.on && (it.kind == Kind.MERGE && it.input(1) != null || it.kind == Kind.MOVE || it.kind == Kind.TEXT) } == true
    private var held: Tile? = null
    /** Fingers size, move and turn it, counted from where they came down. The way is in shares of the picture. */
    fun placed(k: Float, x: Float, y: Float, turn: Float, done: Boolean) {
        val t = tile ?: return; if (t.kind == Kind.TEXT) return text.placed(k, x, y, turn, done)
        val o = held ?: t.also { held = it }; val t0 = file; val p = o.at("place", t0)
        fun rest(v: Float) = if (abs(v - .5f) < .012f) .5f else v
        edit(done) { n -> var r = n
            if (x != 0f || y != 0f) r = r.set("place", listOf(rest(p[0] + x), rest(p[1] + y)).map { it.coerceIn(Kind.FREE) }, t0)
            if (k != 1f) r = r.set("size", listOf((o.number("size", t0) * k).coerceIn(.02f, 5f)), t0)
            if (abs(turn) > 4) r = r.set("angle", listOf((o.number("angle", t0) + turn).let { v -> val q = Math.round(v / 90) * 90f; if (abs(v - q) < 3) q else v }.let { ((it + 180) % 360 + 360) % 360 - 180 }), t0)
            r }
        if (done) held = null
    }
    fun tapped(x: Float, y: Float): Boolean = tile?.kind == Kind.TEXT && placing && text.tapped(x, y)
    /** The corners of what fingers move, in shares of the picture. */
    fun outline(): List<Pair<Float, Float>>? { if (!placing) return null; val t = tile!!; val w = aspect
        val l = if (t.kind == Kind.TEXT) text.outline()?.toList()?.chunked(2) { it[0] to it[1] } ?: return null else Composer.place(t, file, w).let { m -> listOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f).map { (x, y) -> (m.x(x * w, y.toDouble()) / w).toFloat() to m.y(x * w, y.toDouble()).toFloat() } }
        val g = move(); return l.map { (x, y) -> (g.x(x * w, y.toDouble()) / w).toFloat() to g.y(x * w, y.toDouble()).toFloat() } }

    private companion object { val PINS = listOf("p1", "p2", "p3", "p4") }
}
