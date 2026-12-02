package dev.lifecache.engine

import kotlin.math.abs
import kotlin.math.roundToInt

/** One reading of a plan. Readings are not exclusive, so scores are never normalised to 100. */
data class Reading(
    val kind: String, val title: String, val score: Int, val supports: List<String>, val contradicts: List<String>,
    val why: String, val wouldHelp: String,
)

/** What the evidence says about one planned activity. A plan alone never settles it. */
data class Story(
    val id: String, val eventId: String, val topic: String, val span: Span, val status: Status,
    val headline: String, val readings: List<Reading>, val testimony: String? = null,
)

/** At most five readings per plan, each with its own evidence; nothing is combined exhaustively. */
fun stories(claims: List<Claim>, signals: Map<String, Signal>, assertions: List<UserAssertion>, cfg: EngineConfig): List<Story> {
    val plans = claims.filter { it.predicate == Predicate.PLANNED && signals.getValue(it.signalId).modality == Modality.CALENDAR }
    val topics = plans.associate { it.id to tokens(it.topic).toSet() }
    val said0 = claims.filter { it.predicate in setOf(Predicate.CAPTURED, Predicate.RECORDED, Predicate.SAID) }.map { it to tokens(it.value) }
        .sortedBy { it.first.span.start }
    val located = claims.filter { it.predicate == Predicate.AT && it.direct }
    val changes = claims.filter { it.predicate == Predicate.CANCELLED || it.predicate == Predicate.STARTS_AT }.groupBy { it.topic }
    val wordUse = topics.values.flatten().groupingBy { it }.eachCount()
    return plans.map { p ->
        val words = topics.getValue(p.id)
        // Prefer words that only this plan uses, so "meeting" does not link every meeting.
        val own = words.filter { wordUse[it] == 1 }.toSet().ifEmpty { words }
        val near = said0.filter { (c, w) -> c.span.start <= p.span.end + 3 * HOUR && c.span.end >= p.span.start - 15 * MIN && w.any(own::contains) }.map { it.first }
        fun ids(l: List<Claim>) = l.map { it.signalId }.distinct()
        val during = p.span.widen(15 * MIN)
        val after = Span(p.span.start, p.span.end + 3 * HOUR)
        val negative = changes[p.topic].orEmpty().filter { it.predicate == Predicate.CANCELLED }
        val moved = changes[p.topic].orEmpty().filter { it.predicate == Predicate.STARTS_AT }
        val changeIds = (negative + moved).map { it.signalId }.toSet()
        val recorded = near.filter { it.predicate != Predicate.SAID && during.overlaps(it.span) && it.signalId !in changeIds }
        val said = near.filter { it.predicate == Predicate.SAID && it.span.start in after.start..after.end && it.signalId !in changeIds }
        val at = located.filter { it.span.overlaps(p.span) }
        val away = at.filter { a -> p.geo != null && a.geo != null && haversine(p.geo, a.geo) > 200 + p.geo.accuracyM + a.geo.accuracyM }
        val there = at.filter { a -> a !in away && (samePlace(a.value, p.value) || p.geo != null && a.geo != null && haversine(p.geo, a.geo) <= 200) }

        val out = mutableListOf<Reading>()
        fun read(kind: String, title: String, strength: Double, sup: List<Claim>, con: List<Claim>, why: String, help: String) {
            if (sup.isEmpty()) return
            val raw = score(sup, emptyList(), signals, cfg).score
            val against = con.map { signals.getValue(it.signalId).sourceId }.distinct().size * 20
            out += Reading(kind, title, (strength * raw - against.coerceAtMost(40)).roundToInt().coerceIn(0, 90), ids(sup), ids(con), why, help)
        }
        val happened = recorded + said
        read("OCCURRED", "${p.topic} took place", .85, happened, negative + away,
            "Recordings or messages mention it during or just after the planned time.", "A second independent recording or message from that time.")
        read("CANCELLED", "${p.topic} was cancelled", .85, negative, happened,
            "A source says it was cancelled.", "An updated calendar entry, or a message confirming the cancellation.")
        moved.groupBy { it.value }.forEach { (t, l) ->
            read("RESCHEDULED", "${p.topic} started at $t instead", .75, l, emptyList(), "A message gives a different start time from the calendar.", "The original calendar update, or a photo taken at the start.")
        }
        read("ELSEWHERE", "You were away from ${p.value}; it may have been remote, moved or missed", .7, away, there,
            "Location records are too far from the planned place. Remote attendance or GPS error is still possible.", "A meeting link, a message about joining remotely, or a photo from that time.")
        if (happened.isEmpty()) read("PRESENT", "You were at ${there.firstOrNull()?.value ?: p.value}, but whether ${p.topic} happened is unknown", .7, there, negative,
            "Being at the place does not show that the activity happened.", "A photo, note or message about the activity itself.")

        val ranked = out.sortedWith(compareBy({ -it.score }, { r -> -r.supports.maxOf { signals.getValue(it).span!!.start } }, { it.kind }, { it.title }))
        val best = ranked.firstOrNull()
        val rival = ranked.drop(1).firstOrNull { best != null && it.kind != "RESCHEDULED" && abs(it.score - best.score) <= 25 && it.score >= 20 && best.kind != it.kind }
        val status = when {
            best == null || best.kind == "PRESENT" -> Status.UNKNOWN
            best.contradicts.isNotEmpty() || rival != null && "CANCELLED" in listOf(best.kind, rival.kind) -> Status.CONFLICTING
            else -> Status.INFERRED
        }
        val headline = when {
            best == null -> "${p.topic} was planned, but nothing shows whether it happened"
            best.kind == "PRESENT" -> best.title
            status == Status.CONFLICTING -> "Sources disagree about ${p.topic}"
            best.kind == "OCCURRED" -> "${p.topic} probably took place; its exact start is not recorded"
            else -> best.title
        }
        val told = assertions.firstOrNull { it.contradictionId == "story|${p.id}" }?.note
        Story("story|${p.id}", "ev:${p.id}", p.topic, p.span, status, headline, ranked, told)
    }
}

data class Contribution(val artifactIds: Set<String>, val signalId: String, val before: Int, val after: Int?)

/** Removes each piece of evidence in turn and reruns the real engine. Largest effect first. */
fun contributions(input: List<Signal>, assertions: List<UserAssertion>, rec: Reconstruction, eventId: String, cfg: EngineConfig = EngineConfig()): List<Contribution> {
    val e = rec.events.firstOrNull { it.id == eventId } ?: return emptyList()
    // For a plan the question is whether it happened, so its leading reading is measured, not the calendar entry.
    val story = rec.stories.firstOrNull { it.eventId == eventId }
    val top = story?.readings?.firstOrNull()
    fun measure(r: Reconstruction): Int? =
        if (top != null) r.stories.firstOrNull { it.eventId == eventId }?.readings?.firstOrNull { it.kind == top.kind && (top.kind != "RESCHEDULED" || it.title == top.title) }?.score
        else r.events.firstOrNull { it.id == eventId }?.score?.score
    val base = measure(rec) ?: return emptyList()
    val ids = if (top != null) story.readings.flatMap { it.supports + it.contradicts } else e.supports + e.contradicts
    val art = rec.signals.associate { it.id to it.artifactId }
    return ids.distinct().groupBy { withCopies(art.getValue(it), rec) }.map { (set, sigs) ->
        Contribution(set, sigs.first(), base, measure(reconstruct(input, assertions, set, cfg)))
    }.sortedWith(compareBy({ -(abs(base - (it.after ?: -100))) }, { it.signalId }))
}

data class Edge(val from: String, val to: String, val type: String)

/** Evidence graph around one event, as plain adjacency: SUPPORTS, CONTRADICTS, INFERRED_FROM, OCCURRED_AT, PRECEDES. */
fun xray(rec: Reconstruction, eventId: String): List<Edge> {
    val e = rec.events.firstOrNull { it.id == eventId } ?: return emptyList()
    val type = if (e.status == Status.INFERRED) "INFERRED_FROM" else "SUPPORTS"
    val next = rec.events.filter { it.episodeId != null && it.episodeId == e.episodeId && it.span.start > e.span.end }.minByOrNull { it.span.start }
    return e.supports.map { if (type == "SUPPORTS") Edge(it, e.id, type) else Edge(e.id, it, type) } +
        e.contradicts.map { Edge(it, e.id, "CONTRADICTS") } +
        listOfNotNull(e.place?.let { Edge(e.id, it, "OCCURRED_AT") }, next?.let { Edge(e.id, it.id, "PRECEDES") })
}

data class Suggestion(val title: String, val why: String, val kind: String, val target: String)

/** Each suggestion points at something actually unresolved in this reconstruction. */
fun recovery(rec: Reconstruction): List<Suggestion> {
    val out = mutableListOf<Suggestion>()
    rec.stories.filter { it.status != Status.INFERRED && it.testimony == null }.forEach { s ->
        out += Suggestion("Did ${s.topic} happen?", s.headline + ". " + (s.readings.firstOrNull()?.wouldHelp ?: "A photo, note or message from that time would help."), "STORY", s.id)
    }
    rec.contradictions.filter { it.assertion == null }.forEach { out += Suggestion("Resolve a disagreement", it.reason, "CONFLICT", it.id) }
    rec.events.filter { it.status == Status.UNKNOWN && it.span.end - it.span.start >= HOUR }.forEach {
        out += Suggestion("Fill a gap of ${durationText(it.span.end - it.span.start)}", "No evidence covers this time. A photo, message or location file would help.", "GAP", it.id)
    }
    rec.undated.forEach { out += Suggestion("Find the original of ${it.provenance}", "It has no usable time, so it cannot be placed. The original file may still have one.", "UNDATED", it.id) }
    rec.events.filter { it.rule == "VISIBLE_TEXT" }.forEach { out += Suggestion("Confirm ${it.title.lowercase()}", "Only text visible in an image suggests it. A location record would be stronger.", "WEAK", it.id) }
    return out.distinctBy { it.title to it.why }
}

data class RealityDiff(val changes: List<Change>, val newConflicts: List<Contradiction>, val goneConflicts: List<Contradiction>, val storyChanges: List<Pair<Story?, Story?>>)

/** Compares two evidence sets. History is reproduced from evidence, so old results are never stored or overwritten. */
fun realityDiff(input: List<Signal>, assertions: List<UserAssertion>, newer: Set<String>, cfg: EngineConfig = EngineConfig(), labels: List<Waypoint> = emptyList()): RealityDiff {
    val a = reconstruct(input, assertions, newer, cfg, labels)
    val b = reconstruct(input, assertions, emptySet(), cfg, labels)
    val ca = a.contradictions.associateBy { it.id }
    val cb = b.contradictions.associateBy { it.id }
    val sa = a.stories.associateBy { it.id }
    val sb = b.stories.associateBy { it.id }
    return RealityDiff(
        diffEvents(a, b), (cb - ca.keys).values.toList(), (ca - cb.keys).values.toList(),
        (sa.keys + sb.keys).map { sa[it] to sb[it] }.filter { (x, y) -> x?.headline != y?.headline || x?.status != y?.status },
    )
}
