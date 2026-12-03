package dev.lifecache.engine

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

/** Local wall time to UTC. A DST-ambiguous time becomes an interval covering both possibilities. */
fun localToSpan(t: LocalDateTime, zone: ZoneId): Span {
    val all = zone.rules.getValidOffsets(t).map { t.toInstant(it).toEpochMilli() }
    if (all.isEmpty()) return t.atZone(zone).toInstant().toEpochMilli().let { Span(it, it) }
    return Span(all.min(), all.max())
}

/** Interpolated track position; null outside the track or across a long recording break. */
fun positionAt(track: List<TrackPoint>, t: Long, breakMs: Long): Geo? {
    if (track.isEmpty() || t < track.first().time || t > track.last().time) return null
    val i = track.binarySearchBy(t) { it.time }
    if (i >= 0) return track[i].geo
    val b = track[-i - 1]
    val a = track[-i - 2]
    if (b.time - a.time > breakMs) return null
    val f = (t - a.time).toDouble() / (b.time - a.time)
    return Geo(
        a.geo.lat + f * (b.geo.lat - a.geo.lat), a.geo.lon + f * (b.geo.lon - a.geo.lon),
        maxOf(a.geo.accuracyM, b.geo.accuracyM),
    )
}

/**
 * Corrects a source clock only when at least two geotagged signals disagree with a GPS track and one
 * unambiguous shared offset makes ALL of them agree. Otherwise nothing changes.
 */
fun alignClocks(signals: List<Signal>, cfg: EngineConfig): List<Signal> {
    val track = signals.flatMap { it.track }.sortedBy { it.time }.distinctBy { it.time }
    if (track.size < 2) return signals
    val fixes = signals.filter { it.span != null && it.geo != null && it.track.isEmpty() }.groupBy { it.sourceId }
        .mapNotNull { (src, list) -> offsetFor(list, track, cfg)?.let { src to it } }.toMap()
    return signals.map { s ->
        val fix = fixes[s.sourceId]
        val span = s.span
        if (fix == null || span == null || s.track.isNotEmpty()) s
        else s.copy(
            span = span.shift(fix.first), adjustmentMs = fix.first, uncertaintyMs = s.uncertaintyMs + fix.second,
            adjustmentReason = "Clock shifted ${fix.first / MIN} min: every geotagged item from this source then matches the GPS track",
        )
    }
}

/** offset to slack, both in ms */
private fun offsetFor(list: List<Signal>, track: List<TrackPoint>, cfg: EngineConfig): Pair<Long, Long>? {
    if (list.size < 2) return null
    fun dist(s: Signal, off: Long) =
        positionAt(track, s.span!!.start + off, cfg.trackBreakMs)?.let { haversine(it, s.geo!!) }
    if (list.count { s -> dist(s, 0).let { it == null || it > 250 } } < 2) return null
    val ok = (-720L..720L).filter { m -> list.all { s -> (dist(s, m * MIN) ?: 1e9) <= 75 } }
    if (ok.isEmpty() || ok.last() - ok.first() > 40) return null // none, or ambiguous
    val mid = (ok.first() + ok.last()) / 2
    return if (abs(mid) < 10) null else mid * MIN to (ok.last() - ok.first() + 1) * MIN / 2
}

/** signalId to representative id. Same text and kind, each within two minutes of the one before, are treated as copies. */
fun duplicates(signals: List<Signal>): Map<String, String> {
    val out = HashMap<String, String>()
    signals.filter { it.span != null && it.text.isNotBlank() && it.track.isEmpty() }
        .groupBy { it.modality to tokens(it.text).joinToString(" ") }.values.forEach { g ->
            val sorted = g.sortedWith(compareBy({ it.span!!.start }, { it.id }))
            var rep = sorted.first()
            var last = rep.span!!.start
            sorted.drop(1).forEach {
                if (it.span!!.start - last <= 2 * MIN) out[it.id] = rep.id else rep = it
                last = it.span.start
            }
        }
    return out
}

/** Splits a GPX track into stationary stays; derived signals keep the GPX artifact as provenance. */
fun stays(g: Signal, cfg: EngineConfig): List<Signal> {
    val out = mutableListOf<Signal>()
    val pts = g.track.sortedBy { it.time }
    var i = 0
    while (i < pts.size) {
        var j = i
        // Compare with the running centre, not the first sample, and allow for the accuracy each sample states.
        var lat = pts[i].geo.lat
        var lon = pts[i].geo.lon
        var n = 1
        fun inside(p: TrackPoint) = haversine(Geo(lat, lon), p.geo) <= cfg.stayRadiusM + minOf(p.geo.accuracyM, 60.0)
        fun take(p: TrackPoint) { n++; lat += (p.geo.lat - lat) / n; lon += (p.geo.lon - lon) / n }
        while (j + 1 < pts.size && pts[j + 1].time - pts[j].time <= cfg.trackBreakMs) {
            if (inside(pts[j + 1])) { take(pts[j + 1]); j++ }
            // One stray sample does not end a stay if the next sample is back inside.
            else if (j + 2 < pts.size && pts[j + 2].time - pts[j].time <= cfg.trackBreakMs && inside(pts[j + 2])) { take(pts[j + 2]); j += 2 }
            else break
        }
        if (pts[j].time - pts[i].time >= cfg.stayMinMs) {
            val seg = pts.subList(i, j + 1)
            val c = Geo(lat, lon, seg.maxOf { it.geo.accuracyM })
            val near = g.waypoints.minByOrNull { haversine(it.geo, c) }?.takeIf { haversine(it.geo, c) <= cfg.placeNameM }
            out += g.copy(
                id = "${g.id}#stay${out.size}", text = near?.name ?: "", span = Span(pts[i].time, pts[j].time),
                geo = c, place = near?.name, track = emptyList(), waypoints = emptyList(),
                provenance = "Stationary segment of ${g.provenance}",
            )
        }
        i = if (j > i) j + 1 else i + 1
    }
    return out
}
