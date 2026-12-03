package dev.lifecache.engine

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class BadFile(message: String) : Exception(message)

const val MAX_BYTES = 20 * 1024 * 1024

fun sha256(b: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

/** Parses text formats. Photos go through [photoSignal] because EXIF and OCR are platform code. */
fun parseText(name: String, bytes: ByteArray, artifactId: String, zone: ZoneId, modifiedAt: Long?): Pair<Modality, List<Signal>> {
    if (bytes.size > MAX_BYTES) throw BadFile("File is larger than 20 MB")
    val text = bytes.toString(Charsets.UTF_8).removePrefix("﻿")
    if ('\u0000' in text) throw BadFile("This does not look like a text file")
    val lower = name.lowercase()
    return when {
        lower.endsWith(".gpx") -> Modality.GPS to listOf(parseGpx(text, artifactId, name, zone))
        lower.endsWith(".json") || lower.endsWith(".csv") && !lower.endsWith(".apps.csv") -> Modality.GPS to listOf(parseLocations(text, lower.endsWith(".json"), artifactId, name, zone))
        lower.endsWith(".ics") -> Modality.CALENDAR to parseIcs(text, artifactId, name, zone)
        lower.endsWith(".apps.csv") -> Modality.APP to parseApps(text, artifactId, name, zone)
        lower.endsWith(".transcript.txt") -> Modality.VOICE to listOf(parseTranscript(text, artifactId, name, zone))
        CHAT_LINE.containsMatchIn(text) -> Modality.CHAT to parseChat(text, artifactId, name, zone)
        lower.endsWith(".txt") || lower.endsWith(".md") -> Modality.DOCUMENT to listOf(parseDocument(text, artifactId, name, zone, modifiedAt))
        else -> throw BadFile("Unsupported file type")
    }
}

private fun signal(id: String, art: String, m: Modality, text: String, raw: String?, span: Span?, zone: ZoneId, unc: Long, src: String, name: String) =
    Signal(id, art, m, text, raw, span, zone.id, unc, src, provenance = name)

private fun parseGpx(text: String, art: String, name: String, zone: ZoneId): Signal {
    if (text.contains("<!DOCTYPE", true) || text.contains("<!ENTITY", true)) throw BadFile("GPX with a DOCTYPE is not accepted")
    val doc = try {
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder()
            .apply { setErrorHandler(null) }.parse(ByteArrayInputStream(text.toByteArray()))
    } catch (e: Exception) {
        throw BadFile("Not a valid GPX file")
    }
    fun els(tag: String) = doc.getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it) as Element } }
    fun Element.child(t: String) = getElementsByTagName(t).item(0)?.textContent?.trim()
    fun Element.geo(): Geo? {
        val lat = getAttribute("lat").toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
        val lon = getAttribute("lon").toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
        return Geo(lat, lon, (child("hdop")?.toDoubleOrNull() ?: 3.0) * 5)
    }
    val pts = els("trkpt").mapNotNull { e ->
        val t = e.child("time")?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        e.geo()?.let { g -> t?.let { TrackPoint(it, g) } }
    }.sortedBy { it.time }
    if (pts.isEmpty()) throw BadFile("No timed points in this GPX file")
    val wps = els("wpt").mapNotNull { e -> e.geo()?.let { g -> e.child("name")?.let { Waypoint(it, g) } } }
    return Signal("$art:0", art, Modality.GPS, "", Instant.ofEpochMilli(pts.first().time).toString(), Span(pts.first().time, pts.last().time),
        zone.id, 0, "gps:$art", track = pts, waypoints = wps, provenance = name)
}

/**
 * CSV: header time,lat,lon,accuracy (accuracy optional). JSON: an array of flat objects with the same names.
 * Times are ISO 8601; without an offset they are read in the importer's zone. Bad rows are skipped, not guessed.
 */
private fun parseLocations(text: String, json: Boolean, art: String, name: String, zone: ZoneId): Signal {
    val rows: List<Map<String, String>> = if (json) {
        Regex("\\{[^{}]*}").findAll(text).map { o ->
            Regex("\"(\\w+)\"\\s*:\\s*\"?([^\",}]+)\"?").findAll(o.value).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
        }.toList()
    } else {
        val lines = text.lines().filter { it.isNotBlank() }
        val head = lines.firstOrNull().orEmpty().split(",").map { it.trim().lowercase() }
        lines.drop(1).map { l -> head.zip(l.split(",").map { it.trim() }).toMap() }
    }
    val pts = rows.mapNotNull { r ->
        val lat = r["lat"]?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return@mapNotNull null
        val lon = r["lon"]?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return@mapNotNull null
        val t = r["time"]?.let { s ->
            runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { localToSpan(LocalDateTime.parse(s), zone).start }.getOrNull()
        } ?: return@mapNotNull null
        TrackPoint(t, Geo(lat, lon, r["accuracy"]?.toDoubleOrNull()?.takeIf { it >= 0 } ?: 30.0))
    }.sortedBy { it.time }
    if (pts.isEmpty()) throw BadFile("No usable rows. Expected time, lat and lon")
    return Signal("$art:0", art, Modality.GPS, "", Instant.ofEpochMilli(pts.first().time).toString(), Span(pts.first().time, pts.last().time),
        zone.id, 0, "gps:$art", track = pts, provenance = name)
}

private fun parseIcs(text: String, art: String, name: String, zone: ZoneId): List<Signal> {
    val lines = text.replace("\r\n", "\n").replace(Regex("\n[ \t]"), "").lines()
    val out = mutableListOf<Signal>()
    var cur: HashMap<String, Pair<String, String>>? = null
    for (l in lines) {
        if (l == "BEGIN:VEVENT") cur = HashMap()
        else if (l == "END:VEVENT" && cur != null) {
            val c = cur
            fun time(k: String): Span? {
                val (params, v) = c[k] ?: return null
                val tz = Regex("TZID=([^;:]+)").find(params)?.groupValues?.get(1)
                    ?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: if (v.endsWith("Z")) ZoneOffset.UTC else zone
                return runCatching {
                    val f = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
                    localToSpan(if (v.length == 8) LocalDate.parse(v, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay()
                    else LocalDateTime.parse(v.removeSuffix("Z"), f), tz)
                }.getOrNull()
            }
            fun txt(k: String) = c[k]?.second?.replace("\\,", ",")?.replace("\\n", " ")?.takeIf { it.isNotBlank() }
            val s = time("DTSTART")
            val e = time("DTEND") ?: s
            // Daily and weekly repeats become separate instances (at most 60). Other rules keep only the first.
            val rule = c["RRULE"]?.second.orEmpty().split(";").mapNotNull { kv -> kv.split("=").takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            val step = (when (rule["FREQ"]) { "DAILY" -> 1L; "WEEKLY" -> 7L; else -> 0L }) * (rule["INTERVAL"]?.toLongOrNull()?.coerceIn(1, 52) ?: 1L)
            val until = rule["UNTIL"]?.take(8)?.let { runCatching { LocalDate.parse(it, DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull() }
            val count = if (step == 0L || rule["BYDAY"]?.contains(",") == true) 1 else (rule["COUNT"]?.toIntOrNull() ?: if (until != null) 60 else 12).coerceIn(1, 60)
            for (k in 0 until count) {
                // Whole local days, so a class stays at the same clock time across a daylight-saving change.
                fun shift(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).plusDays(step * k).toInstant().toEpochMilli()
                val span = s?.let { Span(shift(it.start), shift(maxOf(it.start, e!!.end))) }
                if (span != null && until != null && Instant.ofEpochMilli(span.start).atZone(zone).toLocalDate() > until) break
                out += signal("$art:${out.size}", art, Modality.CALENDAR, txt("SUMMARY") ?: "Untitled plan", c["DTSTART"]?.second, span, zone, MIN, "calendar", name)
                    .copy(place = txt("LOCATION"), cancelled = c["STATUS"]?.second == "CANCELLED")
            }
            cur = null
        } else cur?.let { m ->
            val i = l.indexOf(':')
            if (i > 0) m[l.take(i).substringBefore(';')] = l.take(i) to l.drop(i + 1)
        }
    }
    if (out.isEmpty()) throw BadFile("No events in this calendar file")
    return out
}

private val CHAT_LINE = Regex("(?m)^\\[?(\\d{1,2}/\\d{1,2}/\\d{2,4}),? (\\d{1,2}:\\d{2}(?: ?[aApP][mM])?)]? ?-? ([^:\\n]{1,40}): (.+)$")

private fun parseChat(text: String, art: String, name: String, zone: ZoneId): List<Signal> =
    CHAT_LINE.findAll(text).mapIndexedNotNull { i, m ->
        val (d, t, who, msg) = m.destructured
        val (dd, mm, yy) = d.split("/").map { it.toInt() }
        val clean = t.uppercase(Locale.ROOT).replace(" ", "")
        val time = runCatching {
            val lt = if (clean.endsWith("M")) java.time.LocalTime.parse(clean, DateTimeFormatter.ofPattern("h:mma", Locale.ENGLISH))
            else java.time.LocalTime.parse(clean, DateTimeFormatter.ofPattern("H:mm"))
            localToSpan(LocalDate.of(if (yy < 100) 2000 + yy else yy, mm, dd).atTime(lt), zone)
        }.getOrNull() ?: return@mapIndexedNotNull null
        signal("$art:$i", art, Modality.CHAT, msg.trim(), "$d $t", time, zone, MIN, "chat:${who.trim().lowercase()}", name).copy(sender = who.trim())
    }.toList().ifEmpty { throw BadFile("No readable messages") }

private fun parseApps(text: String, art: String, name: String, zone: ZoneId): List<Signal> =
    text.lines().drop(1).filter { it.isNotBlank() }.mapIndexed { i, l ->
        val p = l.split(",").map { it.trim() }
        val a = runCatching { localToSpan(LocalDateTime.parse(p[0]), zone) }.getOrElse { throw BadFile("Bad time on row ${i + 2}") }
        signal("$art:$i", art, Modality.APP, p.getOrElse(1) { throw BadFile("Missing app name on row ${i + 2}") }, p[0], a, zone, MIN, "device", name)
    }.ifEmpty { throw BadFile("No app activity rows") }

private fun header(text: String, key: String) = Regex("(?im)^$key:\\s*(.+)$").find(text)?.groupValues?.get(1)?.trim()

private fun parseTranscript(text: String, art: String, name: String, zone: ZoneId): Signal {
    val raw = header(text, "Recorded")
    val span = raw?.let { runCatching { localToSpan(LocalDateTime.parse(it), zone) }.getOrNull() }
    val sec = header(text, "Duration-Seconds")?.toLongOrNull()?.coerceIn(0, 6 * 3600) ?: 0
    val body = text.lines().filterNot { Regex("(?i)^(recorded|duration-seconds):.*").matches(it) }.joinToString("\n").trim()
    return signal("$art:0", art, Modality.VOICE, body, raw, span?.let { Span(it.start, it.end + sec * 1000) }, zone, MIN, "voice",
        "$name (imported transcript, not generated by LifeCache)")
}

private fun parseDocument(text: String, art: String, name: String, zone: ZoneId, modifiedAt: Long?): Signal {
    val raw = header(text, "Date")
    val stated = raw?.let { runCatching { localToSpan(LocalDateTime.parse(it), zone) }.getOrNull() }
    val span = stated ?: modifiedAt?.takeIf { it > 0 }?.let { Span(it, it) }
    return signal("$art:0", art, Modality.DOCUMENT, text.trim().take(20_000), raw ?: modifiedAt?.let { Instant.ofEpochMilli(it).toString() },
        span, zone, if (stated != null) 5 * MIN else 60 * MIN, "doc:$art", name)
}

/**
 * EXIF times have no zone unless an offset is stored. Photos never use file times. Screenshots carry no EXIF time,
 * so they may use the time Android's media library reports, with ten minutes of uncertainty and a note saying so.
 */
fun photoSignal(art: String, name: String, exifTime: String?, offset: String?, geo: Geo?, ocr: String, camera: String?, screenshot: Boolean, zone: ZoneId, libraryTime: Long? = null): Signal {
    val z = offset?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: zone
    val span = exifTime?.let {
        runCatching { localToSpan(LocalDateTime.parse(it, DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")), z) }.getOrNull()
    }
    val fallback = libraryTime?.takeIf { span == null && screenshot && it > 0 }?.let { Span(it, it) }
    return Signal("$art:0", art, if (screenshot) Modality.SCREENSHOT else Modality.PHOTO, ocr, exifTime ?: fallback?.let { Instant.ofEpochMilli(it.start).toString() }, span ?: fallback, zone.id,
        if (fallback != null) 10 * MIN else if (offset != null) 1000 else MIN, "camera:${camera ?: "unknown"}", geo = geo,
        provenance = if (fallback != null) "$name (time from Android media library)" else name)
}
