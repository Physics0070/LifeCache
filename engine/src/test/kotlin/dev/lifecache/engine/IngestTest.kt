package dev.lifecache.engine

import java.io.File
import java.time.ZoneId
import kotlin.test.*

class IngestTest {
    private val z = ZoneId.of("Asia/Kolkata")
    private fun p(name: String, s: String) = parseText(name, s.toByteArray(), "a", z, null)

    @Test fun icsHonoursZoneAndStatus() {
        val s = p("x.ics", "BEGIN:VEVENT\r\nSUMMARY:Talk\r\nDTSTART:20261126T043000Z\r\nDTEND:20261126T053000Z\r\nSTATUS:CANCELLED\r\nEND:VEVENT\r\n").second.single()
        assertEquals("2026-11-26T04:30:00Z", java.time.Instant.ofEpochMilli(s.span!!.start).toString())
        assertTrue(s.cancelled)
    }

    @Test fun chatKeepsColonsAndSenders() {
        val (m, l) = p("c.txt", "26/11/2026, 10:45 - Asha: link: here\n26/11/26, 1:05 PM - Me: ok\n")
        assertEquals(Modality.CHAT, m)
        assertEquals(listOf("link: here", "ok"), l.map { it.text })
        assertEquals("2026-11-26T07:35:00Z", java.time.Instant.ofEpochMilli(l[1].span!!.start).toString())
    }

    @Test fun badInputIsRejectedNotGuessed() {
        assertFailsWith<BadFile> { p("x.gpx", "not xml") }
        assertFailsWith<BadFile> { p("x.gpx", "<!DOCTYPE a [<!ENTITY b SYSTEM \"file:///etc/passwd\">]><gpx/>") }
        assertFailsWith<BadFile> { p("x.ics", "hello") }
        assertFailsWith<BadFile> { p("x.exe", "hello") }
        assertFailsWith<BadFile> { p("x.txt", "a\u0000b") }
    }

    @Test fun onlyScreenshotsMayUseLibraryTime() {
        val shot = photoSignal("a", "1.png", null, null, null, "x", null, true, z, 1000L)
        assertEquals(Span(1000, 1000), shot.span)
        assertTrue("media library" in shot.provenance && shot.uncertaintyMs == 10 * MIN)
        assertNull(photoSignal("a", "1.jpg", null, null, null, "x", null, false, z, 1000L).span)
    }

    @Test fun documentWithoutAnyDateIsUndated() = assertNull(p("n.md", "# idea").second.single().span)

    /** The text half of the real sample day, end to end. OCR and EXIF are exercised on the emulator. */
    @Test fun sampleDayReconstructs() {
        val dir = File("../app/src/main/assets/sample")
        val sig = dir.listFiles()!!.filter { it.extension !in setOf("jpg", "png") }.sorted()
            .flatMap { f -> parseText(f.name, f.readBytes(), f.name, z, null).second }
        val r = reconstruct(sig)
        r.events.forEach { e ->
            fun t(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(z).toLocalTime().withNano(0)
            println("${t(e.span.start)}-${t(e.span.end)} ${e.status} ${e.score?.score} ${e.title} [${e.rule ?: ""}]")
        }
        r.contradictions.forEach { println("CONFLICT ${it.type} ${it.reason}") }
        r.episodes.forEach { println("EPISODE ${it.title} ${it.signalIds.size}") }
        assertTrue(r.events.any { it.status == Status.OBSERVED && !it.isPlan })
        assertTrue(r.events.any { it.status == Status.UNKNOWN })
        assertTrue(r.contradictions.any { it.type == ConflictType.PLAN_VS_ACTUAL })
        assertTrue(r.contradictions.any { it.type == ConflictType.SEMANTIC })
        assertEquals(1, r.undated.size)
    }
}
