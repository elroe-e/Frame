package app.frame.text

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import app.frame.Act
import app.frame.Backing
import app.frame.By
import app.frame.Dress
import app.frame.Anchor
import app.frame.Side
import app.frame.Stage
import app.frame.Title
import app.frame.Words
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws a title for a frame of [canvas]' shape. Everything is laid out in units of which the shorter side of the frame has [UNITS],
 * and enlarged as a drawing, so that the preview and a 4K export have the same lines at the same places, each as sharp as it can be.
 */
class Lettering(val title: Title, canvas: Pair<Int, Int>) {
    private val wide = UNITS * canvas.first / minOf(canvas.first, canvas.second); private val high = UNITS * canvas.second / minOf(canvas.first, canvas.second)

    /** Letters that are drawn in one go, from [x] on, on a line whose letters stand on [y]. */
    private class Run(val from: Int, val to: Int, val x: Float, val y: Float, val width: Float, val rtl: Boolean, val line: Int, val d: Dress)

    private inner class Block(val w: Words) {
        val s = w.style; val size = s.size * UNITS
        val base = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { hinting = Paint.HINTING_OFF; dress(this, Dress(0, 0)) }
        fun dress(p: Paint, d: Dress) { p.typeface = Fonts.of(d.font ?: s.font, d.weight ?: s.weight, d.italic ?: s.italic); p.textSize = size * (d.size ?: 1f); p.letterSpacing = s.spacing; p.isUnderlineText = d.under ?: s.under }
        private inner class Look(val d: Dress) : MetricAffectingSpan() { override fun updateMeasureState(p: TextPaint) = dress(p, d); override fun updateDrawState(p: TextPaint) = dress(p, d) }
        val chars = SpannableString(w.words).also { t -> for (d in w.spans) if (d.from < d.to && d.to <= t.length) t.setSpan(Look(d), d.from, d.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        val layout: StaticLayout = StaticLayout.Builder.obtain(chars, 0, chars.length, base, maxOf(1, Math.round(w.width * wide)))
            .setAlignment(when (s.side) { Side.LEFT -> Layout.Alignment.ALIGN_NORMAL; Side.MIDDLE -> Layout.Alignment.ALIGN_CENTER; Side.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE })
            .setTextDirection(android.text.TextDirectionHeuristics.LTR.let { h -> if (s.side == Side.MIDDLE) android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR else h })
            .setIncludePad(false).setLineSpacing(0f, s.leading).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).setBreakStrategy(if (s.side == Side.MIDDLE) Layout.BREAK_STRATEGY_BALANCED else Layout.BREAK_STRATEGY_SIMPLE).build()
        /** The block's left top corner, before it is turned. */
        val left = w.x * wide - layout.width / 2f
        val top = w.y * high - when (w.hold) { Anchor.TOP -> 0f; Anchor.MIDDLE -> layout.height / 2f; Anchor.BOTTOM -> layout.height.toFloat() }
        val area: RectF = RectF(Float.MAX_VALUE, 0f, -Float.MAX_VALUE, layout.height.toFloat()).also { r -> for (i in 0 until layout.lineCount) if (layout.getLineMax(i) > 0) { r.left = minOf(r.left, layout.getLineLeft(i)); r.right = maxOf(r.right, layout.getLineRight(i)) }; if (r.left > r.right) { r.left = 0f; r.right = layout.width.toFloat() } }

        private fun runs(cuts: List<Int>): List<Run> {
            val out = ArrayList<Run>(); val all = (cuts + w.spans.flatMap { listOf(it.from, it.to) }).toSortedSet()
            for (l in 0 until layout.lineCount) {
                val a = layout.getLineStart(l); val b = layout.getLineVisibleEnd(l)
                val at = sortedSetOf(a, b); at += all.filter { it in a..b }
                for (i in a + 1 until b) if (layout.isRtlCharAt(i) != layout.isRtlCharAt(i - 1)) at += i
                for ((p, q) in at.toList().zipWithNext()) {
                    if (q <= p) continue
                    val d = w.dressAt(p); val rtl = layout.isRtlCharAt(p); dress(ink, d)
                    val n = ink.getRunAdvance(w.words, p, q, a, b, rtl, q)
                    // Where the direction turns, a place has two sides: the second one is that of the letters against the paragraph.
                    val turns = (layout.getParagraphDirection(l) < 0) != rtl && (p == a || layout.isRtlCharAt(p - 1) != rtl)
                    val x = (if (turns) layout.getSecondaryHorizontal(p) else layout.getPrimaryHorizontal(p)).let { if (rtl) it - n else it }
                    out += Run(p, q, x, layout.getLineBaseline(l).toFloat(), n, rtl, l, d)
                }
            }
            return out
        }
        val whole by lazy { runs(emptyList()) }
        /** Letters as a person counts them, so an emoji or a letter with its accents is one. */
        val letters: List<Run> by lazy {
            val c = android.icu.text.BreakIterator.getCharacterInstance().apply { setText(w.words) }; val cuts = ArrayList<Int>(); var i = c.first()
            while (i != android.icu.text.BreakIterator.DONE) { cuts += i; i = c.next() }
            runs(cuts)
        }
        val words: List<Run> by lazy { runs((1 until w.words.length).filter { w.words[it - 1].isWhitespace() && !w.words[it].isWhitespace() }) }
    }

    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { hinting = Paint.HINTING_OFF }
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blocks = title.texts.filter { it.words.isNotEmpty() }.map { Block(it) }

    /** What it looks like at a moment. Two that are equal look the same, so nothing has to be drawn again. */
    data class Moment(val come: Float, val go: Float, val roll: Float)
    fun moment(us: Long, lengthUs: Long) = Moment(title.come?.let { minOf(1f, us.toFloat() / minOf(it.lengthUs, lengthUs).coerceAtLeast(1)) } ?: 1f, title.go?.let { minOf(1f, (lengthUs - us).toFloat() / minOf(it.lengthUs, lengthUs).coerceAtLeast(1)) } ?: 1f, if (title.roll) us.toFloat() / lengthUs else -1f)

    private class Shift(var x: Float = 0f, var y: Float = 0f, var show: Float = 1f, var scale: Float = 1f, var blur: Float = 0f)

    /** How far one of [n] parts has come, when the whole stage has come [t] far. The next part begins before the one before is there. */
    private fun part(st: Stage, t: Float, i: Int, n: Int): Float {
        if (st.act == Act.TYPE) return if (t >= 1 || t * n > i) 1f else 0f
        if (n <= 1) return st.ease.at(t)
        val w = .4f
        return st.ease.at(((t - i.toFloat() / (n - 1) * (1 - w)) / w).coerceIn(0f, 1f))
    }

    private fun move(z: Shift, act: Act, u: Float, by: By, size: Float) {
        if (u >= 1) return
        val far = (if (by == By.ALL) size * 1.2f else size * .7f) * (1 - u)
        z.show *= if (act == Act.TYPE) u else if (act == Act.GROW || act == Act.SHRINK) minOf(1f, u * 1.6f) else u
        when (act) { Act.RISE -> z.y += far; Act.FALL -> z.y -= far; Act.LEFT -> z.x -= far * 1.6f; Act.RIGHT -> z.x += far * 1.6f; Act.GROW -> z.scale *= .4f + .6f * u; Act.SHRINK -> z.scale *= 1 + (1 - u) * .8f; Act.BLUR -> z.blur += (1 - u) * size * .35f; else -> {} }
    }

    /** Draws it at [scale] pixels for each unit. */
    fun draw(c: Canvas, scale: Float, m: Moment) {
        c.save(); c.scale(scale, scale)
        if (m.roll >= 0) { val a = blocks.minOfOrNull { it.top } ?: 0f; val b = blocks.maxOfOrNull { it.top + it.layout.height } ?: 0f; c.translate(0f, (high - a) - m.roll * (high + b - a)) }
        for (b in blocks) draw(c, b, m, scale)
        c.restore()
    }

    private fun draw(c: Canvas, b: Block, m: Moment, scale: Float) {
        val s = b.s; val w = b.w
        c.save()
        c.rotate(w.turn, w.x * wide, w.y * high); c.translate(b.left, b.top)
        // The smallest parts that move by themselves decide how the text is taken apart.
        val stages = listOfNotNull(title.come?.takeIf { m.come < 1 }?.let { it to m.come }, title.go?.takeIf { m.go < 1 }?.let { it to m.go }).map { (st, t) -> (if (st.act == Act.TYPE && st.by != By.WORD) st.copy(by = By.LETTER) else st) to t }
        val fine = stages.maxOfOrNull { it.first.by } ?: By.ALL
        val runs = if (w.bend != 0f || fine == By.LETTER) b.letters else if (fine == By.WORD) b.words else b.whole
        val seen = runs.filter { r -> (r.from until r.to).any { !w.words[it].isWhitespace() } }
        val word = IntArray(w.words.length + 1).also { a -> var n = -1; for (i in w.words.indices) { if (!w.words[i].isWhitespace() && (i == 0 || w.words[i - 1].isWhitespace())) n++; a[i] = n } }
        val words = (word.maxOrNull() ?: 0) + 1
        fun shift(r: Run, i: Int) = Shift().also { z -> for ((st, t) in stages) move(z, st.act, when (st.by) { By.ALL -> part(st, t, 0, 1); By.LINE -> part(st, t, r.line, b.layout.lineCount); By.WORD -> part(st, t, word[r.from], words); By.LETTER -> part(st, t, i, seen.size) }, st.by, b.size) }
        val moved = seen.mapIndexed { i, r -> shift(r, i) }

        if (s.backing != Backing.NONE && s.backShow > 0) {
            val room = s.backRoom * b.size; val round = s.backRound * b.size
            // The background goes with the first letters of its line.
            fun back(r: RectF, z: Shift?) { if (z == null || z.show <= 0) return
                brush.color = s.backColor or 0xFF000000.toInt(); brush.alpha = Math.round(255 * s.backShow * z.show); c.save(); c.translate(z.x, z.y); c.scale(z.scale, z.scale, r.centerX(), r.centerY()); c.drawRoundRect(r, round, round, brush); c.restore() }
            fun most(l: List<Shift>) = l.maxByOrNull { it.show }?.let { z -> if (fine > By.LINE) Shift(show = z.show) else z }
            val a = b.area
            when (s.backing) {
                Backing.BLOCK -> back(RectF(a.left - room * 1.4f, a.top - room, a.right + room * 1.4f, a.bottom + room), most(moved))
                Backing.BAR -> back(RectF(a.left - room - b.size * .12f, a.top, a.left - room, a.bottom), most(moved))
                else -> for (l in 0 until b.layout.lineCount) if (b.layout.getLineMax(l) > 0) { val f = b.layout.getLineBaseline(l); val up = b.layout.getLineAscent(l).toFloat(); val low = b.layout.getLineDescent(l) / 1f
                    back(RectF(b.layout.getLineLeft(l) - room, f + up - room * .3f, b.layout.getLineRight(l) + room, f + low + room * .3f), most(moved.filterIndexed { i, _ -> seen[i].line == l })) }
            }
        }

        val fill = s.second?.let { two ->
            val t = s.angle * PI / 180; val dx = cos(t).toFloat(); val dy = sin(t).toFloat(); val a = b.area
            val far = (abs(dx) * a.width() + abs(dy) * a.height()) / 2
            LinearGradient(a.centerX() - dx * far, a.centerY() - dy * far, a.centerX() + dx * far, a.centerY() + dy * far, s.color or 0xFF000000.toInt(), two or 0xFF000000.toInt(), Shader.TileMode.CLAMP)
        }
        val around = w.bend * PI.toFloat(); val radius = if (around == 0f) 0f else maxOf(b.area.width(), 1f) / around; val middle = b.layout.getLineBaseline(0).let { f -> (f + b.layout.getLineBaseline(b.layout.lineCount - 1)) / 2f }

        fun each(f: (Run, Shift) -> Unit) = seen.forEachIndexed { i, r ->
            val z = moved[i]
            if (z.show > .002f) {
                c.save()
                if (around != 0f) { val mid = r.x + r.width / 2; val a = (mid - b.area.centerX()) / radius; c.rotate(Math.toDegrees(a.toDouble()).toFloat(), b.area.centerX(), middle + radius); c.translate(b.area.centerX() - mid, 0f) }
                c.translate(z.x, z.y)
                if (z.scale != 1f) c.scale(z.scale, z.scale, r.x + r.width / 2, r.y - b.size * .35f)
                b.dress(ink, r.d); ink.shader = null; ink.maskFilter = null; ink.style = Paint.Style.FILL; ink.strokeJoin = Paint.Join.ROUND; ink.strokeWidth = 0f
                f(r, z)
                c.restore()
            }
        }
        fun put(r: Run, soft: Float) { ink.maskFilter = if (soft * scale > .3f) BlurMaskFilter(soft, BlurMaskFilter.Blur.NORMAL) else null
            val l = b.layout; val a = l.getLineStart(r.line); val e = l.getLineVisibleEnd(r.line); c.drawTextRun(w.words, r.from, r.to, a, e, r.x, r.y, r.rtl, ink) }
        fun color(v: Int, show: Float) { ink.color = v or 0xFF000000.toInt(); ink.alpha = Math.round(255 * show.coerceIn(0f, 1f)) }
        if (s.shadow > 0) each { r, z -> if (s.stroke > 0) { ink.style = Paint.Style.FILL_AND_STROKE; ink.strokeWidth = s.stroke * b.size }; color(s.shadowColor, s.shadow * z.show); val far = s.shadowFar * b.size * .7071f; c.translate(far, far); put(r, s.shadowSoft * b.size + z.blur) }
        if (s.stroke > 0) each { r, z -> ink.style = Paint.Style.STROKE; ink.strokeWidth = s.stroke * b.size; color(s.strokeColor, z.show); put(r, z.blur) }
        each { r, z -> if (fill != null && r.d.color == null) { ink.color = -1; ink.alpha = Math.round(255 * z.show); ink.shader = fill } else color(r.d.color ?: s.color, z.show); put(r, z.blur) }
        c.restore()
    }

    /** Where the text of a block lies in the frame, as the four corners in shares of it. Null when it is empty. */
    fun outline(id: String): FloatArray? {
        val b = blocks.firstOrNull { it.w.id == id } ?: return null
        val a = b.area; val p = floatArrayOf(a.left, a.top, a.right, a.top, a.right, a.bottom, a.left, a.bottom)
        Matrix().apply { postTranslate(b.left, b.top); postRotate(b.w.turn, b.w.x * wide, b.w.y * high) }.mapPoints(p)
        return FloatArray(8) { p[it] / if (it % 2 == 0) wide else high }
    }
    /** The block under a place of the frame, the one on top first. */
    fun at(x: Float, y: Float): String? = blocks.reversed().firstOrNull { b ->
        val q = floatArrayOf(x * wide, y * high); Matrix().apply { postRotate(-b.w.turn, b.w.x * wide, b.w.y * high); postTranslate(-b.left, -b.top) }.mapPoints(q)
        RectF(b.area).apply { inset(-UNITS * .03f, -UNITS * .03f) }.contains(q[0], q[1])
    }?.w?.id

    fun picture(w: Int, h: Int, m: Moment, into: Bitmap? = null): Bitmap {
        val b = into?.takeIf { it.width == w && it.height == h }?.also { it.eraseColor(0) } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(b), minOf(w / wide, h / high), m)
        return b
    }

    companion object { const val UNITS = 1080f }
}

/** Letters of one title clip as the engines need them: laid out once, and drawn again only when they look different. Any thread, one at a time. */
class Letters(private val canvas: Pair<Int, Int>, private val title: Title, private val fromUs: Long, private val toUs: Long) {
    private val l by lazy { Lettering(title, canvas) }
    private var bitmap: Bitmap? = null
    fun key(us: Long, w: Int, h: Int): Any = listOf(title, canvas, w, h, l.moment((us - fromUs).coerceIn(0, toUs - fromUs), toUs - fromUs))
    @Synchronized fun draw(us: Long, w: Int, h: Int): Bitmap = l.picture(w, h, l.moment((us - fromUs).coerceIn(0, toUs - fromUs), toUs - fromUs), bitmap).also { bitmap = it }
}
