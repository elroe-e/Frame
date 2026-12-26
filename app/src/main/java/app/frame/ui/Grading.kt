package app.frame.ui

import android.app.AlertDialog
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import app.frame.Blend
import app.frame.Group
import app.frame.Still
import app.frame.color.*
import app.frame.newId

/** Which of the grades that meet in a picture the controls work on. They run in the order group before, clip, group after, timeline. */
enum class Scope(val label: String, val path: String) { CLIP("This clip", ""), PRE("Group, before clip", "pre/"),
    /** Nodes that only one kind of video gets, such as HDR10. */
    TRIM("This clip, only in", "trim/"), POST("Group, after clip", "post/"), ALL("Whole timeline", "all/") }

/** The nodes on the Color page: which one the controls work on, its keyframes, and the pages for the graph and for kept grades. */
internal class Grading(private val a: MainActivity) {
    var scope = Scope.CLIP
        private set
    private var at = ""
    private val seg get() = a.seg
    private val group get() = a.line.groups.firstOrNull { it.id == seg?.group }
    private val stored get() = when (scope) { Scope.CLIP -> seg?.nodes; Scope.PRE -> group?.pre; Scope.TRIM -> seg?.trims?.get(a.line.color.master); Scope.POST -> group?.post; Scope.ALL -> a.line.nodes } ?: emptyList()
    val nodes get() = stored.ifEmpty { listOf(Node("1")) }
    val node: Node get() = nodes.let { l -> l.node(at) ?: l.last { !it.mixer } }
    /** The node's name in the whole recipe of the picture. */
    val path get() = scope.path + node.id
    /** What the times of this grade's keys count from: the clip's file, or the start of the timeline. */
    private val timeUs: Long get() = a.line.rate.floor(a.posUs.coerceIn(0, maxOf(0, a.line.endUs - 1))).let { t -> if (scope == Scope.ALL) t else seg?.mediaTime(t) ?: 0 }
    private val canKey get() = seg != null && (scope == Scope.CLIP || scope == Scope.ALL) && works
    /** Whether it has settings that can change over time, and masks. */
    private val works get() = node.tool == Tool.GRADE || node.tool == Tool.EFFECT
    val grade get() = if (seg == null) Grade() else node.gradeAt(timeUs)
    /** Times of the timeline at which the node has keys. */
    val marks: List<Long> get() { val s = seg ?: return emptyList(); return if (!canKey) emptyList() else if (scope == Scope.ALL) node.times else node.times.map(s::timeOf).filter { it >= s.startUs && it < s.endUs } }

    /** A control moved. Once a node has keyframes, every change makes or moves one at the playhead. */
    fun change(g: Grade, done: Boolean) { if (node.tool == Tool.GRADE || node.tool == Tool.EFFECT && g.copy(layers = emptyList()) == node.gradeAt(timeUs).copy(layers = emptyList())) put(nodes.change(node.id) { it.changed(g, timeUs, canKey && it.keys.isNotEmpty()) }, done) else a.toast("Choose a grade node first. This one is a ${node.tool.label.lowercase()} node${if (node.tool == Tool.EFFECT) ", and its settings are on the Nodes tab" else ""}.") }

    /** Changes one of the node's masks at all of its keyframes. */
    fun mask(i: Int, done: Boolean = true, f: (Layer) -> Layer) { if (works) put(nodes.change(node.id) { it.mask(i, f) }, done) }

    /** Has one of the node's masks follow another subject. */
    fun follow(i: Int, subject: Int) { if (works) put(nodes.change(node.id) { it.follow(i, subject) }, true) }

    /** Puts a mask that goes along with something right in this frame. */
    fun pin(i: Int, l: Layer, from: Long, done: Boolean) = put(nodes.change(node.id) { it.pinned(i, l, timeUs, from) }, done)

    /** Makes a mask the same at all times. */
    fun free(i: Int, l: Layer) = put(nodes.change(node.id) { n -> n.copy(grade = n.grade.copy(layers = n.gradeAt(timeUs).layers.mapIndexed { k, o -> if (k == i) l else o }), keys = n.keys - "mask$i") })

    /** Nothing in this node has keys but the places of its masks. */
    val placesOnly get() = node.keys.keys.all { it.startsWith("mask") }

    private fun display(l: List<Node>) = l.any { it.tool == Tool.SPACE && it.to.shown }

    fun put(l: List<Node>, done: Boolean = true) {
        val s = seg ?: return
        // A node that makes the finished picture takes the place of the automatic output, so that switching it off shows the log picture.
        val had = display(stored); val has = display(l)
        fun out(now: Output) = if (has && !had) now.copy(on = false) else if (had && !has) (if (now.look == Look.LOG) Output() else now.copy(on = true)) else now
        when (scope) {
            Scope.CLIP -> a.apply(a.line.change(s.id) { it.copy(nodes = l, out = if (had == has) it.out else own(out(this.out))) }, done, s.id)
            Scope.TRIM -> a.apply(a.line.change(s.id) { it.copy(trims = it.trims + (a.line.color.master to l)) }, done)
            Scope.ALL -> a.apply(a.line.copy(nodes = l, color = a.line.color.let { it.copy(output = out(it.output)) }), done)
            else -> a.apply(a.line.copy(groups = a.line.groups.map { if (it.id != s.group) it else if (scope == Scope.PRE) it.copy(pre = l) else it.copy(post = l) }), done)
        }
    }
    /** A clip whose output is the timeline's has none of its own. */
    private fun own(o: Output) = o.takeIf { it != a.line.color.output }

    /** The output is the last step after all nodes. Switched off together with them, it leaves the log picture. */
    private fun switchOutput() {
        val s = seg ?: return
        if (a.recipe()?.finished == true) return a.toast(if (a.recipe()?.done == true) "This works on a picture that is finished already, so there is nothing to convert." else "A Color space node already makes the finished picture. Switch that node off to see the log picture.")
        val usual = a.line.color.output
        val next = if (out.converts) out.copy(on = false) else if (out.look != Look.LOG) out.copy(on = true) else if (s.out != null && usual.converts) usual else Output()
        set(next)
    }
    /** The nodes of the whole timeline go with the timeline's output, unless the clip has one of its own. */
    private fun set(o: Output) { val s = seg ?: return
        if (scope == Scope.ALL && s.out == null) a.apply(a.line.copy(color = a.line.color.copy(output = o)), true) else a.apply(a.line.change(s.id) { it.copy(out = own(o)) }, true, s.id) }

    private fun chooseOutput() {
        val all = listOf(Output(), Output(Look.REC709), Output(Look.FILMIC)) + a.project.luts().map { Output(Look.LUT, it) }
        AlertDialog.Builder(a).setTitle("Color space transform to").setSingleChoiceItems(all.map { it.title() }.toTypedArray(), all.indexOfFirst { it.look == out.look && it.lut == out.lut }) { d, i ->
            set(if (all[i].look == Look.LUT) out.copy(look = Look.LUT, lut = all[i].lut, on = true) else all[i]); d.dismiss() }.setNegativeButton("Cancel", null).show()
    }

    /** Everything that can be put into the graph. */
    private fun chooseNew() {
        val all = listOfNotNull("Node after this one" to { add("after") }, ("Color space" to { add("space") }).takeIf { scope == Scope.CLIP || scope == Scope.ALL }, "Effect…" to { chooseEffect(a) { t -> effect(t) } }, "White balance" to { balance() },
            "Node before this one" to { add("before") }, "Parallel node" to { add("beside") }, "Layer node" to { add("layer") }, "Outside node, where this one's masks do not work" to { add("outside") })
        AlertDialog.Builder(a).setTitle("Add to node ${nodes.number(node.id)}").setItems(all.map { it.first }.toTypedArray()) { _, i -> all[i].second() }.setNegativeButton("Cancel", null).show()
    }
    /** Picking a color needs the node to be in the picture's recipe. */
    fun settle() { if (stored.isEmpty()) put(nodes) }

    private fun edit(f: (Node) -> Node) = put(nodes.change(node.id, f))
    private fun choose(id: String) { at = id; a.show() }
    private fun toggle(id: String) = put(nodes.change(id) { it.copy(on = !it.on) })

    private fun add(how: String) {
        val l = nodes; val n = Node(l.free()); val now = node.id
        val next = when (how) {
            "after" -> l.after(now, n)
            "before" -> l.before(now, n)
            "beside" -> l.beside(now, n, Tool.PARALLEL)
            "layer" -> l.beside(now, n, Tool.LAYER)
            "outside" -> { if (node.grade.layers.isEmpty()) return a.toast("An outside node works where this node's masks do not. Add a mask to this node first."); l.after(now, n.copy(outside = now)) }
            // Branches that come together have to be in one space, so there it goes behind them all.
            else -> l.after(if (l.dropWhile { it.id != now }.drop(1).any { it.mixer }) l.last().id else now, n.copy(tool = Tool.SPACE)).let { x -> // it reads what reaches it
                x.change(n.id) { it.copy(from = recipe(x).spaces[n.id] ?: Log.SLOG3_CINE) } }
        }
        at = n.id
        put(next)
    }
    fun effect(t: EffectType) { val l = nodes; val n = Node(l.free(), tool = Tool.EFFECT, use = Use(t.id)); val now = node.id; at = n.id; put(l.after(now, n))
        if (t.remember != null) a.toast("${t.label} compares frames, so press play to see it. The export always has it.") }
    /** A node of its own ahead of all others, and straight on to picking what should be white. */
    private fun balance() { val l = nodes; val n = Node(l.free(), label = "White balance"); at = n.id; put(l.after(Node.START, n)); a.pickWhite(true) }
    private fun recipe(l: List<Node>) = Recipe(l, a.media?.footage ?: Footage(), working = a.line.color.working)

    private fun delete() { val l = nodes; val i = l.filter { !it.mixer }.indexOfFirst { it.id == node.id }; val next = l.without(node.id); at = next.filter { !it.mixer }.let { it[(i - 1).coerceIn(0, it.size - 1)].id }; put(next) }

    // ---- Views ----

    private val dp = a::dp
    private fun small(s: String, name: String, f: (View) -> Unit) = a.button(s) { f(it) }.apply { contentDescription = name; setPadding(0, 0, 0, 0); minWidth = 0; minHeight = 0; gravity = Gravity.CENTER; textSize = 14f; maxLines = 1 }
    private val earlier = small("‹", "Previous node") { step(-1) }
    private val later = small("›", "Next node") { step(1) }
    private val name = a.words("", 13f).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setOnClickListener { a.openTab(0) } }
    private val power = small("On", "Node on") { toggle(node.id) }
    private val back = small("‹", "Previous keyframe") { key(-1) }
    private val dot = small("◇", "Add a keyframe") { if (canKey) edit { n -> if (timeUs in n.times) n.unkeyed(timeUs) else n.keyed(timeUs) } }
    private val forth = small("›", "Next keyframe") { key(1) }
    private val ease = small("Ease", "How the keyframe leads to the next") { chooseEase() }
    /** Under the tabs: which node the controls work on, and its keyframes. */
    val bar = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(2), dp(10), dp(2))
        fun add(v: View, w: Int, share: Float = 0f) = addView(v, LinearLayout.LayoutParams(if (share > 0) 0 else dp(w), dp(36), share).apply { marginEnd = dp(4) })
        add(earlier, 36); add(name, 0, 1f); add(later, 36); add(power, 44); add(back, 32); add(dot, 40); add(forth, 32); add(ease, 46)
    }

    private fun step(by: Int) { val l = nodes.filter { !it.mixer }; choose(l[(l.indexOfFirst { it.id == node.id } + by).coerceIn(0, l.size - 1)].id) }
    private fun key(by: Int) { val t = a.line.rate.floor(a.posUs); (if (by < 0) marks.lastOrNull { it < t } else marks.firstOrNull { it > t })?.let(a::seekTo) }

    private fun chooseEase() {
        val t = timeUs
        val now = node.keys.values.firstNotNullOfOrNull { x -> x.keys.firstOrNull { it.us == t } }?.ease ?: return
        easeDialog(a, now) { e -> edit { it.eased(t, e) } }
    }

    private val graph = GraphView(a, ::choose, ::toggle, ::switchOutput) { id -> choose(id); nodeMenu() }
    private val strength = Slider(a, "Strength", 0f, 1f, 1f, { "%.0f%%".format(it * 100) }) { v, end -> put(nodes.change(node.id) { it.copy(strength = v) }, end) }
    private val knobs = EffectRows(a, { k -> a.point { x, y -> knob(k.name, listOf(x, y), true) } }, null, ::knob)
    private fun knob(name: String, v: List<Float>, done: Boolean) = put(nodes.change(node.id) { it.used(name, v, timeUs, canKey && it.keys.isNotEmpty()) }, done)
    private val head = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val rows = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    val nodesPage = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(10), dp(16))
        addView(head, MATCH_PARENT, WRAP_CONTENT)
        addView(LinearLayout(a).apply {
            addView(HorizontalScrollView(a).apply { isFillViewport = true; isHorizontalScrollBarEnabled = false; addView(graph) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(a.button("+ Node") { if (seg != null) chooseNew() }.apply { setPadding(0, 0, 0, 0); textSize = 13f }, LinearLayout.LayoutParams(dp(72), dp(44)).apply { marginStart = dp(6); topMargin = dp(6) })
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(rows, MATCH_PARENT, WRAP_CONTENT)
    }
    val galleryPage = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(10), dp(16)) }

    private var barShown: Any? = null
    private var nodesShown: Any? = null
    private var galleryShown: Any? = null

    /** Trims are only offered to those who make more than one kind of video. */
    private fun scopes() = Scope.entries.filter { it == Scope.CLIP || it == Scope.ALL || (if (it == Scope.TRIM) a.trims || a.line.color.master.hdr || a.line.items.any { s -> s.trims.isNotEmpty() } else group != null) }
    private fun Scope.name() = if (this == Scope.TRIM) "$label ${a.line.color.master.short}" else label

    fun fill() {
        if (scope !in scopes()) scope = Scope.CLIP
        fillBar()
        val n = node
        if (strength.value != n.strength) strength.value = n.strength
        // While the picture plays this runs for every frame, so pages out of sight are left alone.
        fun open(v: View) = (v.parent as? View)?.visibility == View.VISIBLE
        graph.nodes = nodes; graph.chosen = n.id
        if (open(nodesPage)) { fillNodes(n); if (n.tool == Tool.EFFECT) knobs.fill(Effects[n.use!!.type], n.useAt(timeUs).v) }
        if (open(galleryPage)) fillGallery()
    }

    fun fillBar() {
        val n = node; val l = nodes.filter { !it.mixer }; val here = canKey && timeUs in n.times
        val key = listOf(n, l.size, l.indexOfFirst { it.id == n.id }, here, canKey, scope, seg == null)
        if (key == barShown) return
        barShown = key
        val i = l.indexOfFirst { it.id == n.id }
        name.text = (if (scope == Scope.CLIP) "" else if (scope == Scope.ALL) "Timeline · " else if (scope == Scope.TRIM) "${a.line.color.master.short} · " else "Group · ") + "Node ${i + 1}" + n.title().let { if (it.isEmpty()) "" else " · $it" }
        a.mark(power, n.on); power.text = if (n.on) "On" else "Off"; power.contentDescription = "Node ${if (n.on) "on" else "off"}"
        dot.text = if (here) "◆" else "◇"; dot.contentDescription = if (here) "Remove this keyframe" else "Add a keyframe"
        dot.setTextColor(if (here || n.keys.isNotEmpty()) Ui.ACCENT else Ui.TEXT)
        fun able(v: View, on: Boolean) { v.isEnabled = on; v.alpha = if (on) 1f else .3f }
        able(earlier, i > 0); able(later, i < l.size - 1); able(dot, canKey); able(power, seg != null)
        for (v in listOf(earlier, later)) v.visibility = if (l.size > 1) View.VISIBLE else View.GONE
        // On is how it should be, so only being off is worth a button.
        power.visibility = if (n.on) View.GONE else View.VISIBLE
        for (v in listOf(back, forth)) v.visibility = if (canKey && n.keys.isNotEmpty()) View.VISIBLE else View.GONE
        ease.visibility = if (here) View.VISIBLE else View.GONE
    }

    /** In a few words, what a node does. */
    private fun about(n: Node): String = when (n.tool) {
        Tool.SPACE -> "${n.from.label} to ${n.to.label}"
        Tool.PARALLEL -> "Adds up what its ${n.inputs.size} branches do"
        Tool.LAYER -> "Lays ${n.inputs.size} branches over each other" + if (n.blend == Blend.NORMAL) "" else ", ${n.blend.label.lowercase()}"
        Tool.EFFECT -> Effects[n.use!!.type]?.says ?: "This effect is not on this phone, so the picture stays as it is"
        Tool.GRADE -> {
            val g = n.gradeAt(timeUs); val was = Grade()
            fun changed(vararg p: String) = p.any { Param[it]!!.let { p -> p.get(g) != p.get(was) } } || p.any { it in n.keys }
            listOfNotNull("wheels".takeIf { changed("lift", "gamma", "gain", "offset") }, "exposure".takeIf { changed("exposure") }, "white balance".takeIf { changed("temp", "tint") }, "contrast".takeIf { changed("contrast", "pivot") },
                "saturation".takeIf { changed("saturation") }, "shadows and highlights".takeIf { changed("shadows", "highlights") }, "curves".takeIf { changed("curve0", "curve1", "curve2", "curve3") }, "hue curves".takeIf { changed("hue0", "hue1", "hue2") },
                g.layers.count { it.spot == 0 }.let { if (it == 0) null else if (it == 1) "1 mask" else "$it masks" }, "log wheels".takeIf { changed("log0", "log1", "log2") }, "HDR wheels".takeIf { changed(*Array(7) { "zone$it" }) }, "mixer".takeIf { changed("mixer") }, "color boost".takeIf { changed("boost") },
                "saturation curves".takeIf { changed("sat0", "sat1") }, "warper".takeIf { changed("warpHue", "warpLight", "strokes") }, "blur".takeIf { changed("blur") }, "sharpening".takeIf { changed("sharpen") }, "mist".takeIf { changed("mist") }, "detail".takeIf { changed("detail") },
                "outside node ${nodes.number(n.outside ?: "")}".takeIf { n.outside != null }, n.areas.takeIf { it.isNotEmpty() }?.joinToString(", ", "area of ") { b -> (if (b.how == Join.CUT) "less " else if (b.how == Join.BOTH) "also in " else "") + "node ${nodes.number(b.id)}" }, "keyframes".takeIf { n.keys.isNotEmpty() })
                .joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { "Nothing yet" }
        }
    }

    private fun fillNodes(n: Node) {
        val r = a.recipe(); val finished = r?.finished == true; val end = r?.end ?: Log.SLOG3_CINE; val converts = !finished && out.converts
        graph.output = converts
        val key = listOf(nodes.map { it.copy(strength = 1f, use = it.use?.copy(v = emptyMap()), keys = if (it.tool == Tool.EFFECT) it.keys.mapValues { app.frame.color.Anim(emptyList()) } else it.keys) to about(it) }, n.id, scope, group, seg?.id, seg?.out == null, out.copy(lutMix = 1f), finished, end, a.transformOn, a.line.color, scopes())
        if (key == nodesShown) return
        nodesShown = key
        head.removeAllViews(); rows.removeAllViews()
        if (seg == null) return
        head.addView(a.words("Nodes of: ${scope.name()}  ▾", 13f, if (scope == Scope.CLIP) Ui.DIM else Ui.ACCENT).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, 0, 0); contentDescription = "Whose nodes these are"
            setOnClickListener { a.tray.show("Nodes of", Tray.Group("", scopes().map { s -> Tray.Item(s.name(), scope == s) { scope = s; at = ""; a.show() } })) } }, MATCH_PARENT, dp(36))
        rows.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(5), dp(6), dp(5)); background = a.shape(Ui.RAISED); contentDescription = "Color space transform"
            setOnClickListener { chooseOutput() }
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(a.words("Color space transform  ▾", 13f, if (converts) Ui.TEXT else Ui.DIM))
                addView(a.words(if (finished) (if (r?.done == true) "Not needed, because this works on a finished picture" else "Not used, because a Color space node already makes the finished picture") else if (!converts) "Off. The picture is as the nodes leave it, in ${end.label}"
                    else if (!a.transformOn) "Hidden, because the color transform is switched off under View" else if (a.line.color.master.hdr) (if (r?.rise == 1) "${end.label} to ${a.line.color.made()}" else "${out.title()}, laid into ${a.line.color.made()} as normal video, with white at 203 nits") else "${end.label} to ${out.title()}", 12f, Ui.DIM))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(small(if (converts) "On" else "Off", "Color space transform ${if (converts) "on" else "off"}") { switchOutput() }.also { a.mark(it, converts); it.alpha = if (finished) .35f else 1f }, dp(52), dp(36))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        if (n.tool == Tool.SPACE) {
            fun pick(title: String, now: Log, f: Node.(Log) -> Node) = a.button("$title ${now.label}  ▾") {
                AlertDialog.Builder(a).setTitle(title).setSingleChoiceItems(Log.spaces.map { it.label }.toTypedArray(), Log.spaces.indexOf(now)) { d, i -> edit { it.f(Log.spaces[i]) }; d.dismiss() }.setNegativeButton("Cancel", null).show()
            }.also { rows.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) }
            pick("From", n.from) { copy(from = it) }; pick("To", n.to) { copy(to = it) }
            rows.addView(a.words(if (n.to.shown) "Makes the finished picture, with highlights rolled off, so the color space transform at the end is not used while this node is on." else "Nodes after this one work in ${n.to.label}. The color space transform at the end, if it is on, still makes the finished picture.", 12f, Ui.DIM).apply { setPadding(dp(3), dp(4), dp(3), dp(4)) })
        }
        val all: List<Triple<String, Boolean, () -> Unit>> = listOfNotNull(Triple(if (n.on) "Turn off" else "Turn on", false) { toggle(n.id) }, Triple("Name…", false) { rename(n) },
            Triple("Only in its masks", n.limit) { if (n.grade.layers.isEmpty()) a.toast("Add a mask on the Masks tab first.") else edit { it.copy(limit = !it.limit) } }.takeIf { n.tool == Tool.GRADE },
            Triple("Areas of nodes…", n.areas.isNotEmpty()) { chooseAreas(n) }.takeIf { works },
            Triple("Copy", false) { copiedNode = n; a.toast("Node copied") },
            Triple("Paste", false) { val c = copiedNode; if (c == null) a.toast("Copy a node first.") else edit { it.copy(grade = c.grade, tool = c.tool, label = c.label, limit = c.limit, strength = c.strength, from = c.from, to = c.to, keys = c.keys, use = c.use) } },
            Triple("Remove keyframes", false) { val g = grade; val t = timeUs; edit { it.copy(grade = g, keys = emptyMap(), use = it.use?.let { u -> u.copy(v = n.useAt(t).v) }) } }.takeIf { n.keys.isNotEmpty() },
            Triple("Reset", false) { edit { it.copy(grade = if (n.tool == Tool.EFFECT) it.grade else Grade(), keys = if (n.tool == Tool.EFFECT) it.keys.filterKeys { k -> !k.startsWith(Node.FX) } else emptyMap(), strength = 1f, use = it.use?.copy(v = emptyMap())) } }.takeIf { works }, Triple("Delete", false) { delete() })
        fun of(vararg w: String) = all.filter { it.first in w }
        a.options(of("Turn off", "Turn on", "Reset", "Delete") + Triple("More…", false) { val switched = listOf("Only in its masks", "Areas of nodes…")
            a.tray.show("Node ${nodes.number(n.id)}", Tray.Group("", all.filter { it !in of("Turn off", "Turn on", "Reset", "Delete") }.map { (w, on, f) -> Tray.Item(w, if (w in switched) on else null) { f() } })) }, rows, 4)
        if (works) { (strength.parent as? ViewGroup)?.removeView(strength); rows.addView(strength, MATCH_PARENT, WRAP_CONTENT) }
        if (n.tool == Tool.EFFECT) { (knobs.view.parent as? ViewGroup)?.removeView(knobs.view); rows.addView(knobs.view, MATCH_PARENT, WRAP_CONTENT); rows.addView(a.words("Masks on the Masks tab limit where it works.", 12f, Ui.DIM).apply { setPadding(dp(6), 0, dp(6), dp(4)) }) }
        nodes.filter { it.tool == Tool.LAYER }.forEach { m -> a.options(listOf(Triple("Layers blend: ${m.blend.label}", false) {
            AlertDialog.Builder(a).setTitle("Lay the branches over each other").setSingleChoiceItems(Blend.entries.map { it.label }.toTypedArray(), m.blend.ordinal) { d, i -> put(nodes.change(m.id) { it.copy(blend = Blend.entries[i]) }); d.dismiss() }.setNegativeButton("Cancel", null).show() }), rows, 1) }
        if (a.fold("All nodes", "${nodes.size}", rows) { nodesShown = null }) for (x in nodes) rows.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(6), dp(6), dp(6))
            if (x.id == n.id) background = a.shape(Ui.RAISED)
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(a.words((if (x.mixer) "" else "${nodes.number(x.id)}  ") + x.title(), 13f, if (x.on) Ui.TEXT else Ui.DIM)); addView(a.words(about(x), 12f, Ui.DIM))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (!x.mixer) { setOnClickListener { choose(x.id) }; addView(small(if (x.on) "On" else "Off", "Node ${nodes.number(x.id)} ${if (x.on) "on" else "off"}") { toggle(x.id) }.also { a.mark(it, x.on) }, dp(52), dp(36)) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(3) })
    }

    private var copiedNode: Node? = null

    /** The key mixer: lets a node work where the masks of other nodes are, joined in any way. */
    private fun chooseAreas(n: Node) {
        val l = nodes
        // A node that itself needs this one cannot lend it an area.
        val later = hashSetOf(n.id); for (x in l) if (x.inputs.any { it in later } || x.needs.any { it in later }) later += x.id
        val can = l.filter { !it.mixer && it.id !in later && (it.grade.layers.isNotEmpty() || it.masked) }
        if (can.isEmpty()) return a.toast("Add a mask to another node first. This node can then work where that mask is.")
        val what = n.areas.map { b -> "Remove: ${b.how.label} node ${l.number(b.id)}" to { edit { it.copy(areas = it.areas - b) } } } +
            (if (n.areas.size >= 4) emptyList() else can.flatMap { c -> Join.entries.filter { n.areas.isNotEmpty() || it != Join.BOTH }.map { j ->
                (if (j == Join.ADD) "Add the area of node ${l.number(c.id)}" else if (j == Join.CUT) "Take the area of node ${l.number(c.id)} away" else "Only where node ${l.number(c.id)} is too") to { edit { it.copy(areas = it.areas + Borrow(c.id, j)) } } } })
        AlertDialog.Builder(a).setTitle("Where node ${l.number(n.id)} works").setItems(what.map { it.first }.toTypedArray()) { _, i -> what[i].second() }.setNegativeButton("Cancel", null).show()
    }
    private fun rename(n: Node) = ask("Name of node ${nodes.number(n.id)}", n.label) { s -> put(nodes.change(n.id) { it.copy(label = s) }) }

    private fun ask(title: String, now: String, f: (String) -> Unit) {
        val t = EditText(a).apply { setText(now); setSingleLine(); setSelection(now.length) }
        AlertDialog.Builder(a).setTitle(title).setView(LinearLayout(a).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(t, MATCH_PARENT, WRAP_CONTENT) }).setPositiveButton("OK") { _, _ -> f(t.text.toString().trim().take(40)) }.setNegativeButton("Cancel", null).show()
    }

    private fun nodeMenu() { val n = node
        a.tray.show("Node ${nodes.number(n.id)}", Tray.Group("", listOf(Tray.Item(if (n.on) "Turn off" else "Turn on") { toggle(n.id) }, Tray.Item("Name…") { rename(n) }, Tray.Item("Delete") { delete() }))) }

    // ---- Kept grades ----

    /** A whole grade that was copied, with its output. */
    var copied: Pair<List<Node>, Output>? = null
        private set
    private val out get() = seg?.out ?: a.line.color.output
    private fun give(l: List<Node>, o: Output) { val s = seg ?: return; scope = Scope.CLIP; at = ""; a.apply(a.line.change(s.id) { it.copy(nodes = l, out = o.takeIf { x -> x != a.line.color.output }) }, true, s.id) }
    fun copy() { seg?.let { copied = it.nodes to out; a.toast("Grade copied") } }
    fun paste() { copied?.let { (l, o) -> give(l, o) } }
    /** A finished picture cannot be graded as log, so a grade that ends in one takes the output with it. */
    fun append() { copied?.let { (l, o) -> give(seg!!.nodes.append(l), if (display(l) || display(seg!!.nodes)) o.copy(on = false) else o) } }
    fun reset() = give(listOf(Node("1")), a.line.color.output)

    private val pictures = HashMap<String, Bitmap>()
    private fun picture(id: String) = pictures[id] ?: BitmapFactory.decodeFile(a.project.stillFile(id).path)?.also { pictures[id] = it }

    private fun fillGallery() {
        val s = seg; val doc = a.project.document
        val shared = s?.let { doc[it.media]?.grades } ?: emptyList()
        val c = a.preview.compare
        val key = listOf(s?.id, s?.versions?.map { it.id to it.name }, s?.version, s?.shared, shared.map { it.id to it.name }, s?.group, a.line.groups.map { it.id to it.name }, doc.stills, c?.how, c == null, copied == null)
        if (key == galleryShown) return
        galleryShown = key
        galleryPage.removeAllViews()
        if (s == null) return
        fun note(t: String) = galleryPage.addView(a.words(t, 12f, Ui.DIM).apply { setPadding(dp(3), dp(4), dp(3), dp(2)) })
        a.section("Versions of this piece's grade", galleryPage)
        val own = s.versions.ifEmpty { listOf(null) }
        a.options(own.map { v -> Triple(v?.name ?: "Version 1", v == null || !s.shared && s.version == v.id) { if (v != null) a.document { it.useVersion(s.id, v.id, false) } } } +
            Triple("+ Version", false) { a.document { it.newVersion(s.id, "Version ${s.versions.size.coerceAtLeast(1) + 1}", false, newId()) } }, galleryPage, 3)
        a.section("Versions shared by every piece of this clip", galleryPage)
        a.options(shared.map { v -> Triple(v.name, s.shared && s.version == v.id) { a.document { it.useVersion(s.id, v.id, true) } } } + Triple("+ Shared version", false) { a.document { it.newVersion(s.id, "Shared ${shared.size + 1}", true, newId()) } }, galleryPage, 3)
        val spare = s.versions.filter { s.shared || it.id != s.version }.map { it to false } + shared.filter { !s.shared || it.id != s.version }.map { it to true }
        if (spare.isNotEmpty()) a.options(listOf(Triple("Delete a version…", false) {
            AlertDialog.Builder(a).setTitle("Delete a version").setItems(spare.map { it.first.name }.toTypedArray()) { _, i -> a.document { it.dropVersion(s.id, spare[i].first.id, spare[i].second) } }.setNegativeButton("Cancel", null).show() }), galleryPage, 1)
        a.section("Whole grade", galleryPage)
        a.options(listOf(Triple("Copy", false) { copy() }, Triple("Paste", false) { if (copied == null) a.toast("Copy a grade first.") else paste() }, Triple("Add after", false) { if (copied == null) a.toast("Copy a grade first.") else append() }), galleryPage, 3)
        a.section("Group", galleryPage)
        a.options(listOf(Triple("No group", s.group == null) { a.apply(a.line.change(s.id) { it.copy(group = null) }, true) }) +
            a.line.groups.map { g -> Triple(g.name, s.group == g.id) { a.apply(a.line.change(s.id) { it.copy(group = g.id) }, true) } } +
            Triple("+ Group", false) { val g = Group(newId(), "Group ${a.line.groups.size + 1}"); a.apply(a.line.copy(groups = a.line.groups + g).change(s.id) { it.copy(group = g.id) }, true) }, galleryPage, 3)
        note("Clips in a group share nodes that run before or after their own. Choose which to work on at the top of the Nodes tab.")
        a.section("Stills", galleryPage)
        a.options(listOf(Triple("Keep this picture", false) { grab() }), galleryPage, 1)
        if (c != null) a.options(Wipe.entries.map { w -> Triple(w.label, c.how == w) { a.comparing(c.copy(how = w)) } } + Triple("Stop comparing", false) { a.comparing(null) }, galleryPage)
        if (doc.stills.isEmpty()) note("A still keeps a picture and its grade. Lay it over another clip to match the two, or use its grade there.")
        else if (c == null) note("Tap a still to compare it with the picture.")
        for (part in doc.stills.reversed().chunked(3)) galleryPage.addView(LinearLayout(a).apply {
            for (i in 0..2) addView(part.getOrNull(i)?.let(::still) ?: View(a), LinearLayout.LayoutParams(0, if (i < part.size) WRAP_CONTENT else 1, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        })
        a.section("LUT for other apps", galleryPage)
        a.options(listOf(65, 33).map { n -> Triple("Save .cube, $n points", false) { saveLut(n) } }, galleryPage)
        note("65 points come closest to Frame's picture; some apps and monitors only take 33. The LUT holds all of this picture's nodes and its output, for footage recorded as ${a.media?.log?.label}. Masks with a shape cannot be part of a LUT and are left out, and so are blur, sharpening, mist and detail. Keyframes count as they are at the playhead.")
    }

    private fun still(s: Still) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(ImageView(a).apply { setImageBitmap(picture(s.id)); scaleType = ImageView.ScaleType.CENTER_CROP; background = a.shape(Ui.RAISED); clipToOutline = true }, MATCH_PARENT, dp(66))
        addView(a.words(s.name, 11f, Ui.DIM).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        contentDescription = "Still ${s.name}"
        setOnClickListener { v -> PopupMenu(a, v).apply {
            fun item(t: String, f: () -> Unit) = menu.add(t).setOnMenuItemClickListener { f(); true }
            item("Compare") { val b = picture(s.id); if (b == null) a.toast("The picture of this still is gone.") else a.comparing(Compare(b, a.preview.compare?.how ?: Wipe.SIDE)) }
            item("Use its grade") { give(s.nodes, s.out) }
            item("Add its grade after this one") { give(seg!!.nodes.append(s.nodes), if (display(s.nodes) || display(seg!!.nodes)) s.out.copy(on = false) else s.out) }
            item("Name…") { ask("Name of the still", s.name) { t -> if (t.isNotEmpty()) a.document { d -> d.copy(stills = d.stills.map { if (it.id == s.id) it.copy(name = t) else it }) } } }
            item("Delete") { a.document { d -> d.copy(stills = d.stills.filter { it.id != s.id }) } }
            show()
        } }
    }

    private fun grab() {
        val s = seg ?: return
        // The keys of a grade belong to the clip's time, so the still has the settings of this moment.
        val nodes = s.nodes.map { it.at(s.mediaTime(a.line.rate.floor(a.posUs))) }; val o = out; val title = "${a.media?.name?.substringBeforeLast('.')} ${a.project.document.stills.size + 1}"
        a.preview.grab { b ->
            if (b == null) return@grab a.toast("There is no picture to keep yet.")
            val id = newId()
            Thread {
                val fine = runCatching { a.project.stillFile(id).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) } }.getOrDefault(false)
                a.runOnUiThread { if (fine) { pictures[id] = b; a.document { it.copy(stills = it.stills + Still(id, title, nodes, o)) } } else a.toast("The still could not be saved.") }
            }.start()
        }
    }

    private fun saveLut(n: Int) {
        val r = a.recipe() ?: return
        val name = (a.media?.name?.substringBeforeLast('.') ?: "Frame").replace(Regex("[\\\\/:*?\"<>|]"), "_") + (if (r.master.hdr) " ${r.master.short}" else "") + " $n"
        a.preview.table(r, n) { cube ->
            if (cube == null) return@table a.toast("The LUT could not be made.")
            Thread {
                val done = runCatching {
                    val u = a.contentResolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, "$name.cube"); put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream"); put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Frame")
                    })!!
                    a.contentResolver.openOutputStream(u)!!.use { it.write(cube.write(name).toByteArray()) }
                }
                a.runOnUiThread { a.say(if (done.isSuccess) "Saved to Download/Frame as $name.cube.\n\nUse it on footage recorded as ${r.footage.log.label}, before any other conversion." else "The LUT could not be saved. ${done.exceptionOrNull()?.message ?: ""}") }
            }.start()
        }
    }
}
