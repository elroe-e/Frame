package app.frame.comp

import app.frame.Style
import app.frame.Title
import app.frame.Words
import app.frame.color.Anim
import app.frame.color.Corner
import app.frame.color.Ease
import app.frame.color.EffectType
import app.frame.color.Effects
import app.frame.color.Key
import app.frame.color.Knob
import app.frame.color.Layer
import app.frame.color.Shape
import app.frame.motion.Motion
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

private fun number(n: String, label: String, lo: Float, hi: Float, start: Float) = Knob(n, label, Knob.Kind.NUMBER, lo, hi, listOf(start))
private fun switch(n: String, label: String, on: Boolean = false) = Knob(n, label, Knob.Kind.SWITCH, 0f, 1f, listOf(if (on) 1f else 0f))
private fun choice(n: String, label: String, vararg names: String) = Knob(n, label, Knob.Kind.CHOICE, 0f, names.size - 1f, listOf(0f), names.toList())
private fun color(n: String, label: String, r: Float, g: Float, b: Float) = Knob(n, label, Knob.Kind.COLOR, 0f, 1f, listOf(r, g, b))
private fun point(n: String, label: String, x: Float = .5f, y: Float = .5f) = Knob(n, label, Knob.Kind.POINT, 0f, 1f, listOf(x, y))

private val SOURCES = arrayOf("As it is", "Red", "Green", "Blue", "Alpha", "Brightness", "Second's red", "Second's green", "Second's blue", "Second's alpha", "Second's brightness", "Nothing", "All")

/**
 * What a tile of a composite does. [ins] names the pictures it takes. With [masked] a last one says where it works, by its alpha.
 * Numbers for sizes count in heights of the picture, places in shares of its width and height.
 */
enum class Kind(val label: String, val group: String, val says: String, val ins: List<String>, val masked: Boolean, val knobs: List<Knob>) {
    IN("Clip", "Pictures", "The picture of this clip, before the Color page. In a compound clip, each of its tracks can come in by itself.", emptyList(), false, emptyList()),
    OUT("Result", "", "What leaves the composite and goes on to the Color page. Where it is empty, the tracks below show through.", listOf("Picture"), false, emptyList()),
    BACK("Background", "Pictures", "A color or a gradient that fills the frame. With a mask it becomes a shape of that color.", emptyList(), true, listOf(
        choice("fill", "Kind", "Color", "Gradient", "Round gradient"), color("a", "Color", .13f, .13f, .14f), color("b", "Second color", .9f, .9f, .92f), number("angle", "Direction", -180f, 180f, 90f), number("strength", "Opacity", 0f, 1f, 1f))),
    TEXT("Text", "Pictures", "Words with everything that titles can do. Lay it over the picture with a Merge.", emptyList(), false, listOf(number("strength", "Opacity", 0f, 1f, 1f))),
    MERGE("Merge", "Put together", "Lays one picture over another.", listOf("Below", "Above"), true, listOf(
        number("strength", "Opacity", 0f, 1f, 1f), choice("blend", "How it mixes", "Normal", "Multiply", "Screen", "Overlay", "Soft light", "Add", "Darken", "Lighten", "Difference"),
        point("place", "Place"), number("size", "Size", .02f, 5f, 1f), number("angle", "Turn", -180f, 180f, 0f), switch("light", "Mix like light"))),
    CUT("Cut out", "Put together", "Keeps the picture only where the mask is, or only where it is not.", listOf("Picture", "Mask"), false, listOf(choice("side", "Keep", "Inside the mask", "Outside the mask"))),
    CHANNELS("Channels", "Put together", "Takes red, green, blue and alpha from wherever you like.", listOf("Picture", "Second"), false, listOf(
        choice("red", "Red from", *SOURCES), choice("green", "Green from", *SOURCES), choice("blue", "Blue from", *SOURCES), choice("alpha", "Alpha from", *SOURCES),
        choice("how", "How they go together", "Replace", "Add", "Subtract", "Multiply", "Lighter one", "Darker one"))),
    MOVE("Transform", "Place", "Moves, sizes and turns a picture.", listOf("Picture"), false, listOf(
        point("place", "Place"), number("size", "Size", .02f, 5f, 1f), number("wide", "Width alone", .1f, 4f, 1f), number("angle", "Turn", -180f, 180f, 0f), point("pivot", "Turns around"),
        switch("flipX", "Mirror sideways"), switch("flipY", "Mirror upside down"), choice("edge", "Beyond its edges", "Nothing", "Repeat", "Mirror", "Stretch"), number("shutter", "Motion blur", 0f, 1f, 0f))),
    PIN("Corner pin", "Place", "Puts the four corners of a picture on four places, such as those of a screen.", listOf("Picture"), false, listOf(
        point("p1", "Left top", 0f, 0f), point("p2", "Right top", 1f, 0f), point("p3", "Right bottom", 1f, 1f), point("p4", "Left bottom", 0f, 1f))),
    CROP("Crop", "Place", "Cuts off the sides.", listOf("Picture"), false, listOf(
        number("left", "Left", 0f, 1f, 0f), number("right", "Right", 0f, 1f, 0f), number("top", "Top", 0f, 1f, 0f), number("bottom", "Bottom", 0f, 1f, 0f), number("soft", "Soft edges", 0f, .5f, 0f), switch("full", "Enlarge to the frame"))),
    COLOR("Color", "Look", "Corrects the color of one picture, to match it to the others.", listOf("Picture"), true, listOf(
        number("exposure", "Exposure", -4f, 4f, 0f), number("temp", "Temperature", -120f, 60f, 0f), number("tint", "Tint", -.03f, .03f, 0f), number("contrast", "Contrast", .2f, 2f, 1f), number("saturation", "Saturation", 0f, 2f, 1f),
        number("shadows", "Shadows", -1f, 1f, 0f), number("highlights", "Highlights", -1f, 1f, 0f), number("lift", "Lift", -1f, 1f, 0f), number("gamma", "Gamma", -1f, 1f, 0f), number("gain", "Gain", -1f, 1f, 0f))),
    BLUR("Blur", "Look", "Softens a picture together with its edges.", listOf("Picture"), true, listOf(number("size", "Size", 0f, .2f, .02f), choice("what", "What", "Everything", "Only its edges", "Only its colors"))),
    EFFECT("Effect", "Look", "Any effect of the library.", listOf("Picture"), true, emptyList()),
    CHROMA("Chroma key", "Keys and masks", "Takes a green or blue screen away.", listOf("Picture", "Clean plate", "Leave out", "Keep"), false, listOf(
        color("screen", "Screen color", .28f, .42f, .24f), number("strength", "Strength", .3f, 3f, 1.1f), number("balance", "Balance", 0f, 1f, .5f), number("black", "Clean the empty part", 0f, .9f, .05f), number("white", "Fill the solid part", 0f, .9f, .1f),
        number("grow", "Grow or shrink", -.02f, .02f, 0f), number("soft", "Soften the edge", 0f, .02f, 0f), number("spill", "Take the screen's light away", 0f, 1f, 1f), number("limit", "How much of it", 0f, 1f, .5f), number("restore", "Make up for lost light", 0f, 1f, .5f))),
    LUMA("Luma key", "Keys and masks", "Keeps what is as bright, or as strong in one color, as you say.", listOf("Picture"), false, listOf(
        choice("by", "By", "Brightness", "Red", "Green", "Blue", "Saturation"), number("low", "From", 0f, 1f, .5f), number("high", "To", 0f, 1f, 1f), number("soft", "Softness", 0f, .5f, .1f), switch("invert", "The other way round"))),
    PLATE("Clean plate", "Keys and masks", "Makes a picture of the empty screen from what can be seen of it, so that the key works on an uneven screen too.", listOf("Picture"), false, listOf(
        color("screen", "Screen color", .28f, .42f, .24f), number("reach", "How far off it may be", .05f, .9f, .4f), number("grow", "Keep away from people", 0f, .05f, .01f))),
    MASK("Mask", "Keys and masks", "An area with a soft edge. Connect it to whatever should work only there.", emptyList(), true, listOf(
        number("feather", "Soft edge", 0f, .5f, .02f), number("grow", "Grow or shrink", -.2f, .2f, 0f), number("round", "Round corners", 0f, 1f, 0f), number("strength", "Strength", 0f, 1f, 1f), switch("invert", "The other way round"),
        choice("join", "With the mask before it", "Both together", "Cut out of it", "Only where both are"), number("shutter", "Motion blur", 0f, 1f, 0f))),
    PAINT("Paint", "Keys and masks", "Draw on the picture, or copy one place of it over another. Without a picture it makes a mask.", listOf("Picture"), false, listOf(number("strength", "Strength", 0f, 1f, 1f))),
    TRACK("Tracker", "Place", "Follows something in the clip, so that other tiles can go along with it.", listOf("Picture"), false, emptyList());

    /** The name of each input, with that of the mask. */
    val slots get() = if (masked) ins + "Mask" else ins
    /** Whether it can go along with a tracker. */
    val follows get() = this == MERGE || this == MOVE || this == PIN || this == MASK || this == PAINT || this == TEXT
    /** Whether it has an area drawn with a [Layer]. */
    val shaped get() = this == MASK || this == TRACK

    companion object {
        /** A place that can be anywhere, also outside of the frame. */
        val FREE = -2f..3f
        val SHAPES = listOf(Shape.RECT to "Box mask", Shape.ELLIPSE to "Oval mask", Shape.POLYGON to "Polygon mask", Shape.CURVE to "Curve mask")
    }
}

/** What a [Stroke] does along its way. */
enum class Brush(val label: String) { COLOR("Paint"), CLONE("Clone"), ERASE("Erase") }

/**
 * One line of a finger on a [Kind.PAINT] tile. [points] are places in shares of the picture, across and down in turn. Its [size] is that of the brush in heights
 * of the picture. A clone takes what is [dx], [dy] away. It is there from [from] until [to], in times of the file.
 */
data class Stroke(val how: Brush, val points: List<Float>, val size: Float, val soft: Float, val strength: Float = 1f, val color: Int = 0xFFFFFF, val dx: Float = 0f, val dy: Float = 0f, val from: Long = Long.MIN_VALUE, val to: Long = Long.MAX_VALUE) {
    fun toJson(): JSONObject = JSONObject().put("how", how.name).put("points", JSONArray(points.map { it.toDouble() })).put("size", size.toDouble()).put("soft", soft.toDouble()).put("strength", strength.toDouble()).put("color", color)
        .put("dx", dx.toDouble()).put("dy", dy.toDouble()).also { if (from != Long.MIN_VALUE) it.put("from", from); if (to != Long.MAX_VALUE) it.put("to", to) }
    companion object {
        /** More than that, and a line is thinned out. */
        const val MOST = 256
        fun fromJson(j: JSONObject): Stroke { fun f(n: String) = j.getDouble(n).toFloat()
            return Stroke(Brush.valueOf(j.getString("how")), floats(j.getJSONArray("points")), f("size"), f("soft"), f("strength"), j.getInt("color"), f("dx"), f("dy"), j.optLong("from", Long.MIN_VALUE), j.optLong("to", Long.MAX_VALUE)) }
    }
}

/** Goes along with the tracker [tile] by [use], a part of [Motion]'s movements. It was in its place at [since], a time of the tracked file. With [still] it moves against it, which holds the picture still. */
data class Along(val tile: String, val use: Int = Motion.FLAT, val since: Long = 0, val still: Boolean = false)

private fun floats(a: JSONArray) = List(a.length()) { a.getDouble(it).toFloat() }

/**
 * One tile of a composite. [ins] are the tiles that its pictures come from. [v] holds the settings that are not as they start, and [keys] those that
 * change, by times of the file. [x] and [y] are its place on the page, in tiles.
 */
data class Tile(
    val id: String, val kind: Kind, val ins: List<String?> = emptyList(), val x: Float = 0f, val y: Float = 0f, val on: Boolean = true, val name: String = "",
    val v: Map<String, List<Float>> = emptyMap(), val keys: Map<String, Anim> = emptyMap(),
    /** The effect of an [Kind.EFFECT], or the [Shape] of a mask. */
    val what: String = "",
    val title: Title? = null, val strokes: List<Stroke> = emptyList(),
    /** The movement that a tracker found, or 0. */
    val track: Int = 0, val along: Along? = null,
) {
    val effect: EffectType? get() = if (kind == Kind.EFFECT) Effects[what] else null
    val knobs: List<Knob> get() = if (kind == Kind.EFFECT) effect?.knobs ?: emptyList() else kind.knobs
    val label get() = name.ifEmpty { when (kind) { Kind.EFFECT -> effect?.label ?: "Effect"; Kind.MASK -> Kind.SHAPES.first { it.first == shape }.second; Kind.TEXT -> title?.name?.take(20) ?: "Text"; Kind.IN -> if (row < 0) "Clip" else "Track ${row + 1}"; else -> kind.label } }
    /** The track of a compound clip that comes in, or -1 for all of them together. */
    val row get() = v["row"]?.get(0)?.toInt() ?: -1
    fun knob(n: String) = knobs.firstOrNull { it.name == n }
    fun input(i: Int) = ins.getOrNull(i)
    /** The tile that its mask comes from. */
    val mask get() = if (kind.masked) input(kind.ins.size) else null

    /** A setting at a time of the file. */
    fun at(n: String, us: Long): List<Float> = keys[n]?.at(us) ?: v[n] ?: knob(n)?.start ?: emptyList()
    fun number(n: String, us: Long) = at(n, us)[0]
    fun values(us: Long): Map<String, List<Float>> = v + keys.mapValues { it.value.at(us) }

    /** Changes a setting. One with keys gets or moves a key at that time. */
    fun set(n: String, x: List<Float>, us: Long): Tile { val a = keys[n] ?: return copy(v = v + (n to x)); return copy(keys = keys + (n to a.with(a.near(us) ?: us, x))) }
    private fun Anim.near(us: Long) = keys.firstOrNull { abs(it.us - us) <= NEAR }?.us
    fun keyAt(n: String, us: Long) = keys[n]?.near(us)
    /** Puts a key at that time, or takes away the one that is there. Without its last key a setting stays as it was. */
    fun keyed(n: String, us: Long): Tile {
        val a = keys[n] ?: return copy(keys = keys + (n to Anim(listOf(Key(us, at(n, us), Ease.SMOOTH)))))
        val there = a.near(us) ?: return copy(keys = keys + (n to a.with(us, a.at(us))))
        val left = a.without(there) ?: return unkeyed(n, us)
        return copy(keys = keys + (n to left))
    }
    fun unkeyed(n: String, us: Long): Tile { val x = at(n, us); return copy(keys = keys - n, v = v + (n to x)) }

    // ---- Areas ----

    val shape: Shape get() = if (what.isEmpty()) Shape.RECT else Shape.valueOf(what)
    /** Its area as the mask of a node, which the picture knows how to show and to change. */
    fun layer(us: Long): Layer {
        val n = at(SHAPE, us).ifEmpty { REST }
        return Layer(shape = shape, cx = n[0], cy = n[1], rx = n[2], ry = n[3], angle = n[4], feather = 0f, outer = 0f, corners = n.drop(5).chunked(4).map { (x, y, h, g) -> Corner(x, y, h, g) })
    }
    fun layered(l: Layer, us: Long) = set(SHAPE, numbers(l), us)
    /** Changes the number of corners, which has to be the same in every key. */
    fun cornered(us: Long, f: (Layer) -> Layer): Tile = if (SHAPE !in keys) layered(f(layer(us)), us) else copy(keys = keys + (SHAPE to keys.getValue(SHAPE).each { n -> numbers(f(copy(keys = emptyMap(), v = mapOf(SHAPE to n)).layer(0))) }))

    /** Puts every key and every time at another place. */
    fun timed(f: (Long) -> Long) = if (keys.isEmpty() && strokes.all { it.from == Long.MIN_VALUE && it.to == Long.MAX_VALUE }) this else copy(
        keys = keys.mapValues { (_, a) -> Anim(a.keys.map { it.copy(us = f(it.us)) }.distinctBy { it.us }.sortedBy { it.us }) },
        strokes = strokes.map { s -> s.copy(from = if (s.from == Long.MIN_VALUE) s.from else f(s.from), to = if (s.to == Long.MAX_VALUE) s.to else f(s.to)) })

    /** Whether it looks different from one moment to the next, even when what comes in does not. */
    val moves get() = keys.isNotEmpty() || along != null || effect?.moves == true || title?.let { it.come != null || it.go != null || it.roll } == true || strokes.any { it.from != Long.MIN_VALUE || it.to != Long.MAX_VALUE }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind.name).put("ins", JSONArray(ins.map { it ?: JSONObject.NULL })).put("x", x.toDouble()).put("y", y.toDouble()).put("on", on)
        .put("name", name.ifEmpty { null }).put("what", what.ifEmpty { null }).put("title", title?.toJson()).put("track", if (track == 0) null else track)
        .put("v", if (v.isEmpty()) null else JSONObject().also { o -> v.forEach { (k, l) -> o.put(k, JSONArray(l.map { it.toDouble() })) } })
        .put("keys", if (keys.isEmpty()) null else JSONObject().also { o -> keys.forEach { (k, a) -> o.put(k, a.toJson()) } })
        .put("strokes", if (strokes.isEmpty()) null else JSONArray(strokes.map { it.toJson() }))
        .put("along", along?.let { JSONObject().put("tile", it.tile).put("use", it.use).put("since", it.since).put("still", it.still) })

    companion object {
        const val NEAR = 1500L
        /** Middle, half sizes, turn, and then the corners of an area. */
        const val SHAPE = "shape"
        val REST = listOf(.5f, .5f, .25f, .25f, 0f)
        fun numbers(l: Layer) = listOf(l.cx, l.cy, l.rx, l.ry, l.angle) + l.corners.flatMap { listOf(it.x, it.y, it.hx, it.hy) }

        fun fromJson(j: JSONObject) = Tile(j.getString("id"), Kind.valueOf(j.getString("kind")), j.getJSONArray("ins").let { a -> List(a.length()) { if (a.isNull(it)) null else a.getString(it) } }, j.getDouble("x").toFloat(), j.getDouble("y").toFloat(), j.getBoolean("on"),
            j.optString("name"), j.optJSONObject("v")?.let { o -> o.keys().asSequence().associateWith { floats(o.getJSONArray(it)) } } ?: emptyMap(), j.optJSONObject("keys")?.let { o -> o.keys().asSequence().associateWith { Anim.fromJson(o.getJSONArray(it)) } } ?: emptyMap(),
            j.optString("what"), j.optJSONObject("title")?.let(Title::fromJson), j.optJSONArray("strokes")?.let { a -> List(a.length()) { Stroke.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
            j.optInt("track"), j.optJSONObject("along")?.let { Along(it.getString("tile"), it.getInt("use"), it.getLong("since"), it.getBoolean("still")) })

        /** A new one with everything that it needs to begin with. */
        fun of(id: String, kind: Kind, what: String = ""): Tile {
            val t = Tile(id, kind, List(kind.slots.size) { null }, what = what)
            return when (kind) {
                Kind.TEXT -> t.copy(title = Title(listOf(Words("1", "Text", Style(weight = 600, size = .1f)))))
                Kind.MASK -> t.copy(v = mapOf(SHAPE to numbers(Layer(shape = Shape.RECT, cx = .5f, cy = .5f, rx = .25f, ry = .25f).shaped(t.shape))))
                Kind.TRACK -> t.copy(v = mapOf(SHAPE to listOf(.5f, .5f, .08f, .08f, 0f)))
                else -> t
            }
        }
    }
}

/** A wire that would make a tile wait for itself, and other things that do not work. */
class Knot(message: String) : Exception(message)

/** The composite of a clip: pictures that go through [tiles] until one leaves by the [Kind.OUT]. */
data class Comp(val tiles: List<Tile>, val on: Boolean = true) {
    private val by by lazy { tiles.associateBy { it.id } }
    operator fun get(id: String?) = if (id == null) null else by[id]
    val out get() = tiles.first { it.kind == Kind.OUT }
    fun free() = ((tiles.mapNotNull { it.id.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()
    fun change(id: String, f: (Tile) -> Tile) = copy(tiles = tiles.map { if (it.id == id) f(it) else it })
    /** The tiles that take the picture of this one, with the input that it goes to. */
    fun users(id: String) = tiles.flatMap { t -> t.ins.mapIndexedNotNull { i, x -> if (x == id) t to i else null } }

    /** What [id] is made of and itself, each after those that it needs. */
    fun order(id: String): List<Tile> {
        val done = LinkedHashMap<String, Tile>(); val open = HashSet<String>()
        fun visit(x: String) { val t = by[x] ?: return; if (x in done || !open.add(x)) return; t.ins.forEach { if (it != null) visit(it) }; done[x] = t }
        visit(id); return done.values.toList()
    }
    private fun needs(id: String, other: String) = order(id).any { it.id == other }

    /** Leads the picture of [from] into an input of [to], or takes away the wire that is there. */
    fun link(from: String?, to: String, slot: Int): Comp {
        if (from != null && needs(from, to)) throw Knot("That would go round in a circle.")
        return change(to) { t -> t.copy(ins = List(t.kind.slots.size) { if (it == slot) from else t.input(it) }) }
    }

    /** Adds a tile. Behind the tile [after] it goes in between that and what follows. */
    fun add(t: Tile, after: String? = null): Comp {
        val a = this[after]?.let { if (it.kind == Kind.OUT) this[it.input(0)] else it }
        var c = this
        // What has no picture coming in cannot stand in the middle of something.
        if (a != null && t.kind.ins.isNotEmpty()) {
            val to = users(a.id)
            c = c.copy(tiles = c.tiles + t.copy(ins = listOf<String?>(a.id) + t.ins.drop(1)))
            if (t.kind != Kind.TRACK) for ((u, i) in to) if (u.kind.ins.size > i || !u.kind.masked) c = c.change(u.id) { x -> x.copy(ins = x.ins.mapIndexed { k, o -> if (k == i) t.id else o }) }
        } else c = c.copy(tiles = c.tiles + t)
        // The first picture of all goes straight out.
        if (c.out.input(0) == null && t.kind != Kind.MASK && t.kind != Kind.TRACK) c = c.link(t.id, c.out.id, 0)
        return c
    }

    /** Adds a tile that is a picture of its own and lays it over the one behind the tile [on], or under it. Returns the name of the new Merge too. */
    fun lay(t: Tile, on: String, above: Boolean): Pair<Comp, String> {
        val a = this[on]!!.let { if (it.kind == Kind.OUT) this[it.input(0)] else it } ?: return add(t).let { it to t.id }
        val to = users(a.id); val m = maxOf(free().toInt(), t.id.toInt() + 1).toString()
        var c = copy(tiles = tiles + t + Tile.of(m, Kind.MERGE).copy(ins = if (above) listOf(a.id, t.id, null) else listOf(t.id, a.id, null)))
        for ((u, i) in to) if (u.kind != Kind.TRACK) c = c.change(u.id) { x -> x.copy(ins = x.ins.mapIndexed { k, o -> if (k == i) m else o }) }
        return c to m
    }

    /** Puts what is new since [old] beside what it belongs to, and moves aside what stands there. The others keep their places. */
    fun settled(old: Comp): Comp {
        var c = this
        fun touches(t: Tile) = t.ins.any { old[it] != null }
        for (t in tiles.filter { old[it.id] == null }.sortedBy { if (touches(it)) 0 else 1 }) {
            val before = t.ins.firstNotNullOfOrNull { i -> c[i]?.takeIf { x -> x.id in old.tiles.map { it.id } } }; val user = c.users(t.id).firstOrNull()?.first?.takeIf { old[it.id] != null }
            if (before != null && t.kind == Kind.TRACK) {
                var y = before.y - 1; while (c.tiles.any { it.id != t.id && kotlin.math.abs(it.x - before.x - 1) < .9f && kotlin.math.abs(it.y - y) < .9f }) y -= 1
                c = c.change(t.id) { it.copy(x = before.x + 1, y = y) }
            } else if (before != null) {
                val x = before.x + 1; val y = before.y
                // The whole row behind it makes room.
                if (c.tiles.any { it.id != t.id && kotlin.math.abs(it.x - x) < .9f && kotlin.math.abs(it.y - y) < .9f }) c = c.copy(tiles = c.tiles.map { if (it.id != t.id && it.x > x - .9f) it.copy(x = it.x + 1) else it })
                c = c.change(t.id) { it.copy(x = x, y = y) }
            } else {
                val next = user ?: c.users(t.id).firstOrNull()?.first; val x = next?.let { c[it.id]!!.x - 1 } ?: c.tiles.minOf { it.x }; var y = (next?.let { c[it.id]!!.y } ?: 0f) + 1
                while (c.tiles.any { it.id != t.id && kotlin.math.abs(it.x - x) < .9f && kotlin.math.abs(it.y - y) < .9f }) y += 1
                c = c.change(t.id) { it.copy(x = x, y = y) }
            }
        }
        return c
    }

    /** Takes tiles away. What came into one goes on to where it went. */
    fun without(ids: Set<String>): Comp {
        fun past(id: String?): String? { var x = id; while (x != null && x in ids) x = this[x]?.let { if (it.kind.ins.isEmpty()) null else it.input(0) }; return x }
        return copy(tiles = tiles.filter { it.id !in ids || it.kind == Kind.OUT }.map { t -> val n = t.ins.map(::past); val a = t.along?.takeIf { it.tile !in ids }; if (n == t.ins && a == t.along) t else t.copy(ins = n, along = a) })
    }

    /** Puts the tiles into columns by how far they are from the pictures that they start with. */
    fun tidy(): Comp {
        val deep = HashMap<String, Int>()
        for (t in tiles.flatMap { order(it.id) }.distinct()) deep[t.id] = (t.ins.mapNotNull { it?.let(deep::get) }.maxOrNull() ?: -1) + 1
        // What goes into something stands right before it.
        val last = deep.values.maxOrNull() ?: 0; val at = HashMap<String, Int>(); at[out.id] = last
        for (t in tiles.flatMap { order(it.id) }.distinct().reversed()) if (t.id != out.id) at[t.id] = users(t.id).minOfOrNull { (u, _) -> (at[u.id] ?: (deep.getValue(u.id))) - 1 } ?: deep.getValue(t.id)
        val taken = HashMap<Int, Float>(); val place = HashMap<String, Pair<Float, Float>>(); val low = at.values.minOrNull() ?: 0
        fun put(id: String, row: Float) { if (id in place) return; val t = this[id] ?: return; val c = at.getValue(id) - low; val y = maxOf(row, taken[c] ?: Float.NEGATIVE_INFINITY); taken[c] = y + 1; place[id] = c.toFloat() to y
            t.ins.filterNotNull().forEachIndexed { i, x -> put(x, y + i) } }
        put(out.id, 0f); tiles.forEach { t -> if (t.id !in place) put(t.id, (place.values.maxOfOrNull { it.second } ?: -1f) + 1) }
        return copy(tiles = tiles.map { t -> val (x, y) = place.getValue(t.id); t.copy(x = x, y = y) })
    }

    val tracks get() = tiles.mapNotNull { t -> t.track.takeIf { it != 0 } }
    fun timed(f: (Long) -> Long) = copy(tiles = tiles.map { it.timed(f) })
    /** Without what only belongs to the clip that it was made for. Times then count from [us], where the clip starts. */
    fun template(us: Long) = timed { it - us }.let { c -> c.copy(tiles = c.tiles.map { it.copy(track = 0, along = it.along?.copy(since = 0)) }) }
    fun of(us: Long) = timed { it + us }

    /** Some of the tiles as a group that can be put into other composites, with the wires among them. */
    fun part(ids: Set<String>) = Comp(tiles.filter { it.id in ids && it.kind != Kind.OUT }.map { t -> t.copy(ins = t.ins.map { i -> i?.takeIf { it in ids } }, along = t.along?.takeIf { it.tile in ids }) })
    /** Puts the tiles of a group in, under numbers of their own, behind the tile [after]. Returns what they are called now. */
    fun insert(p: Comp, after: String?): Pair<Comp, Set<String>> {
        var n = free().toInt(); val new = p.tiles.associate { it.id to (n++).toString() }
        val right = (tiles.maxOfOrNull { it.y } ?: 0f) + 1; val top = p.tiles.minOfOrNull { it.y } ?: 0f
        val all = p.tiles.map { t -> t.copy(id = new.getValue(t.id), ins = t.ins.map { i -> i?.let(new::get) }, along = t.along?.let { a -> a.copy(tile = new.getValue(a.tile)) }, y = t.y - top + right) }
        var c = copy(tiles = tiles + all)
        val a = this[after]?.let { if (it.kind == Kind.OUT) this[it.input(0)] else it } ?: return c to new.values.toSet()
        // The picture before goes into the first open input, and the last of the group goes where that went.
        val first = all.firstOrNull { t -> t.kind.ins.isNotEmpty() && t.input(0) == null }; val last = all.lastOrNull { t -> t.kind != Kind.MASK && t.kind != Kind.TRACK && all.none { t.id in it.ins } }
        if (first != null && last != null) { val to = users(a.id); c = c.link(a.id, first.id, 0); for ((u, i) in to) c = c.link(last.id, u.id, i) }
        return c to new.values.toSet()
    }

    fun toJson(): JSONObject = JSONObject().put("on", on).put("tiles", JSONArray(tiles.map { it.toJson() }))

    companion object {
        fun fromJson(j: JSONObject) = Comp(j.getJSONArray("tiles").let { a -> List(a.length()) { Tile.fromJson(a.getJSONObject(it)) } }, j.getBoolean("on"))
        /** One that changes nothing. */
        fun plain() = Comp(listOf(Tile.of("1", Kind.IN), Tile.of("2", Kind.OUT).copy(ins = listOf("1"), x = 1f)))
        /** One that lays the tracks of a compound clip over each other. */
        fun layers(rows: List<Int>): Comp {
            if (rows.size < 2) return plain()
            var c = Comp(rows.mapIndexed { i, r -> Tile.of("${i + 1}", Kind.IN).copy(v = mapOf("row" to listOf(r.toFloat()))) } + Tile.of("${rows.size + 1}", Kind.OUT)); var last = "1"
            for (i in 1 until rows.size) { val id = c.free(); c = c.copy(tiles = c.tiles + Tile.of(id, Kind.MERGE).copy(ins = listOf(last, "${i + 1}", null))); last = id }
            return c.link(last, c.out.id, 0).tidy()
        }
    }
}

/** Composites to start from. */
val STARTS: List<Pair<String, Comp>> get() {
    fun t(id: String, k: Kind, vararg ins: String?, what: String = "", v: Map<String, List<Float>> = emptyMap()) = Tile.of(id, k, what).let { t -> t.copy(ins = List(k.slots.size) { ins.getOrNull(it) }, v = t.v + v) }
    fun text(words: String, y: Float, size: Float) = Title(listOf(Words("1", words, Style(weight = 700, size = size, shadow = .5f), y = y)))
    return listOf(
        "Green screen" to Comp(listOf(t("1", Kind.IN), t("2", Kind.PLATE, "1"), t("3", Kind.CHROMA, "1", "2"), t("4", Kind.OUT, "3"))),
        "Green screen on a color" to Comp(listOf(t("1", Kind.IN), t("2", Kind.CHROMA, "1"), t("3", Kind.BACK, v = mapOf("fill" to listOf(2f), "a" to listOf(.25f, .3f, .4f), "b" to listOf(.05f, .06f, .09f))), t("4", Kind.MERGE, "3", "2"), t("5", Kind.OUT, "4"))),
        "Text behind someone" to Comp(listOf(t("1", Kind.IN), t("2", Kind.TEXT).copy(title = text("BEHIND", .35f, .28f)), t("3", Kind.MERGE, "1", "2"), t("4", Kind.MASK, what = "CURVE"), t("5", Kind.CUT, "1", "4"), t("6", Kind.MERGE, "3", "5"), t("7", Kind.OUT, "6"))),
        "Label that goes along" to Comp(listOf(t("1", Kind.IN), t("2", Kind.TRACK, "1"), t("3", Kind.TEXT).copy(title = text("Label", .4f, .06f), along = Along("2")), t("4", Kind.MERGE, "1", "3"), t("5", Kind.OUT, "4"))),
        "Picture in a shape" to Comp(listOf(t("1", Kind.IN), t("2", Kind.MASK, what = "ELLIPSE"), t("3", Kind.CUT, "1", "2"), t("4", Kind.OUT, "3"))),
        "Glow over the picture" to Comp(listOf(t("1", Kind.IN), t("2", Kind.LUMA, "1", v = mapOf("low" to listOf(.75f))), t("3", Kind.BLUR, "2", v = mapOf("size" to listOf(.05f))), t("4", Kind.MERGE, "1", "3", v = mapOf("blend" to listOf(2f), "strength" to listOf(.7f))), t("5", Kind.OUT, "4"))),
    ).map { (n, c) -> n to c.tidy() }
}
