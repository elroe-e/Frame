package app.frame.text

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.SystemFonts
import java.io.File

/** Letters to choose from: those that Android always has, those that came with this phone, and files that were imported. */
object Fonts {
    /** Where imported files are. */
    @Volatile var dir: File? = null
    private val made = HashMap<String, Typeface>()

    /** The usual ones by the names that Android gives them. */
    val USUAL = listOf("" to "Sans", "sans-serif-condensed" to "Condensed", "serif" to "Serif", "monospace" to "Typewriter", "serif-monospace" to "Serif typewriter", "casual" to "Casual", "cursive" to "Script", "sans-serif-smallcaps" to "Small caps")

    /** What else is on the phone, one for each family. A name is the file's, after "sys:". */
    val phone: List<Pair<String, String>> by lazy {
        val p = Paint()
        SystemFonts.getAvailableFonts().mapNotNull { it.file }.distinctBy { it.name }.map { it to family(it.name) }.filter { (_, n) -> "Emoji" !in n && "Symbols" !in n }
            .groupBy { it.second }.mapNotNull { (n, l) -> val f = l.map { it.first }.let { all -> all.firstOrNull { "Regular" in it.name } ?: all.minBy { it.name.length } }
                val t = runCatching { Typeface.createFromFile(f) }.getOrNull() ?: return@mapNotNull null
                p.typeface = t; if (p.hasGlyph("a") && p.hasGlyph("Q")) "sys:${f.path}" to n else null }.sortedBy { it.second.lowercase() }
    }
    private fun family(file: String) = file.substringBeforeLast('.').replace(Regex("(-|_)?(VF|Variable|Regular|Bold|Italic|Light|Medium|Thin|Black|SemiBold|ExtraBold|ExtraLight|BoldItalic|LightItalic|MediumItalic|BlackItalic|ThinItalic)+(\\[.*])?$"), "").trimEnd('-', '_').replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")

    fun own(): List<Pair<String, String>> = dir?.listFiles()?.map { "own:${it.name}" to it.name.substringBeforeLast('.') }?.sortedBy { it.second.lowercase() } ?: emptyList()
    fun name(font: String) = USUAL.firstOrNull { it.first == font }?.second ?: font.substringAfterLast('/').substringAfter(':').let(::family)

    /** Checks a font file before keeping it, and returns the name to use it by. */
    fun add(bytes: ByteArray, file: String): String {
        val d = dir!!.apply { mkdirs() }; val name = file.replace('/', '_').take(100); val part = File(d.parentFile, "$name.part")
        try {
            part.writeBytes(bytes)
            val magic = bytes.take(4).joinToString("") { "%02x".format(it) }
            if (magic !in listOf("00010000", "4f54544f", "74746366", "74727565") || runCatching { Typeface.Builder(part).build() }.getOrNull() == null) throw java.io.IOException("It is not a font that Android can use. Frame takes .ttf, .otf and .ttc files.")
            part.renameTo(File(d, name))
        } finally { part.delete() }
        synchronized(made) { made.clear() }
        return "own:$name"
    }

    /** A font that is not there any more is replaced by the usual one. */
    fun of(font: String, weight: Int, italic: Boolean): Typeface = synchronized(made) {
        made.getOrPut("$font $weight $italic") {
            val t = when {
                font.startsWith("sys:") -> runCatching { Typeface.createFromFile(font.substring(4)) }.getOrNull()
                font.startsWith("own:") -> dir?.let { File(it, font.substring(4)) }?.takeIf { it.exists() }?.let { f -> runCatching { Typeface.Builder(f).setFontVariationSettings("'wght' $weight").build() }.getOrNull() ?: runCatching { Typeface.createFromFile(f) }.getOrNull() }
                font.isEmpty() -> null
                else -> Typeface.create(font, Typeface.NORMAL)
            } ?: Typeface.DEFAULT
            Typeface.create(t, weight.coerceIn(1, 1000), italic)
        }
    }
}
