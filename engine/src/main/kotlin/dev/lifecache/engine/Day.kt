package dev.lifecache.engine

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** arrival and departure are intervals: the true moment lies between two samples. */
data class Visit(
    val id: String, val number: Int, val name: String, val geo: Geo, val span: Span,
    val arrival: Span, val departure: Span, val events: List<Event>, val signalIds: List<String>,
) { val dwell get() = span.end - span.start }

data class Leg(val span: Span, val path: List<Geo>, val metres: Double)

/** stationary + travel + unobserved always equals the observation window. */
data class DayReport(
    val date: LocalDate, val window: Span?, val visits: List<Visit>, val legs: List<Leg>, val gaps: List<Span>,
    val fixes: List<Pair<Geo, String>>, val metres: Double, val events: List<Event>, val text: String,
) {
    val total get() = window?.let { it.end - it.start } ?: 0
    val stationary get() = visits.sumOf { it.dwell }
    val travel get() = legs.sumOf { it.span.end - it.span.start }
    val unobserved get() = gaps.sumOf { it.end - it.start }
    val coverage get() = if (total == 0L) 0 else ((total - unobserved) * 100.0 / total).roundToInt()
    fun byPlace() = visits.groupBy { it.name }.mapValues { (_, v) -> v.sumOf { it.dwell } }.entries.sortedByDescending { it.value }
}

/**
 * Cleans raw samples: drops invalid or very inaccurate ones, orders them, removes duplicate times, and removes a
 * sample only if reaching it and leaving it would both need an impossible speed.
 */
fun cleanTrack(raw: List<TrackPoint>, cfg: EngineConfig): List<TrackPoint> {
    val ok = raw.filter {
        it.geo.lat in -90.0..90.0 && it.geo.lon in -180.0..180.0 && !(it.geo.lat == 0.0 && it.geo.lon == 0.0) &&
            it.geo.accuracyM <= cfg.maxAccuracyM
    }.sortedWith(compareBy({ it.time }, { it.geo.accuracyM })).distinctBy { it.time }
    fun speed(a: TrackPoint, b: TrackPoint) = haversine(a.geo, b.geo) / ((b.time - a.time) / 1000.0)
    return ok.filterIndexed { i, p ->
        // At either end there is one neighbour, so the end sample goes only when the rest of the track is plausible.
        if (ok.size < 3) true
        else if (i == 0) speed(p, ok[1]) <= cfg.maxSpeedMps || speed(ok[1], ok[2]) > cfg.maxSpeedMps
        else if (i == ok.lastIndex) speed(ok[i - 1], p) <= cfg.maxSpeedMps || speed(ok[i - 2], ok[i - 1]) > cfg.maxSpeedMps
        else speed(ok[i - 1], p) <= cfg.maxSpeedMps || speed(p, ok[i + 1]) <= cfg.maxSpeedMps
    }
}

fun daysIn(r: Reconstruction, zone: ZoneId): List<LocalDate> =
    (r.track.map { it.time } + r.events.filter { it.status != Status.UNKNOWN }.map { it.span.start })
        .map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.distinct().sorted()

fun dayReport(r: Reconstruction, date: LocalDate, zone: ZoneId, cfg: EngineConfig = EngineConfig()): DayReport {
    val day = Span(date.atStartOfDay(zone).toInstant().toEpochMilli(), date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1)
    fun clip(s: Span): Span? = if (!s.overlaps(day)) null else Span(maxOf(s.start, day.start), minOf(s.end, day.end))
    val events = r.events.filter { it.span.overlaps(day) }
    // Recording that continues across midnight is cut exactly at midnight.
    val inDay = r.track.filter { it.time in day.start..day.end }
    val prev = r.track.lastOrNull { it.time < day.start }?.takeIf { p -> inDay.isNotEmpty() && inDay.first().time - p.time <= cfg.trackBreakMs }
    val next = r.track.firstOrNull { it.time > day.end }?.takeIf { n -> inDay.isNotEmpty() && n.time - inDay.last().time <= cfg.trackBreakMs }
    val pts = (listOfNotNull(prev?.copy(time = day.start)) + inDay + listOfNotNull(next?.copy(time = day.end))).distinctBy { it.time }
    val window = if (pts.size < 2) null else Span(pts.first().time, pts.last().time)

    // Two recordings of one stay are one visit; a return after an absence is a new visit.
    val merged = mutableListOf<MutableList<Signal>>()
    r.signals.filter { it.modality == Modality.GPS && it.span != null && it.geo != null && it.span.overlaps(day) }
        .sortedWith(compareBy({ it.span!!.start }, { it.id })).forEach { s ->
            val last = merged.lastOrNull()
            if (last != null && last.any { it.span!!.overlaps(s.span!!) }) last += s else merged += mutableListOf(s)
        }
    val visits = merged.mapNotNull { g ->
        val span = clip(Span(g.minOf { it.span!!.start }, g.maxOf { it.span!!.end })) ?: return@mapNotNull null
        g to span
    }.mapIndexed { i, (g, span) ->
        val before = r.track.lastOrNull { it.time < span.start }?.time
        val after = r.track.firstOrNull { it.time > span.end }?.time
        Visit(
            g.first().id, i + 1, g.firstNotNullOfOrNull { it.place } ?: "Place ${coords(g.first().geo!!)}", g.first().geo!!, span,
            Span(before ?: span.start, span.start), Span(span.end, after ?: span.end),
            events.filter { it.span.overlaps(span) && it.status != Status.UNKNOWN && !it.id.startsWith("gap:") }, g.map { it.id },
        )
    }
    val legs = mutableListOf<Leg>()
    val gaps = mutableListOf<Span>()
    if (window != null) {
        // Walk the samples once; every stretch between two samples lands in exactly one category.
        var path = mutableListOf<TrackPoint>()
        fun close() {
            if (path.size > 1) legs += Leg(Span(path.first().time, path.last().time), path.map { it.geo }, path.zipWithNext { a, b -> haversine(a.geo, b.geo) }.sum())
            path = mutableListOf()
        }
        pts.zipWithNext { a, b ->
            val inside = visits.any { it.span.start <= a.time && b.time <= it.span.end }
            when {
                inside -> close()
                b.time - a.time > cfg.trackBreakMs || haversine(a.geo, b.geo) / ((b.time - a.time) / 1000.0) > cfg.maxSpeedMps -> { close(); gaps += Span(a.time, b.time) }
                else -> { if (path.isEmpty()) path += a; path += b }
            }
        }
        close()
    }
    val fixes = events.filter { it.id.startsWith("at:") }.flatMap { e ->
        e.claimIds.mapNotNull { id -> r.claims.firstOrNull { it.id == id } }.filter { it.direct && it.geo != null && it.signalId.let { s -> r.signals.firstOrNull { x -> x.id == s }?.modality == Modality.PHOTO } }
            .map { it.geo!! to it.signalId }
    }
    val rep = DayReport(date, window, visits, legs, gaps, fixes, legs.sumOf { it.metres }, events, "")
    return rep.copy(text = describe(rep, r, zone))
}

fun durationText(ms: Long): String {
    val m = (ms / MIN.toDouble()).roundToInt()
    return when {
        m < 60 -> "$m min"
        m % 60 == 0 -> "${m / 60} h"
        else -> "${m / 60} h ${m % 60} min"
    }
}

fun distanceText(m: Double) = if (m < 1000) "${(m / 10).roundToInt() * 10} m" else "%.1f km".format(Locale.ROOT, m / 1000)

/** Built only from the report, so it changes whenever the evidence does. */
private fun describe(d: DayReport, r: Reconstruction, zone: ZoneId): String {
    val f = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(f)
    val out = mutableListOf<String>()
    if (d.window == null) out += "No location was recorded, so movement cannot be reconstructed."
    else {
        out += "Location was recorded from ${t(d.window.start)} to ${t(d.window.end)}."
        val names = d.visits.map { it.name }.distinct().size
        if (d.visits.isNotEmpty()) {
            val top = d.byPlace().first()
            out += "You stopped at $names place${if (names == 1) "" else "s"}" +
                (if (d.visits.size > names) " on ${d.visits.size} visits" else "") + ", longest at ${top.key} (about ${durationText(top.value)})."
        }
        if (d.metres >= 10) out += "You travelled about ${distanceText(d.metres)} in ${durationText(d.travel)}."
    }
    val ids = d.events.map { it.id }.toSet()
    // Disputed first, then the best supported; at most three, with the rest counted rather than hidden.
    val all = r.stories.filter { it.eventId in ids }.sortedWith(compareBy({ if (it.status == Status.CONFLICTING) 0 else 1 }, { -(it.readings.firstOrNull()?.score ?: 0) }, { it.span.start }))
    all.take(3).forEach { s -> out += s.headline + "." }
    if (all.size > 3) out += "${all.size - 3} more planned activities are listed below."
    if (d.gaps.isNotEmpty()) out += "Location was missing " + d.gaps.joinToString(" and ") { "between ${t(it.start)} and ${t(it.end)}" } + "."
    return out.joinToString(" ")
}
