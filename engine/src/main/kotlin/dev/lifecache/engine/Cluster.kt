package dev.lifecache.engine

import kotlin.math.exp

private val OWNER_DEVICE = setOf(Modality.APP, Modality.VOICE, Modality.PHOTO, Modality.SCREENSHOT)

private class Group(first: Signal) {
    val items = mutableListOf(first)
    val start = first.span!!.start
    var end = first.span!!.end
}

/**
 * Greedy chronological clustering. A signal joins the best episode when the mean of its three strongest
 * similarities reaches the threshold, so one weak link cannot chain two episodes together.
 * Candidates are limited to a three-hour window.
 */
fun cluster(signals: List<Signal>, track: List<TrackPoint>, cfg: EngineConfig): Pair<List<Episode>, List<MergeTrace>> {
    val sorted = signals.filter { it.span != null }.sortedWith(compareBy({ it.span!!.start }, { it.id }))
    val tf = TfIdf(sorted.map { it.text })
    val plans = sorted.filter { it.modality == Modality.CALENDAR && !it.cancelled }.map { it.span!!.widen(15 * MIN) }
    val geo = sorted.associate { s ->
        s.id to (s.geo ?: if (s.modality in OWNER_DEVICE) positionAt(track, s.span!!.start, cfg.trackBreakMs) else null)
    }
    val ents = sorted.associate { it.id to entities(it.text) }

    fun sim(a: Signal, b: Signal): MergeTrace {
        val time = exp(-(a.span!!.gapTo(b.span!!) / MIN.toDouble()) / cfg.timeTauMin)
        val ga = geo[a.id]
        val gb = geo[b.id]
        val place = when {
            ga != null && gb != null -> exp(-haversine(ga, gb) / cfg.placeTauM)
            a.place != null && b.place != null -> if (samePlace(a.place, b.place)) 1.0 else 0.0
            else -> null
        }
        val text = if (a.text.isBlank() || b.text.isBlank()) null else tf.cosine(a.text, b.text).takeIf { it > 0 || !cfg.ignoreZeroText }
        val ea = ents.getValue(a.id)
        val eb = ents.getValue(b.id)
        val entity = if (ea.isEmpty() || eb.isEmpty()) null else jaccard(ea, eb).takeIf { it > 0 || !cfg.ignoreZeroText }
        val ctx = if (plans.isEmpty()) null
        else if (plans.any { it.overlaps(a.span) && it.overlaps(b.span) }) 1.0 else 0.0
        val parts = listOf(time to cfg.wTime, place to cfg.wPlace, text to cfg.wText, entity to cfg.wEntity, ctx to cfg.wContext)
            .mapNotNull { (v, w) -> v?.let { it to w } }
        val corroborated = listOfNotNull(place, text, entity, ctx).any { it > 0 }
        val total = if (!corroborated) 0.0 else parts.sumOf { it.first * it.second } / parts.sumOf { it.second }
        return MergeTrace(a.id, "", time, place, text, entity, ctx, total, cfg.mergeThreshold)
    }

    val groups = mutableListOf<Group>()
    val traces = mutableListOf<MergeTrace>()
    for (s in sorted) {
        val span = s.span!!
        // ponytail: linear scan of groups; index by end time if the benchmark shows a need.
        val best = groups.filter { g ->
            span.start - g.end <= cfg.windowMs && maxOf(span.end, g.end) - g.start <= cfg.maxEpisodeMs
        }.map { g ->
            val top = g.items.map { sim(s, it) }.sortedByDescending { it.total }.take(3)
            g to top.first().copy(total = top.sumOf { it.total } / top.size)
        }.maxByOrNull { it.second.total }
        if (best != null && best.second.total >= cfg.mergeThreshold) {
            best.first.items += s
            best.first.end = maxOf(best.first.end, span.end)
            traces += best.second.copy(episodeId = "ep:" + best.first.items.first().id)
        } else groups += Group(s)
    }
    val eps = groups.map { g ->
        Episode("ep:" + g.items.first().id, episodeTitle(g.items), Span(g.start, g.end), g.items.map { it.id })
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
