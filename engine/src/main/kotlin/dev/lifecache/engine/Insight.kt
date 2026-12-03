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
    val headline: String, val readings: List<Reading>, val testimony: String? = null, val facets: List<Facet> = emptyList(),
    val lifecycle: String = "", val unplaced: List<String> = emptyList(),
)

/** One separate question about an activity, with its own support. A strong answer to one lends nothing to another. */
data class Facet(
    val id: String, val type: String, val text: String, val status: Status, val score: Int?, val span: Span,
    val supports: List<String>, val contradicts: List<String>, val why: String, val limits: String, val missing: String,
)

/** A few readings per plan, each with its own evidence; nothing is combined exhaustively. */
fun stories(claims: List<Claim>, signals: Map<String, Signal>, assertions: List<UserAssertion>, cfg: EngineConfig): List<Story> {
    val plans = claims.filter { it.predicate == Predicate.PLANNED && signals.getValue(it.signalId).modality == Modality.CALENDAR }
    val about = claims.filter { it.planId != null }.groupBy { it.planId!! }
    val unclear = HashMap<String, MutableList<Claim>>()
    claims.forEach { c -> c.candidates.forEach { unclear.getOrPut(it) { mutableListOf() } += c } }
    val located = claims.filter { it.predicate == Predicate.AT && it.direct }
    return plans.map { p ->
        val mine = about[p.signalId].orEmpty()
        fun of(x: Predicate, hedged: Boolean = false) = mine.filter { it.predicate == x && it.hedged == hedged }
        fun ids(l: List<Claim>) = l.map { it.signalId }.distinct()
        val cancelled = of(Predicate.CANCELLED)
        val stillOn = of(Predicate.NOT_CANCELLED)
        val moved = of(Predicate.STARTS_AT).filter { it.value != clockOf(p, signals) }
        val happened = of(Predicate.OCCURRED)
        val notHappened = of(Predicate.NOT_OCCURRED)
        val at = located.filter { it.span.overlaps(p.span) }
        val away = at.filter { a -> p.geo != null && a.geo != null && haversine(p.geo, a.geo) > 200 + p.geo.accuracyM + a.geo.accuracyM }
        val there = at.filter { a -> a !in away && (samePlace(a.value, p.value) || p.geo != null && a.geo != null && haversine(p.geo, a.geo) <= 200) }

        val out = mutableListOf<Reading>()
        fun read(kind: String, title: String, strength: Double, sup: List<Claim>, con: List<Claim>, why: String, help: String) {
            if (sup.isEmpty()) return
            val raw = score(sup, emptyList(), signals, cfg).score
            val against = con.map { signals.getValue(it.signalId).sourceId }.distinct().size * cfg.penalty
            out += Reading(kind, title, (strength * raw - against.coerceAtMost(40.0)).roundToInt().coerceIn(0, 90), ids(sup), ids(con), why, help)
        }
        read("OCCURRED", "${p.topic} took place", cfg.firm, happened, cancelled + notHappened + away,
            "Statements or recordings from that time support it.", "A second independent recording or message from that time.")
        if (happened.isEmpty()) read("MAYBE_OCCURRED", "${p.topic} may have taken place", cfg.tentative, of(Predicate.OCCURRED, true), cancelled + notHappened,
            "Someone says so only tentatively.", "A firm statement or a recording from that time.")
        read("NOT_OCCURRED", "${p.topic} was missed or did not take place", cfg.firm, notHappened, happened.filter { it.direct },
            "A source says it did not happen or was not attended.", "A recording or message from that time.")
        read("CANCELLED", "${p.topic} was cancelled", cfg.firm, cancelled, happened + stillOn,
            "A source states that it was cancelled.", "An updated calendar entry, or a message confirming the cancellation.")
        if (cancelled.isEmpty()) read("MAYBE_CANCELLED", "${p.topic} may have been cancelled", cfg.tentative, of(Predicate.CANCELLED, true), happened + stillOn,
            "A source only suggests it; nothing confirms it.", "A firm cancellation message or calendar update.")
        moved.groupBy { it.value }.forEach { (t, l) ->
            read("RESCHEDULED", "${p.topic} was rescheduled to $t", cfg.replan, l, emptyList(), "A message gives a different planned time. It does not show that the activity happened then.", "The calendar update, or a photo taken at the new time.")
        }
        read("ELSEWHERE", "You were away from ${p.value}; it may have been remote, moved or missed", cfg.presence, away, there,
            "Location records are too far from the planned place. Remote attendance or GPS error is still possible.", "A meeting link, a message about joining remotely, or a photo from that time.")
        if (happened.isEmpty()) read("PRESENT", "You were at ${there.firstOrNull()?.value ?: p.value}, but whether ${p.topic} happened is unknown", cfg.presence, there, cancelled,
            "Being at the place does not show that the activity happened.", "A photo, note or message about the activity itself.")

        val ranked = out.sortedWith(compareBy({ -it.score }, { r -> -r.supports.maxOf { signals.getValue(it).span!!.start } }, { it.kind }, { it.title }))
        val best = ranked.firstOrNull()
        val settles = setOf("OCCURRED", "CANCELLED", "NOT_OCCURRED")
        val firmKinds = ranked.filter { it.kind in settles }
        val status = when {
            firmKinds.size > 1 || firmKinds.firstOrNull()?.contradicts?.isNotEmpty() == true -> Status.CONFLICTING
            firmKinds.size == 1 -> Status.INFERRED
            best?.kind == "ELSEWHERE" -> Status.INFERRED
            else -> Status.UNKNOWN
        }
        val unplaced = unclear[p.signalId].orEmpty().map { it.signalId }.distinct()
        val main = firmKinds.firstOrNull() ?: best
        val headline = when {
            main == null -> "${p.topic} was planned, but nothing shows whether it happened"
            status == Status.CONFLICTING -> "Sources disagree about ${p.topic}"
            main.kind == "PRESENT" -> main.title
            main.kind == "RESCHEDULED" -> "${main.title}; nothing shows whether it happened"
            main.kind == "OCCURRED" -> "${p.topic} probably took place; its exact start is not recorded"
            main.kind.startsWith("MAYBE") -> "${main.title}; this is not confirmed"
            else -> main.title
        }
        val lifecycle = when {
            main == null -> "Planned"
            status == Status.CONFLICTING -> "Disputed"
            else -> mapOf("OCCURRED" to "Supported as occurred", "MAYBE_OCCURRED" to "Possibly occurred", "CANCELLED" to "Confirmed cancelled", "MAYBE_CANCELLED" to "Possibly cancelled",
                "RESCHEDULED" to "Rescheduled", "NOT_OCCURRED" to "Reported as not attended", "ELSEWHERE" to "Unknown", "PRESENT" to "Unknown").getValue(main.kind)
        }

        fun facet(type: String, text: String, sup: List<Claim>, con: List<Claim>, span: Span, st: Status, factor: Double, why: String, limits: String, missing: String) =
            Facet("${p.id}|$type", type, text, if (sup.isEmpty()) Status.UNKNOWN else if (con.isNotEmpty()) Status.CONFLICTING else st,
                if (sup.isEmpty()) null else (score(sup, emptyList(), signals, cfg).score * factor - cfg.penalty * con.map { signals.getValue(it.signalId).sourceId }.distinct().size.coerceAtMost(2)).roundToInt().coerceIn(0, 100),
                span, ids(sup), ids(con), why, limits, missing)
        val startedWords = happened.filter { STARTED.containsMatchIn(it.value) }
        val where = there.ifEmpty { away }.ifEmpty { at } // a named place still says where you were, even if the planned room has no coordinates
        val facets = listOf(
            facet("SCHEDULE", "It was scheduled" + (if (p.value.isNotBlank()) " at ${p.value}" else ""), listOf(p), moved, p.span, Status.OBSERVED, 1.0, "A calendar entry records the plan.", "A plan is not attendance.", "Nothing more is needed for the plan itself."),
            facet("LOCATION", if (where.isEmpty()) "Where you were" else "You were at ${where.first().value}", where, emptyList(), where.firstOrNull()?.span ?: p.span, Status.OBSERVED, 1.0,
                if (where.isEmpty()) "No location record covers the planned time." else "Location evidence overlaps the planned time.", "Being at a place does not show what happened there.", if (where.isEmpty()) "A GPS record or geotagged photo." else "Nothing more is needed for presence."),
            facet("OCCURRENCE", "It took place", happened, cancelled + notHappened, p.span, Status.INFERRED, .85,
                if (happened.isEmpty()) "No firm statement or recording says it happened." else "Statements or recordings from that time support it.", "Statements can be mistaken, and a photo shows only one moment.", "An independent recording made during it."),
            facet("START", if (startedWords.isEmpty()) "When it actually started" else startedWords.first().value.trim(), startedWords, emptyList(), p.span, Status.INFERRED, .7,
                if (startedWords.isEmpty()) "Only planned times are recorded." else "A statement gives a start time.", "A planned or rescheduled time is not an actual start.", "A statement or recording at the moment it began."),
            facet("DURATION", "How long it lasted", emptyList(), emptyList(), p.span, Status.UNKNOWN, 1.0, "No source records both its beginning and its end.", "The planned length is not the actual length.", "Evidence at the start and at the end."),
        )
        val told = assertions.firstOrNull { it.contradictionId == "story|${p.id}" }?.note
        Story("story|${p.id}", "ev:${p.id}", p.topic, p.span, status, headline, ranked, told, facets, lifecycle, unplaced)
    }
}

private val STARTED = Regex("\\b(started|began)\\b.*\\d", RegexOption.IGNORE_CASE)
private fun clockOf(p: Claim, signals: Map<String, Signal>) =
    java.time.Instant.ofEpochMilli(p.span.start).atZone(java.time.ZoneId.of(signals.getValue(p.signalId).zone)).toLocalTime().toString().take(5)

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
    groupConflicts(rec.contradictions).filter { !it.touched }.forEach { out += Suggestion("Resolve a disagreement", it.reason, "CONFLICT", it.id) }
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
