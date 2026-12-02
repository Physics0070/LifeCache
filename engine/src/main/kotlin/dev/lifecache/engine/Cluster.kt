package dev.lifecache.engine

private val OWNER_DEVICE = setOf(Modality.APP, Modality.VOICE, Modality.PHOTO, Modality.SCREENSHOT)

/**
 * Conservative clustering. Every merge needs a stated reason and may be vetoed:
 *  1. evidence close in time and about the same topic belongs together;
 *  2. device activity with no topic of its own joins its nearest neighbour in time;
 *  3. a plan bridges separate evidence only when that evidence mentions the plan;
 *  4. GPS stays join the episode they overlap most.
 * Veto: never across distant places, and never beyond the maximum episode length.
 * Messages and documents with no shared topic stay separate: people talk about other things.
 */
fun cluster(signals: List<Signal>, track: List<TrackPoint>, cfg: EngineConfig): Pair<List<Episode>, List<MergeTrace>> {
    val sorted = signals.filter { it.span != null }.sortedWith(compareBy({ it.span!!.start }, { it.id }))
    val (plans, rest) = sorted.partition { it.modality == Modality.CALENDAR }
    val (stays, acts) = rest.partition { it.modality == Modality.GPS }
    val tf = TfIdf((acts + plans).map { it.text })
    val geo = sorted.associate { s ->
        s.id to (s.geo ?: if (s.modality in OWNER_DEVICE) positionAt(track, s.span!!.start, cfg.trackBreakMs) else null)
    }
    val group = HashMap<String, MutableList<Signal>>()
    sorted.forEach { group[it.id] = mutableListOf(it) }
    val traces = mutableListOf<MergeTrace>()

    fun linked(a: Signal, b: Signal) = tf.cosine(a.text, b.text) >= cfg.topicLink
    fun join(a: Signal, b: Signal, why: String): Boolean {
        val ga = group.getValue(a.id)
        val gb = group.getValue(b.id)
        if (ga === gb) return false
        // ponytail: compares all located members; groups are small because episodes are capped at 8 h.
        val far = ga.any { x -> geo[x.id]?.let { p -> gb.any { y -> geo[y.id]?.let { haversine(p, it) > cfg.placeVetoM } ?: false } } ?: false }
        val both = ga + gb
        if (far || both.maxOf { it.span!!.end } - both.minOf { it.span!!.start } > cfg.maxEpisodeMs) return false
        ga += gb
        gb.forEach { group[it.id] = ga }
        traces += MergeTrace(b.id, a.id, why)
        return true
    }

    // Time segments: a run of evidence with no pause longer than the limit.
    val segments = mutableListOf<MutableList<Signal>>()
    var end = Long.MIN_VALUE
    acts.forEach {
        if (segments.isEmpty() || it.span!!.start - end > cfg.segmentGapMs) segments += mutableListOf<Signal>()
        segments.last() += it
        end = maxOf(end, it.span!!.end)
    }
    for (seg in segments) {
        for (i in seg.indices) for (j in i + 1 until seg.size) {
            if (seg[j].span!!.start - seg[i].span!!.end > cfg.maxEpisodeMs) break
            if (linked(seg[i], seg[j])) join(seg[i], seg[j], "close in time and same topic")
        }
        for (s in seg.filter { it.modality in OWNER_DEVICE && group.getValue(it.id).size == 1 }) {
            seg.filter { it !== s && it.modality in OWNER_DEVICE }
                .sortedWith(compareBy({ it.span!!.gapTo(s.span!!) }, { it.id }))
                .firstOrNull { join(it, s, "device activity next to this in time") }
        }
    }
    for (p in plans.filter { !it.cancelled }) {
        val window = p.span!!.widen(cfg.planMarginMs)
        acts.filter { a ->
            window.overlaps(a.span!!) && linked(p, a) && group.getValue(a.id).none { it.modality == Modality.CALENDAR && it.id != p.id }
        }.forEach { join(p, it, "evidence mentions this plan during its time") }
    }
    for (p in plans.filter { it.cancelled }) {
        acts.filter { linked(p, it) && it.span!!.gapTo(p.span!!) <= 3 * HOUR }
            .minWithOrNull(compareBy({ it.span!!.gapTo(p.span!!) }, { it.id }))?.let { join(it, p, "mentions this cancelled plan") }
    }
    for (s in stays) {
        acts.filter { it.span!!.overlaps(s.span!!) }
            .groupBy { group.getValue(it.id) }.values.maxByOrNull { it.size }?.let { join(it.first(), s, "recorded during this stay") }
    }
    val eps = sorted.map { group.getValue(it.id) }.distinctBy { System.identityHashCode(it) }.map { g ->
        val items = g.sortedWith(compareBy({ it.span!!.start }, { it.id }))
        Episode("ep:" + items.first().id, episodeTitle(items), Span(items.first().span!!.start, items.maxOf { it.span!!.end }), items.map { it.id })
    }
    return eps to traces
}

private fun episodeTitle(g: List<Signal>): String {
    val what = g.flatMap { tokens(it.text).toSet() }.filter { it.any(Char::isLetter) }.groupingBy { it }.eachCount()
        .entries.filter { it.value > 1 }.sortedWith(compareBy({ -it.value }, { it.key })).take(2)
        .joinToString(" ") { it.key }.replaceFirstChar { it.uppercase() }
    val place = g.filter { it.modality != Modality.CALENDAR }.mapNotNull { it.place }.groupingBy { it }.eachCount()
        .entries.sortedWith(compareBy({ -it.value }, { it.key })).firstOrNull()?.key
    return when {
        what.isBlank() -> place ?: "Activity"
        place == null -> what
        else -> "$what at $place"
    }
}

/** Evaluation baseline: start a new cluster when the time gap exceeds 30 minutes. */
fun clusterTimeOnly(signals: List<Signal>, gapMs: Long = 30 * MIN): List<List<String>> {
    val out = mutableListOf<MutableList<String>>()
    var end = Long.MIN_VALUE
    signals.filter { it.span != null }.sortedWith(compareBy({ it.span!!.start }, { it.id })).forEach {
        if (out.isEmpty() || it.span!!.start - end > gapMs) out += mutableListOf<String>()
        out.last() += it.id
        end = maxOf(end, it.span!!.end)
    }
    return out
}
