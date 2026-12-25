package app.frame.color

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/** A colour wheel: puck position inside the unit circle plus the master slider. */
data class Wheel(val x: Float = 0f, val y: Float = 0f, val master: Float = 0f) {
    /** Colour push per channel. Red sits at 100 degrees and green at 220, as on a vectorscope. */
    fun rgb(color: Float, m: Float) = FloatArray(3) { k ->
        val a = (100 + 120 * k) * PI / 180
        master * m + color * (x * cos(a) + y * sin(a)).toFloat()
    }
}

/** Curve through sorted control points in 0..1, monotone cubic so it never overshoots. */
data class Curve(val points: List<Pair<Float, Float>> = listOf(0f to 0f, 1f to 1f)) {
    fun sample(n: Int): FloatArray {
        val p = points
        val s = FloatArray(p.size - 1) { (p[it + 1].second - p[it].second) / (p[it + 1].first - p[it].first) }
        val t = FloatArray(p.size) {
            when {
                it == 0 -> s[0]
                it == p.size - 1 -> s[it - 1]
                s[it - 1] * s[it] <= 0 -> 0f
                else -> 2 * s[it - 1] * s[it] / (s[it - 1] + s[it])
            }
        }
        var k = 0
        return FloatArray(n) {
            val x = it / (n - 1f)
            while (k < p.size - 2 && x > p[k + 1].first) k++
            val (x0, y0) = p[k]
            val (x1, y1) = p[k + 1]
            if (x <= x0) y0 else if (x >= x1) y1 else {
                val h = x1 - x0
                val u = (x - x0) / h
                val v = 1 - u
                y0 * (1 + 2 * u) * v * v + t[k] * h * u * v * v + y1 * u * u * (3 - 2 * u) - t[k + 1] * h * u * u * v
            }
        }
    }
}

/** A curve around the colour circle: the ends join up, and 0.5 means no change. */
fun Curve.sampleAround(n: Int): FloatArray {
    val p = points
    val all = p.takeLast(2).map { it.first - 1 to it.second } + p + p.take(2).map { it.first + 1 to it.second }
    val lo = all.first().first
    val span = all.last().first - lo
    val s = Curve(all.map { (it.first - lo) / span to it.second }).sample(n * 4)
    return FloatArray(n) {
        val x = (it / n.toFloat() - lo) / span * (s.size - 1)
        val i = x.toInt().coerceIn(0, s.size - 2)
        s[i] + (s[i + 1] - s[i]) * (x - i)
    }
}

val FLAT = Curve(List(6) { (it / 6f + 1 / 24f) to .5f })

/** What happens after the last node. [SCREEN] is the usual one, [REC709] that of versions 0.5.2 to 0.9.4 and [FILMIC] the one before. The order is the shader's. */
enum class Look { FILMIC, LOG, LUT, REC709, SCREEN }
enum class Shape(val label: String) { NONE("Everything"), ELLIPSE("Oval"), RECT("Box"), GRADIENT("Gradient"), POLYGON("Polygon"), CURVE("Curve"),
    /** A person or thing that the mask follows. */
    SUBJECT("Subject");
    /** Drawn from points instead of a formula. */
    val free get() = this == POLYGON || this == CURVE
}
/** What a color key goes by: hue, saturation and brightness; red, green and blue; or how close a color is to those that were tapped. */
enum class KeyKind(val label: String) { HSL("Hue, sat, light"), RGB("Red, green, blue"), COLORS("Tapped colors") }

/** A color that was tapped: its brightness and its place on the color circle. [take] is false for one that the key leaves out. */
data class Tapped(val light: Float, val x: Float, val y: Float, val take: Boolean = true)

/** A corner of a free shape, in units of its size around its center, with a handle that bends the line on both sides. */
data class Corner(val x: Float, val y: Float, val hx: Float = 0f, val hy: Float = 0f)

/**
 * A correction limited to part of the picture: a colour key, a shape, or both together.
 * Hue runs 0..1 around the vectorscope, positions are fractions of the picture and sizes are fractions of its height.
 */
data class Layer(
    val key: Boolean = false, val hue: Float = .3f, val hueWidth: Float = .06f, val satLo: Float = .02f, val satHi: Float = 1f,
    val lumLo: Float = 0f, val lumHi: Float = 1f, val soft: Float = .3f,
    val shape: Shape = Shape.ELLIPSE, val cx: Float = .5f, val cy: Float = .5f, val rx: Float = .3f, val ry: Float = .3f,
    /** [feather] softens the edge inward and [outer] outward. */
    val angle: Float = 0f, val feather: Float = .3f, val invert: Boolean = false,
    val exposure: Float = 0f, val contrast: Float = 1f, val saturation: Float = 1f, val hueShift: Float = 0f, val push: Wheel = Wheel(),
    val outer: Float = feather, val kind: KeyKind = KeyKind.HSL,
    /** Lowest and highest red, green and blue. */
    val rgb: List<Float> = ANY,
    /** Cleaning of the key: what counts as nothing, what counts as all, softening, growing or shrinking, and taking specks away. */
    val cleanBlack: Float = 0f, val cleanWhite: Float = 0f, val blur: Float = 0f, val grow: Float = 0f, val denoise: Float = 0f,
    val reach: Float = .3f, val colors: List<Tapped> = emptyList(), val corners: List<Corner> = emptyList(),
    /** Which of the clip's subjects a mask of that kind follows, how closely it keeps to the edges in the picture, growing or shrinking, softening, and how much of a flicker is taken away. */
    val subject: Int = 0, val refine: Float = 1f, val swell: Float = 0f, val soften: Float = 0f, val steady: Float = 0f,
    /** The movement that the window goes along with, or 0, and which parts of it. The window's place is then the one it had where that started. */
    val track: Int = 0, val use: Int = app.frame.motion.Motion.FLAT,
    /** How far from the outline of a subject to look for loose strands of hair. */
    val hair: Float = .5f,
    /** Takes in places where the model is not quite sure of the subject, or leaves out some where it is, from -1 to 1. Until 0.9.4 this was 0. */
    val more: Float = .25f,
    /** This is no mask of its own but a spot of the subject mask with the same [subject] number: 1 adds its area to that mask, and -1 cuts it out. */
    val spot: Int = 0,
) {
    /** For a spot that goes by color: how far around its outline it reaches, in heights of the picture, because its place is never quite right. */
    val halo get() = (maxOf(rx, ry) * .3f).coerceIn(.008f, .025f)
    /** The spot takes only what has the colors of the subject, or cuts only what has not. */
    val byColor get() = spot != 0 && refine > 0
    /** Whether the other mask [l] is a spot of this one. */
    fun has(l: Layer) = shape == Shape.SUBJECT && spot == 0 && l.spot != 0 && l.subject == subject
    /** The key needs passes of its own. */
    val finesse get() = key && (cleanBlack > 0 || cleanWhite > 0 || blur > 0 || grow != 0f || denoise > 0)

    internal fun numbers() = floatArrayOf(if (key) 1f else 0f, hue, hueWidth, satLo, satHi, lumLo, lumHi, soft, shape.ordinal.toFloat(), cx, cy, rx, ry,
        angle, feather, if (invert) 1f else 0f, exposure, contrast, saturation, hueShift, push.x, push.y, push.master,
        outer, kind.ordinal.toFloat(), *rgb.toFloatArray(), cleanBlack, cleanWhite, blur, grow, denoise, reach, colors.size.toFloat(), subject.toFloat(), refine, swell, soften, steady, track.toFloat(), use.toFloat(), hair, more, spot.toFloat(),
        *colors.flatMap { listOf(it.light, it.x, it.y, if (it.take) 1f else 0f) }.toFloatArray(), *corners.flatMap { listOf(it.x, it.y, it.hx, it.hy) }.toFloatArray())

    /** The outline of a free shape as short straight lines, in the shape's own units. */
    fun outline(): List<Pair<Float, Float>> = if (shape == Shape.POLYGON) corners.map { it.x to it.y } else corners.indices.flatMap { i ->
        val a = corners[i]; val b = corners[(i + 1) % corners.size]
        List(BEND) { k -> val t = k / BEND.toFloat(); val u = 1 - t
            fun at(p: Float, h: Float, g: Float, q: Float) = u * u * u * p + 3 * u * u * t * (p + h) + 3 * u * t * t * (q - g) + t * t * t * q
            at(a.x, a.hx, b.hx, b.x) to at(a.y, a.hy, b.hy, b.y) }
    }

    /** The shape [s], with corners to start from when it needs them. */
    fun shaped(s: Shape): Layer = copy(shape = s, corners = if (!s.free) corners else if (corners.isEmpty()) START else corners).let { l -> if (s == Shape.CURVE && l.corners.all { it.hx == 0f && it.hy == 0f }) l.rounded() else l }

    /** Handles along the line between the neighbours, for a smooth way through all corners. */
    private fun rounded() = copy(corners = corners.mapIndexed { i, c -> val a = corners[(i + corners.size - 1) % corners.size]; val b = corners[(i + 1) % corners.size]; c.copy(hx = (b.x - a.x) * .19f, hy = (b.y - a.y) * .19f) })

    /** A new corner in the middle of the line after corner [i]. The outline hardly changes. */
    fun split(i: Int): Layer {
        if (corners.size >= CORNERS || i !in corners.indices) return this
        val j = (i + 1) % corners.size; val a = corners[i]; val b = corners[j]
        if (shape == Shape.POLYGON) return copy(corners = corners.toMutableList().also { it.add(i + 1, Corner((a.x + b.x) / 2, (a.y + b.y) / 2)) })
        // Halving a Bezier curve. The handles are the same on both sides of a corner, so the new neighbours keep theirs.
        fun mid(p: Float, h: Float, g: Float, q: Float) = (p + 3 * (p + h) + 3 * (q - g) + q) / 8
        fun way(p: Float, h: Float, g: Float, q: Float) = ((q - g + q) - (p + p + h)) / 8
        return copy(corners = corners.toMutableList().also { it.add(i + 1, Corner(mid(a.x, a.hx, b.hx, b.x), mid(a.y, a.hy, b.hy, b.y), way(a.x, a.hx, b.hx, b.x), way(a.y, a.hy, b.hy, b.y))) })
    }
    fun cut(i: Int) = if (corners.size <= 3) this else copy(corners = corners.filterIndexed { k, _ -> k != i })

    companion object {
        const val MAX = 4
        /** A spot along a loop that a finger drew: places in shares of a picture that is [aspect] times as wide as high. Null when it is hardly more than a dot. */
        fun loop(way: List<Pair<Float, Float>>, aspect: Double, subject: Int, spot: Int): Layer? {
            var p = way.map { (x, y) -> x * aspect to y.toDouble() }
            fun far(a: Pair<Double, Double>, b: Pair<Double, Double>) = hypot(a.first - b.first, a.second - b.second)
            if (p.size < 4) return null
            // A finger often goes on past the place where it began. What is over is left out.
            val q = p.size / 4; val (i, j) = (0..q).flatMap { i -> (p.size - 1 - q until p.size).map { i to it } }.minBy { (i, j) -> far(p[i], p[j]) + .0005 * (i + p.size - 1 - j) }
            p = p.subList(i, j + 1)
            val steps = p.indices.map { far(p[it], p[(it + 1) % p.size]) }; val long = steps.sum()
            if (long < .04) return null
            val even = List(LOOP) { n -> var d = long * n / LOOP; var k = 0; while (k < p.size - 1 && d > steps[k]) d -= steps[k++]; val a = p[k]; val b = p[(k + 1) % p.size]; val t = if (steps[k] > 0) d / steps[k] else 0.0; a.first + (b.first - a.first) * t to a.second + (b.second - a.second) * t }
            val x0 = even.minOf { it.first }; val x1 = even.maxOf { it.first }; val y0 = even.minOf { it.second }; val y1 = even.maxOf { it.second }
            val cx = (x0 + x1) / 2; val cy = (y0 + y1) / 2; val rx = maxOf((x1 - x0) / 2, .004); val ry = maxOf((y1 - y0) / 2, .004)
            val soft = (minOf(rx, ry) * .3).coerceAtMost(.02).toFloat()
            return Layer(shape = Shape.CURVE, cx = (cx / aspect).toFloat(), cy = cy.toFloat(), rx = rx.toFloat(), ry = ry.toFloat(), feather = soft, outer = soft, subject = subject, spot = spot, hair = 0f, more = 0f, steady = .5f,
                corners = even.map { (x, y) -> Corner(((x - cx) / rx).toFloat(), ((y - cy) / ry).toFloat()) }).rounded()
        }
        /** Corners of a loop drawn by hand. */
        private const val LOOP = 12
        /** Most corners of a free shape, most tapped colors, and lines for each bend. */
        const val CORNERS = 16; const val COLORS = 8; const val BEND = 8
        val ANY = listOf(0f, 1f, 0f, 1f, 0f, 1f)
        private val START = List(6) { i -> val a = i * PI / 3; Corner(cos(a).toFloat(), sin(a).toFloat()) }
        /** Until project format 6 a mask had only the first 23 numbers, and one softness for both sides. */
        internal fun of(n: FloatArray): Layer {
            val l = Layer(n[0] > 0, n[1], n[2], n[3], n[4], n[5], n[6], n[7], Shape.entries[n[8].toInt()], n[9], n[10], n[11], n[12],
                n[13], n[14], n[15] > 0, n[16], n[17], n[18], n[19], Wheel(n[20], n[21], n[22]))
            if (n.size < 38) return l
            // Colors and corners are four numbers each, so what is left over tells how many come in front of them: 38 in
            // project format 7, 43 in format 8, 45 in format 9 and 48 since. Before format 12 the last of those was always 0.
            val front = when (n.size % 4) { 2 -> 38; 3 -> 43; 1 -> 45; else -> 48 }
            val rest = n.drop(front); val k = (n[37].toInt() * 4).coerceIn(0, rest.size)
            return (if (front > 38) l.copy(subject = n[38].toInt(), refine = n[39], swell = n[40], soften = n[41], steady = n[42]) else l).let { if (front > 43) it.copy(track = n[43].toInt(), use = n[44].toInt()) else it }.let { if (front > 45) it.copy(hair = n[45], more = n[46], spot = n[47].toInt()) else if (it.shape == Shape.SUBJECT) it.copy(more = 0f) else it }.copy(outer = n[23], kind = KeyKind.entries[n[24].toInt()], rgb = n.slice(25..30), cleanBlack = n[31], cleanWhite = n[32], blur = n[33], grow = n[34], denoise = n[35], reach = n[36],
                colors = rest.take(k).chunked(4) { Tapped(it[0], it[1], it[2], it[3] > .5f) }, corners = rest.drop(k).chunked(4) { Corner(it[0], it[1], it[2], it[3]) })
        }
    }
}

data class Grade(
    val lift: Wheel = Wheel(), val gamma: Wheel = Wheel(), val gain: Wheel = Wheel(), val offset: Wheel = Wheel(),
    val exposure: Float = 0f, val temp: Float = 0f, val tint: Float = 0f,
    val contrast: Float = 1f, val pivot: Float = SLog3.GREY, val saturation: Float = 1f,
    val shadows: Float = 0f, val highlights: Float = 0f,
    /** Master, red, green, blue. */
    val curves: List<Curve> = List(4) { Curve() },
    /** Hue against hue, saturation and brightness. */
    val hueCurves: List<Curve> = List(3) { FLAT },
    val layers: List<Layer> = emptyList(),
    val more: More = More.NONE,
) {
    /** True when this grade leaves the picture alone, so it need not be drawn. */
    val neutral get() = this == NONE

    fun toJson(): JSONObject = JSONObject().apply {
        listOf("lift" to lift, "gamma" to gamma, "gain" to gain, "offset" to offset).forEach { (n, w) ->
            put(n, JSONArray(listOf(w.x.toDouble(), w.y.toDouble(), w.master.toDouble())))
        }
        listOf("exposure" to exposure, "temp" to temp, "tint" to tint, "contrast" to contrast, "pivot" to pivot,
            "saturation" to saturation, "shadows" to shadows, "highlights" to highlights)
            .forEach { (n, v) -> put(n, v.toDouble()) }
        fun of(l: List<Curve>) = JSONArray(l.map { c -> JSONArray(c.points.flatMap { listOf(it.first.toDouble(), it.second.toDouble()) }) })
        put("curves", of(curves)); put("hueCurves", of(hueCurves))
        if (more != More.NONE) put("more", more.toJson())
        put("layers", JSONArray(layers.map { l -> JSONArray(l.numbers().map { it.toDouble() }) }))
    }

    companion object {
        private val NONE = Grade()

        fun fromJson(j: JSONObject): Grade {
            val d = Grade()
            fun w(n: String) = j.optJSONArray(n)?.let { Wheel(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat()) } ?: Wheel()
            fun f(n: String, v: Float) = j.optDouble(n, v.toDouble()).toFloat()
            fun curves(n: String, d: List<Curve>) = j.optJSONArray(n)?.let { a ->
                List(a.length()) { i -> a.getJSONArray(i).let { c -> Curve(List(c.length() / 2) { c.getDouble(it * 2).toFloat() to c.getDouble(it * 2 + 1).toFloat() }) } }
            } ?: d
            val layers = j.optJSONArray("layers")?.let { a -> List(a.length()) { i -> a.getJSONArray(i).let { l -> Layer.of(FloatArray(l.length()) { l.getDouble(it).toFloat() }) } } }
            return Grade(
                w("lift"), w("gamma"), w("gain"), w("offset"),
                f("exposure", 0f), f("temp", 0f), f("tint", 0f), f("contrast", 1f), f("pivot", d.pivot), f("saturation", 1f),
                f("shadows", 0f), f("highlights", 0f), curves("curves", d.curves), curves("hueCurves", d.hueCurves), layers ?: emptyList(), j.optJSONObject("more")?.let(More::fromJson) ?: More.NONE,
            )
        }
    }
}

/** The numbers the grading shader needs, worked out once per change. The node gets its picture in the color space [space]. */
class GradeParams(g: Grade, val space: Log = Log.SLOG3_CINE) {
    /** White balance and exposure, in linear light. */
    val lin: Mat3 = run {
        val wb = whiteBalance(g.temp.toDouble(), g.tint.toDouble())
        val m = space.gamut.toXyz.inverse() * wb * space.gamut.toXyz
        Mat3(DoubleArray(9) { m.m[it] * 2.0.pow(g.exposure.toDouble()) })
    }
    /** The code of black, around which the wheels work. */
    val black = maxOf(0.0, space.encode(0.0)).toFloat()
    val linOn = g.temp != 0f || g.tint != 0f || g.exposure != 0f
    val lift = g.lift.rgb(.15f, .3f)
    val gamma = g.gamma.rgb(.4f, 1f).map { 2f.pow(-it) }.toFloatArray()
    val gain = g.gain.rgb(.3f, 1f).map { 2f.pow(it) }.toFloatArray()
    val offset = g.offset.rgb(.1f, .3f)
    val contrast = g.contrast
    val pivot = g.pivot
    val saturation = g.saturation
    val shadows = g.shadows
    val highlights = g.highlights

    /** RGBA rows of [CURVE_SIZE] texels: the master curve followed by each channel's own curve. */
    val curves: FloatArray by lazy {
        val s = g.curves.map { it.sample(CURVE_SIZE) }
        fun at(c: FloatArray, x: Float): Float {
            val p = x.coerceIn(0f, 1f) * (CURVE_SIZE - 1)
            val i = p.toInt().coerceAtMost(CURVE_SIZE - 2)
            return c[i] + (c[i + 1] - c[i]) * (p - i)
        }
        FloatArray(CURVE_SIZE * 4) { if (it % 4 == 3) 1f else at(s[1 + it % 4], s[0][it / 4]) }
    }

    /** RGBA rows: hue turn (0..1 is a full circle), saturation gain and brightness change, by hue. */
    val hue: FloatArray by lazy {
        val s = g.hueCurves.map { it.sampleAround(CURVE_SIZE) }
        FloatArray(CURVE_SIZE * 4) { val v = if (it % 4 == 3) 0f else s[it % 4][it / 4]; when (it % 4) { 0 -> (v - .5f) / 3; 1 -> v * 2; 2 -> (v - .5f) * .4f; else -> 1f } }
    }
    val hueOn = g.hueCurves.any { c -> c.points.any { !near(it.second, .5f) } }

    // Shader arrays, four numbers per layer.
    private fun pack(g: Grade, f: (Layer) -> List<Float>) = FloatArray(Layer.MAX * 4).also { a -> g.layers.take(Layer.MAX).forEachIndexed { i, l -> f(l).forEachIndexed { k, v -> a[i * 4 + k] = v } } }
    val layers = g.layers.size.coerceAtMost(Layer.MAX)
    val keyA = pack(g) { listOf(it.hue, it.hueWidth, it.soft, if (it.key) 1f + it.kind.ordinal else 0f) }
    val keyB = pack(g) { listOf(it.satLo, it.satHi, it.lumLo, it.lumHi) }
    val shapeA = pack(g) { listOf(it.cx, it.cy, it.rx.coerceAtLeast(.001f), it.ry.coerceAtLeast(.001f)) }
    val shapeB = pack(g) { listOf(it.angle, it.feather, it.shape.ordinal.toFloat(), if (it.spot != 0) it.halo else if (it.invert) 1f else 0f) }
    /** Softness outward, whether the key was cleaned in passes of its own, and how many colors were tapped and how close they have to be. */
    val shapeC = pack(g) { listOf(it.outer, if (it.finesse) 1f else 0f, minOf(it.colors.size, Layer.COLORS).toFloat(), it.reach * .4f) }
    val rgbLo = pack(g) { listOf(it.rgb[0], it.rgb[2], it.rgb[4]) }
    val rgbHi = pack(g) { listOf(it.rgb[1], it.rgb[3], it.rgb[5]) }
    val colors = FloatArray(Layer.MAX * Layer.COLORS * 4).also { a -> g.layers.take(Layer.MAX).forEachIndexed { i, l -> l.colors.take(Layer.COLORS).forEachIndexed { k, c -> listOf(c.light, c.x, c.y, if (c.take) 1f else -1f).forEachIndexed { q, v -> a[(i * Layer.COLORS + k) * 4 + q] = v } } } }
    /** Null when the node uses none of the tools of [More] and only simple masks, which is less work for the phone. */
    val more = if (g.more != More.NONE || g.layers.any { it.finesse || it.shape.ordinal > Shape.GRADIENT.ordinal || it.key && it.kind != KeyKind.HSL }) MoreParams(g.more, space) else null
    val adjustA = pack(g) { listOf(it.exposure * STOP, it.contrast, it.saturation, it.hueShift) }
    /** For a spot, the last number names the masks that it belongs to, one bit each and one that is always there, below 0 when it cuts. */
    val adjustB = pack(g) { l -> l.push.rgb(.1f, .3f).toList() + if (l.spot == 0) 0f else l.spot.coerceIn(-1, 1) * (16f + g.layers.take(Layer.MAX).withIndex().filter { (_, o) -> o.has(l) }.sumOf { (i, _) -> 1 shl i }) }

    companion object {
        const val CURVE_SIZE = 1024
        /** One stop in S-Log3 code, away from the toe. */
        const val STOP = .076949f
    }
}

/** True when two floats are close enough to treat a control as untouched. */
fun near(a: Float, b: Float) = abs(a - b) < 1e-4f
