package app.frame

import app.frame.color.Ease
import org.json.JSONArray
import org.json.JSONObject

enum class Side(val label: String) { LEFT("Left"), MIDDLE("Centered"), RIGHT("Right") }
/** Which part of a block of text stays where it was put, when there is more or less of it. */
enum class Anchor(val label: String) { TOP("Grows down"), MIDDLE("Grows both ways"), BOTTOM("Grows up") }
enum class Backing(val label: String) { NONE("None"), LINES("Each line"), BLOCK("Box"), BAR("Bar beside") }

/** How text looks. Lengths are shares of the frame's shorter side, or of the text's [size] where that says so. Colors are 0xRRGGBB. */
data class Style(
    /** Empty for the phone's usual one, see [app.frame.text.Fonts]. */
    val font: String = "", val weight: Int = 500, val italic: Boolean = false, val under: Boolean = false, val size: Float = .1f,
    val color: Int = 0xFFFFFF, /** Another color to change into, along [angle]. */ val second: Int? = null, val angle: Float = 90f,
    /** Between letters, in shares of the size, and from line to line as a multiple of the usual. */
    val spacing: Float = 0f, val leading: Float = 1f, val side: Side = Side.MIDDLE,
    val stroke: Float = 0f, val strokeColor: Int = 0,
    val shadow: Float = 0f, val shadowColor: Int = 0, val shadowSoft: Float = .08f, val shadowFar: Float = .05f,
    val backing: Backing = Backing.NONE, val backColor: Int = 0, val backShow: Float = .6f, val backRoom: Float = .25f, val backRound: Float = .15f,
) {
    fun toJson(): JSONObject = JSONObject().put("font", font).put("weight", weight).put("italic", italic).put("under", under).put("size", size.toDouble()).put("color", color).put("second", second).put("angle", angle.toDouble())
        .put("spacing", spacing.toDouble()).put("leading", leading.toDouble()).put("side", side.name).put("stroke", stroke.toDouble()).put("strokeColor", strokeColor)
        .put("shadow", shadow.toDouble()).put("shadowColor", shadowColor).put("shadowSoft", shadowSoft.toDouble()).put("shadowFar", shadowFar.toDouble())
        .put("backing", backing.name).put("backColor", backColor).put("backShow", backShow.toDouble()).put("backRoom", backRoom.toDouble()).put("backRound", backRound.toDouble())

    companion object {
        fun fromJson(j: JSONObject): Style { fun f(n: String) = j.getDouble(n).toFloat()
            return Style(j.getString("font"), j.getInt("weight"), j.getBoolean("italic"), j.getBoolean("under"), f("size"), j.getInt("color"), if (j.has("second")) j.getInt("second") else null, f("angle"), f("spacing"), f("leading"), Side.valueOf(j.getString("side")),
                f("stroke"), j.getInt("strokeColor"), f("shadow"), j.getInt("shadowColor"), f("shadowSoft"), f("shadowFar"), Backing.valueOf(j.getString("backing")), j.getInt("backColor"), f("backShow"), f("backRoom"), f("backRound")) }
    }
}

/** What some letters have of their own. Null is what the rest has. [size] multiplies theirs. */
data class Dress(val from: Int, val to: Int, val color: Int? = null, val weight: Int? = null, val italic: Boolean? = null, val under: Boolean? = null, val size: Float? = null, val font: String? = null) {
    val plain get() = color == null && weight == null && italic == null && under == null && size == null && font == null
    fun toJson(): JSONObject = JSONObject().put("from", from).put("to", to).put("color", color).put("weight", weight).put("italic", italic).put("under", under).put("size", size?.toDouble()).put("font", font)
    companion object { fun fromJson(j: JSONObject): Dress { fun has(n: String) = j.has(n)
        return Dress(j.getInt("from"), j.getInt("to"), if (has("color")) j.getInt("color") else null, if (has("weight")) j.getInt("weight") else null, if (has("italic")) j.getBoolean("italic") else null, if (has("under")) j.getBoolean("under") else null,
            if (has("size")) j.getDouble("size").toFloat() else null, if (has("font")) j.getString("font") else null) } }
}

/** One block of text. [x] and [y] are where its middle, or the edge that it is held at, lies in the frame, and [width] is what a line may take of the frame. */
data class Words(
    val id: String, val words: String, val style: Style = Style(), val spans: List<Dress> = emptyList(), val x: Float = .5f, val y: Float = .5f, val width: Float = .9f, val hold: Anchor = Anchor.MIDDLE,
    val turn: Float = 0f, /** Runs along a part of a circle: 1 is half of one with the middle on top, -1 the other way up. */ val bend: Float = 0f,
) {
    /** Changes the letters from [a] until [b], or without those the whole block. */
    fun dressed(a: Int, b: Int, f: (Dress) -> Dress): Words {
        if (b <= a) return this
        val cuts = (spans.flatMap { listOf(it.from, it.to) } + a + b).filter { it in 0..words.length }.distinct().sorted()
        val new = cuts.zipWithNext().mapNotNull { (p, q) -> val old = spans.firstOrNull { it.from <= p && it.to >= q } ?: Dress(p, q); (if (p >= a && q <= b) f(old) else old).copy(from = p, to = q).takeIf { !it.plain } }
        // Neighbours that look the same are one.
        return copy(spans = new.fold(ArrayList<Dress>()) { l, d -> val e = l.lastOrNull(); if (e != null && e.to == d.from && e.copy(from = 0, to = 0) == d.copy(from = 0, to = 0)) l[l.size - 1] = e.copy(to = d.to) else l += d; l })
    }
    fun dressAt(i: Int) = spans.firstOrNull { i >= it.from && i < it.to } ?: Dress(i, i + 1)

    /** Other words. What was before and after the place that changed keeps its looks. */
    fun written(new: String): Words {
        if (new == words) return this
        val a = words.commonPrefixWith(new).length; val z = words.substring(a).commonSuffixWith(new.substring(a)).length
        val end = words.length - z; val by = new.length - words.length
        fun move(i: Int) = if (i <= a) i else if (i >= end) i + by else a
        return copy(words = new, spans = spans.map { d -> d.copy(from = if (d.from in (a + 1) until end) a else move(d.from), to = if (d.to >= end && d.from <= a && end > a) d.to + by else if (d.to == a && end == a) d.to + by else move(d.to)) }.map { it.copy(from = it.from.coerceIn(0, new.length), to = it.to.coerceIn(0, new.length)) }.filter { it.to > it.from })
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("words", words).put("style", style.toJson()).put("spans", JSONArray(spans.map { it.toJson() })).put("x", x.toDouble()).put("y", y.toDouble()).put("width", width.toDouble()).put("hold", hold.name).put("turn", turn.toDouble()).put("bend", bend.toDouble())
    companion object {
        fun fromJson(j: JSONObject) = Words(j.getString("id"), j.getString("words"), Style.fromJson(j.getJSONObject("style")), j.getJSONArray("spans").let { a -> List(a.length()) { Dress.fromJson(a.getJSONObject(it)) } },
            j.getDouble("x").toFloat(), j.getDouble("y").toFloat(), j.getDouble("width").toFloat(), Anchor.valueOf(j.getString("hold")), j.getDouble("turn").toFloat(), j.getDouble("bend").toFloat())
    }
}

/** What text does while it comes or goes. */
enum class Act(val label: String) { FADE("Fade"), RISE("Rise"), FALL("Drop"), LEFT("From the left"), RIGHT("From the right"), GROW("Grow"), SHRINK("Shrink"), BLUR("Sharpen"), TYPE("Typewriter") }
enum class By(val label: String) { ALL("All at once"), LINE("Line by line"), WORD("Word by word"), LETTER("Letter by letter") }
data class Stage(val act: Act = Act.FADE, val by: By = By.ALL, val lengthUs: Long = 600_000, val ease: Ease = Ease.OUT) {
    fun toJson(): JSONObject = JSONObject().put("act", act.name).put("by", by.name).put("length", lengthUs).put("ease", ease.toJson())
    companion object { fun fromJson(j: JSONObject) = Stage(Act.valueOf(j.getString("act")), By.valueOf(j.getString("by")), j.getLong("length"), easeOf(j.getJSONArray("ease"))) }
}

/** The times that a subtitle file gave for a line, in thousandths of a second, so that it can be written back as it was. */
data class Cue(val fromMs: Long, val toMs: Long)

/** What a title clip shows. [come] and [go] move its text at the start and the end; with [roll] all of it runs through the frame from below. */
data class Title(val texts: List<Words>, val come: Stage? = null, val go: Stage? = null, val roll: Boolean = false, val cue: Cue? = null) {
    fun change(id: String, f: (Words) -> Words) = copy(texts = texts.map { if (it.id == id) f(it) else it })
    /** In a few words, for its place on the timeline. */
    val name get() = texts.joinToString(" / ") { plain(it.words).trim() }.replace('\n', ' ').take(60).ifEmpty { "Title" }

    fun toJson(): JSONObject = JSONObject().put("texts", JSONArray(texts.map { it.toJson() })).put("come", come?.toJson()).put("go", go?.toJson()).put("roll", roll).put("cue", cue?.let { JSONArray(listOf(it.fromMs, it.toMs)) })
    companion object {
        fun fromJson(j: JSONObject) = Title(j.getJSONArray("texts").let { a -> List(a.length()) { Words.fromJson(a.getJSONObject(it)) } }, j.optJSONObject("come")?.let(Stage::fromJson), j.optJSONObject("go")?.let(Stage::fromJson), j.getBoolean("roll"), j.optJSONArray("cue")?.let { Cue(it.getLong(0), it.getLong(1)) })

        private fun w(id: String, words: String, y: Float, s: Style, hold: Anchor = Anchor.MIDDLE, x: Float = .5f, width: Float = .86f) = Words(id, words, s, emptyList(), x, y, width, hold)
        /** Ready to fill in. */
        val TEMPLATES: List<Pair<String, Title>> = listOf(
            "Title" to Title(listOf(w("1", "Title", .5f, Style(weight = 700, size = .15f))), Stage(), Stage()),
            "Title and line" to Title(listOf(w("1", "Title", .5f, Style(weight = 800, size = .16f), Anchor.BOTTOM), w("2", "A line below it", .53f, Style(size = .06f, spacing = .12f), Anchor.TOP)), Stage(Act.RISE, By.LETTER, 900_000), Stage()),
            "Name below" to Title(listOf(w("1", "First Last", .82f, Style(weight = 700, size = .075f, side = Side.LEFT, shadow = .5f), Anchor.BOTTOM), w("2", "What they do", .83f, Style(size = .045f, side = Side.LEFT, color = 0xF2A33A, shadow = .5f), Anchor.TOP)), Stage(Act.LEFT, By.LINE, 700_000), Stage(Act.FADE, By.ALL, 400_000)),
            "Name in a box" to Title(listOf(w("1", "First Last", .82f, Style(weight = 700, size = .065f, side = Side.LEFT, color = 0x101012, backing = Backing.LINES, backColor = 0xFFFFFF, backShow = 1f, backRoom = .3f, backRound = 0f), Anchor.BOTTOM),
                w("2", "What they do", .84f, Style(size = .042f, side = Side.LEFT, backing = Backing.LINES, backColor = 0xD6492A, backShow = 1f, backRoom = .3f, backRound = 0f), Anchor.TOP)), Stage(Act.LEFT, By.ALL, 600_000), Stage(Act.LEFT, By.ALL, 400_000)),
            "Name with a bar" to Title(listOf(w("1", "First Last\nWhat they do", .86f, Style(weight = 600, size = .06f, side = Side.LEFT, backing = Backing.BAR, backColor = 0xF2A33A, backShow = 1f, backRoom = .35f, shadow = .4f), Anchor.BOTTOM).copy(spans = listOf(Dress(11, 23, weight = 400, size = .75f)))), Stage(Act.RISE, By.LINE, 700_000), Stage()),
            "Chapter" to Title(listOf(w("1", "CHAPTER ONE", .46f, Style(size = .04f, spacing = .4f, color = 0xF2A33A), Anchor.BOTTOM), w("2", "Where it began", .49f, Style(font = "serif", weight = 400, size = .12f), Anchor.TOP)), Stage(Act.BLUR, By.ALL, 1_000_000), Stage(Act.BLUR, By.ALL, 700_000)),
            "Quote" to Title(listOf(w("1", "“Say something worth\nkeeping.”", .48f, Style(font = "serif", weight = 400, italic = true, size = .095f, leading = 1.1f), Anchor.BOTTOM), w("2", "Who said it", .54f, Style(size = .045f, spacing = .1f), Anchor.TOP)), Stage(Act.FADE, By.WORD, 1_500_000), Stage()),
            "Bold for social" to Title(listOf(w("1", "WAIT FOR IT", .3f, Style(weight = 900, size = .14f, stroke = .12f, shadow = .6f)).copy(spans = listOf(Dress(9, 11, color = 0xFFD83A)))), Stage(Act.GROW, By.WORD, 600_000), null),
            "Typed" to Title(listOf(w("1", "Somewhere, late at night", .5f, Style(font = "monospace", weight = 400, size = .06f))), Stage(Act.TYPE, By.LETTER, 1_600_000, Ease.LINEAR), Stage()),
            "On a curve" to Title(listOf(w("1", "ROUND AND ROUND", .5f, Style(weight = 700, size = .09f, spacing = .08f)).copy(bend = .8f)), Stage(Act.FADE, By.LETTER, 900_000), Stage()),
            "Credits" to Title(listOf(w("1", "Directed by\nFirst Last\n\nCamera\nFirst Last\n\nMusic\nFirst Last\n\nThank you\nEveryone who helped", .5f, Style(size = .06f, leading = 1.3f))), roll = true),
        )
    }
}

val Segment.titled get() = media == Made.TITLE

/** The usual look of subtitles. */
val CAPTIONS = Words("s", "", Style(weight = 500, size = .055f, stroke = .08f, shadow = .5f), x = .5f, y = .93f, width = .86f, hold = Anchor.BOTTOM)

/** What a piece on a track of subtitles shows: its own words with the looks of the track. The words may hold the few tags that subtitle files know. */
fun Lane.lettered(s: Segment): Title? = s.title?.let { t -> if (caps == null) t else { val (w, d) = tagged(t.texts.firstOrNull()?.words ?: ""); Title(listOf(caps.copy(words = w, spans = d))) } }

/** Takes tags out of a line of subtitles. */
fun plain(s: String) = tagged(s).first

/** Finds the tags for bold, italic, underlined and colored letters. Others, such as those for places on the screen, are left out. */
fun tagged(s: String): Pair<String, List<Dress>> {
    if ('<' !in s && '{' !in s) return s to emptyList()
    val out = StringBuilder(); val open = ArrayList<Pair<String, Dress>>(); var words = Words("", ""); val found = ArrayList<Dress>()
    var i = 0
    val tag = Regex("""<(/?)(i|b|u|font|c|v|ruby|rt|lang)\b([^<>]*)>|<\d[\d:.]*>|\{\\[^\{\}]*\}""", RegexOption.IGNORE_CASE)
    while (i < s.length) {
        val m = if (s[i] == '<' || s[i] == '{') tag.matchAt(s, i) else null
        if (m == null) { out.append(s[i++]); continue }
        i = m.range.last + 1
        val n = m.groupValues[2].lowercase()
        if (m.groupValues[1] == "/") { val k = open.indexOfLast { it.first == n }; if (k >= 0) { val d = open.removeAt(k).second; if (d.from < out.length) found += d.copy(to = out.length) } }
        else if (n.isNotEmpty()) open += n to Dress(out.length, 0, weight = if (n == "b") 800 else null, italic = if (n == "i") true else null, under = if (n == "u") true else null,
            color = if (n == "font") Regex("""color\s*=\s*["']?#?([0-9a-f]{6})""", RegexOption.IGNORE_CASE).find(m.groupValues[3])?.groupValues?.get(1)?.toInt(16) else null)
    }
    open.forEach { (_, d) -> if (d.from < out.length) found += d.copy(to = out.length) }
    words = words.copy(words = out.toString())
    for (d in found) words = words.dressed(d.from, d.to) { o -> o.copy(color = d.color ?: o.color, weight = d.weight ?: o.weight, italic = d.italic ?: o.italic, under = d.under ?: o.under) }
    return words.words to words.spans
}
