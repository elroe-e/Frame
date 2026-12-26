import app.frame.*
import app.frame.media.*
import app.frame.sound.*
import app.frame.sound.Strip
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File
import kotlin.math.*

/** The sound engine: every effect does what its numbers say, and the mix is exact to the sample. */
class SoundTest {
    private val rnd = java.util.Random(7)
    private fun sine(hz: Double, db: Double, sec: Double = 2.0, phase: Double = 0.0) = FloatArray((sec * RATE).toInt() * 2) { i -> (10.0.pow(db / 20) * sin(2 * PI * hz * (i / 2) / RATE + phase)).toFloat() }
    private fun Process.play(b: FloatArray): FloatArray { val o = b.copyOf(b.size / 2048 * 2048); val p = FloatArray(2048); for (i in o.indices step 2048) { o.copyInto(p, 0, i, i + 2048); run(p, 1024); p.copyInto(o, i) }; return o }
    private fun through(b: FloatArray, vararg u: Effect) = Chain(u.fold(Strip()) { s, x -> s.with(x) }).play(b)
    private fun db(b: FloatArray, from: Double = .5, to: Double = 1.0): Double { val a = (b.size * from).toInt(); val z = (b.size * to).toInt(); return 10 * log10((a until z).sumOf { b[it].toDouble().pow(2) } / (z - a) * 2 + 1e-20) }
    /** How much of a tone is in a sound, in dB. */
    private fun tone(b: FloatArray, hz: Double): Double { val n = b.size / 2; var c = 0.0; var s = 0.0; for (i in n / 2 until n) { val w = .5 - .5 * cos(2 * PI * (i - n / 2) / (n / 2)); c += b[i * 2] * w * cos(2 * PI * hz * i / RATE); s += b[i * 2] * w * sin(2 * PI * hz * i / RATE) }; return 20 * log10(hypot(c, s) / (n / 2) * 4 + 1e-12) }
    private fun Effect.set(vararg p: Pair<Int, Float>) = p.fold(this) { u, (i, x) -> u.with(i, x) }

    @Test fun equalizerFollowsItsCurve() {
        val u = Effect(Fx.EQ).set(0 to 1f, 1 to 90f, 8 + 2 to -6f, 12 + 1 to 1000f, 12 + 2 to 12f, 16 + 2 to 4f, 20 to 1f, 21 to 12000f)
        for (hz in listOf(30.0, 90.0, 250.0, 400.0, 1000.0, 2500.0, 8000.0, 12000.0, 17000.0)) assertEquals("$hz Hz", Biquad.bands(u.v).sumOf { it.at(hz) }, db(through(sine(hz, -20.0), u)) + 20, .1)
        assertEquals(12.0, db(through(sine(1000.0, -20.0), Effect(Fx.EQ).set(13 to 1000f, 14 to 12f))) + 20, .05); assertEquals(-3.0, Biquad.highPass(90f, .707f).at(90.0), .05)
        val hum = Effect(Fx.HUM); assertTrue(db(through(sine(100.0, -20.0), hum)) < -32); assertEquals(-20.0, db(through(sine(440.0, -20.0), hum)), .3)
        assertEquals("nothing to do leaves every number as it was", sine(440.0, -3.0).toList().subList(0, 90000), through(sine(440.0, -3.0), Effect(Fx.EQ)).toList().subList(0, 90000))
    }

    @Test fun dynamicsTurnDownByTheirNumbers() {
        val c = Effect(Fx.COMP).set(0 to -20f, 1 to 4f, 2 to 0f, 3 to 5f, 4 to 200f)
        assertEquals("10 dB over at 4 to 1", -17.5, db(through(sine(1000.0, -10.0), c)), .4); assertEquals(-30.0, db(through(sine(1000.0, -30.0), c)), .05); assertEquals(-26.0, db(through(sine(1000.0, -30.0), c.set(5 to 4f))), .05)
        val g = Effect(Fx.GATE); assertEquals(-80.0, db(through(sine(1000.0, -60.0), g)), .5); assertEquals(-20.0, db(through(sine(1000.0, -20.0), g)), .05)
        val s = Effect(Fx.ESS); assertEquals(-17.5, db(through(sine(9000.0, -10.0), s)), 1.0); assertEquals(-10.0, db(through(sine(700.0, -10.0), s)), .3)
        // Whatever comes in, nothing gets over the ceiling, and what is quiet passes untouched but a little later.
        val l = Effect(Fx.LIMIT).set(0 to -1f, 1 to 18f); val noise = FloatArray(RATE * 4) { (rnd.nextGaussian() * if (it / 9000 % 3 == 0) .6 else .02).toFloat() }
        val o = through(noise, l); assertTrue(o.maxOf { abs(it) } <= 10f.pow(-1 / 20f) + 1e-6f); assertTrue(o.maxOf { abs(it) } > .85f)
        val quiet = sine(440.0, -20.0); val q = through(quiet, Effect(Fx.LIMIT)); val late = Chain(Strip().with(Effect(Fx.LIMIT))).latency; for (i in 5000..90000) assertEquals(quiet[i], q[i + late * 2], 1e-6f)
    }

    @Test fun roomsEchoesAndPitch() {
        val click = FloatArray(RATE * 2 * 4).also { it[2000] = 1f; it[2001] = 1f }
        val e = through(click, Effect(Fx.ECHO).set(0 to 250f, 1 to .5f, 3 to 0f, 4 to 1f)); assertEquals(1f, e[2000 + 24000], .01f); assertEquals(.5f, e[2000 + 48000], .01f); assertEquals(.25f, e[2000 + 72000], .01f)
        for (sec in listOf(.8f, 2f)) { val r = through(click, Effect(Fx.REVERB).set(0 to sec, 2 to 0f, 4 to 1f)); fun at(t: Double) = db(r, t / 4, (t + .1) / 4)
            assertEquals("falls by 60 dB in $sec s", 60.0 / sec, (at(.2) - at(.2 + sec / 2.0)) / (sec / 2.0), 60 / sec * .25); assertTrue("both sides differ", (30000 until 60000 step 2).any { abs(r[it] - r[it + 1]) > 1e-3 }) }
        for (st in listOf(-5f, 3f, 12f)) { val hz = 440 * 2.0.pow(st / 12.0); val p = through(sine(440.0, -12.0), Effect(Fx.PITCH).set(0 to st)); assertEquals("$st semitones", -12.0, tone(p, hz), 1.5); assertTrue(tone(p, 440.0) < -30) }
        // It stays in time: a click comes out where it should, within a few hundredths of a second.
        val p = Chain(Strip().with(Effect(Fx.PITCH).set(0 to 4f))); val o = p.play(click); val at = o.indices.filter { it % 2 == 0 }.maxByOrNull { abs(o[it]) }!! / 2; assertEquals(1000.0 + p.latency, at.toDouble(), 1000.0)
    }

    /** The measurements that EBU Tech 3341 asks of a loudness meter. */
    @Test fun loudnessReadsAsTheStandardSays() {
        fun of(vararg p: Pair<Double, Double>) = Loudness().also { l -> for ((db, sec) in p) l.add(sine(1000.0, db, sec), (sec * RATE).toInt()) }
        of(-23.0 to 20.0).let { assertEquals(-23f, it.whole, .1f); assertEquals(-23f, it.short, .1f); assertEquals(-23f, it.momentary, .1f); assertEquals(-23f, it.truePeak, .2f) }
        assertEquals(-33f, of(-33.0 to 20.0).whole, .1f); assertEquals(-23f, of(-36.0 to 10.0, -23.0 to 60.0, -36.0 to 10.0).whole, .1f)
        assertEquals(-23f, of(-72.0 to 10.0, -36.0 to 10.0, -23.0 to 60.0, -36.0 to 10.0, -72.0 to 10.0).whole, .1f); assertEquals(-23f, of(-26.0 to 20.0, -20.0 to 20.1, -26.0 to 20.0).whole, .1f)
        // The highest point lies between two samples.
        assertEquals(-6f, Loudness().also { it.add(sine(12000.0, -6.0206, 1.0, PI / 4), RATE) }.truePeak, .3f)
        assertEquals(-120f, Loudness().whole, 0f)
    }

    private fun wav(name: String, b: FloatArray, bits: Int = 32) = File.createTempFile(name, ".wav").also { f -> f.deleteOnExit(); java.io.RandomAccessFile(f, "rw").use { r -> Wav(r.fd, 2, bits).use { it.write(b, b.size / 2) } } }
    private fun item(id: String, f: File, start: Double, from: Double, to: Double, strip: Strip? = null, ch: Channel? = null, v: Float = 1f) = Playable(id, (start * 1e6).toLong(), (from * 1e6).toLong(), (to * 1e6).toLong(), 25.0, v, f.path, { error("") }, { FfmpegAudio(f.path) }, strip = strip, to = ch)
    private fun mix(l: List<Playable>, from: Double, to: Double, ch: Collection<Channel> = emptyList(), each: (Mixdown, Int) -> Unit = { _, _ -> }): FloatArray = Mixdown(l, (from * 1e6).toLong(), (to * 1e6).toLong(), false, ch).use { m -> val o = ArrayList<FloatArray>(); var k = 0; while (m.next { b, n -> o += b.copyOf(n * 2) }) each(m, k++)
        FloatArray(o.sumOf { it.size }).also { var at = 0; for (b in o) { b.copyInto(it, at); at += b.size } } }

    @Test fun wavFilesHoldWhatWasWritten() {
        val b = FloatArray(20000) { (rnd.nextFloat() * 2 - 1) * .9f }
        for ((bits, off) in listOf(16 to 2e-5f, 24 to 2e-7f, 32 to 0f)) { val f = wav("bits", b, bits); assertEquals(44L + 20000 * bits / 8, f.length()); val o = FfmpegAudio(f.path).use { a -> generateSequence { a.next()?.first }.flatMap { it.asSequence() }.toList() }; assertEquals(20000, o.size); for (i in b.indices) assertEquals(b[i], o[i], off + 1e-7f) }
    }

    @Test fun everyWayThroughTheMixerIsEquallyLong() {
        val click = FloatArray(RATE * 4).also { it[RATE] = .25f; it[RATE + 1] = .25f }; val f = wav("click", click); val at = 24000
        val main = Channel("main", Strip().with(Effect(Fx.LIMIT)), null); val bus = Channel("bus", Strip().with(Effect(Fx.PITCH)), main); val a = Channel("a", Strip(), main); val b = Channel("b", Strip().with(Effect(Fx.LIMIT)), bus)
        val l = listOf(item("1", f, 0.0, 0.0, 2.0, ch = a), item("2", f, 0.0, 0.0, 2.0, Strip().with(Effect(Fx.LIMIT)), a), item("3", f, 0.0, 0.0, 2.0, ch = b), item("4", f, 0.0, 0.0, 2.0, ch = main))
        val o = mix(l, 0.0, 2.0, listOf(main, bus, a, b)); assertEquals(RATE * 4, o.size); val top = o.indices.maxByOrNull { abs(o[it]) }!!; assertEquals(at, top / 2)
        assertTrue("all four at the same sample", o[at * 2] > .8f); assertEquals(0f, o.indices.filter { it / 2 != at && abs(it / 2 - at) < 20000 }.maxOf { abs(o[it]) }, .02f)
        // From the middle too.
        assertEquals(at - 12000, mix(l, .25, 2.0, listOf(main, bus, a, b)).let { x -> x.indices.maxByOrNull { abs(x[it]) }!! / 2 })
    }

    @Test fun cutsAreNotHeardAndSettingsChangeWithoutAClick() {
        val f = wav("tone", FloatArray(RATE * 8) { (.3 * sin(2 * PI * 220 * (it / 2) / RATE) + .1 * sin(2 * PI * 1330 * (it / 2) / RATE)).toFloat() }); val s = Strip.PRESETS[0].second
        val whole = mix(listOf(item("1", f, 0.0, 0.0, 4.0, s)), 0.0, 4.0); val cut = mix(listOf(item("1", f, 0.0, 0.0, 1.24, s), item("2", f, 1.24, 1.24, 2.6, s), item("3", f, 2.6, 2.6, 4.0, s)), 0.0, 4.0)
        for (i in whole.indices) assertEquals(whole[i], cut[i], 1e-4f)
        // A fader and an equalizer that move while it plays.
        val c = Channel("a", Strip(), Channel("main", Strip(), null)); fun jump(b: FloatArray) = (2 until b.size).maxOf { abs(b[it] - b[it - 2]) }
        val still = mix(listOf(item("1", f, 0.0, .5, 3.5, ch = c)), 0.0, 3.0); val o = mix(listOf(item("1", f, 0.0, .5, 3.5, ch = c)), 0.0, 3.0) { m, k -> if (k in 20..60) m.tune(Mixdown.Tuning(mapOf("a" to Strip(-(k - 20) * .5f).with(Effect(Fx.EQ).with(10, (k - 20) * .3f))), emptyMap())) }
        assertTrue("${jump(o)} ${jump(still)}", jump(o) < jump(still) * 1.8f); assertTrue(db(o, .8) < db(still, .8) - 10)
        // An echo goes on after its clip.
        val e = mix(listOf(item("1", f, 0.0, 0.0, 1.0, Strip().with(Effect(Fx.ECHO).set(0 to 500f, 4 to 1f))), item("2", f, 3.0, 0.0, 1.0, v = 0f)), 0.0, 4.0); assertTrue(db(e, .26, .36) > -30)
    }

    @Test fun tracksSubmixesAndSidesOfAProject() {
        val f = wav("tone", sine(500.0, -20.0, 4.0)); val m = Media("m", "x", "x.wav", VideoInfo(0, 0, 25.0, 4_000_000, "", 0, "", false, false, 0, true), ready = true, soundOnly = true)
        fun seg(id: String) = Segment(id, "m", 0, 2_000_000)
        val t = Timeline("t", "T", listOf(Lane("v1"), Lane("a1", Kind.AUDIO, listOf(seg("1")), strip = Strip(-6f, -1f), bus = "b"), Lane("a2", Kind.AUDIO, listOf(seg("2").copy(sound = Strip(pan = 1f))))), buses = listOf(Bus("b", "Voices", Strip(-4f))), main = Strip(1f))
        val d = Document(listOf(m), listOf(t))
        fun play(d: Document): FloatArray { val desk = Desk(d.timeline); return mix(d.heard(d.timeline, desk).map { h -> item(h.s.id, f, h.s.startUs / 1e6, h.s.inUs / 1e6, h.s.outUs / 1e6, h.s.sound, h.to, h.s.volume) }, 0.0, 2.0, desk.all) }
        fun sides(b: FloatArray) = (0..1).map { s -> 10 * log10(b.indices.filter { it % 2 == s }.sumOf { b[it].toDouble().pow(2) } / b.size * 4 + 1e-20) }
        val (l, r) = sides(play(d)); assertEquals(-29.0, l, .1); assertEquals(-19.0, r, .1)
        // As one clip it sounds the same, and taking it apart brings the pieces back.
        val c = d.compound(setOf("1", "2"), "in", "C"); sides(play(c)).let { (x, y) -> assertTrue("$x $y", abs(y + 19) < .1) }
        assertEquals(c, Document.fromJson(JSONObject(c.toJson().toString()))); assertEquals(d, Document.fromJson(JSONObject(d.toJson().toString())))
        assertEquals(-19.0, sides(play(d.withTimeline(t.copy(lanes = t.lanes.map { it.copy(solo = it.id == "a2") }))))[1], .1); assertTrue(sides(play(d.withTimeline(t.copy(lanes = t.lanes.map { it.copy(solo = it.id == "a2") }))))[0] < -90)
        val v = with(app.frame.ui.Voice) { t.spoken(Segment("v", "m", 333_333, 1_500_000).copy(startUs = 400_000)) }; assertEquals(4, v.lanes.size); assertEquals(333_333L, v["v"]!!.inUs); assertEquals(400_000L, v["v"]!!.startUs); assertTrue(v["v"]!!.outUs <= 1_500_000)
    }

    @Test fun mixReachesTheLoudnessAskedFor() {
        val f = wav("speech", FloatArray(RATE * 24) { i -> val t = i / 2 / RATE.toDouble(); ((.05 + .25 * max(0.0, sin(2 * PI * 1.7 * t))) * (sin(2 * PI * 180 * t) + .5 * sin(2 * PI * 960 * t) + .4 * rnd.nextGaussian() * .5) * if (t % 5 < 4) 1.0 else .01).toFloat() })
        for (want in listOf(-14f, -23f)) { fun measure(s: Strip) = timelineSound(listOf(item("1", f, 0.0, 0.0, 12.0)), 0, 12_000_000, true, listOf(Channel("main", s, null))) { true }!!
            val a = measure(Strip()); val s = Strip().toward(a.whole, a.truePeak, want); val b = measure(s); assertEquals("${a.says} to $want: ${b.says}, $s", want, b.whole, .5f); assertTrue(b.truePeak < -.5f) }
        assertEquals(-3f, Strip().toward(-20f, -10f, -23f).db, 0f); assertNull(Strip().toward(-20f, -10f, -23f)[Fx.LIMIT]); assertEquals(6f, Strip().toward(-20f, -3f, -14f)[Fx.LIMIT]!!.v[1], 0f)
    }

    @Test fun sixteenTracksPlayWithTimeToSpare() {
        val f = wav("noise", FloatArray(RATE * 40) { (rnd.nextGaussian() * .1).toFloat() }); val main = Channel("main", Strip().with(Effect(Fx.LIMIT)), null); val s = Strip.PRESETS[0].second
        val l = List(16) { item("$it", f, 0.0, 0.0, 20.0, ch = Channel("a$it", s.with(s[Fx.EQ]!!.with(4, 1f).with(6, 3f).with(20, 1f)), main)) }
        mix(l, 0.0, 4.0); val a = System.nanoTime(); var worst = 0L; var last = a; mix(l, 0.0, 20.0) { _, _ -> val n = System.nanoTime(); worst = max(worst, n - last); last = n }
        val times = 20 / ((System.nanoTime() - a) / 1e9); println("SPEED 16 tracks with equalizer and compressor: %.1f times as fast as they play, slowest block %.1f ms of 21".format(times, worst / 1e6)); assertTrue("$times", times > 3)
    }

    @Test fun waveformsShowWhereItIsLoud() {
        val f = wav("steps", FloatArray(RATE * 4) { val t = it / 2 / RATE.toDouble(); if (t in .5..1.0) .64f else if (t > 1.5) .01f else 0f }); val o = File.createTempFile("wave", ".wave"); Waves.make(2_000_000, o, {}) { FfmpegAudio(f.path) }; val w = Waves.read(o); o.delete()
        assertEquals(0f, w.peak(0, 400_000), .01f); assertEquals(.8f, w.peak(600_000, 610_000), .01f); assertEquals(.8f, w.peak(0, 2_000_000), .01f); assertEquals(.1f, w.peak(1_600_000, 1_900_000), .01f); assertEquals(0f, w.peak(9_000_000, 9_100_000), 0f); assertEquals(.8f, w.peak(-50_000, 700_000), .01f)
    }
}
