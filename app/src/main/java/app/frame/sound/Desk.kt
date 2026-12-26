package app.frame.sound

import app.frame.Timeline
import kotlin.math.abs
import kotlin.math.max

/** Several tracks that are mixed together before they go on, so that they can be treated as one. */
data class Bus(val id: String, val name: String, val strip: Strip = Strip())

/** A place where sounds come together: a track, a submix, a compound clip, or in the end the [MAIN] one, which leads nowhere. */
class Channel(val key: String, val strip: Strip, val to: Channel?) {
    companion object { const val MAIN = "main" }
}

/** Where the sound of each track goes, for a timeline that is itself heard through [out]. */
class Desk(t: Timeline, name: String = "", out: Channel? = null) {
    val main: Channel = Channel(name + Channel.MAIN, t.main, out)
    private val buses = t.buses.associate { it.id to Channel(name + it.id, it.strip, main) }
    private val lanes = t.audio.associate { it.id to Channel(name + it.id, it.strip, buses[it.bus] ?: main) }
    operator fun get(lane: String) = lanes.getValue(lane)
    val all get() = lanes.values + buses.values + main
}

/** How loud a moment was: the peak on both sides of every channel, how much the compressors turned down, and the loudness of all of it. */
class Reading(val atUs: Long, val peaks: Map<String, FloatArray>, val momentary: Float, val short: Float, val whole: Float, val truePeak: Float)

/** Puts the channels together, block by block. Every way through it takes equally long, however slow the effects on it are. */
class Mixer(ends: Collection<Channel>, private val measure: Boolean) {
    private inner class Node(val c: Channel) {
        val chain = Chain(c.strip)
        val from = ArrayList<Node>(); var own = 0
        /** What comes in from pieces directly, and what comes in altogether. */
        val sum = FloatArray(BLOCK * 2); var fed = false
        var late = 0
        val waits = ArrayList<Wait>(); lateinit var pieces: Wait
        private var want = c.strip.sides; private var left = want[0]; private var right = want[1]
        fun tune(s: Strip) { want = s.sides; chain.tune(s) }
        val peak = FloatArray(3)
        fun settle(): Int {
            val l = from.map { it.settle() }; val most = max(own, l.maxOrNull() ?: 0)
            l.forEach { waits += Wait(most - it) }; pieces = Wait(most - own); late = most + chain.latency
            return late
        }
        fun run(n: Int) {
            pieces.run(sum, n)
            for ((i, f) in from.withIndex()) { f.run(n); waits[i].run(f.sum, n); for (k in 0 until n * 2) sum[k] += f.sum[k] }
            if (!chain.empty) chain.run(sum, n)
            var a = 0f; var b = 0f; val dl = (want[0] - left) / n; val dr = (want[1] - right) / n
            for (i in 0 until n) { left += dl; right += dr; val l = sum[i * 2] * left; val r = sum[i * 2 + 1] * right; sum[i * 2] = l; sum[i * 2 + 1] = r; a = max(a, abs(l)); b = max(b, abs(r)) }
            left = want[0]; right = want[1]; peak[0] = a; peak[1] = b; peak[2] = chain.down
        }
        fun clear() { sum.fill(0f); from.forEach { it.clear() } }
    }
    private val nodes = LinkedHashMap<Channel, Node>()
    private fun node(c: Channel): Node = nodes[c] ?: Node(c).also { n -> nodes[c] = n; c.to?.let { node(it).from += n } }
    private val root: Node
    val loudness = if (measure) Loudness() else null
    init { ends.forEach { node(it) }; root = nodes.values.first { it.c.to == null } }

    /** Tells it how late the pieces on a channel come out of their own effects, before it starts. */
    fun late(c: Channel, by: Int) { node(c).let { it.own = max(it.own, by) } }
    /** How late everything comes out. */
    val latency by lazy { root.settle() }
    fun into(c: Channel) = nodes.getValue(c).sum

    fun tune(s: Map<String, Strip>) { for (n in nodes.values) s[n.c.key]?.let(n::tune) }
    fun clear() = root.clear()
    /** Mixes what lies in the channels. The result is in [out]. */
    fun run(n: Int) { root.run(n); loudness?.add(root.sum, n) }
    val out get() = root.sum

    fun reading(us: Long, whole: Float) = Reading(us, nodes.values.associate { it.c.key to it.peak.clone() }, loudness?.momentary ?: -120f, loudness?.short ?: -120f, whole, loudness?.truePeak ?: -120f)

    companion object { const val BLOCK = 1024 }
}
