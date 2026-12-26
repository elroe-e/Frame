package app.frame.sound

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow

/** One setting of an effect. [curve] says how a slider runs: even, or with the same step for each doubling. */
class Setting(val name: String, val lo: Float, val hi: Float, val rest: Float, val unit: String = "", val doubles: Boolean = false) {
    fun show(v: Float): String = when (unit) {
        "dB" -> if (lo == -60f && v <= lo) "Off" else "%+.1f dB".format(v)
        "Hz" -> if (v >= 1000) "%.1f kHz".format(v / 1000) else "%.0f Hz".format(v)
        "ms" -> if (v < 10) "%.1f ms".format(v) else "%.0f ms".format(v)
        "%" -> "%.0f%%".format(v * 100)
        ":1" -> if (v >= hi) "Wall" else "%.1f : 1".format(v)
        "st" -> "%+.1f semitones".format(v)
        "#" -> "%.0f".format(v)
        "s" -> "%.1f s".format(v)
        else -> "%.2f".format(v)
    }
}

private fun f(name: String, lo: Float, hi: Float, rest: Float, unit: String) = Setting(name, lo, hi, rest, unit, unit == "Hz" || unit == "ms" || unit == ":1")

/**
 * What can be done to a sound, in the order in which it is done. The settings are looked up by their place in the list, so new ones
 * only ever go to the end.
 */
enum class Fx(val label: String, val says: String, val settings: List<Setting>) {
    HUM("Hum remover", "Takes out the hum of the mains and what rings along with it.", listOf(f("Mains", 45f, 65f, 50f, "Hz"), f("How deep", 0f, 1f, .8f, "%"), f("How many", 1f, 10f, 6f, "#"))),
    GATE("Noise gate", "Turns down what is quieter than the threshold, such as the room between two sentences.", listOf(f("Threshold", -80f, 0f, -45f, "dB"), f("Ratio", 1f, 20f, 4f, ":1"), f("Turns down by", -80f, 0f, -20f, "dB"), f("Opens in", .1f, 100f, 2f, "ms"), f("Holds for", 1f, 1000f, 80f, "ms"), f("Closes in", 5f, 2000f, 150f, "ms"))),
    ESS("De-esser", "Softens a sharp S.", listOf(f("From", 2000f, 12000f, 5500f, "Hz"), f("Threshold", -60f, 0f, -30f, "dB"), f("At most", -24f, 0f, -8f, "dB"))),
    EQ("Equalizer", "Six bands. Drag the points.", List(6) { i -> listOf(
        f("On", 0f, 1f, if (i in 1..4) 1f else 0f, ""), f("Frequency", 20f, 20000f, listOf(80f, 120f, 400f, 2500f, 8000f, 16000f)[i], "Hz"), f("Gain", -24f, 24f, 0f, "dB"), f("Width", .3f, 12f, listOf(.71f, .71f, 1f, 1f, .71f, .71f)[i], "")) }.flatten()),
    COMP("Compressor", "Evens out loud and quiet.", listOf(f("Threshold", -60f, 0f, -20f, "dB"), f("Ratio", 1f, 20f, 3f, ":1"), f("Soft knee", 0f, 24f, 6f, "dB"), f("Attack", .1f, 200f, 10f, "ms"), f("Release", 10f, 2000f, 120f, "ms"), f("Make up", 0f, 24f, 0f, "dB"))),
    PITCH("Pitch", "Higher or lower at the same speed.", listOf(f("Pitch", -12f, 12f, 0f, "st"))),
    ECHO("Delay", "Repeats the sound.", listOf(f("Time", 10f, 2000f, 350f, "ms"), f("Repeats", 0f, .95f, .35f, "%"), f("Side to side", 0f, 1f, 0f, "%"), f("Darker each time", 0f, 1f, .3f, "%"), f("Amount", 0f, 1f, .25f, "%"))),
    REVERB("Reverb", "Puts the sound into a room.", listOf(f("Length", .2f, 10f, 1.4f, "s"), f("Size", .2f, 1f, .6f, "%"), f("Darker", 0f, 1f, .4f, "%"), f("Starts after", 0f, 200f, 15f, "ms").let { Setting(it.name, 0f, 200f, 15f, "ms") }, f("Amount", 0f, 1f, .2f, "%"))),
    LIMIT("Limiter", "Nothing gets louder than the ceiling.", listOf(f("Ceiling", -20f, 0f, -1f, "dB"), f("Push into it", 0f, 24f, 0f, "dB"), f("Release", 10f, 1000f, 80f, "ms")));

    companion object { /** The kinds of the equalizer's six bands. */ val BANDS = listOf("Low cut", "Low shelf", "Bell 1", "Bell 2", "High shelf", "High cut") }
}

/** An effect with its settings. It can be off without losing them. */
data class Effect(val fx: Fx, val on: Boolean = true, val v: List<Float> = fx.settings.map { it.rest }) {
    fun with(i: Int, x: Float) = copy(v = v.mapIndexed { k, o -> if (k == i) x.coerceIn(fx.settings[k].lo, fx.settings[k].hi) else o })
}

/** What a sound goes through: its effects, then how loud and on which side. */
data class Strip(val db: Float = 0f, val pan: Float = 0f, val units: List<Effect> = emptyList()) {
    operator fun get(f: Fx) = units.firstOrNull { it.fx == f }
    /** Effects always stand in the order of [Fx]. */
    fun with(u: Effect) = copy(units = (units.filter { it.fx != u.fx } + u).sortedBy { it.fx })
    fun without(f: Fx) = copy(units = units.filter { it.fx != f })
    val plain get() = db == 0f && pan == 0f && units.none { it.on }
    val gain get() = gain(db)
    /** How loud it is on the left and on the right. In the middle a sound keeps its loudness, and no side gets louder than that. */
    val sides get() = floatArrayOf(gain * if (pan <= 0) 1f else cos(pan * PI / 2).toFloat(), gain * if (pan >= 0) 1f else cos(pan * PI / 2).toFloat())
    /** Its effects that take time. When these change, a running mix has to be put together anew. */
    val slow get() = units.filter { it.on && (it.fx == Fx.PITCH || it.fx == Fx.LIMIT) }.map { it.fx }

    /** Louder or quieter by the way from [now] to [want] LUFS. Where the peaks would get too high, a limiter takes over. */
    fun toward(now: Float, peak: Float, want: Float): Strip {
        val by = want - now; val u = get(Fx.LIMIT)?.takeIf { it.on }
        if (u == null && peak + by <= -1f && db + by in LOW + 1..HIGH) return copy(db = db + by)
        // The fader comes after the limiter, so it goes to 0 for the ceiling to be what is heard.
        val l = u ?: Effect(Fx.LIMIT); val push = l.v[1] + by + db
        return if (push >= 0) copy(db = 0f).with(l.with(0, minOf(l.v[0], -1f)).with(1, push)) else copy(db = push).with(l.with(1, 0f))
    }

    fun toJson(): JSONObject = JSONObject().put("db", db.toDouble()).put("pan", pan.toDouble()).put("units", JSONArray(units.map { u -> JSONObject().put("fx", u.fx.name).put("on", u.on).put("v", JSONArray(u.v.map(Float::toDouble))) }))

    companion object {
        /** The fader's lower end is silence. */
        const val LOW = -60f
        const val HIGH = 12f
        fun gain(db: Float) = if (db <= LOW) 0f else 10f.pow(db / 20)
        fun fromJson(j: JSONObject) = Strip(j.getDouble("db").toFloat(), j.getDouble("pan").toFloat(), j.getJSONArray("units").let { a -> List(a.length()) { i -> val u = a.getJSONObject(i); val fx = Fx.valueOf(u.getString("fx")); val v = u.getJSONArray("v")
            Effect(fx, u.getBoolean("on"), fx.settings.mapIndexed { k, s -> if (k < v.length()) v.getDouble(k).toFloat() else s.rest }) } })
        /** Starting points for common work. */
        val PRESETS: List<Pair<String, Strip>> = listOf(
            "Clear voice" to Strip().with(eq(0 to listOf(1f, 90f, 0f, .71f), 2 to listOf(1f, 320f, -3f, 1f), 3 to listOf(1f, 3500f, 2.5f, .9f), 4 to listOf(1f, 9000f, 1.5f, .71f))).with(Effect(Fx.ESS)).with(Effect(Fx.COMP, true, listOf(-22f, 3f, 6f, 8f, 120f, 4f))),
            "Wind and rumble" to Strip().with(eq(0 to listOf(1f, 140f, 0f, .71f), 1 to listOf(1f, 200f, -4f, .71f))),
            "Music under a voice" to Strip(-14f).with(eq(3 to listOf(1f, 2500f, -4f, .7f))),
            "Phone call" to Strip().with(eq(0 to listOf(1f, 400f, 0f, 1f), 3 to listOf(1f, 1800f, 5f, .8f), 5 to listOf(1f, 3200f, 0f, 1f))),
            "Large hall" to Strip().with(Effect(Fx.REVERB, true, listOf(3.5f, .95f, .35f, 30f, .3f))),
            "Loud and safe" to Strip().with(Effect(Fx.COMP, true, listOf(-18f, 2.5f, 8f, 15f, 150f, 3f))).with(Effect(Fx.LIMIT)),
        )
        private fun eq(vararg b: Pair<Int, List<Float>>) = b.fold(Effect(Fx.EQ)) { u, (i, l) -> l.foldIndexed(u) { k, x, v -> x.with(i * 4 + k, v) } }
    }
}
