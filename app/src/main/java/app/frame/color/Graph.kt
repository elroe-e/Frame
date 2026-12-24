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
}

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
    /** How much of the node's effect is used. */
    val strength: Float = 1f,
    /** How a layer mixer lays its inputs over each other. */
    val blend: Blend = Blend.NORMAL,
    /** What a color space node reads and makes. */
    val from: Log = Log.SLOG3_CINE, val to: Log = Log.REC709_DISPLAY,
    /** Settings that change over time, by the name of their [Param]. They win over [grade]. */
    val keys: Map<String, Anim> = emptyMap(),
) {
    val mixer get() = tool == Tool.PARALLEL || tool == Tool.LAYER
    /** True when the masks decide where the whole node works. */
    val masked get() = outside != null || limit && grade.layers.isNotEmpty()
    /** Times of all keys. */
    val times get() = keys.values.flatMap { a -> a.keys.map { it.us } }.distinct().sorted()

    /** The settings at one moment. */
    fun gradeAt(us: Long) = keys.entries.fold(grade) { g, (n, a) -> Param[n]?.set?.invoke(g, a.at(us)) ?: g }
    fun at(us: Long) = if (keys.isEmpty()) this else copy(grade = gradeAt(us), keys = emptyMap())

    /** What a control does at time [us]. Settings with keys get one there; with [keying] every setting that changes starts to have them. */
    fun changed(g: Grade, us: Long, keying: Boolean = false): Node {
        val old = gradeAt(us)
        var n = this
        if (g.layers.size != old.layers.size) {
            // The keys of the masks after a deleted one move up with them.
            val gone = old.layers.indices.firstOrNull { it >= g.layers.size || old.layers[it] != g.layers[it] }
            if (g.layers.size < old.layers.size && gone != null) n = n.copy(keys = n.keys.filterKeys { it != "mask$gone" }.mapKeys { (k, _) ->
                k.removePrefix("mask").toIntOrNull()?.takeIf { k.startsWith("mask") && it > gone }?.let { "mask${it - 1}" } ?: k })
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

    /** A key at [us] for every setting as it is there. */
    fun keyed(us: Long, ease: Ease? = null): Node { val g = gradeAt(us)
        return copy(keys = keys + Param.all.mapNotNull { p -> val v = p.get(g); if (v.isEmpty()) null else p.name to (keys[p.name]?.with(us, v, ease) ?: Anim(listOf(Key(us, v, ease ?: Ease.LINEAR)))) }) }

    /** Takes all keys at [us] away. A setting that loses its last one stays as it was there. */
    fun unkeyed(us: Long): Node { val g = gradeAt(us)
        return keys.entries.fold(copy(keys = emptyMap())) { n, (k, a) -> a.without(us)?.let { n.copy(keys = n.keys + (k to it)) } ?: n.copy(grade = Param[k]!!.let { p -> p.set(n.grade, p.get(g)) }) } }

    /** How the settings leave the keys at [us]. */
    fun eased(us: Long, ease: Ease) = copy(keys = keys.mapValues { (_, a) -> Anim(a.keys.map { if (it.us == us) it.copy(ease = ease) else it }) })

    fun moved(us: Long) = if (keys.isEmpty() || us == 0L) this else copy(keys = keys.mapValues { (_, a) -> Anim(a.keys.map { it.copy(us = it.us + us) }) })

    fun toJson(): JSONObject = JSONObject().put("id", id).put("tool", tool.name).put("inputs", JSONArray(inputs)).put("on", on).put("label", label).put("limit", limit)
        .put("outside", outside).put("strength", strength.toDouble()).put("blend", blend.name).put("from", from.name).put("to", to.name).put("grade", grade.toJson())
        .put("keys", JSONObject().also { o -> keys.forEach { (n, a) -> o.put(n, a.toJson()) } })

    companion object {
        const val START = ""
        fun fromJson(j: JSONObject) = Node(j.getString("id"), Grade.fromJson(j.getJSONObject("grade")), j.getJSONArray("inputs").let { a -> List(a.length()) { a.getString(it) } },
            Tool.valueOf(j.getString("tool")), j.optBoolean("on", true), j.optString("label"), j.optBoolean("limit"), j.optString("outside").ifEmpty { null }, j.optDouble("strength", 1.0).toFloat(),
            Blend.valueOf(j.optString("blend", "NORMAL")), Log.valueOf(j.getString("from")), Log.valueOf(j.getString("to")),
            j.optJSONObject("keys")?.let { o -> o.keys().asSequence().associateWith { Anim.fromJson(o.getJSONArray(it)) } } ?: emptyMap())
    }
}

/** A setting of a grade that can have keys. A mask that is not there has no numbers. */
class Param(val name: String, val get: (Grade) -> List<Float>, val set: (Grade, List<Float>) -> Grade) {
    companion object {
        private fun one(n: String, get: (Grade) -> Float, set: (Grade, Float) -> Grade) = Param(n, { listOf(get(it)) }, { g, v -> set(g, v[0]) })
        private fun wheel(n: String, get: (Grade) -> Wheel, set: (Grade, Wheel) -> Grade) = Param(n, { g -> get(g).let { listOf(it.x, it.y, it.master) } }, { g, v -> set(g, Wheel(v[0], v[1], v[2])) })
        private fun curve(n: String, i: Int, get: (Grade) -> List<Curve>, set: (Grade, List<Curve>) -> Grade) =
            Param(n, { g -> get(g)[i].points.flatMap { listOf(it.first, it.second) } }, { g, v -> set(g, get(g).mapIndexed { k, c -> if (k == i) Curve(v.chunked(2).map { it[0] to it[1] }) else c }) })

        val all = listOf(
            wheel("lift", { it.lift }) { g, w -> g.copy(lift = w) }, wheel("gamma", { it.gamma }) { g, w -> g.copy(gamma = w) },
            wheel("gain", { it.gain }) { g, w -> g.copy(gain = w) }, wheel("offset", { it.offset }) { g, w -> g.copy(offset = w) },
            one("exposure", { it.exposure }) { g, v -> g.copy(exposure = v) }, one("temp", { it.temp }) { g, v -> g.copy(temp = v) }, one("tint", { it.tint }) { g, v -> g.copy(tint = v) },
            one("contrast", { it.contrast }) { g, v -> g.copy(contrast = v) }, one("pivot", { it.pivot }) { g, v -> g.copy(pivot = v) }, one("saturation", { it.saturation }) { g, v -> g.copy(saturation = v) },
            one("shadows", { it.shadows }) { g, v -> g.copy(shadows = v) }, one("highlights", { it.highlights }) { g, v -> g.copy(highlights = v) },
        ) + List(4) { curve("curve$it", it, { g -> g.curves }) { g, l -> g.copy(curves = l) } } + List(3) { curve("hue$it", it, { g -> g.hueCurves }) { g, l -> g.copy(hueCurves = l) } } +
            List(Layer.MAX) { i -> Param("mask$i", { g -> g.layers.getOrNull(i)?.numbers()?.toList() ?: emptyList() }, { g, v -> if (i in g.layers.indices) g.copy(layers = g.layers.mapIndexed { k, l -> if (k == i) Layer.of(v.toFloatArray()) else l }) else g }) }
        private val named = all.associateBy { it.name }
        operator fun get(name: String) = named[name]
    }
}

/** What happens after the last node. */
data class Output(
    val look: Look = Look.REC709, val lut: String = "", val lutMix: Float = 1f,
    /** True when the LUT was made for S-Log3 / S-Gamut3.Cine rather than for the clip's own log. */
    val lutSLog3: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("look", look.name).put("lut", lut).put("lutMix", lutMix.toDouble()).put("lutSLog3", lutSLog3)

    companion object {
        /** Until project format 5 these were part of the last node's grade, under the same names. */
        fun fromJson(j: JSONObject) = Output(Look.valueOf(j.optString("look", "REC709")), j.optString("lut"), j.optDouble("lutMix", 1.0).toFloat(), j.optBoolean("lutSLog3"))
    }
}

/** How a timeline treats color: the space that nodes work in, or null when clips keep their own and nodes convert it, and the usual output. */
data class Management(val working: Log? = Log.SLOG3_CINE, val output: Output = Output())

/** Everything that turns one frame of a clip into its finished picture. The nodes' settings are those of one moment. */
data class Recipe(val nodes: List<Node> = emptyList(), val footage: Footage = Footage(), val out: Output = Output(), val cube: Cube? = null, val working: Log? = Log.SLOG3_CINE) {
    /** Ordinary video comes out as it went in, whichever way the picture leaves. */
    val seen = if (footage.log == Log.REC709 && (out.look == Look.REC709 || nodes.any { it.tool == Tool.SPACE && it.to == Log.REC709_DISPLAY })) footage.copy(log = Log.REC709_DISPLAY) else footage
    val start get() = working ?: seen.log

    /** The color space in which each node gets its picture. */
    val spaces: Map<String, Log> = HashMap<String, Log>().also { into ->
        val after = hashMapOf(Node.START to start)
        for (n in nodes) { val s = after[n.inputs[0]] ?: start; into[n.id] = s; after[n.id] = if (n.tool == Tool.SPACE && n.on) n.to else s }
        into[Node.START] = nodes.lastOrNull()?.let { after[it.id] } ?: start
    }
    /** The space the last node leaves the picture in. */
    val end get() = spaces.getValue(Node.START)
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
    fun visit(id: String) { val n = by[id] ?: return; if (id in done) return; n.inputs.forEach(::visit); n.outside?.let(::visit); done[id] = n }
    visit(last)
    return done.values.map { n -> if (n.outside != null && n.outside !in done) n.copy(outside = null) else n }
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
        l.mapTo(all) { n -> n.copy(id = pre + n.id, inputs = n.inputs.map { if (it == Node.START) before else pre + it }, outside = n.outside?.let { pre + it }) }
    }
    return all
}

/** This grade followed by another one, as a single graph. */
fun List<Node>.append(more: List<Node>): List<Node> {
    val first = if (all { it.tool == Tool.GRADE && it.grade.neutral && it.keys.isEmpty() }) emptyList() else this
    val shift = (first.mapNotNull { it.id.toIntOrNull() }.maxOrNull() ?: 0)
    val names = more.withIndex().associate { (i, n) -> n.id to "${shift + 1 + i}" }
    return first + more.map { n -> n.copy(id = names.getValue(n.id), inputs = n.inputs.map { names[it] ?: first.lastOrNull()?.id ?: Node.START }, outside = n.outside?.let(names::get)) }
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
    val l = n.grade.layers.filter { it.shape == Shape.NONE }
    if (n.outside != null || n.limit && l.size < n.grade.layers.size) n.copy(on = false, outside = null) else n.copy(grade = n.grade.copy(layers = l))
})
