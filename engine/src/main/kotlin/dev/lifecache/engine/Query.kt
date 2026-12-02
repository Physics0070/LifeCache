package dev.lifecache.engine

import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Intent { EVENTS, WHERE, CONFLICTS, INFERRED, GAPS }
data class Query(val intent: Intent, val date: LocalDate?, val from: LocalTime?, val to: LocalTime?, val topic: Set<String>)
data class Sentence(val text: String, val eventId: String, val evidence: List<String>)
data class Answer(val query: Query, val interpretation: String, val events: List<Event>, val sentences: List<Sentence>, val message: String?)

private val QWORDS = ("what happened during show all which events event are is was were did do where when between and at on last this my the " +
    "missing part day conflict conflicts contradiction contradictions inferred gap gaps unknown before after today yesterday " +
    "am pm noon midnight happen me i to from in of tell about why does lifecache believe college").split(" ").toSet() +
    DayOfWeek.entries.map { it.name.lowercase() } + (1..12).map { java.time.Month.of(it).name.lowercase() } +
    (1..12).map { java.time.Month.of(it).name.lowercase().take(3) }

fun parseQuery(q: String, clock: Clock): Query {
    val s = q.lowercase()
    val today = LocalDate.now(clock)
    val day = DayOfWeek.entries.firstOrNull { Regex("\\b${it.name.lowercase()}\\b").containsMatchIn(s) }
    val iso = Regex("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b").find(s)?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val dm = Regex("\\b(\\d{1,2}) (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\b").find(s)?.let { m ->
        val month = (1..12).first { java.time.Month.of(it).name.lowercase().startsWith(m.groupValues[2]) }
        runCatching { LocalDate.of(today.year, month, m.groupValues[1].toInt()) }.getOrNull()
            ?.let { if (it > today) it.minusYears(1) else it }
    }
    val date = when {
        iso != null -> iso
        dm != null -> dm
        "yesterday" in s -> today.minusDays(1)
        "today" in s -> today
        day != null -> generateSequence(today.minusDays(1)) { it.minusDays(1) }.first { it.dayOfWeek == day }
        else -> null
    }
    val clean = s.replace(Regex("\\d{4}-\\d{2}-\\d{2}"), " ").replace(Regex("\\b\\d{1,2} (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*"), " ")
    val times = Regex("\\b(\\d{1,2}):(\\d{2})\\s*(am|pm)?\\b|\\b(\\d{1,2})\\s*(am|pm)\\b|\\b(noon)\\b").findAll(clean).mapNotNull { m ->
        val g = m.groupValues
        if (g[6] == "noon") LocalTime.NOON else {
            var h = (g[1].ifEmpty { g[4] }).toInt()
            val ap = g[3].ifEmpty { g[5] }
            if (ap == "pm" && h < 12) h += 12
            if (ap == "am" && h == 12) h = 0
            runCatching { LocalTime.of(h, g[2].ifEmpty { "0" }.toInt()) }.getOrNull()
        }
    }.toList()
    val intent = when {
        Regex("contradict|conflict|disagree").containsMatchIn(s) -> Intent.CONFLICTS
        Regex("\\binferred\\b|\\bguess").containsMatchIn(s) -> Intent.INFERRED
        Regex("missing|\\bgaps?\\b|unknown").containsMatchIn(s) -> Intent.GAPS
        s.trim().startsWith("where") -> Intent.WHERE
        else -> Intent.EVENTS
    }
    val (from, to) = when {
        times.size >= 2 -> times[0] to times[1]
        times.size == 1 && "before" in s -> null to times[0]
        times.size == 1 && "after" in s -> times[0] to null
        times.size == 1 -> times[0].minusMinutes(15) to times[0].plusMinutes(15)
        else -> null to null
    }
    val topic = tokens(q).filter { it !in QWORDS && !it.all(Char::isDigit) && !Regex("\\d+(am|pm)").matches(it) }.toSet()
    return Query(intent, date, from, to, topic)
}

/** Every sentence is generated from one event and cites its evidence; there is no free text generation. */
fun answer(q: Query, r: Reconstruction, zone: ZoneId): Answer {
    val text = r.signals.associate { it.id to tokens(it.text).toSet() }
    fun d(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone)
    var pool = r.events.filter { e ->
        (q.date == null || (d(e.span.start).toLocalDate() <= q.date && d(e.span.end).toLocalDate() >= q.date)) &&
            (q.from == null || d(e.span.end).toLocalTime() >= q.from) && (q.to == null || d(e.span.start).toLocalTime() <= q.to)
    }
    var scope = ""
    var unmatched = false
    if (q.topic.isNotEmpty() && q.intent in setOf(Intent.EVENTS, Intent.WHERE)) {
        fun hits(e: Event) = tokens(e.title).any(q.topic::contains) || e.supports.any { id -> text[id].orEmpty().any(q.topic::contains) }
        val hit = pool.filter(::hits)
        unmatched = hit.isEmpty()
        // A topic selects the episodes that mention it. Other episodes that merely overlap in time stay out;
        // places, transitions and gaps have no episode of their own, so they are matched by time.
        val eps = hit.mapNotNull { it.episodeId }.toSet()
        val own = r.episodes.filter { it.id in eps }.flatMap { it.signalIds }.toSet()
        val spans = r.episodes.filter { it.id in eps }.map { it.span }
        pool = pool.filter { e -> e in hit || e.episodeId in eps || ((e.place != null && !e.isPlan || e.status == Status.UNKNOWN || e.id.startsWith("gap:") && e.supports.any { it in own }) && spans.any { it.overlaps(e.span) }) }
        if (unmatched) pool = emptyList()
        scope = " about " + q.topic.sorted().joinToString(" ")
    }
    val events = when (q.intent) {
        Intent.CONFLICTS -> pool.filter { it.status == Status.CONFLICTING || it.contradicts.isNotEmpty() }
        Intent.INFERRED -> pool.filter { it.status == Status.INFERRED }
        Intent.GAPS -> pool.filter { it.status == Status.UNKNOWN || it.id.startsWith("gap:") }
        Intent.WHERE -> pool.filter { it.place != null && !it.isPlan }
        Intent.EVENTS -> pool
    }
    val f = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    val sentences = events.map { e ->
        val t = d(e.span.start).format(f) + if (e.span.end - e.span.start >= MIN) "–" + d(e.span.end).format(f) else ""
        val label = when (e.status) {
            Status.OBSERVED -> if (e.isPlan) "Scheduled" else "Recorded"
            Status.INFERRED -> "Inferred"
            Status.CONFLICTING -> "Sources disagree"
            Status.UNKNOWN -> "Unknown"
        }
        Sentence("$t  $label: ${e.title}", e.id, e.supports)
    }
    val interp = q.intent.name.lowercase().replaceFirstChar { it.uppercase() } + scope +
        (q.date?.let { " on " + it.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)) } ?: " on any day") +
        (if (q.from != null || q.to != null) ", ${q.from ?: "start"} to ${q.to ?: "end"}" else "")
    val msg = when {
        unmatched -> "No evidence mentions${scope.removePrefix(" about")}. Try another topic or remove it."
        events.isEmpty() -> "No evidence matches this question. Try another date or a wider time."
        else -> null
    }
    return Answer(q, interp, events, sentences, msg)
}
