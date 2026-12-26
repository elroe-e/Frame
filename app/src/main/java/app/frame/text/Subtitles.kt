package app.frame.text

import app.frame.Cue
import app.frame.Kind
import app.frame.Lane
import app.frame.Made
import app.frame.Refused
import app.frame.Segment
import app.frame.Timeline
import app.frame.Title
import app.frame.Words
import app.frame.CAPTIONS
import app.frame.color.Node
import app.frame.newId

/** A line of subtitles as its file has it. */
data class Line(val cue: Cue, val words: String)

/** Reads and writes SubRip (.srt) and WebVTT (.vtt) files. */
object Subtitles {
    private val TIMES = Regex("""^\s*(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})(?:\s.*)?$""")

    private fun ms(h: String, m: String, s: String, f: String) = ((h.toLongOrNull() ?: 0) * 60 + m.toLong()) * 60_000 + s.toLong() * 1000 + f.padEnd(3, '0').toLong()

    /** Both kinds have a line with two times and then the words, up to an empty line. */
    fun read(text: String): List<Line> {
        val l = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val vtt = l.first().startsWith("WEBVTT"); val out = ArrayList<Line>()
        var i = 0
        while (i < l.size) {
            val m = TIMES.matchEntire(l[i++])?.groupValues ?: continue
            val w = ArrayList<String>()
            while (i < l.size && l[i].isNotEmpty()) {
                // Some files leave out the empty line. A number and then two times begin the next one.
                if (!vtt && l[i].trim().toIntOrNull() != null && l.getOrNull(i + 1)?.let(TIMES::matches) == true) break
                w += l[i++]
            }
            val a = ms(m[1], m[2], m[3], m[4]); val b = ms(m[5], m[6], m[7], m[8])
            if (b > a && w.any { it.isNotBlank() }) out += Line(Cue(a, b), w.joinToString("\n").let { if (vtt) it.replace("&lt;", "‹").replace("&gt;", "›").replace("&nbsp;", " ").replace("&amp;", "&") else it })
        }
        return out
    }

    private fun time(ms: Long, dot: Char) = "%02d:%02d:%02d%c%03d".format(java.util.Locale.ROOT, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, dot, ms % 1000)

    fun srt(l: List<Line>) = l.withIndex().joinToString("") { (i, x) -> "${i + 1}\n${time(x.cue.fromMs, ',')} --> ${time(x.cue.toMs, ',')}\n${x.words}\n\n" }
    fun vtt(l: List<Line>) = "WEBVTT\n\n" + l.joinToString("") { x -> "${time(x.cue.fromMs, '.')} --> ${time(x.cue.toMs, '.')}\n${x.words.replace("&", "&amp;")}\n\n" }

    /** The lines on a track, in order. A line that still lies on the frames where its file put it keeps that file's exact times. */
    fun of(t: Timeline, l: Lane): List<Line> = l.items.filter { it.on && it.title != null }.map { s ->
        val c = s.title!!.cue; val (a, b) = c?.let { t.span(it) } ?: (-1L to -1L)
        // No empty lines inside, because they would end it.
        Line(Cue(if (a == s.startUs) c!!.fromMs else Math.round(s.startUs / 1000.0), if (b == s.endUs) c!!.toMs else Math.round(s.endUs / 1000.0)), (s.title.texts.firstOrNull()?.words ?: "").split('\n').filter { it.isNotBlank() }.joinToString("\n"))
    }

    private fun Timeline.span(c: Cue): Pair<Long, Long> { val a = rate.snap(c.fromMs * 1000); return a to maxOf(rate.snap(c.toMs * 1000), rate.us(rate.frame(a) + 1)) }

    fun piece(words: String, startUs: Long, endUs: Long, cue: Cue? = null) =
        Segment(newId(), Made.TITLE, nodes = listOf(Node("1")), title = Title(listOf(Words("1", words)), cue = cue)).copy(startUs = startUs, inUs = Made.FROM, outUs = Made.FROM + endUs - startUs)

    /** Puts the lines on tracks of their own. Lines that show at the same time need more than one, and those of the next one stand higher. */
    fun add(t: Timeline, l: List<Line>): Timeline {
        if (l.isEmpty()) throw Refused("There are no subtitles in this file.")
        val base = if (t.width == 0) t.copy(width = 1920, height = 1080) else t
        val rows = ArrayList<ArrayList<Segment>>()
        for (x in l.sortedBy { it.cue.fromMs }) {
            val (a, b) = base.span(x.cue)
            val row = rows.firstOrNull { it.last().endUs <= a } ?: ArrayList<Segment>().also { rows += it }
            row += piece(x.words, a, b, x.cue)
        }
        return rows.foldIndexed(base) { i, y, r -> y.copy(lanes = y.lanes.withCaps(Lane(newId(), Kind.VIDEO, r, caps = CAPTIONS.copy(y = CAPTIONS.y - i * .14f)))) }
    }

    /** Adds one line at [us], on the first track of subtitles with room there, and returns it too. */
    fun put(t: Timeline, us: Long, words: String): Pair<Timeline, String> {
        val base = if (t.width == 0) t.copy(width = 1920, height = 1080) else t
        val at = base.rate.floor(us); val l = base.lanes.firstOrNull { l -> l.caps != null && !l.locked && l.items.none { at >= it.startUs && at < it.endUs } }
        val end = minOf(at + base.rate.snap(2_500_000), l?.items?.firstOrNull { it.startUs > at }?.startUs ?: Long.MAX_VALUE); val s = piece(words, at, end)
        if (l != null) return base.copy(lanes = base.lanes.map { if (it.id == l.id) it.copy(items = (it.items + s).sortedBy { x -> x.startUs }) else it }) to s.id
        val n = base.lanes.count { it.caps != null }
        return base.copy(lanes = base.lanes.withCaps(Lane(newId(), Kind.VIDEO, listOf(s), caps = CAPTIONS.copy(y = CAPTIONS.y - n * .14f)))) to s.id
    }

    /** Writes a file to Download/Frame and returns its name. */
    fun save(c: android.content.Context, name: String, text: String): String {
        val u = c.contentResolver.insert(android.provider.MediaStore.Downloads.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
            put(android.provider.MediaStore.Downloads.MIME_TYPE, if (name.endsWith(".vtt")) "text/vtt" else "application/x-subrip")
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/Frame")
        }) ?: throw java.io.IOException("Android refused to create the file.")
        c.contentResolver.openOutputStream(u)!!.use { it.write(text.toByteArray()) }
        return c.contentResolver.query(u, arrayOf(android.provider.MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
    }

    /** Tracks of subtitles lie over all other pictures. */
    fun List<Lane>.withCaps(l: Lane): List<Lane> { val at = indexOfLast { it.kind == Kind.VIDEO } + 1; return take(at) + l + drop(at) }
}
