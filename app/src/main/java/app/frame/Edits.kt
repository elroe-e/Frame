package app.frame

/** Why an edit cannot be done, in words for the person. */
class Refused(why: String) : Exception(why)

/** The part of a clip that an edit puts on the timeline. */
fun Media.chosen(): LongRange {
    val end = info?.durationUs ?: 0
    val from = if (markIn in 0 until end) markIn else 0
    return from..(if (markOut in (from + 1)..end) markOut else end)
}

/** Takes the size and frame rate from a clip. */
fun Timeline.shaped(m: Media) = m.shape.let { (w, h) -> copy(width = w, height = h, rate = Rate.of(m.info?.fps ?: 25.0)) }

/**
 * One edit. Every command below makes a new timeline and leaves the old one alone, so undo always works. Pieces that are cut
 * in two on several lanes at once keep their partners: [links] names the new pairs.
 */
private class Cutter(val t: Timeline) {
    private val links = HashMap<String, String>()

    fun split(s: Segment, us: Long): List<Segment> = if (us <= s.startUs || us >= s.endUs) listOf(s) else {
        val cut = s.inUs + us - s.startUs
        listOf(s.copy(outUs = cut, outro = null), s.copy(id = newId(), startUs = us, inUs = cut, intro = null, link = s.link?.let { links.getOrPut(it, ::newId) }))
    }

    /** Clears [a] until [b] on a lane. */
    fun carve(l: Lane, a: Long, b: Long): Lane = l.copy(items = l.items.flatMap { split(it, a) }.flatMap { split(it, b) }.filter { it.endUs <= a || it.startUs >= b })

    fun put(l: Lane, s: Segment): Lane = carve(l, s.startUs, s.endUs).let { c -> c.copy(items = (c.items + s).sortedBy { it.startUs }) }
}

internal fun Timeline.lanes(f: (Lane) -> Lane) = copy(lanes = lanes.map(f))
private fun Lane.shift(from: Long, by: Long) = copy(items = items.map { if (it.startUs >= from) it.copy(startUs = it.startUs + by) else it })

private fun Timeline.free(l: Lane?) { if (l?.locked == true) throw Refused("Track ${nameOf(l)} is locked.") }

/** Whether pieces of one track could lie on the other. */
internal fun Lane.like(o: Lane) = kind == o.kind && (caps == null) == (o.caps == null)

/** V1, V2, A1 and so on. Tracks of subtitles are S1, S2. */
fun Timeline.nameOf(l: Lane) = (if (l.kind == Kind.VIDEO) "V" else "A").let { if (l.caps != null) "S" else it } + (lanes.filter { it.like(l) }.indexOfFirst { it.id == l.id } + 1)

/** Pieces that belong together with the given ones. */
fun Timeline.linked(ids: Set<String>): Set<String> {
    val links = items.filter { it.id in ids && it.link != null }.mapTo(HashSet()) { it.link }
    return if (links.isEmpty()) ids else ids + items.filter { it.link in links }.map { it.id }
}

/** The picture and sound of a clip's chosen part at a time, for the lanes that take new clips. */
private fun Timeline.source(m: Media, at: Long, v: Lane?, a: Lane?, name: String = newId(), upTo: Long = Long.MAX_VALUE): Map<String, Segment> {
    val part = m.chosen()
    val start = rate.snap(maxOf(0, at))
    val end = minOf(rate.floor(start + part.last - part.first + 1), upTo) // the 1 allows for lengths rounded down by the camera
    if (end <= start) throw Refused("This part of ${m.name} is shorter than one frame.")
    val picture = v != null && !m.soundOnly; val sound = a != null && m.hasSound
    if (!picture && !sound) throw Refused(if (m.soundOnly) "Choose an audio track for new clips first." else "Choose a video or audio track for new clips first.")
    free(v.takeIf { picture }); free(a.takeIf { sound })
    val link = if (picture && sound) name else null
    val s = Segment(name, m.id, part.first, part.first + end - start).copy(startUs = start, link = link)
    return buildMap { if (picture) put(v!!.id, s); if (sound) put(a!!.id, if (picture) s.copy(id = "$name.a") else s) }
}

private val Timeline.intoVideo get() = plain.firstOrNull { it.target }
private val Timeline.intoAudio get() = audio.firstOrNull { it.target }
/** The first picture decides the size and frame rate. Sound that is there already moves to the new frames. */
private fun Timeline.sized(m: Media) = if (width == 0 && !m.soundOnly) shaped(m).let { at(it.rate).copy(width = it.width, height = it.height) } else this

/** Puts the clip over whatever is there. */
fun Timeline.overwrite(m: Media, at: Long): Timeline = sized(m).run {
    val new = source(m, at, intoVideo, intoAudio); val c = Cutter(this)
    lanes { l -> new[l.id]?.let { c.put(l, it) } ?: l }
}

/** Makes room at [at] on every unlocked lane and puts the clip there. */
fun Timeline.insert(m: Media, at: Long): Timeline = sized(m).run {
    val new = source(m, at, intoVideo, intoAudio); val c = Cutter(this)
    val s = new.values.first()
    lanes { l -> if (l.locked) l else l.copy(items = l.items.flatMap { c.split(it, s.startUs) }).shift(s.startUs, s.lengthUs).evened(rate).let { x -> new[l.id]?.let { c.put(x, it) } ?: x } }
}

/** Puts the clip after everything on the lanes it goes to. A sound recording gets a track of its own, from the start. */
fun Timeline.append(m: Media, name: String = newId()): Timeline = sized(m).run {
    if (m.soundOnly) {
        val own = audio.firstOrNull { it.items.isEmpty() && !it.locked }?.id ?: "$name.t"
        val t = if (audio.any { it.id == own }) this else addLane(Kind.AUDIO, own)
        val s = t.source(m, 0, null, t.lanes.first { it.id == own }, name).getValue(own)
        return t.lanes { l -> if (l.id == own) l.copy(items = listOf(s)) else l }
    }
    // Clips from an import always find a lane, even if none is chosen for new clips.
    val v = intoVideo ?: plain.first(); val a = intoAudio ?: audio.firstOrNull()
    val at = listOfNotNull(v.takeIf { !m.soundOnly }, a.takeIf { m.hasSound }).maxOfOrNull { it.items.lastOrNull()?.endUs ?: 0 } ?: 0
    val new = source(m, at, v.copy(locked = false), a?.copy(locked = false), name); val c = Cutter(this)
    lanes { l -> new[l.id]?.let { c.put(l, it) } ?: l }
}

/** Changes the clip of the piece at [at] and keeps the piece's place, length and grade. */
fun Timeline.replace(m: Media, at: Long): Timeline {
    val v = intoVideo ?: throw Refused("Choose a video track for new clips first.")
    if (m.soundOnly) throw Refused("${m.name} has no picture.")
    val old = v.items.firstOrNull { at >= it.startUs && at < it.endUs } ?: throw Refused("There is no clip on track ${nameOf(v)} at the playhead.")
    free(v)
    val part = m.chosen()
    if ((m.info?.durationUs ?: 0) - part.first < old.lengthUs - 1) throw Refused("${m.name} is too short here. The piece needs ${"%.1f".format(old.lengthUs / 1e6)} seconds from the in point.")
    return map { s ->
        val sound = s.id != old.id && s.link != null && s.link == old.link
        if (s.id == old.id || (sound && m.hasSound && laneOf(s.id)?.locked == false)) (part.first + s.startUs - old.startUs).let { from ->
            // Keys stay at their place in the piece. Grades shared between pieces belong to the old clip.
            s.copy(media = m.id, paint = null, inUs = from, outUs = from + s.lengthUs, speed = null, pose = s.pose.timed { it + from - s.inUs }, nodes = s.nodes.map { it.moved(from - s.inUs) }, effects = s.effects.map { it.moved(from - s.inUs) }, versions = s.versions.map { v -> v.copy(nodes = v.nodes.map { it.moved(from - s.inUs) }) })
                .let { if (it.shared) it.copy(shared = false, version = null, versions = emptyList()) else it } } else s
    }.let { t -> // sound that reached beyond the picture keeps only what the new file has, in whole frames
        val zero = part.first - old.startUs; val length = m.info?.durationUs ?: 0
        t.copy(lanes = t.lanes.map { l -> l.copy(items = l.items.mapNotNull { s ->
            if (s.media != m.id || s.link == null || s.link != old.link || s.id == old.id) return@mapNotNull s
            val a = maxOf(s.startUs, rate.floor(-zero).let { if (it + zero < 0) rate.us(rate.frame(it) + 1) else it })
            val b = minOf(s.endUs, rate.floor(length - zero + 1))
            if (b <= a) null else if (a == s.startUs && b == s.endUs) s else s.copy(startUs = a, inUs = a + zero, outUs = b + zero)
        }) }) }
}

/** Puts the clip on the first track above everything that shows at that time, on a new track if there is none. */
fun Timeline.onTop(m: Media, at: Long): Timeline = sized(m).run {
    if (m.soundOnly) throw Refused("${m.name} has no picture.")
    val s = source(m, at, Lane("?"), null).values.first()
    fun Lane.busy() = items.any { it.startUs < s.endUs && it.endUs > s.startUs }
    var t = this
    val above = t.plain.drop(t.plain.indexOfLast { it.busy() } + 1).firstOrNull { !it.locked }?.id ?: newId().also { t = t.addLane(Kind.VIDEO, it) }
    val beside = if (!m.hasSound) null else t.audio.firstOrNull { !it.busy() && !it.locked }?.id ?: newId().also { t = t.addLane(Kind.AUDIO, it) }
    val new = t.source(m, at, t.lanes.first { it.id == above }, t.lanes.firstOrNull { it.id == beside })
    val c = Cutter(t)
    t.lanes { l -> new[l.id]?.let { c.put(l, it) } ?: l }
}

internal fun Timeline.freeAll(ids: Set<String>) = lanes.forEach { l -> if (l.locked && l.items.any { it.id in ids }) free(l) }

/** Takes pieces away and leaves a gap. */
fun Timeline.lift(ids: Set<String>): Timeline { freeAll(ids); return lanes { l -> l.copy(items = l.items.filter { it.id !in ids }) } }

/** Moves everything from [first] on by [by]. A lane without room for that stays as it is. [on] gives lanes a time of their own. */
private fun Timeline.ripple(first: Long, by: Long, keep: Set<String> = emptySet(), on: Map<String, Long> = emptyMap()) = lanes { l ->
    val from = on[l.id] ?: first
    val next = l.items.firstOrNull { it.startUs >= from && it.id !in keep }
    val before = l.items.lastOrNull { it.startUs < from || it.id in keep }
    if (l.locked || next == null || next.startUs + by < (before?.endUs ?: 0)) l else l.copy(items = l.items.map { if (it.startUs >= from && it.id !in keep) it.copy(startUs = it.startUs + by) else it }).evened(rate)
}

/** Takes pieces away and closes the gap they leave, as far as nothing else plays there. */
fun Timeline.rippleDelete(ids: Set<String>): Timeline {
    freeAll(ids)
    // The stretch of time each group of linked pieces took, joined where they overlap, from the last to the first.
    val spans = ArrayList<LongArray>()
    for (s in items.filter { it.id in ids }.sortedBy { it.startUs }) spans.lastOrNull()?.takeIf { s.startUs < it[1] }?.let { it[1] = maxOf(it[1], s.endUs) } ?: spans.add(longArrayOf(s.startUs, s.endUs))
    val main = lanes.filter { l -> l.items.any { it.id in ids } }.map { it.id }
    var t = lift(ids)
    for ((a, b) in spans.reversed().map { it[0] to it[1] }) {
        // What still plays there on the lanes that lost a piece limits how far they can close up.
        val end = t.lanes.filter { it.id in main }.minOf { l -> l.items.firstOrNull { it.endUs > a && it.startUs < b }?.startUs ?: b }
        val start = t.lanes.filter { it.id in main }.maxOf { l -> l.items.lastOrNull { it.startUs < a && it.endUs > a }?.endUs ?: a }
        if (end > start) t = t.ripple(end, start - end)
    }
    return t
}

/** Closes the empty stretch at [at] on the lane. */
fun Timeline.closeGap(lane: String, at: Long): Timeline {
    val l = lanes.first { it.id == lane }
    val a = l.items.lastOrNull { it.endUs <= at }?.endUs ?: 0
    val next = l.items.firstOrNull { it.startUs > at } ?: return this
    free(l)
    return ripple(next.startUs, a - next.startUs)
}

/** Cuts pieces at a time: the given ones, or everything on the unlocked lanes. */
fun Timeline.cut(us: Long, ids: Set<String>? = null): Timeline {
    val at = rate.snap(us); val c = Cutter(this)
    return lanes { l -> if (l.locked) l else l.copy(items = l.items.flatMap { if (ids == null || it.id in ids) c.split(it, at) else listOf(it) }) }
}

/**
 * Moves pieces by a time and a number of tracks. Pieces of the [held] kind change tracks and go over whatever lies there.
 * The others come along on their own track. Where that would take away part of a clip whose other half stays, they go to
 * a free track instead.
 */
fun Timeline.move(ids: Set<String>, byUs: Long, up: Int = 0, held: Kind? = null): Timeline {
    freeAll(ids)
    val first = items.filter { it.id in ids }.minOfOrNull { it.startUs } ?: return this
    val by = rate.snap(maxOf(0, first + byUs)) - first
    var t = this
    val kinds = lanes.filter { l -> l.items.any { it.id in ids } }.mapTo(HashSet()) { it.kind }
    val kind = held?.takeIf { it in kinds } ?: if (Kind.VIDEO in kinds) Kind.VIDEO else Kind.AUDIO
    val step = if (kind == Kind.AUDIO) -up else up
    val places = HashMap<String, Int>()
    for (l in lanes) { val i = lanes.filter { it.like(l) }.indexOf(l); for (s in l.items) if (s.id in ids) places[s.id] = if (l.kind == kind && l.caps == null) i + step else i }
    if (places.values.any { it < 0 }) return this
    while (places.any { (id, i) -> i >= t.lanes.count { it.like(laneOf(id)!!) } }) t = t.addLane(kind, newId())
    val moving = lanes.flatMap { l -> l.items.filter { it.id in ids }.map { Triple(t.lanes.filter { x -> x.like(l) }[places[it.id]!!], l, it) } }
    moving.forEach { t.free(it.first) }
    val c = Cutter(t)
    t = t.lanes { l -> l.copy(items = l.items.filter { it.id !in ids }) }
    val stays = t
    val covered = HashSet<String>() // links of the clips that the held pieces were dropped on
    for ((to, from, s) in moving.sortedBy { it.second.kind != kind }) {
        // Rounded at both ends, so the piece still covers whole frames.
        val start = rate.snap(s.startUs + by); val end = rate.snap(s.endUs + by)
        fun Lane.under() = items.filter { it.startUs < end && it.endUs > start }
        var goal = to.id
        if (from.kind == kind) stays.lanes.first { it.id == goal }.under().mapNotNullTo(covered) { it.link }
        else if (t.lanes.first { it.id == goal }.under().any { it.link == null || it.link !in covered }) {
            val same = t.lanes.filter { it.like(from) }; val at = same.indexOfFirst { it.id == goal }
            // A picture only goes up, where it still shows.
            val l = same.drop(at + 1) + if (from.kind == Kind.AUDIO) same.take(at) else emptyList()
            goal = l.firstOrNull { !it.locked && it.under().isEmpty() }?.id ?: newId().also { t = t.addLane(from.kind, it) }
        }
        t = t.lanes { l -> if (l.id != goal) l else c.put(l, s.copy(startUs = start, outUs = s.inUs + end - start)) }
    }
    return t
}

/** Changes places with the piece before or after it, together with their linked pieces. */
fun Timeline.swap(id: String, by: Int): Timeline {
    val l = laneOf(id) ?: return this
    val i = l.items.indexOfFirst { it.id == id }
    val other = l.items.getOrNull(i + by) ?: return this
    val (a, b) = if (by > 0) l.items[i] to other else other to l.items[i]
    val first = linked(setOf(a.id)); val second = linked(setOf(b.id))
    freeAll(first + second)
    val gap = b.startUs - a.endUs
    val t = lanes { x -> x.copy(items = x.items.map { if (it.id in first) it.copy(startUs = rate.snap(it.startUs + b.lengthUs + gap)) else if (it.id in second) it.copy(startUs = rate.snap(it.startUs - a.lengthUs - gap)) else it }.sortedBy { it.startUs }).evened(rate) }
    if (t.lanes.any { x -> x.items.zipWithNext().any { (p, q) -> p.endUs > q.startUs } || x.items.any { it.startUs < 0 } }) throw Refused("Linked sound is in the way. Unlink it first.")
    return t
}

/** Moving a piece can put its ends a microsecond beside their frames, because of rounding. This puts them back. */
internal fun Lane.evened(r: Rate) = copy(items = items.map { s -> val a = r.snap(s.startUs); val e = r.snap(s.endUs); if (a == s.startUs && e == s.endUs) s else s.copy(startUs = a, outUs = s.inUs + e - a) })

/**
 * Moves one edge of pieces by [byUs]. With [ripple] whatever comes later moves along; without it the edge stops at the
 * neighbour. [length] gives how long a file is.
 */
fun Timeline.trim(ids: Set<String>, start: Boolean, byUs: Long, ripple: Boolean, length: (Segment) -> Long): Timeline {
    freeAll(ids)
    val all = items.filter { it.id in ids }
    if (all.isEmpty()) return this
    if (lanes.any { l -> l.items.count { it.id in ids } > 1 }) throw Refused("Trim one clip on a track at a time.")
    val frame = rate.us(1)
    var lo = Long.MIN_VALUE / 4; var hi = Long.MAX_VALUE / 4
    for (s in all) {
        val l = laneOf(s.id)!!.items; val i = l.indexOf(s)
        if (start) {
            lo = maxOf(lo, -s.inUs, if (ripple) lo else (l.getOrNull(i - 1)?.takeIf { it.id !in ids }?.endUs ?: 0) - s.startUs)
            hi = minOf(hi, s.lengthUs - frame)
        } else {
            lo = maxOf(lo, frame - s.lengthUs)
            hi = minOf(hi, maxOf(0, s.wholeUs(length(s)) - s.outUs), if (ripple) hi else (l.getOrNull(i + 1)?.takeIf { it.id !in ids }?.startUs ?: Long.MAX_VALUE / 2) - s.endUs)
        }
    }
    val edge = if (start) all.minOf { it.startUs } else all.maxOf { it.endUs }
    // On a frame, and never past the limits.
    var to = rate.snap(edge + byUs.coerceIn(lo, maxOf(lo, hi)))
    if (to - edge > hi) to = rate.us(rate.frame(to) - 1)
    if (to - edge < lo) to = rate.us(rate.frame(to) + 1)
    val by = to - edge
    if (by == 0L) return this
    if (!ripple) return map { s -> if (s.id !in ids) s else if (start) s.copy(startUs = s.startUs + by, inUs = s.inUs + by) else s.copy(outUs = s.outUs + by) }.even()
    // The piece keeps its place, and everything after it closes up or makes room.
    // Picture and sound can end at different times, so their own tracks move from where each one ends.
    val end = all.minOf { it.endUs }
    val ends = all.associate { laneOf(it.id)!!.id to it.endUs }
    val grown = if (start) -by else by
    val room = if (grown > 0) ripple(end, grown, ids, ends) else this
    val t = room.map { s -> if (s.id !in ids) s else if (start) s.copy(inUs = s.inUs + by) else s.copy(outUs = s.outUs + by) }
    return (if (grown < 0) t.ripple(end, grown, ids, ends) else t).even()
}

private fun Timeline.even() = lanes { it.evened(rate) }

/** The nearest time of a frame to [edge] moved by [by], but within limits that are counted from [edge]. */
private fun Timeline.within(edge: Long, by: Long, lo: Long, hi: Long): Long {
    if (hi < lo) return 0
    var to = rate.snap(edge + by.coerceIn(lo, hi))
    if (to - edge > hi) to = rate.us(rate.frame(to) - 1)
    if (to - edge < lo) to = rate.us(rate.frame(to) + 1)
    return if (to - edge in lo..hi) to - edge else 0
}

/** The neighbours that touch a piece on its track. */
private fun Timeline.beside(s: Segment): Pair<Segment?, Segment?> { val l = laneOf(s.id)!!.items; val i = l.indexOfFirst { it.id == s.id }
    return l.getOrNull(i - 1)?.takeIf { it.endUs == s.startUs } to l.getOrNull(i + 1)?.takeIf { it.startUs == s.endUs } }

private fun Timeline.pick(ids: Set<String>): List<Segment> {
    freeAll(ids)
    if (lanes.any { l -> l.items.count { it.id in ids } > 1 }) throw Refused("Trim one clip on a track at a time.")
    return items.filter { it.id in ids }
}

/** Moves the cut between pieces and the ones beside them. One gets longer by what the other gets shorter, and nothing else moves. */
fun Timeline.roll(ids: Set<String>, start: Boolean, byUs: Long, length: (Segment) -> Long): Timeline {
    val cuts = pick(ids).mapNotNull { s -> beside(s).let { (a, b) -> if (start) a?.let { it to s } else b?.let { s to it } } }
    if (cuts.isEmpty()) throw Refused("There is no clip right beside this end.")
    val frame = rate.us(1)
    val by = within(cuts[0].second.startUs, byUs, cuts.maxOf { (a, b) -> maxOf(frame - a.lengthUs, -b.inUs) }, cuts.minOf { (a, b) -> minOf(maxOf(0, a.wholeUs(length(a)) - a.outUs), b.lengthUs - frame) })
    if (by == 0L) return this
    val left = cuts.mapTo(HashSet()) { it.first.id }; val right = cuts.mapTo(HashSet()) { it.second.id }
    // A piece in the middle of three can be on both sides, when a cut on another track is linked to its other end.
    return map { s -> s.let { if (it.id in left) it.copy(outUs = it.outUs + by) else it }.let { if (it.id in right) it.copy(startUs = it.startUs + by, inUs = it.inUs + by) else it } }.even()
}

/** Shows another part of the file in the same place. Keyframes of the picture's place stay where they are on the timeline. */
fun Timeline.slip(ids: Set<String>, byUs: Long, length: (Segment) -> Long): Timeline {
    val all = pick(ids).ifEmpty { return this }
    val by = within(0, byUs, all.maxOf { -it.inUs }, all.minOf { maxOf(0, it.wholeUs(length(it)) - it.outUs) })
    return if (by == 0L) this else map { s -> if (s.id !in ids) s else s.copy(inUs = s.inUs + by, outUs = s.outUs + by, pose = s.pose.timed { it + by }) }
}

/** Moves pieces between their neighbours, which get longer and shorter to make up for it. */
fun Timeline.slide(ids: Set<String>, byUs: Long, length: (Segment) -> Long): Timeline {
    val all = pick(ids).ifEmpty { return this }
    val frame = rate.us(1); var lo = Long.MIN_VALUE / 4; var hi = Long.MAX_VALUE / 4
    val left = HashSet<String>(); val right = HashSet<String>()
    for (s in all) {
        val (a, b) = beside(s); val l = laneOf(s.id)!!.items; val i = l.indexOf(s)
        lo = maxOf(lo, if (a != null) frame - a.lengthUs else (l.getOrNull(i - 1)?.endUs ?: 0) - s.startUs, if (b != null) -b.inUs else lo)
        hi = minOf(hi, if (b != null) b.lengthUs - frame else l.getOrNull(i + 1)?.let { it.startUs - s.endUs } ?: hi, if (a != null) maxOf(0, a.wholeUs(length(a)) - a.outUs) else hi)
        a?.let { left += it.id }; b?.let { right += it.id }
    }
    val by = within(all.minOf { it.startUs }, byUs, lo, hi)
    if (by == 0L) return this
    return map { s -> when (s.id) { in ids -> s.copy(startUs = s.startUs + by); in left -> s.copy(outUs = s.outUs + by); in right -> s.copy(startUs = s.startUs + by, inUs = s.inUs + by); else -> s } }.even()
}

/** The piece at another speed. It shows the same part of its file, so its length changes. */
private fun Segment.at(new: Speed?, rate: Rate): Segment {
    val n = new?.takeIf { !it.plain }; val old = speed
    /** Where a time of the old clock is on the new one. Within a hold it stays as far from the beginning of that. */
    fun carry(c: Long): Long { val p = old?.place(c) ?: c; return (n?.clock(p) ?: p) + minOf(c - (old?.clock(p) ?: p), n?.holdAt(p) ?: 0).coerceAtLeast(0) }
    val same = (old?.back ?: 0) > 0 == (n?.back ?: 0) > 0
    val a = if (same) carry(inUs) else if (n != null && n.back > 0) n.clock(maxOf(0, n.back - toUs)) else n?.clock(fromUs) ?: fromUs
    val b = if (same) carry(outUs) else if (n != null && n.back > 0) n.clock(maxOf(0, n.back - fromUs)) else n?.clock(toUs) ?: toUs
    val length = maxOf(1, rate.frame(startUs + b - a) - rate.frame(startUs)).let { rate.us(rate.frame(startUs) + it) - startUs }
    return copy(speed = n, inUs = a, outUs = a + length, pose = pose.timed { if (same) carry(it) else a + Math.round((it - inUs) * (length.toDouble() / lengthUs)) })
}

/**
 * Gives pieces another speed. Each still starts where it did. With [ripple] what comes later moves along; without it a piece
 * that gets longer ends at its neighbour.
 */
fun Timeline.retime(ids: Set<String>, ripple: Boolean, f: (Segment) -> Speed?): Timeline {
    freeAll(ids)
    if (items.any { it.id in ids && it.made }) throw Refused("Only clips from files can run at another speed.")
    return items.filter { it.id in ids }.groupBy { it.link ?: it.id }.values.sortedByDescending { l -> l.minOf { it.startUs } }.fold(this) { t, l ->
        val group = l.mapTo(HashSet()) { it.id }
        val new = l.associate { s -> s.id to s.at(f(s), rate) }
        val by = new.values.maxOf { it.endUs } - l.maxOf { it.endUs }
        val ends = l.associate { t.laneOf(it.id)!!.id to it.endUs }; val end = l.minOf { it.endUs }
        val room = if (ripple && by > 0) t.ripple(end, by, group, ends) else t
        val put = room.lanes { x -> x.copy(items = x.items.mapIndexed { i, s -> new[s.id]?.let { n -> val next = x.items.getOrNull(i + 1)?.startUs ?: Long.MAX_VALUE; if (n.endUs > next) n.copy(outUs = n.inUs + next - n.startUs) else n } ?: s }) }
        (if (ripple && by < 0) put.ripple(end, by, group, ends) else put).even()
    }
}

fun Timeline.link(ids: Set<String>, on: Boolean): Timeline {
    freeAll(ids)
    if (on && lanes.any { l -> l.items.count { it.id in ids } > 1 }) throw Refused("Only clips on different tracks can be linked.")
    val l = if (on) newId() else null
    // Unlinking a clip that was cut from others must not leave a partner behind that still thinks it is linked.
    val all = if (on) ids else linked(ids)
    return map { if (it.id in all) it.copy(link = l) else it }
}

/** A new video track goes on top of the others, but under subtitles, and a new audio track to the bottom. */
fun Timeline.addLane(k: Kind, id: String = newId()): Timeline {
    val at = if (k == Kind.VIDEO) lanes.indexOfLast { it.kind == k && it.caps == null } + 1 else lanes.size
    return copy(lanes = lanes.take(at) + Lane(id, k) + lanes.drop(at))
}

fun Timeline.removeLane(id: String): Timeline {
    val l = lanes.first { it.id == id }
    free(l)
    if (l.caps == null && lanes.count { it.like(l) } == 1) throw Refused("A timeline keeps at least one ${if (l.kind == Kind.VIDEO) "video" else "audio"} track.")
    val left = lanes.filter { it.id != id }
    // Someone must take new clips.
    val heir = if (l.target) left.first { it.like(l) }.id else null
    return copy(lanes = left.map { if (it.id == heir) it.copy(target = true) else it })
}

/** Chooses the lane of its kind that takes new clips, or none when it was chosen already. */
fun Timeline.aim(id: String): Timeline {
    val l = lanes.first { it.id == id }
    if (l.caps != null) throw Refused("Clips cannot go on a track of subtitles.")
    return lanes { if (it.kind != l.kind) it else it.copy(target = it.id == id && !l.target) }
}

/** Changes the frame rate. Every piece is put on the nearest new frame. */
fun Timeline.at(r: Rate): Timeline = copy(rate = r, markers = markers.map { it.copy(us = r.snap(it.us)) }).lanes { l ->
    l.copy(items = l.items.mapNotNull { s -> val a = r.snap(s.startUs); val b = r.snap(s.endUs); if (b <= a) null else s.copy(startUs = a, outUs = s.inUs + b - a) })
}

/** The nearest of the marks that pieces snap to, or null when none is within [reach]. */
fun Timeline.near(us: Long, reach: Long, without: Set<String>, playhead: Long): Long? =
    (listOf(0L, playhead) + markers.map { it.us } + items.filter { it.id !in without }.flatMap { listOf(it.startUs, it.endUs) })
        .minByOrNull { kotlin.math.abs(it - us) }?.takeIf { kotlin.math.abs(it - us) <= reach }

/** Puts a copy of the pieces right after them and makes room for it. */
fun Timeline.duplicate(ids: Set<String>): Timeline {
    freeAll(ids)
    val all = items.filter { it.id in ids }
    val end = all.maxOfOrNull { it.endUs } ?: return this
    val by = end - all.minOf { it.startUs }
    val c = Cutter(this); val names = HashMap<String, String>()
    // Sound that ends before its picture may have a neighbour that starts before the picture ends. That moves on too.
    val open = ripple(end, by, on = lanes.filter { l -> l.items.any { it.id in ids } }.associate { l -> l.id to l.items.last { it.id in ids }.endUs })
    return open.lanes { l -> l.items.filter { it.id in ids }.fold(l) { x, s ->
        c.put(x, s.copy(id = newId(), startUs = rate.snap(s.startUs + by), link = s.link?.let { names.getOrPut(it, ::newId) }))
    }.evened(rate) }
}

/** What the topmost picture is from moment to moment: the piece with its start and end in view. */
fun Timeline.tops(): List<Triple<Segment, Long, Long>> {
    val v = plain.filter { it.on }.map { l -> l.items.filter { it.on && !it.titled } }
    val out = ArrayList<Triple<Segment, Long, Long>>()
    val turns = v.flatMap { l -> l.flatMap { listOf(it.startUs, it.endUs) } }.distinct().sorted()
    val at = IntArray(v.size)
    for ((a, b) in turns.zipWithNext()) {
        val s = v.indices.reversed().firstNotNullOfOrNull { i ->
            while (at[i] < v[i].size && v[i][at[i]].endUs <= a) at[i]++
            v[i].getOrNull(at[i])?.takeIf { it.startUs <= a }
        } ?: continue
        val last = out.lastOrNull()
        if (last != null && last.first === s && last.third == a) out[out.size - 1] = Triple(s, last.second, b) else out += Triple(s, a, b)
    }
    return out
}

/**
 * Only these pieces, from the start of the timeline and with everything that their files hold before and after them, to play on past a
 * cut. Pieces at their own speed can run [times] as fast, backwards below zero.
 */
fun Timeline.loose(ids: Set<String>, times: Int, length: (Segment) -> Long, fps: Double): Timeline {
    val room = rate.snap(Made.LENGTH * 2)
    val alone = copy(markers = emptyList(), lanes = lanes.map { l -> l.copy(locked = false, on = l.on || l.kind == Kind.VIDEO, items = l.items.filter { it.id in ids }.map { it.copy(startUs = it.startUs + room, on = true, intro = null, outro = null) }) })
    val all = alone.trim(ids, true, -room, false, length).trim(ids, false, room, false, length)
    val run = if (times == 1) all else all.retime(ids, false) { s -> Speed(kotlin.math.abs(times).toFloat()).let { if (times < 0) it.turned(length(s), fps) else it } }
    val from = run.items.minOfOrNull { it.startUs } ?: 0
    return run.map { it.copy(startUs = it.startUs - from) }
}
