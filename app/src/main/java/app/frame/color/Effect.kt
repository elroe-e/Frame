package app.frame.color

/** A setting that an effect has. */
class Knob(val name: String, val label: String, val kind: Kind, val from: Float, val to: Float, val start: List<Float>, /** The words for each value of a choice. */ val names: List<String> = emptyList()) {
    enum class Kind(val size: Int) { NUMBER(1), SWITCH(1), CHOICE(1), COLOR(3), POINT(2) }
}

/**
 * An effect as its text describes it. Frame's own effects are written in the same language as those that someone adds from a
 * file. EFFECTS.md explains it.
 */
class EffectType(val id: String, val label: String, val group: String, val says: String, val knobs: List<Knob>, val parts: List<Part>, val code: String,
    /** The part whose last result is kept for the next frame. */ val remember: String?, val source: String) {
    sealed interface Part { val name: String }
    /** A picture softened by [sigma] picture heights. */
    class Soft(override val name: String, val of: String, val sigma: (Map<String, Float>) -> Float) : Part
    /** A picture made by a shader, [div] times smaller. */
    class Pass(override val name: String, val div: Int, val code: String) : Part

    /** Whether it looks different from one frame to the next by itself. */
    val moves = remember != null || (parts.filterIsInstance<Pass>().map { it.code } + code).any { MOVES.containsMatchIn(it) }
    fun start(): Map<String, List<Float>> = knobs.associate { it.name to it.start }
    fun values(v: Map<String, List<Float>>, k: Knob) = v[k.name]?.takeIf { it.size == k.kind.size } ?: k.start

    companion object {
        const val PICTURE = "picture"
        private val MOVES = Regex("\\b(time|seed)\\b")
        private val NAME = Regex("[a-z][a-zA-Z0-9]*_?")
        private val WORD = Regex("\"([^\"]*)\"|\\S+")
        /** Names with a meaning of their own in the shaders. */
        private val TAKEN = setOf("image", "last", "known", "uv", "time", "seed", "aspect", "size0", "light", "code", "luma", "hash", "noise", "turn", "pixel", "run", "main", "float", "int", "bool", "if", "for", "return", "split", "join", "bell")

        class Wrong(message: String) : Exception(message)
        private fun wrong(line: Int, s: String): Nothing = throw Wrong("Line ${line + 1}: $s")

        /** Reads the text of an effect. What is wrong with it is said in a way that helps to mend it. */
        fun read(text: String, id: String? = null): EffectType {
            val lines = text.replace("\r", "").split('\n')
            var name = ""; var group = ""; var says = ""; var remember: String? = null; var code = ""; val knobs = ArrayList<Knob>(); val parts = ArrayList<Part>()
            val known = hashSetOf("image")
            var i = 0
            fun fresh(n: String) { if (!NAME.matches(n)) wrong(i, "\"$n\" cannot be a name. Use letters and digits, and begin with a small letter."); if (n in TAKEN || !known.add(n)) wrong(i, "The name \"$n\" is taken.") }
            /** The text between braces, from this line on. */
            fun block(): String {
                val first = i; var deep = 0; val out = StringBuilder(); var begun = false
                while (i < lines.size) {
                    for (c in lines[i].substringBefore("//")) { if (c == '{' && deep++ == 0) { begun = true; continue }; if (c == '}' && --deep == 0) return out.toString(); if (begun) out.append(c) }
                    if (!begun) wrong(first, "A { is missing."); out.append('\n'); i++
                }
                wrong(first, "The { of this line is never closed.")
            }
            while (i < lines.size) {
                val l = lines[i].trim(); if (l.isEmpty() || l.startsWith("//")) { i++; continue }
                val w = WORD.findAll(l.substringBefore("{")).map { m -> m.groups[1]?.value ?: m.value }.toList()
                fun word(k: Int) = w.getOrNull(k) ?: wrong(i, "Something is missing after \"${w.last()}\".")
                fun number(k: Int) = word(k).toFloatOrNull()?.takeIf { it.isFinite() } ?: wrong(i, "\"${word(k)}\" should be a number.")
                fun numbers(from: Int, n: Int) = List(n) { number(from + it) }
                when (w[0]) {
                    "effect" -> { name = word(1); group = w.getOrNull(2) ?: "Own" }
                    "says" -> says = word(1)
                    "number" -> { fresh(word(1)); val (a, b, s) = numbers(3, 3); if (a >= b || s !in a..b) wrong(i, "The numbers are the lowest, the highest and the one to start with."); knobs += Knob(word(1), word(2), Knob.Kind.NUMBER, a, b, listOf(s)) }
                    "switch" -> { fresh(word(1)); knobs += Knob(word(1), word(2), Knob.Kind.SWITCH, 0f, 1f, listOf(if (word(3) == "on") 1f else 0f)) }
                    "choice" -> { fresh(word(1)); val all = w.drop(3); if (all.size < 2) wrong(i, "A choice needs two words or more to choose from."); knobs += Knob(word(1), word(2), Knob.Kind.CHOICE, 0f, all.size - 1f, listOf(0f), all) }
                    "color" -> { fresh(word(1)); knobs += Knob(word(1), word(2), Knob.Kind.COLOR, 0f, 1f, numbers(3, 3)) }
                    "point" -> { fresh(word(1)); knobs += Knob(word(1), word(2), Knob.Kind.POINT, 0f, 1f, numbers(3, 2)) }
                    "remember" -> remember = word(1)
                    "soft" -> { fresh(word(1)); if (word(2) != "=") wrong(i, "It should say: soft name = size")
                        val of = w.indexOf("of"); val from = if (of < 0) "image" else word(of + 1); if (parts.none { it.name == from } && from != "image") wrong(i, "There is no picture \"$from\" above.")
                        val sum = l.substringAfter("=").let { if (of < 0) it else it.substringBeforeLast(" of ") }; parts += Soft(word(1), from, try { Sum(sum, knobs.filter { it.kind.size == 1 }.map { it.name }).read() } catch (e: Wrong) { wrong(i, e.message!!) }) }
                    "pass" -> { val n = word(1); fresh(n); val d = if (w.size > 2) number(2).toInt() else 1; if (d !in listOf(1, 2, 4, 8, 16, 32, 64)) wrong(i, "A picture can be 1, 2, 4, 8, 16, 32 or 64 times smaller."); parts += Pass(n, d, block()) }
                    "code" -> code += block() + "\n"
                    PICTURE -> parts += Pass(PICTURE, 1, block())
                    else -> wrong(i, "\"${w[0]}\" is not a word that Frame knows here.")
                }
                i++
            }
            if (name.isEmpty()) throw Wrong("It has to begin with: effect \"Name\" Group")
            if (parts.lastOrNull()?.name != PICTURE || parts.count { it.name == PICTURE } != 1) throw Wrong("The last part has to be: picture { … }")
            if (remember != null && parts.none { it is Pass && it.name == remember }) throw Wrong("There is no part \"$remember\" to remember.")
            if (parts.size > 16 || knobs.size > 24) throw Wrong("That is too much for one effect.")
            return EffectType(id ?: name, name, group, says, knobs, parts, code, remember, text)
        }
    }

    /** A sum of numbers and settings, with + - * / and brackets. */
    private class Sum(private val s: String, private val names: List<String>) {
        private var at = 0
        private fun next(): Char? { while (at < s.length && s[at].isWhitespace()) at++; return s.getOrNull(at) }
        fun read(): (Map<String, Float>) -> Float { val v = sum(); next()?.let { throw Wrong("\"$it\" is out of place.") }; return v }
        private fun sum(): (Map<String, Float>) -> Float { var a = times(); while (true) { val c = next(); if (c != '+' && c != '-') return a; at++; val x = a; val b = times(); a = if (c == '+') { m -> x(m) + b(m) } else { m -> x(m) - b(m) } } }
        private fun times(): (Map<String, Float>) -> Float { var a = one(); while (true) { val c = next(); if (c != '*' && c != '/') return a; at++; val x = a; val b = one(); a = if (c == '*') { m -> x(m) * b(m) } else { m -> x(m) / b(m) } } }
        private fun one(): (Map<String, Float>) -> Float {
            val c = next() ?: throw Wrong("Something is missing at the end.")
            if (c == '(') { at++; val v = sum(); if (next() != ')') throw Wrong("A ) is missing."); at++; return v }
            val from = at; while (at < s.length && (s[at].isLetterOrDigit() || s[at] == '.')) at++
            val w = s.substring(from, at); if (w.isEmpty()) throw Wrong("\"$c\" is out of place.")
            w.toFloatOrNull()?.let { n -> return { n } }; if (w !in names) throw Wrong("There is no setting \"$w\" above."); return { m -> m.getValue(w) }
        }
    }
}

/** An effect in use: which one, and its settings where they are not those it starts with. [us] is the moment, for effects that move by themselves. */
data class Use(val type: String, val v: Map<String, List<Float>> = emptyMap(), val us: Long = 0) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject().put("type", type).put("v", org.json.JSONObject().also { o -> v.forEach { (k, l) -> o.put(k, org.json.JSONArray(l.map { it.toDouble() })) } })
    companion object {
        fun fromJson(j: org.json.JSONObject) = Use(j.getString("type"), j.getJSONObject("v").let { o -> o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> List(a.length()) { a.getDouble(it).toFloat() } } } })
    }
}

/** Every effect there is, by its id. */
object Effects {
    val built: List<EffectType> by lazy { EFFECTS.split("\n====\n").map { EffectType.read(it.trim()) } }
    /** Those that were added from files. */
    @Volatile var own: List<EffectType> = emptyList(); private set
    private val named by lazy { built.associateBy { it.id } }
    operator fun get(id: String): EffectType? = named[id] ?: own.firstOrNull { it.id == id }
    val all get() = built + own
    const val OWN = "own:"

    /** Reads those that were added earlier. */
    fun open(dir: java.io.File) { own = (dir.listFiles() ?: emptyArray()).filter { it.extension == "txt" }.sortedBy { it.name }.mapNotNull { f -> runCatching { EffectType.read(f.readText(), OWN + f.nameWithoutExtension) }.getOrNull() } }
    /** Keeps the text of an effect. One with the same name takes its place, and changes wherever it is used. */
    fun add(dir: java.io.File, text: String): EffectType {
        val t = EffectType.read(text); val n = t.label.replace(Regex("[^\\p{L}\\p{N} _-]"), "_").take(60); dir.mkdirs()
        java.io.File(dir, "$n.txt").writeText(text); open(dir); return get(OWN + n)!!
    }
    fun remove(dir: java.io.File, id: String) { java.io.File(dir, id.removePrefix(OWN) + ".txt").delete(); open(dir) }
}
