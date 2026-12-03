package dev.lifecache.engine

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** One claim that an experiment changed, and why. */
data class ClaimChange(val about: String, val claim: String, val before: Int?, val after: Int?, val beforeStatus: Status, val afterStatus: Status, val reason: String)
data class Experiment(val claims: List<ClaimChange>, val headlines: List<Pair<String, String>>, val newConflicts: Int, val goneConflicts: Int)

/** Compares two real reconstructions claim by claim. Nothing here estimates: both sides were computed by the engine. */
fun compare(a: Reconstruction, b: Reconstruction): Experiment {
    val after = b.stories.associateBy { it.id }
    val alive = b.signals.map { it.id }.toSet()
    val old = a.signals.map { it.id }.toSet()
    val out = mutableListOf<ClaimChange>()
    val heads = mutableListOf<Pair<String, String>>()
    for (s in a.stories) {
        val t = after[s.id]
        if (t == null) { heads += s.headline to "The plan itself is no longer in evidence"; continue }
        if (t.headline != s.headline) heads += s.headline to t.headline
        val fs = t.facets.associateBy { it.type }
        for (f in s.facets) {
            val g = fs.getValue(f.type)
            if (f.score == g.score && f.status == g.status && f.text == g.text) continue
            val lost = f.supports.filter { it !in alive }
            val freed = f.contradicts.filter { it !in alive }
            // A different answer to the same question is a different claim, so both are listed.
            if (f.text != g.text && f.score != null && g.score != null) {
                out += ClaimChange(s.topic, f.text, f.score, null, f.status, Status.UNKNOWN, "Its evidence was removed")
                out += ClaimChange(s.topic, g.text, null, g.score, Status.UNKNOWN, g.status, "Remaining evidence points here instead")
                continue
            }
            val why = listOfNotNull(
                if (lost.isNotEmpty() && lost.size == f.supports.size && g.supports.isNotEmpty()) "other evidence now supports it" else
                if (lost.isNotEmpty() && g.supports.isEmpty()) "all ${f.supports.size} supporting item${if (f.supports.size == 1) " was" else "s were"} removed"
                else if (lost.isNotEmpty()) "${lost.size} of ${f.supports.size} supporting items were removed" else null,
                if (freed.isNotEmpty()) "${freed.size} opposing item${if (freed.size == 1) " was" else "s were"} removed" else null,
                g.supports.count { it !in old }.takeIf { it > 0 }?.let { "$it new supporting item${if (it == 1) "" else "s"}" },
                g.contradicts.count { it !in old }.takeIf { it > 0 }?.let { "$it new opposing item${if (it == 1) "" else "s"}" },
            ).joinToString(" and ").ifEmpty { "evidence it depends on changed" }
            out += ClaimChange(s.topic, f.text, f.score, g.score, f.status, g.status, why.replaceFirstChar { it.uppercase() })
        }
    }
    val pair = samePlaceEvents(a, b)
    a.events.filter { it.id.startsWith("at:") }.forEach { e ->
        val g = pair[e.id]
        if (g?.score?.score != e.score?.score || g?.status != e.status) out += ClaimChange("Location", e.title, e.score?.score, g?.score?.score, e.status, g?.status ?: Status.UNKNOWN,
            if (g == null) "No remaining evidence places you there" else "${e.supports.count { it !in alive }} of ${e.supports.size} supporting items were removed")
    }
    val ca = groupConflicts(a.contradictions).map { it.id }.toSet()
    val cb = groupConflicts(b.contradictions).map { it.id }.toSet()
    return Experiment(out.sortedByDescending { abs((it.before ?: 0) - (it.after ?: 0)) }, heads, (cb - ca).size, (ca - cb).size)
}

/** Any two points in the import history; both are rebuilt from evidence. */
fun historyDiff(input: List<Signal>, assertions: List<UserAssertion>, laterThanOld: Set<String>, laterThanNew: Set<String>, labels: List<Waypoint> = emptyList(), cfg: EngineConfig = EngineConfig()): Pair<RealityDiff, Experiment> {
    val a = reconstruct(input, assertions, laterThanOld, cfg, labels)
    val b = reconstruct(input, assertions, laterThanNew, cfg, labels)
    val ca = a.contradictions.associateBy { it.id }
    val cb = b.contradictions.associateBy { it.id }
    val sa = a.stories.associateBy { it.id }
    val sb = b.stories.associateBy { it.id }
    return RealityDiff(diffEvents(a, b), (cb - ca.keys).values.toList(), (ca - cb.keys).values.toList(),
        (sa.keys + sb.keys).map { sa[it] to sb[it] }.filter { (x, y) -> x?.headline != y?.headline || x?.status != y?.status }) to compare(a, b)
}

data class Gap(val title: String, val known: String, val missing: String, val why: String, val help: String, val kind: String, val target: String)

/** Important holes in a day, each stated as a legitimate result rather than a failure. */
fun missing(r: Reconstruction, d: DayReport, zone: ZoneId): List<Gap> {
    val f = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(f)
    val ids = d.events.map { it.id }.toSet()
    val out = mutableListOf<Gap>()
    r.stories.filter { it.eventId in ids && it.status != Status.INFERRED && it.testimony == null }.forEach { s ->
        val occ = s.facets.first { it.type == "OCCURRENCE" }
        out += Gap(if (s.status == Status.CONFLICTING) "${s.topic}: sources disagree" else "${s.topic}: not confirmed",
            s.facets.filter { it.supports.isNotEmpty() && it.type in setOf("SCHEDULE", "LOCATION") }.joinToString(". ") { it.text }, "Whether it took place", if (s.status == Status.CONFLICTING) s.headline else occ.why, occ.missing, "STORY", s.eventId)
    }
    d.gaps.forEach { g ->
        val before = d.visits.lastOrNull { it.span.end <= g.start + MIN }?.name
        val after = d.visits.firstOrNull { it.span.start >= g.end - MIN }?.name
        out += Gap("Location missing ${t(g.start)} to ${t(g.end)}", listOfNotNull(before?.let { "Last recorded at $it" }, after?.let { "next recorded at $it" }).joinToString(", ").ifEmpty { "Recording stopped and resumed" },
            "Where you were for ${durationText(g.end - g.start)}", "No location sample was recorded", "A geotagged photo or a location file", "GAP", "")
    }
    d.visits.filter { it.arrival.end - it.arrival.start > 15 * MIN }.forEach { v ->
        out += Gap("Arrival at ${v.name} is a range", "You were there by ${t(v.arrival.end)}", "The moment you arrived", "The previous sample is from ${t(v.arrival.start)}", "A message or photo on arrival", "ARRIVAL", v.id)
    }
    d.events.filter { it.id.startsWith("at:") && it.score?.sources == 1 && it.status != Status.CONFLICTING && it.supports.none { s -> s.contains("#stay") } }.forEach { e ->
        out += Gap("${e.title} rests on one source", e.explanation, "Independent confirmation", "A single source can be wrong", "A location record or a second photo", "WEAK", e.id)
    }
    r.undated.forEach { out += Gap("${it.provenance} has no time", "Its content was read", "When it was created", "The file carries no usable time", "The original file", "UNDATED", it.id) }
    return out
}

data class Insight(val text: String, val eventId: String?, val rank: Double)

/** Ranked by duration, independent sources, contradictions and novelty. Every line is computed from this day. */
fun insights(r: Reconstruction, d: DayReport, cfg: EngineConfig = EngineConfig(), zone: ZoneId): List<Insight> {
    val ids = d.events.map { it.id }.toSet()
    val out = mutableListOf<Insight>()
    r.stories.filter { it.eventId in ids }.forEach { s ->
        val sources = s.readings.firstOrNull()?.supports?.mapNotNull { id -> r.signals.firstOrNull { it.id == id }?.sourceId }?.distinct()?.size ?: 0
        out += Insight(s.headline, s.eventId, 2.0 + .4 * sources + (if (s.status == Status.CONFLICTING) 2.0 else 0.0) + (s.span.end - s.span.start).toDouble() / (4 * HOUR))
    }
    val elsewhere = daysIn(r, zone).filter { it != d.date }.flatMap { o -> dayReport(r, o, zone, cfg).visits.map { it.name } }.toSet()
    d.byPlace().firstOrNull()?.let { (n, ms) -> out += Insight("Your longest recorded stay was at $n, about ${durationText(ms)}", null, 1.5 + ms.toDouble() / (4 * HOUR)) }
    if (elsewhere.isNotEmpty()) d.visits.map { it.name }.distinct().filter { it !in elsewhere }.forEach { out += Insight("First recorded visit to $it", null, 1.2) }
    if (d.unobserved >= 20 * MIN) out += Insight("Location is missing for ${durationText(d.unobserved)} of the recorded window", null, 1.4 + d.unobserved.toDouble() / (4 * HOUR))
    d.events.mapNotNull { e -> r.signals.firstOrNull { it.id == e.supports.firstOrNull() && it.adjustmentMs != 0L } }.distinctBy { it.sourceId }
        .forEach { out += Insight("One camera's clock was wrong by ${durationText(abs(it.adjustmentMs))}; its photos were moved and the original times kept", null, 1.6) }
    return out.sortedWith(compareBy({ -it.rank }, { it.text }))
}

/** Where the marker is at one moment. SAMPLED: near a real sample. ESTIMATED: between two samples. MISSING: nothing is known. */
enum class Seen { SAMPLED, ESTIMATED, MISSING }
data class ReplayFrame(val time: Long, val geo: Geo?, val seen: Seen, val visit: Visit?, val events: List<Event>)

fun replayAt(r: Reconstruction, d: DayReport, time: Long, cfg: EngineConfig = EngineConfig()): ReplayFrame {
    val gap = d.gaps.any { time > it.start && time < it.end }
    val g = if (gap) null else positionAt(r.track, time, cfg.trackBreakMs)
    val i = r.track.binarySearchBy(time) { it.time }.let { if (it >= 0) it else -it - 1 }
    val near = listOfNotNull(r.track.getOrNull(i - 1), r.track.getOrNull(i)).minOfOrNull { abs(it.time - time) } ?: Long.MAX_VALUE
    val seen = if (g == null) Seen.MISSING else if (near <= 20_000) Seen.SAMPLED else Seen.ESTIMATED
    return ReplayFrame(time, g, seen, d.visits.firstOrNull { time in it.span.start..it.span.end },
        d.events.filter { !it.isPlan && it.status != Status.UNKNOWN && !it.id.startsWith("at:") && it.span.start in (time - 10 * MIN)..time })
}

data class Line(val text: String, val eventId: String?, val status: Status? = null)
data class Response(
    val direct: String, val lines: List<Line>, val uncertain: String?, val alternatives: List<String>,
    val actions: List<String>, val topicEventId: String?, val understood: String,
)

/**
 * The single entry point for questions: rules choose an intent, the engine supplies every fact, templates word it.
 * context is the plan discussed last, so "why?" or "what contradicts it?" can follow on.
 */
fun respond(q: String, r: Reconstruction, clock: Clock, zone: ZoneId, context: String? = null, cfg: EngineConfig = EngineConfig()): Response {
    val s = q.lowercase()
    val words = tokens(q).toSet()
    val named = r.stories.filter { st -> tokens(st.topic).any(words::contains) }
    val day = parseQuery(q, clock).date
    val story = named.sortedBy { st -> if (day == null || Instant.ofEpochMilli(st.span.start).atZone(zone).toLocalDate() == day) 0 else 1 }.firstOrNull()
        ?: r.stories.firstOrNull { it.eventId == context && (Regex("\\b(it|that|this)\\b").containsMatchIn(s) || s.split(" ").size <= 4) }
    fun line(id: String) = (r.events.firstOrNull { it.id.startsWith("ev:$id:") && !it.isPlan } ?: r.events.firstOrNull { e -> !e.isPlan && id in e.supports })?.let { e ->
        val sig = r.signals.first { it.id == id }
        Line(if (sig.text.isBlank()) e.title else "${e.title}: “${sig.text.trim().replace('\n', ' ').take(90)}”", e.id, e.status)
    }
    fun storyResponse(st: Story, extra: String? = null): Response {
        val ids = st.readings.flatMap { it.supports + it.contradicts }.distinct()
        val open = st.facets.filter { it.status == Status.UNKNOWN }
        return Response(extra ?: (st.headline + "."), st.facets.filter { it.supports.isNotEmpty() }.map { Line("${it.text} (support ${it.score})", st.eventId, it.status) } + ids.mapNotNull(::line).distinctBy { it.eventId }.take(6),
            (open.map { it.text.replaceFirstChar { c -> c.lowercase() } }.takeIf { it.isNotEmpty() }?.let { "Not established: " + it.joinToString("; ") + "." }),
            st.readings.drop(1).map { "${it.title} (support ${it.score})" }, listOf("XRAY", "WHATIF") + (if (st.status == Status.CONFLICTING) listOf("CONFLICTS") else emptyList()), st.eventId,
            "About ${st.topic}. Support is not probability.")
    }
    val weak = Regex("\\bweak(est)?\\b|least (certain|evidence)").containsMatchIn(s)
    val against = Regex("contradict|disagree|conflict").containsMatchIn(s)
    val changed = Regex("what (has )?changed").containsMatchIn(s)
    val without = Regex("\\bwhat (if|would change)\\b|\\bwithout\\b|unavailable").containsMatchIn(s)
    if (weak) {
        val l = r.events.filter { it.score != null && it.status != Status.UNKNOWN && !it.isPlan && day.let { d -> d == null || Instant.ofEpochMilli(it.span.start).atZone(zone).toLocalDate() == d } }
            .sortedWith(compareBy({ it.score!!.score }, { it.id })).take(5)
        return Response(if (l.isEmpty()) "There is nothing to rank yet." else "The weakest claim is “${l.first().title}”, with support ${l.first().score!!.score}.", l.map { Line("${it.title} · support ${it.score!!.score}", it.id, it.status) }, "Low support means little evidence, not that it is false.", emptyList(), listOf("GAPS"), null, "Weakest claims")
    }
    if (changed) return Response("Reality Diff compares your imports and shows what each one changed.", emptyList(), null, emptyList(), listOf("DIFF"), null, "Changes after an import")
    if (without) return if (story != null) storyResponse(story, "Choose evidence to ignore. The engine will rebuild ${story.topic} without it.").copy(actions = listOf("WHATIF", "XRAY"))
        else Response("Choose evidence to ignore and the engine rebuilds everything without it.", emptyList(), null, emptyList(), listOf("WHATIF"), null, "Experiment")
    if (against && story != null) {
        val ids = r.contradictions.filter { c -> listOf(c.a, c.b).any { it.planId == story.eventId.removePrefix("ev:").substringBefore(":PLANNED") || it.signalId in story.readings.flatMap { x -> x.supports } } }
        val groups = groupConflicts(ids)
        return Response(if (groups.isEmpty()) "No evidence contradicts ${story.topic}." else "${groups.size} disagreement${if (groups.size == 1) "" else "s"} about ${story.topic}.", groups.map { g -> Line(g.reason, story.eventId, Status.CONFLICTING) }, null, emptyList(), listOf("CONFLICTS", "XRAY"), story.eventId, "Evidence against ${story.topic}")
    }
    askDays(q, r, clock, zone, cfg)?.let { a ->
        if (s.contains("why") && story != null) return storyResponse(story)
        return Response(a.lines.firstOrNull()?.text?.trim() ?: "Nothing recorded answers this.", a.lines.drop(1).map { Line(it.text, it.eventId) }, null, emptyList(),
            if ("not recorded" in a.lines.joinToString { it.text }) listOf("GAPS", "MAP") else listOf("MAP"), a.lines.firstOrNull()?.eventId, a.interpretation)
    }
    if (Regex("^(and )?why\\b|how do you know|show (the )?(support|evidence)").containsMatchIn(s) && story != null) return storyResponse(story)
    val parsed = parseQuery(q, clock)
    if (story != null && parsed.intent == Intent.EVENTS && named.isNotEmpty() && (day == null || Instant.ofEpochMilli(story.span.start).atZone(zone).toLocalDate() == day)) return storyResponse(story)
    val a = answer(parsed, r, zone)
    val gaps = a.events.count { it.status == Status.UNKNOWN }
    val direct = a.message ?: when (parsed.intent) {
        Intent.CONFLICTS -> "${a.events.size} claims have evidence on both sides."
        Intent.INFERRED -> "${a.events.size} claims are inferred rather than recorded."
        Intent.GAPS -> "${a.events.size} stretches have little or no evidence."
        Intent.WHERE -> a.events.firstOrNull()?.let { "${it.title}." } ?: "No location is recorded."
        Intent.EVENTS -> "${a.events.count { it.status == Status.OBSERVED }} recorded and ${a.events.count { it.status == Status.INFERRED }} inferred moments."
    }
    return Response(direct, a.events.zip(a.sentences).take(14).map { (e, x) -> Line(x.text, e.id, e.status) }, if (gaps > 0) "$gaps stretch${if (gaps == 1) " has" else "es have"} no evidence." else null, emptyList(),
        listOf("TIMELINE") + (if (parsed.intent == Intent.CONFLICTS) listOf("CONFLICTS") else emptyList()), a.events.firstOrNull()?.id, a.interpretation)
}

/** Pairs that ask one question: the same kind of disagreement about the same event. Every pair stays inside. */
data class ConflictGroup(val id: String, val type: ConflictType, val reason: String, val left: List<Claim>, val right: List<Claim>, val pairs: List<Contradiction>) {
    /** The pair's own choice that favours one side of the group. */
    fun choice(c: Contradiction, favourLeft: Boolean) = if (left.any { it.id == c.a.id } == favourLeft) Choice.PREFER_A else Choice.PREFER_B

    /** "LEFT", "RIGHT", another shared choice, or null when undecided or mixed. */
    val decision: String? get() {
        val d = pairs.map { c -> when (c.assertion?.choice) { null -> null; Choice.PREFER_A, Choice.PREFER_B -> if (c.assertion.choice == choice(c, true)) "LEFT" else "RIGHT"; else -> c.assertion.choice.name } }.distinct()
        return d.singleOrNull()
    }
    val touched get() = pairs.any { it.assertion != null }
}

fun groupConflicts(all: List<Contradiction>): List<ConflictGroup> = all.groupBy { c ->
    // Distances differ between pairs of one spatial dispute, so numbers are ignored there.
    val why = if (c.type == ConflictType.SPATIAL) listOf(c.a.value, c.b.value).sorted().joinToString() else c.reason
    "${c.type}|${c.a.planId ?: c.b.planId}|$why"
}.map { (key, pairs) ->
    val f = pairs.first()
    fun side(x: Claim) = if (f.a.predicate != f.b.predicate) x.predicate.name else x.value
    val first = minOf(side(f.a), side(f.b))
    val claims = pairs.flatMap { listOf(it.a, it.b) }.distinctBy { it.id }.sortedBy { it.id }
    ConflictGroup(key, f.type, f.reason, claims.filter { side(it) == first }, claims.filter { side(it) != first }, pairs)
}
