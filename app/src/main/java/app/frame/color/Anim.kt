package app.frame.color

import org.json.JSONArray
import org.json.JSONObject

/** How a value gets from one key to the next: the handles of a Bezier curve from (0, 0) to (1, 1), time across and progress up. */
data class Ease(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    /** The progress after the share [t] of the time. */
    fun at(t: Float): Float {
        if (this == HOLD) return if (t >= 1) 1f else 0f
        if (this == LINEAR) return t
        fun b(a: Float, c: Float, u: Float) = 3 * a * u * (1 - u) * (1 - u) + 3 * c * u * u * (1 - u) + u * u * u
        var lo = 0f; var hi = 1f
        repeat(24) { val u = (lo + hi) / 2; if (b(x1, x2, u) < t) lo = u else hi = u }
        return b(y1, y2, (lo + hi) / 2)
    }

    companion object {
        val LINEAR = Ease(0f, 0f, 1f, 1f)
        val SMOOTH = Ease(.42f, 0f, .58f, 1f)
        /** Slow at the first key, or at the second. */
        val IN = Ease(.42f, 0f, 1f, 1f)
        val OUT = Ease(0f, 0f, .58f, 1f)
        /** Stays, and jumps at the next key. */
        val HOLD = Ease(1f, 0f, 1f, 0f)
    }
}

/** A value at a time, and how to leave it. One number, or several that belong together such as a position. */
data class Key(val us: Long, val value: List<Float>, val ease: Ease = Ease.LINEAR)

/**
 * A value that changes over time, for anything in Frame that can be animated. The keys are in order of time and no two share
 * one. What the time counts from is up to the owner: a clip's own settings use the time in its file, so that keys stay on
 * their picture when the clip is moved, cut or trimmed.
 */
data class Anim(val keys: List<Key>) {
    init { require(keys.isNotEmpty()) }

    fun at(us: Long): List<Float> {
        val i = keys.indexOfLast { it.us <= us }
        if (i < 0) return keys.first().value
        val a = keys[i]
        val b = keys.getOrNull(i + 1) ?: return a.value
        // Values of another size, such as a curve that gained a point, have nothing in between.
        if (a.value.size != b.value.size) return a.value
        val t = a.ease.at((us - a.us).toFloat() / (b.us - a.us))
        return if (t == 0f) a.value else List(a.value.size) { a.value[it] + (b.value[it] - a.value[it]) * t }
    }

    /** Puts a key here. A new one takes over the way the value moved at this place. */
    fun with(us: Long, value: List<Float>, ease: Ease? = null): Anim {
        val old = keys.firstOrNull { it.us == us }
        val k = Key(us, value, ease ?: old?.ease ?: keys.lastOrNull { it.us < us }?.ease ?: keys[0].ease)
        return Anim((keys.filter { it.us != us } + k).sortedBy { it.us })
    }

    fun each(f: (List<Float>) -> List<Float>) = Anim(keys.map { it.copy(value = f(it.value)) })

    /** Null when no key is left. */
    fun without(us: Long) = keys.filter { it.us != us }.takeIf { it.isNotEmpty() }?.let(::Anim)

    fun toJson() = JSONArray(keys.map { k ->
        JSONObject().put("at", k.us).put("value", JSONArray(k.value.map { it.toDouble() })).put("ease", JSONArray(listOf(k.ease.x1, k.ease.y1, k.ease.x2, k.ease.y2).map { it.toDouble() })) })

    companion object {
        private fun floats(a: JSONArray) = List(a.length()) { a.getDouble(it).toFloat() }
        fun fromJson(a: JSONArray) = Anim(List(a.length()) { i -> a.getJSONObject(i).let { k -> Key(k.getLong("at"), floats(k.getJSONArray("value")), floats(k.getJSONArray("ease")).let { (p, q, r, s) -> Ease(p, q, r, s) }) } })
    }
}
