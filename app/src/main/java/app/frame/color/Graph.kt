package app.frame.color

import app.frame.Blend
import org.json.JSONArray
import org.json.JSONObject

enum class Tool(val label: String) {
    GRADE("Grade"), SPACE("Color space"),
    /** Adds up what each of its inputs did to the picture they share. */
    PARALLEL("Parallel mixer"),
    /** Lays its inputs over each other, the last on top, each where its node's masks let it. */
    LAYER("Layer mixer"),
    /** One of the [Effects]. */
    EFFECT("Effect"),
}

/** How the areas of several nodes come together. */
enum class Join(val label: String) { ADD("add"), CUT("take away"), BOTH("only where both are") }

/** The area in which the masks of the node [id] work, used by another node. */
data class Borrow(val id: String, val how: Join = Join.ADD)

/**
 * One step of a grade. [inputs] names the nodes whose pictures it works on, or [START] for the picture the graph begins with.
 *
 * A graph is a list of nodes in which every node comes after its inputs, and the last one gives the result.
 */
data class Node(
    val id: String, val grade: Grade = Grade(), val inputs: List<String> = listOf(START), val tool: Tool = Tool.GRADE,
    val on: Boolean = true, val label: String = "",
    /** The whole node works only inside its masks, instead of each mask limiting just its own corrections. */
    val limit: Boolean = false,
    /** Works where that node's masks do not. */
    val outside: String? = null,
    /** Works only where these areas of other nodes, joined in this order, are. */
    val areas: List<Borrow> = emptyList(),
    /** How much of the node's effect is used. */
    val strength: Float = 1f,
    /** How a layer mixer lays its inputs over each other. */
    val blend: Blend = Blend.NORMAL,
    /** What a color space node reads and makes. */
    val from: Log = Log.SLOG3_CINE, val to: Log = Log.REC709_SCREEN,
    /** Settings that change over time, by the name of their [Param]. They win over [grade]. */
    val keys: Map<String, Anim> = emptyMap(),
    /** What an effect node does. */
    val use: Use? = null,
) {
    val mixer get() = tool == Tool.PARALLEL || tool == Tool.LAYER
    /** True when the masks decide where the whole node works. */
    val masked get() = outside != null || areas.isNotEmpty() || (limit || tool == Tool.EFFECT) && grade.layers.isNotEmpty()
    /** Times of all keys. */
    val times get() = keys.values.flatMap { a -> a.keys.map { it.us } }.distinct().sorted()

    /** Nodes whose areas this one needs. */
    val needs get() = listOfNotNull(outside) + areas.map { it.id }

    /** Its masks, also as they are at each key. */
    fun layers() = grade.layers + keys.filterKeys { it.startsWith("mask") }.values.flatMap { a -> a.keys.map { Layer.of(it.value.toFloatArray()) } }

    /** The settings at one moment. */
    fun gradeAt(us: Long) = keys.entries.fold(grade) { g, (n, a) -> Param[n]?.set?.invoke(g, a.at(us)) ?: g }
    fun at(us: Long): Node { val u = use?.let { useAt(us) }; return if (keys.isEmpty() && u === use) this else copy(grade = gradeAt(us), keys = emptyMap(), use = u) }

    /** The settings of its effect at one moment. */
    fun useAt(us: Long): Use {
        val u = use!!; val moves = Effects[u.type]?.moves == true; val k = keys.filterKeys { it.startsWith(FX) }
        return if (k.isEmpty() && !moves) u else u.copy(v = u.v + k.map { (n, a) -> n.removePrefix(FX) to a.at(us) }, us = if (moves) us else 0)
    }
    /** What a control of the effect does at time [us], like [changed]. */
    fun used(name: String, v: List<Float>, us: Long, keying: Boolean = false): Node {
        val u = use ?: return this; val a = keys[FX + name]
        if (a == null && !keying) return copy(use = u.copy(v = u.v + (name to v)))
        val was = Effects[u.type]?.let { t -> t.knobs.firstOrNull { it.name == name }?.let { t.values(useAt(us).v, it) } }
        val e = times.filter { it != us }.let { t -> t.lastOrNull { it < us } ?: t.firstOrNull() }
        return copy(keys = keys + (FX + name to (a?.with(us, v) ?: if (e != null && was != null) Anim(listOf(Key(e, was))).with(us, v) else Anim(listOf(Key(us, v))))))
    }

    /** What a control does at time [us]. Settings with keys get one there; with [keying] every setting that changes starts to have them. */
    fun changed(g: Grade, us: Long, keying: Boolean = false): Node {
        val old = gradeAt(us)
        var n = this
        if (g.layers.size != old.layers.size) {
            // The keys of the masks after deleted ones move up with them.
            if (g.layers.size < old.layers.size) {
                var k = 0; val now = old.layers.mapIndexed { i, l -> "mask$i" to if (k < g.layers.size && g.layers[k] == l) "mask${k++}" else null }.toMap()
                n = n.copy(keys = n.keys.filterKeys { it !in now || now[it] != null }.mapKeys { (k, _) -> now[k] ?: k })
            }
            n = n.copy(grade = n.grade.copy(layers = g.layers))
        }
        for (p in Param.all) {
            val v = p.get(g)
            if (v == p.get(old) || v.isEmpty()) continue
            val a = n.keys[p.name]
            n = when {
                a != null -> n.copy(keys = n.keys + (p.name to a.with(us, v)))
                // The other keys of the node remember what this setting was, so that it changes from there to here.
                keying -> { val was = p.get(old); val e = times.filter { it != us }.let { t -> t.lastOrNull { it < us } ?: t.firstOrNull() }
                    n.copy(keys = n.keys + (p.name to (if (e != null && was.isNotEmpty()) Anim(listOf(Key(e, was))).with(us, v) else Anim(listOf(Key(us, v))))) ) }
                else -> n.copy(grade = p.set(n.grade, v))
            }
        }
        return n
    }

    /** Changes the mask [i] at all times, for what cannot change gradually such as its kind or the number of its corners. */
    fun mask(i: Int, f: (Layer) -> Layer) = copy(grade = grade.copy(layers = grade.layers.mapIndexed { k, l -> if (k == i) f(l) else l }),
        keys = keys.mapValues { (n, a) -> if (n == "mask$i") a.each { v -> f(Layer.of(v.toFloatArray())).numbers().toList() } else a })

    /** Has the mask [i] follow another subject. Its spots stay with it, unless a second mask follows the first subject too. */
    fun follow(i: Int, subject: Int): Node { val was = grade.layers.getOrNull(i) ?: return this
        val with = grade.layers.indices.filter { grade.layers[it].spot != 0 && grade.layers[it].subject == was.subject }.takeIf { grade.layers.withIndex().none { (k, l) -> k != i && l.shape == Shape.SUBJECT && l.subject == was.subject } } ?: emptyList()
        return (with + i).fold(this) { n, k -> n.mask(k) { it.copy(subject = subject) } } }

    /** Puts the mask [i] right at [us], while at [from] it stays as it was. In between it goes gradually from one to the other. */
    fun pinned(i: Int, l: Layer, us: Long, from: Long): Node {
        val g = gradeAt(us); val was = g.layers.getOrNull(i) ?: return this
        val n = if ("mask$i" in keys || us == from) this else copy(keys = keys + ("mask$i" to Anim(listOf(Key(from, was.numbers().toList())))))
        return n.changed(g.copy(layers = g.layers.mapIndexed { k, o -> if (k == i) l else o }), us)
    }

    /** A key at [us] for every setting as it is there. */
    fun keyed(us: Long, ease: Ease? = null): Node { val g = gradeAt(us)
        return copy(keys = keys + Param.all.mapNotNull { p -> val v = p.get(g); if (v.isEmpty() || p.rare && p.name !in keys && v == p.get(PLAIN)) null else p.name to (keys[p.name]?.with(us, v, ease) ?: Anim(listOf(Key(us, v, ease ?: Ease.LINEAR)))) } +
            (use?.let { Effects[it.type] }?.let { t -> val u = useAt(us); t.knobs.filter { it.kind.size > 1 || it.kind == Knob.Kind.NUMBER }.map { k -> val v = t.values(u.v, k); FX + k.name to (keys[FX + k.name]?.with(us, v, ease) ?: Anim(listOf(Key(us, v, ease ?: Ease.LINEAR)))) } } ?: emptyList())) }

    /** Takes all keys at [us] away. A setting that loses its last one stays as it was there. */
    fun unkeyed(us: Long): Node { val g = gradeAt(us)
        return keys.entries.fold(copy(keys = emptyMap())) { n, (k, a) -> a.without(us)?.let { n.copy(keys = n.keys + (k to it)) } ?: if (k.startsWith(FX)) n.copy(use = n.use?.let { it.copy(v = it.v + (k.removePrefix(FX) to a.at(us))) }) else n.copy(grade = Param[k]!!.let { p -> p.set(n.grade, p.get(g)) }) } }

    /** How the settings leave the keys at [us]. */
    fun eased(us: Long, ease: Ease) = copy(keys = keys.mapValues { (_, a) -> Anim(a.keys.map { if (it.us == us) it.copy(ease = ease) else it }) })

    fun moved(us: Long) = if (keys.isEmpty() || us == 0L) this else copy(keys = keys.mapValues { (_, a) -> Anim(a.keys.map { it.copy(us = it.us + us) }) })

    fun toJson(): JSONObject = JSONObject().put("id", id).put("tool", tool.name).put("inputs", JSONArray(inputs)).put("on", on).put("label", label).put("limit", limit)
        .put("outside", outside).put("areas", JSONArray(areas.map { JSONObject().put("id", it.id).put("how", it.how.name) })).put("strength", strength.toDouble()).put("blend", blend.name).put("from", from.name).put("to", to.name).put("grade", grade.toJson())
        .put("use", use?.toJson()).put("keys", JSONObject().also { o -> keys.forEach { (n, a) -> o.put(n, a.toJson()) } })

    companion object {
        const val START = ""
        /** What the names of an effect's keys begin with. */
        const val FX = "fx."
        private val PLAIN = Grade()
        fun fromJson(j: JSONObject) = Node(j.getString("id"), Grade.fromJson(j.getJSONObject("grade")), j.getJSONArray("inputs").let { a -> List(a.length()) { a.getString(it) } },
            Tool.valueOf(j.getString("tool")), j.optBoolean("on", true), j.optString("label"), j.optBoolean("limit"), j.optString("outside").ifEmpty { null },
            j.optJSONArray("areas")?.let { a -> List(a.length()) { a.getJSONObject(it).let { b -> Borrow(b.getString("id"), Join.valueOf(b.getString("how"))) } } } ?: emptyList(), j.optDouble("strength", 1.0).toFloat(),
            Blend.valueOf(j.optString("blend", "NORMAL")), Log.valueOf(j.getString("from")), Log.valueOf(j.getString("to")),
            j.optJSONObject("keys")?.let { o -> o.keys().asSequence().associateWith { k -> Anim.fromJson(o.getJSONArray(k)).let { a ->
                // Masks have more numbers since project format 7.
                if (k.startsWith("mask")) a.each { v -> Layer.of(v.toFloatArray()).numbers().toList() } else a } } } ?: emptyMap(), j.optJSONObject("use")?.let(Use::fromJson))
    }
}

/** A setting of a grade that can have keys. A mask that is not there has no numbers. A [rare] one gets keys only once it is used. */
class Param(val name: String, val get: (Grade) -> List<Float>, val set: (Grade, List<Float>) -> Grade, val rare: Boolean = false) {
    companion object {
        private fun one(n: String, get: (Grade) -> Float, set: (Grade, Float) -> Grade) = Param(n, { listOf(get(it)) }, { g, v -> set(g, v[0]) })
        private fun wheel(n: String, get: (Grade) -> Wheel, set: (Grade, Wheel) -> Grade) = Param(n, { g -> get(g).let { listOf(it.x, it.y, it.master) } }, { g, v -> set(g, Wheel(v[0], v[1], v[2])) })
        private fun curve(n: String, i: Int, get: (Grade) -> List<Curve>, set: (Grade, List<Curve>) -> Grade) =
            Param(n, { g -> get(g)[i].points.flatMap { listOf(it.first, it.second) } }, { g, v -> set(g, get(g).mapIndexed { k, c -> if (k == i) Curve(v.chunked(2).map { it[0] to it[1] }) else c }) })

        private fun more(n: String, get: (More) -> List<Float>, set: (More, List<Float>) -> More) = Param(n, { get(it.more) }, { g, v -> g.copy(more = set(g.more, v)) }, true)
        private fun more1(n: String, get: (More) -> Float, set: (More, Float) -> More) = more(n, { listOf(get(it)) }, { m, v -> set(m, v[0]) })
        private fun <T> List<T>.put(i: Int, v: T) = mapIndexed { k, x -> if (k == i) v else x }

        private val rare = List(3) { i -> more("log$i", { m -> m.logs[i].let { listOf(it.x, it.y, it.master) } }) { m, v -> m.copy(logs = m.logs.put(i, Wheel(v[0], v[1], v[2]))) } } +
            List(7) { i -> more("zone$i", { it.zones[i].numbers() }) { m, v -> m.copy(zones = m.zones.put(i, Zone.of(v))) } } +
            List(2) { i -> more("sat$i", { m -> m.satCurves[i].points.flatMap { listOf(it.first, it.second) } }) { m, v -> m.copy(satCurves = m.satCurves.put(i, Curve(v.chunked(2).map { it[0] to it[1] }))) } } +
            listOf(
                more1("logLow", { it.logLow }) { m, v -> m.copy(logLow = v) }, more1("logHigh", { it.logHigh }) { m, v -> m.copy(logHigh = v) }, more("mixer", { it.mixer }) { m, v -> m.copy(mixer = v) },
                more1("boost", { it.boost }) { m, v -> m.copy(boost = v) }, more1("detail", { it.detail }) { m, v -> m.copy(detail = v) },
                more("warpHue", { it.warpHue }) { m, v -> m.copy(warpHue = v) }, more("warpLight", { it.warpLight }) { m, v -> m.copy(warpLight = v) }, more1("warpAxis", { it.warpAxis }) { m, v -> m.copy(warpAxis = v) },
                // Even without strokes there is one number, because no numbers means that a setting is not there.
                more("strokes", { m -> listOf(m.strokes.size.toFloat()) + m.strokes.flatMap { More.run { it.numbers() } } }) { m, v -> m.copy(strokes = More.strokes(v.drop(1))) },
                more1("blur", { it.blur }) { m, v -> m.copy(blur = v) }, more1("sharpen", { it.sharpen }) { m, v -> m.copy(sharpen = v) }, more1("sharpenSize", { it.sharpenSize }) { m, v -> m.copy(sharpenSize = v) },
                more1("mist", { it.mist }) { m, v -> m.copy(mist = v) }, more1("mistSize", { it.mistSize }) { m, v -> m.copy(mistSize = v) })

        val all = listOf(
            wheel("lift", { it.lift }) { g, w -> g.copy(lift = w) }, wheel("gamma", { it.gamma }) { g, w -> g.copy(gamma = w) },
            wheel("gain", { it.gain }) { g, w -> g.copy(gain = w) }, wheel("offset", { it.offset }) { g, w -> g.copy(offset = w) },
            one("exposure", { it.exposure }) { g, v -> g.copy(exposure = v) }, one("temp", { it.temp }) { g, v -> g.copy(temp = v) }, one("tint", { it.tint }) { g, v -> g.copy(tint = v) },
            one("contrast", { it.contrast }) { g, v -> g.copy(contrast = v) }, one("pivot", { it.pivot }) { g, v -> g.copy(pivot = v) }, one("saturation", { it.saturation }) { g, v -> g.copy(saturation = v) },
            one("shadows", { it.shadows }) { g, v -> g.copy(shadows = v) }, one("highlights", { it.highlights }) { g, v -> g.copy(highlights = v) },
        ) + List(4) { curve("curve$it", it, { g -> g.curves }) { g, l -> g.copy(curves = l) } } + List(3) { curve("hue$it", it, { g -> g.hueCurves }) { g, l -> g.copy(hueCurves = l) } } +
            List(Layer.MAX) { i -> Param("mask$i", { g -> g.layers.getOrNull(i)?.numbers()?.toList() ?: emptyList() }, { g, v -> if (i in g.layers.indices) g.copy(layers = g.layers.mapIndexed { k, l -> if (k == i) Layer.of(v.toFloatArray()) else l }) else g }) } + rare
        private val named = all.associateBy { it.name }
        operator fun get(name: String) = named[name]
    }
}

/** What happens after the last node. */
data class Output(
    val look: Look = Look.SCREEN, val lut: String = "", val lutMix: Float = 1f,
    /** True when the LUT was made for S-Log3 / S-Gamut3.Cine rather than for the clip's own log. */
    val lutSLog3: Boolean = false,
    /** Switched off, the picture stays as the nodes leave it. */
    val on: Boolean = true,
) {
    /** Whether it changes the picture at all. */
    val converts get() = on && look != Look.LOG

    fun toJson(): JSONObject = JSONObject().put("on", on).put("look", look.name).put("lut", lut).put("lutMix", lutMix.toDouble()).put("lutSLog3", lutSLog3)

    companion object {
        /** Until project format 5 these were part of the last node's grade, under the same names. */
        fun fromJson(j: JSONObject) = Output(Look.valueOf(j.optString("look", "REC709")), j.optString("lut"), j.optDouble("lutMix", 1.0).toFloat(), j.optBoolean("lutSLog3"), j.optBoolean("on", true))
    }
}

/** How a timeline treats color: the space that nodes work in, or null when clips keep their own and nodes convert it, and the usual output. */
data class Management(val working: Log? = Log.SLOG3_CINE, val output: Output = Output(),
    /** The kind of video that is graded now, and the brightness in nits that its highlights may have when that is HDR10. */
    val master: Master = Master.SDR, val peak: Int = 1000)

/** Everything that turns one frame of a clip into its finished picture. The nodes' settings are those of one moment. */
data class Recipe(val nodes: List<Node> = emptyList(), val footage: Footage = Footage(), val out: Output = Output(), val cube: Cube? = null, val working: Log? = Log.SLOG3_CINE, val master: Master = Master.SDR, val peak: Int = 1000,
    /** It begins with a finished picture of the kind [master] says, made from several others. */
    val done: Boolean = false) {
    /** Ordinary video comes out as it went in, whichever way the picture leaves. */
    val seen = if (done) Footage(when (master) { Master.SDR -> Log.REC709_SCREEN; Master.HDR10 -> Log.PQ; Master.HLG -> Log.HLG }, Levels.AS_IS) else if (footage.log != Log.REC709) footage else {
        fun ends(l: Look, s: Log) = out.on && out.look == l || nodes.any { it.tool == Tool.SPACE && it.to == s }
        if (ends(Look.SCREEN, Log.REC709_SCREEN)) footage.copy(log = Log.REC709_SCREEN) else if (ends(Look.REC709, Log.REC709_DISPLAY)) footage.copy(log = Log.REC709_DISPLAY) else footage
    }
    val start get() = working ?: seen.log
    /** Whether something in it can look far away from a place, so that a part of the picture cannot be made by itself. */
    val whole = nodes.any { it.tool == Tool.EFFECT && it.on && it.strength > 0 }

    /** The color space in which each node gets its picture. */
    val spaces: Map<String, Log> = HashMap<String, Log>().also { into ->
        val after = hashMapOf(Node.START to start)
        for (n in nodes) { val s = after[n.inputs[0]] ?: start; into[n.id] = s; after[n.id] = if (n.tool == Tool.SPACE && n.on) n.to else s }
        into[Node.START] = nodes.lastOrNull()?.let { after[it.id] } ?: start
    }
    /** The space the last node leaves the picture in. */
    val end get() = spaces.getValue(Node.START)
    /** The nodes have made the finished picture already. Converting it again would spoil it, so the output does nothing. */
    val finished get() = end.shown
    /** The look that is really used. */
    val look get() = if (finished || !out.on) Look.LOG else out.look
    /**
     * How the picture gets into HDR: 0 not at all, 1 from the light of the scene, 2 as ordinary video, whose white is that of
     * paper. The latter is for what has no brighter highlights left: normal video, LUTs, and the picture with its transform off.
     * With 3 the nodes made this very kind of HDR themselves.
     */
    val rise get() = if (!master.hdr) 0 else if (look == Look.LOG && end == (if (master == Master.HLG) Log.HLG else Log.PQ)) 3 else if (footage.log == Log.REC709 || look == Look.LOG || look == Look.LUT && cube != null) 2 else 1
    /** The same picture on a screen that shows HDR, or one that does not. */
    fun seenOn(hdr: Boolean) = if (!master.hdr) this else if (!hdr) copy(master = Master.SDR) else if (master == Master.HLG && (done || rise != 3)) copy(master = Master.HDR10, peak = 1000) else this
}

// ---- Building graphs ----

fun serial(vararg g: Grade) = g.mapIndexed { i, x -> Node("${i + 1}", x, listOf(if (i == 0) Node.START else "$i")) }

fun List<Node>.node(id: String?) = firstOrNull { it.id == id }
fun List<Node>.change(id: String, f: (Node) -> Node) = map { if (it.id == id) f(it) else it }
/** An id that no node has. */
fun List<Node>.free() = ((mapNotNull { it.id.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()

/** Puts every node after its inputs, and leaves out those that lead nowhere. */
private fun List<Node>.sorted(last: String): List<Node> {
    val by = associateBy { it.id }
    val done = LinkedHashMap<String, Node>()
    fun visit(id: String) { val n = by[id] ?: return; if (id in done) return; n.inputs.forEach(::visit); n.needs.forEach(::visit); done[id] = n }
    visit(last)
    return done.values.map { n -> if (n.needs.any { it !in done }) n.copy(outside = n.outside?.takeIf { it in done }, areas = n.areas.filter { it.id in done }) else n }
}

private fun List<Node>.reroute(from: String, to: String, but: String = "-") = map { n -> if (n.id != but && from in n.inputs) n.copy(inputs = n.inputs.map { if (it == from) to else it }) else n }

/** Puts [n] behind the node [id], or first of all when that is [Node.START]. */
fun List<Node>.after(id: String, n: Node): List<Node> = (reroute(id, n.id) + n.copy(inputs = listOf(id))).sorted(if (isEmpty() || last().id == id) n.id else last().id)
fun List<Node>.before(id: String, n: Node): List<Node> = (change(id) { it.copy(inputs = listOf(n.id)) } + n.copy(inputs = node(id)!!.inputs.take(1))).sorted(last().id)

/** Puts [n] beside the node [id], working on the same picture, and brings both together in a mixer. */
fun List<Node>.beside(id: String, n: Node, how: Tool): List<Node> {
    val at = node(id)!!
    val new = n.copy(inputs = at.inputs.take(1))
    val mix = firstOrNull { it.tool == how && id in it.inputs }
    if (mix != null) return (change(mix.id) { it.copy(inputs = it.inputs + n.id) } + new).sorted(last().id)
    val m = Node((this + n).free(), inputs = listOf(id, n.id), tool = how)
    return (reroute(id, m.id) + new + m).sorted(if (last().id == id) m.id else last().id)
}

/** Takes a node away. Mixers go by themselves once a single input is left. The last node of all is emptied instead. */
fun List<Node>.without(id: String): List<Node> {
    val n = node(id) ?: return this
    if (n.mixer) return this
    if (none { it.id != id && !it.mixer }) return listOf(Node(id))
    val before = n.inputs[0]
    val source = sourceOf()
    val rest = filter { it.id != id }.map { x ->
        if (id !in x.inputs) x
        // A branch that is empty now would only add the plain picture to the mix.
        else if (x.mixer && before == source[x.id]) x.copy(inputs = x.inputs - id)
        // The same picture twice is one branch.
        else x.copy(inputs = x.inputs.map { if (it == id) before else it }.distinct())
    }
    var out = rest; var end = if (last().id == id) before else last().id
    while (true) {
        val alone = out.firstOrNull { it.mixer && it.inputs.size == 1 } ?: return out.sorted(end)
        val to = alone.inputs[0]
        out = out.filter { it.id != alone.id }.map { x -> if (alone.id in x.inputs) x.copy(inputs = x.inputs.map { if (it == alone.id) to else it }.distinct()) else x }
        if (end == alone.id) end = to
    }
}

/** For each mixer the node where its branches part. */
fun List<Node>.sourceOf(): Map<String, String> {
    val above = hashMapOf(Node.START to listOf(Node.START))
    val out = HashMap<String, String>()
    for (n in this) {
        val all = n.inputs.map { above[it] ?: listOf(Node.START) }
        // Each list runs from the start to the node, so the last shared entry is where the paths part.
        val shared = all.reduce { a, b -> a.filter(b.toHashSet()::contains) }
        if (n.mixer) out[n.id] = shared.last()
        above[n.id] = (if (n.mixer) shared else all[0]) + n.id
    }
    return out
}

/** One graph after another, with names that cannot clash. The part named "" keeps its own. */
fun chain(vararg parts: Pair<String, List<Node>>): List<Node> {
    val all = ArrayList<Node>()
    for ((name, l) in parts) {
        val before = all.lastOrNull()?.id ?: Node.START
        val pre = if (name.isEmpty()) "" else "$name/"
        l.mapTo(all) { n -> n.copy(id = pre + n.id, inputs = n.inputs.map { if (it == Node.START) before else pre + it }, outside = n.outside?.let { pre + it }, areas = n.areas.map { it.copy(id = pre + it.id) }) }
    }
    return all
}

/** This grade followed by another one, as a single graph. */
fun List<Node>.append(more: List<Node>): List<Node> {
    val first = if (all { it.tool == Tool.GRADE && it.grade.neutral && it.keys.isEmpty() }) emptyList() else this
    val shift = (first.mapNotNull { it.id.toIntOrNull() }.maxOrNull() ?: 0)
    val names = more.withIndex().associate { (i, n) -> n.id to "${shift + 1 + i}" }
    return first + more.map { n -> n.copy(id = names.getValue(n.id), inputs = n.inputs.map { names[it] ?: first.lastOrNull()?.id ?: Node.START }, outside = n.outside?.let(names::get), areas = n.areas.mapNotNull { b -> names[b.id]?.let { b.copy(id = it) } }) }
}

/** Where each node sits in a drawing: its column and its row. */
fun List<Node>.places(): Map<String, Pair<Int, Int>> {
    val at = LinkedHashMap<String, Pair<Int, Int>>()
    for (n in this) {
        val c = n.inputs.maxOf { at[it]?.first ?: -1 } + 1
        // Straight on from its input, or in the next free row when another branch is there.
        var r = if (n.mixer) n.inputs.minOf { at[it]?.second ?: 0 } else at[n.inputs[0]]?.second ?: 0
        // A branch that ends in a mixer further right needs its row free the whole way.
        while (at.values.any { it.second == r && it.first >= c }) r++
        at[n.id] = c to r
    }
    return at
}

/**
 * The part of a recipe that a table of colors can hold, for a camera's codes as another app reads them. Areas and
 * moments have no place in it, so corrections limited to an area are left out.
 */
fun Recipe.forTable(): Recipe = copy(footage = footage.copy(levels = Levels.AS_IS), nodes = nodes.map { n ->
    val l = n.grade.layers.filter { it.shape == Shape.NONE }.map { it.copy(blur = 0f, grow = 0f, denoise = 0f) }
    if (n.tool == Tool.EFFECT) n.copy(on = false, outside = null, areas = emptyList(), grade = Grade()) else if (n.outside != null || n.areas.isNotEmpty() || n.limit && l.size < n.grade.layers.size) n.copy(on = false, outside = null, areas = emptyList()) else n.copy(grade = n.grade.copy(layers = l, more = n.grade.more.flat()))
})

/** Puts nodes one after the other, whatever they were behind before. */
fun List<Node>.inRow() = mapIndexed { i, n -> n.copy(id = "${i + 1}", inputs = listOf(if (i == 0) Node.START else "$i")) }
