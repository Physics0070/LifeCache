package dev.lifecache.engine

import java.time.Instant
import java.time.ZoneId

private val OWNER = setOf("me", "you", "i")
private val PRESENCE = Regex("\\b(i'?m|i am|we are|we're|inside|reached|arrived|currently|standing in|here in|here at)\\b", RegexOption.IGNORE_CASE)
private val BACK_REF = Regex("\\b(it|that|this)\\b", RegexOption.IGNORE_CASE)
private val RELOCATE = Regex("\\b(moved|shifted|changed|relocated) to\\b", RegexOption.IGNORE_CASE)
private val NOT_THERE = Regex("\\b(not|never|no longer|isn't|wasn't|aren't|near|nearby|towards|leaving|left)\\b", RegexOption.IGNORE_CASE)

/** Turns signals into small typed statements. A calendar entry only ever yields a PLANNED claim. */
fun extractClaims(signals: List<Signal>, waypoints: List<Waypoint>, cfg: EngineConfig = EngineConfig()): List<Claim> {
    val plans = signals.filter { it.modality == Modality.CALENDAR && it.span != null }
    val places = (waypoints.map { it.name } + plans.mapNotNull { it.place }).distinct().sortedByDescending { it.length }
    fun geoOf(place: String) = waypoints.firstOrNull { samePlace(it.name, place) }?.geo
    val index = PlanIndex(plans)
    val planById = plans.associateBy { it.id }
    val out = mutableListOf<Claim>()

    for (s in signals) {
        val span = s.span ?: continue
        val made = HashMap<Predicate, Int>()
        fun add(p: Predicate, topic: String, value: String, rel: Double, direct: Boolean, geo: Geo? = null, named: Boolean = false, plan: String? = null, maybe: List<String> = emptyList(), hedged: Boolean = false) {
            out += Claim("${s.id}:$p:${made.getOrDefault(p, 0)}", p, topic, value, span, s.id, rel, direct, geo, named, plan, maybe, hedged)
            made[p] = made.getOrDefault(p, 0) + 1
        }
        when (s.modality) {
            Modality.PHOTO -> add(Predicate.CAPTURED, "photo", s.text, 1.0, true, s.geo)
            Modality.SCREENSHOT -> add(Predicate.CAPTURED, "screenshot", s.text, 1.0, true)
            Modality.VOICE -> add(Predicate.RECORDED, "voice note", s.text, 1.0, true)
            Modality.CHAT -> add(Predicate.SAID, s.sender ?: "unknown sender", s.text, 1.0, true)
            Modality.DOCUMENT -> add(Predicate.WROTE, "document", s.text, .8, true)
            Modality.APP -> add(Predicate.USED, s.text, s.text, 1.0, true)
            Modality.CALENDAR -> add(Predicate.PLANNED, s.text, s.place ?: "", 1.0, true, s.place?.let(::geoOf), plan = s.id)
            Modality.GPS -> if (s.geo != null) add(Predicate.AT, "owner", s.place ?: coords(s.geo), 1.0, true, s.geo)
        }
        if (s.modality == Modality.CALENDAR && s.cancelled) add(Predicate.CANCELLED, s.text, s.text, 1.0, true, plan = s.id)
        if (s.modality == Modality.PHOTO && s.geo != null) {
            val near = waypoints.minByOrNull { haversine(it.geo, s.geo) }?.takeIf { haversine(it.geo, s.geo) <= 100 }
            add(Predicate.AT, "owner", near?.name ?: coords(s.geo), .9, true, s.geo)
        }
        if (s.modality == Modality.GPS || s.modality == Modality.CALENDAR || s.modality == Modality.APP) continue

        var lastTopic = emptySet<String>()
        for (line in clauses(s.text)) {
            val words = tokens(line).toSet()
            val named = words.filter { w -> plans.isNotEmpty() && w in index.vocabulary }.toSet()
            // "It was cancelled" refers back to the subject of the previous clause, if there was one.
            val subject = named.ifEmpty { if (BACK_REF.containsMatchIn(line)) lastTopic else emptySet() }
            if (named.isNotEmpty()) lastTopic = named
            val st = if (Part.STATEMENT_READING in cfg.off) keywordStatement(line) else interpret(line, subject)
            val states = st.type !in setOf(StatementType.QUESTION, StatementType.HYPOTHETICAL, StatementType.SUGGESTION) && !st.hedged
            val place = places.firstOrNull { line.contains(it, ignoreCase = true) }
            val m = if (subject.isEmpty()) Match(null, emptyList()) else if (Part.EVENT_MATCHING in cfg.off) index.nearest(subject, span) else index.resolve(subject, st, span, cfg)
            val plan = m.plan
            val ownWords = s.modality == Modality.VOICE || (s.modality == Modality.CHAT && s.sender?.lowercase() in OWNER)
            if (place != null && states && !NOT_THERE.containsMatchIn(line)) {
                if (RELOCATE.containsMatchIn(line)) { if (plan != null) add(Predicate.PLANNED, plan.text, place, .8, true, geoOf(place), plan = plan.id) }
                else if (ownWords && st.type != StatementType.INTENTION && PRESENCE.containsMatchIn(line)) add(Predicate.AT, "owner", place, .85, true, geoOf(place), true)
                // Text visible in a photo suggests a place but does not record the owner's position.
                else if (s.modality == Modality.PHOTO) add(Predicate.AT, "owner", place, .6, false, geoOf(place), true)
            }
            if (m.candidates.isEmpty()) continue
            val topic = plan?.text ?: m.candidates.first().text
            val maybe = if (plan == null) m.candidates.map { it.id } else emptyList()
            fun say(p: Predicate, v: String, rel: Double = .9) = add(p, topic, v, rel, true, plan = plan?.id, maybe = maybe, hedged = st.hedged)
            val clock = plan?.let { timeIn(line, Instant.ofEpochMilli(it.span!!.start).atZone(ZoneId.of(it.zone)).toLocalTime()) }?.toString()
            when (st.effect) {
                Effect.CANCELLED -> say(Predicate.CANCELLED, topic)
                Effect.NOT_CANCELLED -> say(Predicate.NOT_CANCELLED, topic)
                Effect.RESCHEDULED -> say(Predicate.STARTS_AT, clock ?: "a later time")
                Effect.SCHEDULED -> if (clock != null) say(Predicate.STARTS_AT, clock)
                Effect.OCCURRED -> say(Predicate.OCCURRED, line)
                Effect.NOT_OCCURRED -> say(Predicate.NOT_OCCURRED, line)
                // A photo of the activity's own sign or slide, taken while it was due, is weak support that it was on.
                Effect.NONE -> if (s.modality == Modality.PHOTO && st.type == StatementType.UNKNOWN && plan != null && plan.span!!.widen(5 * MIN).overlaps(span))
                    add(Predicate.OCCURRED, topic, line, .6, false, plan = plan.id)
            }
        }
    }
    return out
}

fun coords(g: Geo) = "%.4f, %.4f".format(java.util.Locale.ROOT, g.lat, g.lon)

/** Detects only structured, like-for-like disagreements; different wording alone is never a conflict. */
fun detectContradictions(claims: List<Claim>, signals: Map<String, Signal>, assertions: List<UserAssertion>): List<Contradiction> {
    val out = LinkedHashMap<String, Contradiction>()
    val byId = assertions.associateBy { it.contradictionId }
    fun add(t: ConflictType, x: Claim, y: Claim, why: String) {
        val (a, b) = if (x.id <= y.id) x to y else y to x
        val id = "$t|${a.id}|${b.id}"
        out[id] = Contradiction(id, t, a, b, why, byId[id])
    }
    fun src(c: Claim) = signals.getValue(c.signalId).sourceId
    val at = claims.filter { it.predicate == Predicate.AT }
    val planned = claims.filter { it.predicate == Predicate.PLANNED && it.value.isNotBlank() }

    for (i in at.indices) for (j in i + 1 until at.size) {
        val a = at[i]
        val b = at[j]
        if (src(a) == src(b) || a.geo == null || b.geo == null || !a.span.overlaps(b.span)) continue
        val d = haversine(a.geo, b.geo)
        if (d > a.geo.accuracyM + b.geo.accuracyM + 200)
            add(ConflictType.SPATIAL, a, b, "Two sources place the owner ${d.toInt()} m apart at the same time")
    }
    for (p in planned) for (a in at) {
        if (signals.getValue(p.signalId).modality != Modality.CALENDAR || !p.span.overlaps(a.span) || samePlace(p.value, a.value)) continue
        val far = p.geo != null && a.geo != null && haversine(p.geo, a.geo) > 200 + p.geo.accuracyM + a.geo.accuracyM
        val named = a.named
        if (far || named) add(ConflictType.PLAN_VS_ACTUAL, p, a, "Planned at ${p.value}, but evidence indicates ${a.value}")
    }
    for (i in planned.indices) for (j in i + 1 until planned.size) {
        val a = planned[i]
        val b = planned[j]
        if (a.planId != null && a.planId == b.planId && a.signalId != b.signalId && !samePlace(a.value, b.value))
            add(ConflictType.SEMANTIC, a, b, "Sources disagree on the venue: ${a.value} or ${b.value}")
    }
    val starts = claims.filter { it.predicate == Predicate.STARTS_AT && it.planId != null && !it.hedged && it.value[0].isDigit() }
    for (c in starts) {
        claims.filter { it.predicate == Predicate.PLANNED && it.signalId == c.planId }
            .forEach { p ->
                val s = signals.getValue(p.signalId)
                val t = Instant.ofEpochMilli(p.span.start).atZone(ZoneId.of(s.zone)).toLocalTime().toString().take(5)
                if (t != c.value) add(ConflictType.SEMANTIC, p, c, "Calendar start is $t, but a message says ${c.value}")
            }
        starts.filter { it.id > c.id && it.planId == c.planId && it.value != c.value }
            .forEach { add(ConflictType.SEMANTIC, c, it, "Messages give different start times: ${c.value} and ${it.value}") }
    }
    for (c in claims.filter { it.predicate == Predicate.CANCELLED && it.planId != null && !it.hedged }) {
        val plan = claims.firstOrNull {
            it.predicate == Predicate.PLANNED && it.signalId == c.planId
        } ?: continue
        val topic = tokens(c.topic).toSet()
        claims.filter { it.predicate == Predicate.NOT_CANCELLED && it.planId == c.planId && !it.hedged }
            .forEach { add(ConflictType.SEMANTIC, c, it, "One source says ${c.topic} was cancelled, another says it was not") }
        claims.filter { it.predicate == Predicate.OCCURRED && it.planId == c.planId && !it.hedged && it.direct }
            .forEach { add(ConflictType.SEMANTIC, c, it, "One source says ${c.topic} was cancelled, another says it took place") }
        val happened = claims.filter {
            it.predicate in setOf(Predicate.CAPTURED, Predicate.RECORDED) && plan.span.overlaps(it.span) &&
                tokens(it.value).any(topic::contains)
        }
        if (happened.map(::src).distinct().size >= 2)
            add(ConflictType.PLAN_VS_ACTUAL, c, happened.first(), "Marked cancelled, but independent recordings mention it during the planned time")
    }
    for (c in claims.filter { it.predicate == Predicate.NOT_OCCURRED && it.planId != null && !it.hedged })
        claims.filter { it.predicate == Predicate.OCCURRED && it.planId == c.planId && !it.hedged && it.direct }
            .forEach { add(ConflictType.SEMANTIC, c, it, "Sources disagree about whether ${c.topic} took place") }
    claims.filter { it.predicate == Predicate.CAPTURED && signals.getValue(it.signalId).adjustmentMs != 0L }
        .groupBy(::src).values.forEach { g ->
            val gps = at.firstOrNull { signals.getValue(it.signalId).modality == Modality.GPS } ?: return@forEach
            add(ConflictType.TEMPORAL, g.first(), gps, "Recorded file time disagrees with the GPS track; a corrected time is used and the original kept")
        }
    return out.values.toList()
}
