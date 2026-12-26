import android.graphics.Bitmap
import app.frame.*
import app.frame.text.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*
import java.io.File

/** Text as Frame draws it, with Android's own letters. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TitleTest {
    private fun Bitmap.keep(name: String) = File("/tmp/shots").apply { mkdirs() }.let { d -> File(d, "$name.png").outputStream().use { o -> val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888); android.graphics.Canvas(b).apply { drawColor(0xFF405060.toInt()); drawBitmap(this@keep, 0f, 0f, null) }; b.compress(Bitmap.CompressFormat.PNG, 100, o) } }
    private val still = Lettering.Moment(1f, 1f, -1f)
    private fun Bitmap.ink(): List<Int> { val p = IntArray(width * height); getPixels(p, 0, width, 0, 0, width, height); val on = p.indices.filter { p[it] ushr 24 > 100 }; return if (on.isEmpty()) emptyList() else listOf(on.minOf { it % width }, on.minOf { it / width }, on.maxOf { it % width }, on.maxOf { it / width }) }

    /** Every template, still and in the middle of coming. A picture of them all is kept to look at. */
    @Test fun templates() {
        for ((shape, tag) in listOf((1920 to 1080) to "wide", (1080 to 1920) to "tall")) Title.TEMPLATES.forEachIndexed { i, (n, t) ->
            val l = Lettering(t, shape); val w = shape.first / 3; val h = shape.second / 3; val m = if (t.roll) l.moment(2_500_000, 5_000_000) else still
            val b = l.picture(w, h, m); assertTrue(n, b.ink().isNotEmpty()); val all = Bitmap.createBitmap(w * 2, h, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(all); c.drawBitmap(b, 0f, 0f, null)
            c.drawBitmap(l.picture(w, h, l.moment((t.come?.lengthUs ?: 1_000_000) * 45 / 100, 5_000_000)), w.toFloat(), 0f, null); all.keep("title-$tag-%02d".format(i))
        }
    }

    /** The preview and a 4K export have the same letters at the same places. */
    @Test fun sameAtEverySize() = Title.TEMPLATES.forEach { (n, t) ->
        val l = Lettering(t, 3840 to 2160); val m = if (t.roll) l.moment(2_000_000, 5_000_000) else still
        val small = l.picture(960, 540, m); val large = l.picture(3840, 2160, m); val a = small.ink(); val b = large.ink()
        a.zip(b).forEach { (x, y) -> assertEquals(n, y / 4.0, x.toDouble(), 1.6) }
        // Sharp means that an edge takes a pixel or two, also at the largest size.
        val row = IntArray(3840); var soft = 0; var hard = 0
        for (y in b[1]..b[3] step 7) { large.getPixels(row, 0, 3840, 0, y, 3840, 1); for (x in 1 until 3839) { val v = row[x] ushr 24; if (v in 30..225) soft++; if (kotlin.math.abs((row[x + 1] ushr 24) - (row[x - 1] ushr 24)) > 200) hard++ } }
        if (t.texts.all { it.style.shadow == 0f && it.style.backing == Backing.NONE }) assertTrue("$n: $soft soft, $hard hard", soft < hard * 4)
    }

    @Test fun movesAndHoldsStill() {
        val t = Title(listOf(Words("1", "Hello there", Style(size = .2f))), Stage(Act.TYPE, By.LETTER, 1_000_000), Stage(Act.FADE, By.ALL, 1_000_000)); val l = Lettering(t, 1920 to 1080)
        fun wide(us: Long) = l.picture(960, 540, l.moment(us, 5_000_000)).ink().let { if (it.isEmpty()) 0 else it[2] - it[0] }
        assertTrue(wide(0) < 100); assertTrue(wide(300_000) in 50 until wide(700_000)); assertTrue(wide(700_000) < wide(1_000_000)); assertEquals(l.moment(1_000_000, 5_000_000), l.moment(3_999_999, 5_000_000)); assertEquals(0, wide(4_900_000))
        val k = Letters(1920 to 1080, t, 2_000_000, 7_000_000); assertEquals(k.key(3_500_000, 960, 540), k.key(5_000_000, 960, 540)); assertNotEquals(k.key(2_100_000, 960, 540), k.key(2_200_000, 960, 540))
        for (a in Act.entries) for (b in By.entries) Lettering(t.copy(come = Stage(a, b)), 1920 to 1080).let { x -> assertEquals("$a $b", l.picture(480, 270, still).ink(), x.picture(480, 270, still).ink()); x.picture(480, 270, Lettering.Moment(.5f, 1f, -1f)) }
    }

    /** Emoji, letters that join, right to left, Amharic, several looks in a word, long lines and a place to tap. */
    @Test fun anyWriting() {
        val s = Style(size = .1f); val t = Title(listOf(Words("a", "ሰላም 👩‍👩‍👧 é مرحبا بالعالم שלום", s, y = .2f), Words("b", "Two looks in one word and a line that is far too long to fit into the frame", s, y = .6f).dressed(4, 6) { it.copy(color = 0xFF3030, weight = 900, size = 1.5f) }, Words("c", "", s)), Stage(Act.RISE, By.LETTER))
        val l = Lettering(t, 1920 to 1080); l.picture(960, 540, still).keep("title-writing"); l.picture(960, 540, Lettering.Moment(.6f, 1f, -1f)).keep("title-writing-moving")
        assertEquals("a", l.at(.5f, .2f)); assertEquals("b", l.at(.5f, .6f)); assertNull(l.at(.5f, .97f)); assertNull(l.outline("c")); assertEquals(8, l.outline("a")!!.size)
        // Drawn letter by letter, the end is the same picture.
        val whole = Lettering(t.copy(come = null), 1920 to 1080).picture(960, 540, still); val fine = l.picture(960, 540, Lettering.Moment(.99999f, 1f, -1f)); var far = 0; for (y in 0 until 540 step 3) for (x in 0 until 960 step 3) if (kotlin.math.abs((whole.getPixel(x, y) ushr 24) - (fine.getPixel(x, y) ushr 24)) > 60) far++
        assertTrue("$far places differ", far < 60)
    }

    @Test fun fonts() {
        Fonts.phone; val d = File("/tmp/fonts-test").apply { deleteRecursively(); mkdirs() }; Fonts.dir = File(d, "fonts")
        val f = javaClass.getResource("/fonts/DejaVuSans.ttf")?.readBytes() ?: File("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf").readBytes(); val n = Fonts.add(f, "My Font.ttf"); assertEquals("own:My Font.ttf", n); assertEquals(listOf(n to "My Font"), Fonts.own()); assertNotNull(Fonts.of(n, 700, true)); assertNotNull("one that is gone", Fonts.of("own:nothing.ttf", 400, false))
        assertThrows(java.io.IOException::class.java) { Fonts.add("no".toByteArray(), "x.ttf") }; assertEquals(1, Fonts.own().size); Fonts.dir = null
    }
}
