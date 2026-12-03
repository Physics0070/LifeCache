package dev.lifecache.engine

import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** The whole product is this pure function: the same evidence always gives the same reconstruction. */
fun reconstruct(
    input: List<Signal>, assertions: List<UserAssertion> = emptyList(),
    excludedArtifacts: Set<String> = emptySet(), cfg: EngineConfig = EngineConfig(), labels: List<Waypoint> = emptyList(),
): Reconstruction {
    val kept = input.filter { it.artifactId !in excludedArtifacts }.distinctBy { it.id }.sortedBy { it.id }
        .map { s -> if (s.track.isEmpty()) s else s.copy(track = if (Part.TRACK_CLEANING in cfg.off) s.track.sortedBy { it.time }.distinctBy { it.time } else cleanTrack(s.track, cfg), waypoints = labels + s.waypoints) }
    val tracks = kept.filter { it.track.isNotEmpty() }
    val track = tracks.flatMap { it.track }.sortedBy { it.time }.distinctBy { it.time }
    val waypoints = (labels + tracks.flatMap { it.waypoints }).distinct()
    val aligned = if (Part.CLOCK_REPAIR in cfg.off) kept else alignClocks(kept, cfg)
    val usable = aligned.filter { it.track.isEmpty() } + tracks.flatMap { stays(it, cfg) }
    val (dated, undated) = usable.partition { it.span != null }
    val dup = if (Part.COPY_DETECTION in cfg.off) emptyMap() else copies(kept.filter { it.track.isEmpty() }, dated)
    val unique = dated.filter { it.id !in dup }
    val byId = dated.associateBy { it.id }
    val (episodes, merges) = cluster(unique, track, cfg)
    val epOf = episodes.flatMap { e -> e.signalIds.map { it to e.id } }.toMap()
    val claims = extractClaims(unique, waypoints, cfg)
    val conflicts = detectContradictions(claims, byId, assertions)

    val copiesOf = dup.entries.groupBy({ it.value }, { it.key })
    val conflictsOf = HashMap<String, MutableSet<Contradiction>>()
    conflicts.forEach { c -> listOf(c.a.id, c.b.id).forEach { conflictsOf.getOrPut(it) { linkedSetOf() } += c } }
    val claimsOf = claims.groupBy { it.signalId }
    fun copies(ids: List<String>) = (ids + ids.flatMap { copiesOf[it].orEmpty() }).distinct().sorted()
    fun event(id: String, title: String, cs: List<Claim>, isPlan: Boolean = false, place: String? = null): Event {
        val ids = cs.map { it.id }.toSet()
        // A wrong camera clock is the camera's problem; the GPS event it was checked against keeps its standing.
        val mine = ids.flatMap { conflictsOf[it].orEmpty() }.distinct().sortedBy { it.id }.filter { c ->
            !(c.type == ConflictType.TEMPORAL && cs.any { it.predicate == Predicate.AT })
        }
        val sc = score(cs, mine, byId, cfg)
        val status = when {
            mine.any { it.type != ConflictType.TEMPORAL && !wins(it, ids) } -> Status.CONFLICTING
            cs.any { it.direct } -> Status.OBSERVED
            else -> Status.INFERRED
        }
        val shown = if (status == Status.INFERRED && sc.score > 60) sc.copy(score = 60, formula = "min(60, ${sc.formula})") else sc
        return Event(
            id, title, Span(cs.minOf { it.span.start }, cs.maxOf { it.span.end }), status, shown,
            copies(cs.map { it.signalId }),
            mine.map { if (it.a.id in ids) it.b.signalId else it.a.signalId }.filter { o -> cs.none { it.signalId == o } }.distinct(),
            cs.map { it.id }, epOf[cs.first().signalId], place,
            rule = if (status == Status.INFERRED) "VISIBLE_TEXT" else null,
            explanation = if (status == Status.INFERRED) "Text visible in an image suggests this place; nothing records the owner's position directly."
            else "Based on " + cs.map { byId.getValue(it.signalId).modality.name.lowercase() }.distinct().joinToString(" and ") + " evidence.",
            isPlan = isPlan,
        )
    }

    val events = mutableListOf<Event>()
    for (c in claims) {
        val s = byId.getValue(c.signalId)
        val title = when (c.predicate) {
            Predicate.CAPTURED -> if (s.modality == Modality.PHOTO) "Photo captured" else "Screenshot captured"
            Predicate.RECORDED -> "Voice note recorded"
            Predicate.SAID -> "Message from ${c.topic}"
            Predicate.USED -> "${c.value} opened"
            Predicate.WROTE -> "Document last modified"
            Predicate.PLANNED -> if (s.modality == Modality.CALENDAR) "${if (s.cancelled) "Cancelled plan" else "Planned"}: ${c.topic}" else null
            else -> null
        } ?: continue
        val extra = if (c.predicate == Predicate.PLANNED) claimsOf.getValue(c.signalId).filter { it.predicate == Predicate.CANCELLED } else emptyList()
        events += event("ev:${c.id}", title, listOf(c) + extra, c.predicate == Predicate.PLANNED, c.value.takeIf { c.predicate == Predicate.PLANNED && it.isNotBlank() })
    }
    // Location claims about the same place close in time support one event.
    val groups = mutableListOf<MutableList<Claim>>()
    claims.filter { it.predicate == Predicate.AT }.sortedWith(compareBy({ it.span.start }, { it.id })).forEach { c ->
        val g = groups.firstOrNull { g -> samePlace(g.first().value, c.value) && g.any { it.span.gapTo(c.span) <= 45 * MIN } }
        if (g != null) g += c else groups += mutableListOf(c)
    }
    val seen = HashMap<String, Int>()
    groups.forEach { g ->
        val key = tokens(g.first().value).joinToString("-")
        val n = seen.merge(key, 1, Int::plus)
        events += event("at:$key:$n", "At " + (if (g.first().value.first().isLetter()) g.first().value else "an unnamed place (${g.first().value})"), g, place = g.first().value)
    }
    fun one(id: String) = claimsOf[id].orEmpty().let { if (it.isEmpty()) 0 else score(it.take(1), emptyList(), byId, cfg).score }
    fun inferred(strength: Double, ids: List<String>) = (strength * ids.map(::one).average()).roundToInt().coerceIn(0, 60)
    events += transitions(tracks, byId, cfg, ::inferred)
    events += gaps(events, unique, claims, epOf, cfg, ::inferred)
    check(events.filter { it.status == Status.OBSERVED }.all { it.supports.isNotEmpty() }) { "Observed event without evidence" }
    return Reconstruction(
        dated, undated, claims, events.sortedWith(compareBy({ it.span.start }, { it.span.end }, { it.id })),
        episodes, merges, conflicts, dup, track, stories(claims, byId, assertions, cfg),
    )
}

/**
 * Copies are matched on original times first: repairing one camera's clock moves its photo, but a forwarded copy keeps the
 * wrong time and would otherwise look like a second witness. The repaired original represents the group.
 */
private fun copies(original: List<Signal>, aligned: List<Signal>): Map<String, String> {
    val repaired = aligned.filter { it.adjustmentMs != 0L }.map { it.id }.toSet()
    val out = HashMap<String, String>()
    duplicates(original).entries.groupBy({ it.value }, { it.key }).forEach { (rep, others) ->
        val all = (listOf(rep) + others).sorted()
        val main = all.firstOrNull { it in repaired } ?: rep
        all.filter { it != main }.forEach { out[it] = main }
    }
    out += duplicates(aligned.filter { it.id !in out })
    return out.mapValues { (_, v) -> out[v] ?: v }
}

private fun wins(c: Contradiction, ids: Set<String>) = when (c.assertion?.choice) {
    Choice.PREFER_A -> c.a.id in ids
    Choice.PREFER_B -> c.b.id in ids
    else -> false
}

/** Support score, not a probability. See docs/ALGORITHMS.md for the formula and its limits. */
fun score(cs: List<Claim>, conflicts: List<Contradiction>, signals: Map<String, Signal>, cfg: EngineConfig): ScoreBreakdown {
    val bySource = cs.groupBy { signals.getValue(it.signalId).sourceId }.values
    // Best source per factor, then corroboration: weak extra support must never dilute strong support.
    val rel = bySource.map { g -> g.maxOf { cfg.reliability.getValue(signals.getValue(it.signalId).modality) } }.max()
    val n = bySource.size
    val cor = 1 - 0.5.pow(n - 1)
    val prec = bySource.map { g -> g.maxOf { exp(-signals.getValue(it.signalId).uncertaintyMs / (30.0 * MIN)) } }.max()
    val relv = bySource.map { g -> g.maxOf { it.relevance } }.max()
    val ids = cs.map { it.id }.toSet()
    // One penalty per opposing source: extra agreeing evidence must never lower the score.
    val pen = conflicts.groupBy { c -> signals.getValue((if (c.a.id in ids) c.b else c.a).signalId).sourceId }.values.map { g ->
        g.maxOf<Contradiction, Int> { c ->
            val decided = c.assertion?.choice == Choice.PREFER_A || c.assertion?.choice == Choice.PREFER_B
            if (c.type == ConflictType.TEMPORAL) (cfg.penalty / 2).roundToInt() else if (wins(c, ids)) 0 else if (decided) 40 else cfg.penalty.roundToInt()
        }
    }.sum().coerceAtMost(40)
    val raw = 100 * (cfg.wReliability * rel + cfg.wCorroboration * cor + cfg.wPrecision * prec + cfg.wRelevance * relv) - pen
    return ScoreBreakdown(
        raw.roundToInt().coerceIn(0, 100), rel, cor, prec, relv, pen, n,
        "100 x (%.2f x %.2f + %.2f x %.2f + %.2f x %.2f + %.2f x %.2f) - %d".format(java.util.Locale.ROOT, cfg.wReliability, rel, cfg.wCorroboration, cor, cfg.wPrecision, prec, cfg.wRelevance, relv, pen),
    )
}

/** Arrival and departure are bounded by real track points, never given a made-up exact minute. */
private fun transitions(tracks: List<Signal>, byId: Map<String, Signal>, cfg: EngineConfig, inf: (Double, List<String>) -> Int): List<Event> =
    tracks.flatMap { t ->
        val pts = t.track.sortedBy { it.time }
        stays(t, cfg).filter { it.id in byId }.flatMap { s ->
            val span = s.span!!
            val name = s.place ?: coords(s.geo!!)
            val before = pts.lastOrNull { it.time < span.start }?.takeIf { span.start - it.time <= cfg.trackBreakMs }
            val after = pts.firstOrNull { it.time > span.end }?.takeIf { it.time - span.end <= cfg.trackBreakMs }
            listOfNotNull(
                before?.let { Triple("ARRIVAL", "Arrived at $name", Span(it.time, span.start)) },
                after?.let { Triple("DEPARTURE", "Left $name", Span(span.end, it.time)) },
            ).map { (rule, title, sp) ->
                Event("$rule:${s.id}", title, sp, Status.INFERRED, plain(inf(.9, listOf(s.id)), "min(60, 0.90 x supporting score)"),
                    listOf(s.id), emptyList(), emptyList(), place = name, rule = rule,
                    explanation = "The GPS track changes between moving and stationary within this interval.")
            }
        }
    }

private fun plain(s: Int, f: String) = ScoreBreakdown(s, 0.0, 0.0, 0.0, 0.0, 0, 0, f)

private fun gaps(
    events: List<Event>, signals: List<Signal>, claims: List<Claim>, epOf: Map<String, String>,
    cfg: EngineConfig, inf: (Double, List<String>) -> Int,
): List<Event> {
    val byId = signals.associateBy { it.id }
    val stays = signals.filter { it.modality == Modality.GPS && it.span != null }.sortedBy { it.span!!.start }
    val plans = signals.filter { it.modality == Modality.CALENDAR && it.span != null }
    val cancels = claims.filter { it.predicate == Predicate.CANCELLED }
    val acts = events.filter { e -> !e.isPlan && !e.id.startsWith("at:") }.sortedBy { it.span.start }
    val out = mutableListOf<Event>()
    var prev: Event? = null
    for (e in acts) {
        val p = prev
        if (p != null && e.span.start - p.span.end in cfg.gapMs..(6 * HOUR)) {
            val gap = Span(p.span.end, e.span.start)
            val hs = mutableListOf<Hypothesis>()
            fun hyp(rule: String, title: String, sp: Span, strength: Double, sup: List<String>, con: List<String>, why: String) {
                hs += Hypothesis("$rule:${gap.start}", title, sp, rule, sup, con, inf(strength, sup), why)
            }
            stays.zipWithNext().firstOrNull { (a, b) ->
                b.span!!.start > a.span!!.end && b.span.start - a.span.end <= HOUR && Span(a.span.end, b.span.start).overlaps(gap) && haversine(a.geo!!, b.geo!!) > 300
            }?.let { (a, b) ->
                val sp = Span(maxOf(a.span!!.end, gap.start), minOf(b.span!!.start, gap.end))
                if (sp.end > sp.start) hyp("TRANSIT", "Travelling from ${a.place ?: "one place"} to ${b.place ?: "another"}", sp, .8,
                    listOf(a.id, b.id), emptyList(), "The GPS track leaves one stationary area and settles in another.")
            }
            val left = p.supports.firstOrNull { it in byId }
            val right = e.supports.firstOrNull { it in byId }
            if (left != null) {
                val s = byId.getValue(left)
                val words = tokens(s.text).toSet()
                plans.firstOrNull { pl ->
                    !pl.cancelled && s.modality in setOf(Modality.APP, Modality.DOCUMENT, Modality.SCREENSHOT) &&
                        pl.span!!.start >= gap.start && pl.span.start - gap.start <= 2 * HOUR && tokens(pl.text).any(words::contains)
                }?.let { pl ->
                    val con = cancels.filter { it.planId == pl.id && !it.hedged }.map { it.signalId }
                    hyp("PREPARATION", "Preparing for ${pl.text}", Span(gap.start, minOf(gap.end, pl.span!!.start).coerceAtLeast(gap.start)), .5,
                        listOf(left, pl.id), con, "Related material was open shortly before the planned start.")
                }
                if (right != null && left != right && epOf[left] != null && epOf[left] == epOf[right] &&
                    tokens(byId.getValue(right).text).any(words::contains)
                ) hyp("CONTINUATION", "The same activity continuing", gap, .6, listOf(left, right), emptyList(),
                    "Evidence on both sides belongs to one episode and shares a topic.")
            }
            plans.firstOrNull { !it.cancelled && it.span!!.overlaps(gap) }?.let { pl ->
                val sp = Span(maxOf(gap.start, pl.span!!.start), minOf(gap.end, pl.span.end))
                if (sp.end - sp.start >= 5 * MIN) hyp("SCHEDULED", "Possibly at ${pl.text}", sp, .4, listOf(pl.id),
                    cancels.filter { it.planId == pl.id && !it.hedged }.map { it.signalId }, "It was scheduled then; a schedule alone does not prove attendance.")
            }
            val top = hs.sortedWith(compareBy({ -it.score }, { it.rule })).take(2)
            // Only the part a rule can justify is labelled; the rest of the gap stays unknown.
            val rest = if (top.isEmpty()) listOf(gap) else {
                val sp = top[0].span
                out += Event("gap:${gap.start}", top[0].title, sp, Status.INFERRED, plain(top[0].score, "min(60, rule strength x mean supporting score)"),
                    top[0].supports, top[0].contradicts, emptyList(), rule = top[0].rule, explanation = top[0].explanation, hypotheses = top)
                listOf(gap.start to sp.start, sp.end to gap.end).filter { (x, y) -> y - x >= cfg.gapMs }.map { (x, y) -> Span(x, y) }
            }
            rest.forEach {
                out += Event("unknown:${it.start}", "Unknown", it, Status.UNKNOWN, null, emptyList(), emptyList(), emptyList(),
                    explanation = "Unknown: insufficient evidence to reconstruct this interval.")
            }
        }
        if (p == null || e.span.end > p.span.end) prev = e
    }
    return out
}

/** If an item is wrong, its copies are wrong too. */
fun withCopies(artifactId: String, rec: Reconstruction): Set<String> {
    val art = rec.signals.associate { it.id to it.artifactId }
    val reps = rec.signals.filter { it.artifactId == artifactId }.map { rec.duplicates[it.id] ?: it.id }.toSet()
    return setOf(artifactId) + rec.signals.filter { it.id in reps || rec.duplicates[it.id] in reps }.mapNotNull { art[it.id] }
}

data class Change(val id: String, val title: String, val before: Event?, val after: Event?)

/** "What if this were wrong?": same engine, less evidence, then a diff. Nothing is scripted or deleted. */
fun whatIf(input: List<Signal>, assertions: List<UserAssertion>, removed: Set<String>, cfg: EngineConfig = EngineConfig(), labels: List<Waypoint> = emptyList()): Pair<Reconstruction, List<Change>> {
    val rec = reconstruct(input, assertions, removed, cfg, labels)
    return rec to diffEvents(reconstruct(input, assertions, emptySet(), cfg, labels), rec)
}

/**
 * Visits are numbered per place, so with less evidence a later visit can inherit an earlier one's number. Across two runs a
 * visit is the same only when it shares evidence, or the same place and time. Each is used once.
 */
fun samePlaceEvents(a: Reconstruction, b: Reconstruction): Map<String, Event> {
    val left = b.events.filter { it.id.startsWith("at:") }.toMutableList()
    val out = HashMap<String, Event>()
    val mine = a.events.filter { it.id.startsWith("at:") }
    fun take(e: Event, ok: (Event) -> Boolean) { left.firstOrNull { it.place == e.place && ok(it) }?.let { out[e.id] = it; left -= it } }
    mine.forEach { e -> take(e) { g -> g.supports.any(e.supports::contains) } }
    mine.filter { it.id !in out }.forEach { e -> take(e) { g -> g.span.overlaps(e.span) } }
    return out
}

fun diffEvents(x: Reconstruction, y: Reconstruction): List<Change> {
    val before = x.events.associateBy { it.id }
    val pair = samePlaceEvents(x, y)
    val matched = pair.values.map { it.id }.toSet()
    val after = y.events.filter { !it.id.startsWith("at:") }.associateBy { it.id } + pair +
        y.events.filter { it.id.startsWith("at:") && it.id !in matched }.associateBy { if (it.id in before) it.id + ":new" else it.id }
    val diff = (before.keys + after.keys).mapNotNull { k ->
        val b = before[k]
        val a = after[k]
        if (b?.status == a?.status && b?.score?.score == a?.score?.score && b?.title == a?.title && b?.span == a?.span) null
        else Change(k, (a ?: b)!!.title, b, a)
    }
    return diff.sortedBy { (it.before ?: it.after)!!.span.start }
}
