package app.frame.ui

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.frame.Rate
import app.frame.color.Master
import app.frame.media.Export
import app.frame.media.Format
import app.frame.media.Jobs
import app.frame.media.Order
import app.frame.media.Task
import app.frame.media.frameTime
import app.frame.newId

/** Where files are made: what they are to be like, and the queue. */
class DeliverPage(private val a: MainActivity) {
    val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(13), a.dp(4), a.dp(13), a.dp(20)) }
    private val queue = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val page = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    init { root.addView(queue); root.addView(page) }

    private var order = Order.PRESETS[0].second
    private var preset = Order.PRESETS[0].first
    /** What the page was made for, and the texts that change while something runs. */
    private var shown: Any? = null; private var listed: Any? = null
    private var running: Pair<Task, TextView>? = null
    private val t get() = a.line
    private val orders get() = a.project.orders

    private fun set(f: (Order) -> Order) { order = f(order); fill() }
    private fun note(s: String, to: LinearLayout = page) = to.addView(a.words(s, 12f, Ui.DIM).apply { setPadding(a.dp(3), a.dp(4), 0, 0) })

    fun fill() {
        fillQueue()
        // Only sound so far, so only sound can come out.
        if (t.width == 0 && order.format.picture && t.endUs > 0) order = order.copy(format = Format.WAV)
        val kind = order.kind(t); val lines = t.video.any { it.caps != null && it.items.isNotEmpty() }
        val key = listOf(order, preset, t.width, t.height, t.rate, t.endUs, t.color, lines, orders.own, orders.tasks.any { it.state == Task.State.WAITING && !queued(it) })
        if (key == shown) return
        shown = key; page.removeAllViews()
        if (t.endUs == 0L) return note("Add clips first. The finished video is made here.")
        a.options((Order.PRESETS + orders.own).map { (n, o) -> Triple(n, n == preset) { preset = n; order = o.copy(fromUs = order.fromUs, toUs = order.toUs); fill() } }, page, 3)
        val f = order.format
        val (from, to) = order.span(t); val (w, h) = if (f.picture) order.size(t) else 0 to 0
        note((if (f.picture) "$w×$h · ${order.rate(t).label} fps · " else "") + "${f.label}${if (f.video) (if (kind.hdr) " in ${kind.short}" else if (f == Format.PRORES || order.deep) " in 10-bit" else " in 8-bit") else ""} · " + length(to - from) + size(w, h, to - from) + ". Made from the original files, also while Frame is in the background.")
        page.addView(LinearLayout(a).apply {
            addView(a.button("Export now", true) { send(true) }, LinearLayout.LayoutParams(0, a.dp(46), 1f).apply { setMargins(a.dp(3), a.dp(8), a.dp(3), 0) })
            addView(a.button("Add to the queue") { send(false) }, LinearLayout.LayoutParams(0, a.dp(46), 1f).apply { setMargins(a.dp(3), a.dp(8), a.dp(3), 0) })
        })
        if (fold("Kind of file", order.format.label)) {
            a.options(Format.entries.filter { t.width > 0 || !it.picture }.map { f -> Triple(f.label, order.format == f) { set { it.copy(format = f, mbps = 0) } } }, page, 3)
            note(f.says + if (f == Format.AV1 && !app.frame.media.chipMakesAv1(1920, 1080, false)) " This phone has none, so its processor does it." else "")
        }
        if (f.picture) pictures(f, kind)
        if (lines && f.video && fold("Subtitles", listOfNotNull("in the picture".takeIf { order.burn }, "as a file".takeIf { order.asFile }).joinToString(", ").ifEmpty { "none" })) {
            a.options(listOf(Triple("In the picture", order.burn) { set { it.copy(burn = !it.burn) } }, Triple("As an .srt file", order.asFile) { set { it.copy(asFile = !it.asFile) } }), page)
        }
        part()
        if (f.picture && fold("Written into the picture", listOfNotNull("time".takeIf { order.time }, "clip name".takeIf { order.clip }, order.note.ifBlank { null }).joinToString(", ").ifEmpty { "nothing" })) {
            a.options(listOf(Triple("Time", order.time) { set { it.copy(time = !it.time) } }, Triple("Clip name", order.clip) { set { it.copy(clip = !it.clip) } }, Triple(order.note.ifBlank { "Text…" }, order.note.isNotBlank()) { a.ask("Text over the picture", order.note, true) { n -> set { it.copy(note = n) } } }), page, 3)
            if (order.time || order.clip || order.note.isNotBlank()) a.options(listOf(Triple("At the bottom", !order.top) { set { it.copy(top = false) } }, Triple("At the top", order.top) { set { it.copy(top = true) } }), page)
        }
        a.options(listOfNotNull(Triple("Keep these settings…", false) { a.ask("Keep as", "My settings") { n -> preset = n; orders.keep(n, order.copy(fromUs = 0, toUs = Long.MAX_VALUE)); fill() } },
            if (orders.own.any { it.first == preset }) Triple("Forget \"$preset\"", false) { orders.forget(preset); preset = ""; fill() } else null), page)
    }
    private fun fold(n: String, now: String) = a.fold(n, now, page) { shown = null; fill() }

    private fun length(us: Long) = (us / 1_000_000).let { if (it >= 3600) "%d:%02d:%02d".format(it / 3600, it / 60 % 60, it % 60) else "%d:%02d".format(it / 60, it % 60) }
    private fun size(w: Int, h: Int, us: Long): String {
        val s = us / 1e6; val fps = order.rate(t).fps
        val bytes = when (order.format) {
            Format.PRORES -> w * h * fps * s * listOf(.09, .2, .29, .44)[order.prores]; Format.WAV -> s * 288_000; Format.AAC -> s * 40_000; Format.FLAC, Format.PNG, Format.TIFF, Format.EXR -> return ""
            else -> (order.bits(w, h, fps) + 320_000) * s / 8 }
        return " · about " + if (bytes >= 1e9) "%.1f GB".format(bytes / 1e9) else "%.0f MB".format(maxOf(1.0, bytes / 1e6))
    }

    private fun pictures(f: Format, kind: Master) {
        if (f != Format.H264) { if (fold("Colors", kind.label)) {
            a.options(Master.entries.map { m -> Triple(m.label, kind == m) { set { it.copy(kind = m) } } }, page, 3)
            note(when (kind) {
                Master.SDR -> if (t.color.master.hdr) "Made from the same grade, with highlights rolled off for normal screens. Nodes under \"only in SDR\" are used." else "Plays everywhere."
                Master.HDR10 -> "Up to ${t.color.peak} nits, for HDR phones, TVs and YouTube. Set the brightness on the Look tab."
                Master.HLG -> "For HDR phones, TVs and YouTube. Older screens show it too, a little flat."
            } + if (kind != t.color.master && kind.hdr) " The timeline is graded for ${t.color.master.label}, so look at it in ${kind.short} first: Look tab, The timeline is graded for." else "")
        } } else if (t.color.master.hdr) note("H.264 is always normal video. Highlights are rolled off for it.")
        val (sw, sh) = order.size(t)
        if (!fold("Size and quality", "$sw×$sh, ${order.rate(t).label} fps")) return
        val full = minOf(t.width, t.height)
        a.options(listOf(0 to "Like the timeline") .plus(listOf(2160, 1440, 1080, 720).filter { it != full }.map { it to "${it}p" }).map { (s, n) -> Triple(n, order.side == s || s == 0 && order.side == full) { set { it.copy(side = s) } } }, page, 3)
        val shapes = listOf<Pair<Pair<Int, Int>?, String>>(null to "Same shape", (9 to 16) to "9:16", (4 to 5) to "4:5", (1 to 1) to "1:1", (16 to 9) to "16:9", (21 to 9) to "21:9")
        a.options(shapes.map { (s, n) -> Triple(n, order.shape == s) { set { it.copy(shape = s) } } }, page, 3)
        if (order.shape != null) a.options(listOf(Triple("Cut to fill it", order.fill) { set { it.copy(fill = true) } }, Triple("All of it, with bars", !order.fill) { set { it.copy(fill = false) } }), page)
        a.options(listOfNotNull(
            Triple("Frame rate: ${order.rate?.label ?: "like the timeline"}", order.rate != null) {
                val l = listOf<Rate?>(null) + Rate.ALL
                AlertDialog.Builder(a).setTitle("Frames a second").setItems(l.map { it?.label ?: "Like the timeline (${t.rate.label})" }.toTypedArray()) { _, i -> set { it.copy(rate = l[i]) } }.setNegativeButton("Cancel", null).show()
            },
            if (f == Format.H265 && !kind.hdr || f == Format.AV1 && !kind.hdr) Triple(if (order.ten) "10-bit" else "8-bit", order.ten) { set { it.copy(ten = !it.ten) } } else null,
            if (f == Format.PRORES) Triple("Quality: ${PRORES[order.prores]}", false) { AlertDialog.Builder(a).setTitle("ProRes").setItems(PRORES.toTypedArray()) { _, i -> set { it.copy(prores = i) } }.setNegativeButton("Cancel", null).show() } else null,
            if (f.video && f != Format.PRORES) Triple(if (order.mbps == 0) "Quality: automatic" else "${order.mbps} Mbit/s", order.mbps > 0) {
                val (w, h) = order.size(t); val auto = (order.copy(mbps = 0).bits(w, h, order.rate(t).fps) / 1_000_000).toInt(); val l = listOf(0, 6, 10, 16, 25, 40, 60, 100, 150, 200)
                AlertDialog.Builder(a).setTitle("Megabits a second").setItems((listOf("Automatic ($auto)") + l.drop(1).map { "$it" } + "Another…").toTypedArray()) { _, i ->
                    if (i < l.size) set { it.copy(mbps = l[i]) } else a.ask("Megabits a second", "$auto", true) { n -> n.trim().toIntOrNull()?.let { v -> set { it.copy(mbps = v.coerceIn(1, 400)) } } }
                }.setNegativeButton("Cancel", null).show()
            } else null), page)
        if (order.shape == null && t.video.any { l -> l.items.any { s -> !s.fill && a.project.of(s)?.shape?.let { (x, y) -> kotlin.math.abs(x.toDouble() * t.height / y / t.width - 1) > .002 } == true } })
            note("Some clips have another shape than the timeline and get black bars. Choose Fill the frame under Motion on the Edit page to crop them instead.")
    }

    private fun part() {
        val (from, to) = order.span(t); val all = from == 0L && to == t.endUs
        if (!fold("Which part", if (!all) "${frameTime(from, t.rate)} to ${frameTime(to, t.rate)}" else if (order.each) "a file for each clip" else "all of it")) return
        a.options(listOf(Triple("All of it", all) { set { it.copy(fromUs = 0, toUs = Long.MAX_VALUE) } }, Triple("Start here", from > 0) { val at = t.rate.floor(a.posUs); set { o -> o.copy(fromUs = at, toUs = if (o.toUs <= at) Long.MAX_VALUE else o.toUs) } },
            Triple("End here", to < t.endUs) { val at = t.rate.us(t.rate.frame(t.rate.floor(a.posUs)) + 1); set { o -> o.copy(toUs = at, fromUs = if (o.fromUs >= at) 0 else o.fromUs) } }), page, 3)
        if (!all) note("From ${frameTime(from, t.rate)} until ${frameTime(to, t.rate)}")
        a.options(listOf(Triple("One file", !order.each) { set { it.copy(each = false) } }, Triple("A file for each clip", order.each) { set { it.copy(each = true) } }), page)
    }

    /** Puts what is set up into the queue, and starts it. */
    private fun send(now: Boolean) {
        a.halt(); val d = a.project.document
        val parts = order.parts(d); if (parts.isEmpty()) return a.toast("There are no clips on the lowest picture track.")
        val name = "${d.timeline.name}, ${order.format.label}" + (if (preset.isNotEmpty() && preset != Order.PRESETS[0].first && (Order.PRESETS + orders.own).firstOrNull { it.first == preset }?.second?.copy(fromUs = order.fromUs, toUs = order.toUs) == order) " for $preset" else "")
        val k = Task(newId(), name, d.timeline.id, order, d)
        a.tracked(d.timeline.copy(color = d.timeline.color.copy(master = order.kind(d.timeline))), order.format.picture) { first -> orders.add(k); if (first.isNotEmpty()) Jobs.add(a, *first.toTypedArray()); if (now) start(k) else a.toast("It waits in the queue. Press Start there.") }
    }

    // ---- The queue ----

    private fun queued(k: Task) = Jobs.all().any { it is Export && it.task === k }
    private fun start(k: Task) { if (!queued(k)) { k.state = Task.State.WAITING; Jobs.add(a, Export(k)) }; fill() }
    private fun stop(k: Task) { val runs = k.state == Task.State.RUNNING; Jobs.cancel { it is Export && it.task === k }; if (!runs) { k.state = Task.State.STOPPED; orders.changed() }; fill() }

    private fun fillQueue() {
        val l = orders.tasks
        running?.let { (k, w) -> val p = (Jobs.current as? Export)?.takeIf { it.task === k }?.progress ?: 0f; w.text = "${(p * 100).toInt()}%" + if (k.cooling) ", slower to let the phone cool down" else "" }
        val key = l.map { listOf(it.id, it.state, it.says, it.files.size, queued(it)) }; if (key == listed) return
        listed = key; queue.removeAllViews(); running = null
        if (l.isEmpty()) return
        a.section("Queue", queue)
        val rest = l.filter { it.state == Task.State.WAITING && !queued(it) }
        for (k in l.reversed()) queue.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; background = a.shape(0xFF141417.toInt()); setPadding(a.dp(10), a.dp(8), a.dp(6), a.dp(6))
            addView(a.words(k.name, 14f))
            val says = a.words(when (k.state) { Task.State.WAITING -> if (queued(k)) "Next in line" else "Waiting"; Task.State.RUNNING -> "0%"; Task.State.DONE -> k.says; Task.State.FAILED -> "Did not work: ${k.says}"; Task.State.STOPPED -> "Stopped" }, 12f, if (k.state == Task.State.FAILED) 0xFFFF8A7A.toInt() else Ui.DIM)
            addView(says.apply { setPadding(0, a.dp(2), 0, a.dp(4)) }); if (k.state == Task.State.RUNNING) running = k to says
            a.options(listOfNotNull<Triple<String, Boolean, () -> Unit>>(
                if (k.state == Task.State.WAITING && !queued(k)) Triple("Start", false) { start(k) } else null,
                if (k.state == Task.State.RUNNING || queued(k)) Triple("Stop", false) { stop(k) } else null,
                if (k.state == Task.State.DONE && !k.order.format.series) Triple("Share", false) { share(k) } else null,
                if (k.state == Task.State.DONE && !k.order.format.series) Triple("Play", false) { play(k) } else null,
                if (k.state == Task.State.FAILED || k.state == Task.State.STOPPED) Triple("Try again", false) { start(k) } else null,
                if (k.state != Task.State.RUNNING && !queued(k)) Triple("Take off the list", false) { orders.drop(k.id); fill() } else null), this, 3)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(a.dp(3), a.dp(3), a.dp(3), a.dp(5)) })
        if (rest.size > 1) queue.addView(a.button("Start all ${rest.size}", true) { rest.forEach(::start) }.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH_PARENT, a.dp(44)).apply { setMargins(a.dp(3), a.dp(4), a.dp(3), 0) })
        running?.let { fillRunning(it) }
    }
    private fun fillRunning(r: Pair<Task, TextView>) { val p = (Jobs.current as? Export)?.progress ?: 0f; r.second.text = "${(p * 100).toInt()}%" }

    private fun type(f: Format) = if (f.picture) "video/*" else "audio/*"
    fun share(k: Task) {
        val l = ArrayList(k.files.map(Uri::parse)); if (l.isEmpty()) return
        val i = if (l.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, l[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, l)
        i.setType(type(k.order.format)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).clipData = android.content.ClipData.newRawUri("", l[0]).also { c -> l.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) } }
        a.startActivity(Intent.createChooser(i, null))
    }
    fun play(k: Task) { try { a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(k.files.firstOrNull() ?: return), type(k.order.format)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (e: android.content.ActivityNotFoundException) { a.toast("No app on this phone plays it.") } }

    private companion object { val PRORES = listOf("Proxy", "LT", "422", "HQ") }
}
