package dev.lifecache.engine

import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

data class DayLine(val text: String, val eventId: String?)
data class DayAnswer(val interpretation: String, val lines: List<DayLine>)

/** Rule-based location questions (keyword patterns, not a language model). Null means: use the event search instead. */
fun askDays(q: String, r: Reconstruction, clock: Clock, zone: ZoneId, cfg: EngineConfig = EngineConfig()): DayAnswer? {
    val s = q.lowercase()
    val kind = when {
        Regex("\\bwhy\\b").containsMatchIn(s) -> "why"
        Regex("\\b(longest|most time)\\b").containsMatchIn(s) -> "longest"
        Regex("\\bhow (much time|long)\\b").containsMatchIn(s) -> "duration"
        Regex("\\bhow far\\b|\\bdistance\\b").containsMatchIn(s) -> "distance"
        Regex("\\bwhen did i (leave|depart)\\b").containsMatchIn(s) -> "left"
        Regex("\\bwhen did i (arrive|reach|get)\\b").containsMatchIn(s) -> "arrived"
        Regex("\\bwhere did i go\\b|\\bplaces\\b").containsMatchIn(s) -> "places"
        Regex("\\bwhat (happened|did i do) (before|after) (my|the)\\b").containsMatchIn(s) -> "around"
        else -> return null
    }
    val today = LocalDate.now(clock)
    val explicit = parseQuery(q, clock).date
    val dates: List<LocalDate> = when {
        "this week" in s -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).let { m -> (0..6L).map { m.plusDays(it) } }
        "last week" in s -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1).let { m -> (0..6L).map { m.plusDays(it) } }
        explicit != null -> listOf(explicit)
        else -> daysIn(r, zone).takeLast(1)
    }
    val days = dates.filter { it in daysIn(r, zone) }.map { dayReport(r, it, zone, cfg) }
    val df = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    val whenText = if (dates.size > 1) "${dates.first().format(df)} to ${dates.last().format(df)}" else dates.firstOrNull()?.format(df) ?: "no day"
    fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))
    fun around(sp: Span) = if (sp.end - sp.start > 5 * MIN) "between ${t(sp.start)} and ${t(sp.end)}" else "about ${t(sp.end)}"
    fun ev(v: Visit) = v.events.firstOrNull { it.id.startsWith("at:") && v.signalIds.any(it.supports::contains) }?.id
    fun none(what: String) = listOf(DayLine("No recorded evidence answers this ($what, $whenText).", null))
    val visits = days.flatMap { d -> d.visits.map { d to it } }
    val place = visits.map { it.second.name }.distinct().sortedByDescending { it.length }
        .firstOrNull { n -> tokens(n).any { w -> w in tokens(s) && w !in setOf("place", "main") } }
    // A named place that was never visited must not be answered with a different place.
    val asked = Regex("\\b(?:at|leave|reach|arrive at|arrive|to)\\s+(?:the |my )?([a-z]+)").findAll(s).map { it.groupValues[1] }
        .firstOrNull { it !in setOf("a", "each", "home").minus("home") && it !in setOf("place", "places", "today", "yesterday", "this", "last", "one") }
    val unknownPlace = place == null && asked != null && kind in setOf("duration", "left", "arrived")
    val mine = visits.filter { place == null || it.second.name == place }
    fun label(d: DayReport) = if (days.size > 1) d.date.format(df) + ": " else ""

    val lines: List<DayLine> = when (kind) {
        "places" -> visits.map { (d, v) -> DayLine("${label(d)}${t(v.span.start)}–${t(v.span.end)}  ${v.name}, ${durationText(v.dwell)} recorded", ev(v)) } +
            days.flatMap { d -> d.gaps.map { DayLine("${label(d)}${t(it.start)}–${t(it.end)}  location not recorded", null) } }
        "duration" -> if (unknownPlace) none("no recorded visit to $asked") else if (place == null) days.flatMap { d -> d.byPlace().map { DayLine("${label(d)}${it.key}: ${durationText(it.value)} recorded", null) } }
            else listOf(DayLine("$place: ${durationText(mine.sumOf { it.second.dwell })} recorded on ${mine.size} visit${if (mine.size == 1) "" else "s"}. Unrecorded time is not counted.", mine.firstOrNull()?.let { ev(it.second) }))
        "longest" -> visits.maxByOrNull { it.second.dwell }?.let { (d, v) -> listOf(DayLine("${label(d)}${v.name}, ${t(v.span.start)} to ${t(v.span.end)} (${durationText(v.dwell)})", ev(v))) }.orEmpty()
        "distance" -> days.filter { it.window != null }.map { DayLine("${label(it)}about ${distanceText(it.metres)} recorded", null) }
        "left" -> if (unknownPlace) none("no recorded visit to $asked") else mine.filter { it.second.departure.end > it.second.departure.start }.map { (d, v) -> DayLine("${label(d)}Left ${v.name} ${around(v.departure)}", ev(v)) }
        "arrived" -> if (unknownPlace) none("no recorded visit to $asked") else mine.filter { it.second.arrival.end > it.second.arrival.start }.map { (d, v) -> DayLine("${label(d)}Reached ${v.name} ${around(v.arrival)}", ev(v)) }
        "why", "around" -> {
            val words = tokens(s).toSet()
            val st = r.stories.filter { x -> tokens(x.topic).any(words::contains) }.minByOrNull { x -> if (explicit == null || Instant.ofEpochMilli(x.span.start).atZone(zone).toLocalDate() == explicit) 0 else 1 }
            when {
                st == null && kind == "why" -> return null // a place or other claim: the event search shows its evidence
                st == null -> none("no planned activity matches")
                kind == "why" -> listOf(DayLine(st.headline, st.eventId)) + st.readings.map { DayLine("${it.title} (support ${it.score}): ${it.why}", st.eventId) }
                else -> {
                    val day = Instant.ofEpochMilli(st.span.start).atZone(zone).toLocalDate()
                    val before = Regex("\\bbefore\\b").containsMatchIn(s)
                    r.events.filter { e -> !e.isPlan && e.status != Status.UNKNOWN && Instant.ofEpochMilli(e.span.start).atZone(zone).toLocalDate() == day && (if (before) e.span.end <= st.span.start else e.span.start >= st.span.end) }
                        .let { if (before) it.takeLast(8) else it.take(8) }.map { DayLine("${t(it.span.start)}  ${it.title} (${it.status.name.lowercase()})", it.id) }
                }
            }
        }
        else -> emptyList()
    }
    val title = mapOf("places" to "Places visited", "duration" to "Recorded time" + (place?.let { " at $it" } ?: ""), "longest" to "Longest stay", "distance" to "Distance",
        "left" to "Departures", "arrived" to "Arrivals", "why" to "Reasons", "around" to "Events around a plan").getValue(kind)
    return DayAnswer("$title · $whenText", lines.ifEmpty { none("nothing recorded") })
}
