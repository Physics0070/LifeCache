package dev.lifecache.engine

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.*

private val Z: ZoneId = ZoneId.of("Asia/Kolkata")
private val D: LocalDate = LocalDate.of(2026, 11, 26)
private fun at(h: Int, m: Int, d: Int = 26) = LocalDateTime.of(2026, 11, d, h, m).atZone(Z).toInstant().toEpochMilli()
private val home = Geo(18.5000, 73.8000, 10.0)
private val college = Geo(18.5200, 73.8500, 10.0)
private fun stay(g: Geo, a: Long, b: Long, step: Long = 2) = (0..(b - a) / (step * MIN)).map { TrackPoint(a + it * step * MIN, g) }
private fun move(p: Geo, q: Geo, a: Long, b: Long): List<TrackPoint> {
    val n = ((b - a) / MIN).toInt()
    return (1 until n).map { TrackPoint(a + it * MIN, Geo(p.lat + (q.lat - p.lat) * it / n, p.lon + (q.lon - p.lon) * it / n, 10.0)) }
}
private fun gps(pts: List<TrackPoint>, id: String = "gps") = Signal(
    id, id, Modality.GPS, "", "raw", Span(pts.minOf { it.time }, pts.maxOf { it.time }), Z.id, 0, "gpx$id", track = pts,
    waypoints = listOf(Waypoint("Home", home), Waypoint("College", college)),
)
private fun sig(id: String, m: Modality, h: Int, mi: Int, t: String, sender: String? = null, place: String? = null, until: Long? = null, cancelled: Boolean = false, src: String = id) =
    Signal(id, id, m, t, "raw", Span(at(h, mi), until ?: at(h, mi)), Z.id, MIN, src, sender, null, place, cancelled)
private fun full() = stay(home, at(8, 0), at(8, 30)) + move(home, college, at(8, 30), at(9, 0)) + stay(college, at(9, 0), at(12, 0)) +
    move(college, home, at(12, 0), at(12, 30)) + stay(home, at(12, 30), at(13, 0))
private fun day(pts: List<TrackPoint>) = dayReport(reconstruct(listOf(gps(pts))), D, Z)
private fun talk(place: String? = "College") = sig("p", Modality.CALENDAR, 10, 0, "Project Presentation", place = place, until = at(11, 0))

class DayTest {
    @Test fun categoriesAddUpToTheWindow() {
        listOf(full(), full().filter { it.time !in at(10, 0)..at(10, 40) }, full().shuffled()).forEach { p ->
            val d = day(p)
            assertEquals(d.total, d.stationary + d.travel + d.unobserved)
        }
    }

    @Test fun dwellTravelAndRepeatVisits() {
        val d = day(full())
        assertEquals(listOf("Home", "College", "Home"), d.visits.map { it.name })
        assertTrue(abs(d.visits[1].dwell - 3 * HOUR) <= 5 * MIN, durationText(d.visits[1].dwell))
        assertTrue(abs(d.metres - 2 * haversine(home, college)) < 600, "${d.metres}")
        assertEquals(2, d.byPlace().size)
    }

    @Test fun missingSamplesAreUnobservedNotStationary() {
        val d = day(full().filter { it.time !in at(10, 0)..at(10, 40) })
        assertEquals(1, d.gaps.size)
        assertTrue(d.unobserved >= 40 * MIN)
        assertTrue(d.visits.filter { it.name == "College" }.sumOf { it.dwell } <= 2 * HOUR + 25 * MIN)
    }

    @Test fun jitterAndSpikesDoNotSplitAStay() {
        val p = full().toMutableList()
        val i = p.indexOfFirst { it.time == at(10, 0) }
        p[i] = p[i].copy(geo = Geo(18.5220, 73.8500, 10.0)) // 220 m stray
        val j = p.indexOfFirst { it.time == at(10, 30) }
        p[j] = p[j].copy(geo = Geo(19.9, 75.0, 10.0)) // impossible jump
        val k = p.indexOfFirst { it.time == at(11, 0) }
        p[k] = p[k].copy(geo = Geo(18.6, 73.9, 900.0)) // very inaccurate
        val d = day(p)
        assertEquals(1, d.visits.count { it.name == "College" })
        assertTrue(d.metres < 2 * haversine(home, college) + 600)
    }

    @Test fun staleFirstOrLastFixIsNotTravel() {
        val far = Geo(37.42, -122.08, 5.0)
        val clean = day(full()).metres
        assertEquals(clean, day(listOf(TrackPoint(at(7, 59), far)) + full()).metres, 1.0)
        assertEquals(clean, day(full() + TrackPoint(at(13, 1), far)).metres, 1.0)
        val two = day(listOf(TrackPoint(at(8, 0), far), TrackPoint(at(8, 1), home)))
        assertEquals(0.0, two.metres)
        assertEquals(two.total, two.unobserved)
    }

    @Test fun sparseArrivalIsAnInterval() {
        val d = day(stay(home, at(8, 0), at(8, 30)) + stay(college, at(9, 30), at(10, 0)))
        assertEquals(Span(at(8, 30), at(9, 30)), d.visits[1].arrival)
        assertEquals(HOUR, d.unobserved)
    }

    @Test fun midnightSplitsAStayWithoutLosingTime() {
        val r = reconstruct(listOf(gps(stay(home, at(23, 0), at(1, 0, 27)))))
        val a = dayReport(r, D, Z)
        val b = dayReport(r, D.plusDays(1), Z)
        assertEquals(a.total, a.stationary + a.travel + a.unobserved)
        assertTrue(abs(a.stationary + b.stationary - 2 * HOUR) <= 3 * MIN)
    }

    @Test fun twoRecordingsOfOneStayAreOneVisit() {
        val r = reconstruct(listOf(gps(full()), gps(stay(college, at(9, 10), at(11, 0)).map { it.copy(time = it.time + 30_000) }, "b")))
        val d = dayReport(r, D, Z)
        assertEquals(1, d.visits.count { it.name == "College" })
        assertEquals(d.total, d.stationary + d.travel + d.unobserved)
    }

    @Test fun userLabelNamesAPlace() {
        val g = gps(full()).copy(waypoints = emptyList())
        val d = dayReport(reconstruct(listOf(g), labels = listOf(Waypoint("Library", college))), D, Z)
        assertTrue(d.visits.any { it.name == "Library" })
    }

    @Test fun textComesFromData() {
        assertTrue("College" in day(full()).text && "missing" !in day(full()).text)
        assertTrue("missing between" in day(full().filter { it.time !in at(10, 0)..at(10, 40) }).text)
        assertTrue("cannot be reconstructed" in dayReport(reconstruct(listOf(talk())), D, Z).text)
    }

    @Test fun locationFilesParseAndRejectRubbish() {
        fun p(n: String, s: String) = parseText(n, s.toByteArray(), "a", Z, null).second.single().track
        assertEquals(2, p("x.csv", "time,lat,lon,accuracy\n2026-11-26T08:05:00,18.5,73.8,5\n2026-11-26T08:00:00,18.5,73.8,\n2026-11-26T08:01:00,999,73.8,5\n").size)
        assertEquals(at(8, 0), p("x.json", "[{\"time\":\"2026-11-26T02:30:00Z\",\"lat\":18.5,\"lon\":73.8}]").single().time)
        assertFailsWith<BadFile> { p("x.csv", "a,b\n1,2\n") }
    }

    @Test fun gpsAtCollegeDoesNotProveThePresentation() {
        val s = reconstruct(listOf(gps(full()), talk())).stories.single()
        assertEquals(Status.UNKNOWN, s.status)
        assertEquals("PRESENT", s.readings.first().kind)
    }

    @Test fun messageMakesItLikelyAndRemovalMakesItUnknown() {
        val all = listOf(gps(full()), talk(), sig("m", Modality.CHAT, 11, 15, "Your presentation went well", "Asha"), sig("f", Modality.PHOTO, 10, 35, "Project Presentation slide"))
        assertEquals("OCCURRED", reconstruct(all).stories.single().readings.first().kind)
        assertEquals(Status.UNKNOWN, reconstruct(all, excludedArtifacts = setOf("m", "f")).stories.single().status)
    }

    @Test fun cancellationStaysVisibleAndCompetes() {
        val s = reconstruct(listOf(talk(), sig("c", Modality.CHAT, 9, 0, "Project presentation is cancelled", "Ravi"), sig("m", Modality.CHAT, 11, 15, "Your presentation went well", "Asha"))).stories.single()
        assertEquals(Status.CONFLICTING, s.status)
        assertTrue(s.readings.map { it.kind }.containsAll(listOf("OCCURRED", "CANCELLED")))
        s.readings.forEach { assertTrue(it.supports.isNotEmpty()) }
    }

    @Test fun questionsAreNotStatements() {
        val r = reconstruct(listOf(talk(), sig("c", Modality.CHAT, 9, 0, "Is the project presentation cancelled?", "Ravi")))
        assertTrue(r.claims.none { it.predicate == Predicate.CANCELLED })
    }

    private val clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-03T06:30:00Z"), Z)
    private fun ask(q: String, vararg s: Signal) = askDays(q, reconstruct(listOf(gps(full()), *s)), clock, Z)

    @Test fun locationQuestions() {
        assertEquals(listOf("Home", "College", "Home"), ask("Where did I go last Thursday?")!!.lines.map { it.text.substringAfter("  ").substringBefore(",") })
        assertTrue("College: 3 h" in ask("How much time did I spend at college last Thursday?")!!.lines.single().text)
        assertTrue("College" in ask("What is the longest time I spent at a place last Thursday?")!!.lines.single().text)
        assertTrue(ask("When did I leave home last Thursday?")!!.lines.first().text.startsWith("Left Home"))
        assertTrue("No recorded evidence" in ask("How long was I at the gym last Thursday?")!!.lines.single().text)
        assertTrue("No recorded evidence" in ask("Where did I go yesterday?")!!.lines.single().text)
        assertTrue(ask("Why does LifeCache think the presentation happened?", talk())!!.lines.size >= 2)
        assertNull(ask("Show all contradictions"))
    }

    @Test fun removingTheCancellationRaisesSupport() {
        val all = listOf(talk(), sig("c", Modality.CHAT, 9, 0, "Project presentation is cancelled", "Ravi"), sig("m", Modality.CHAT, 11, 15, "Your presentation went well", "Asha"))
        fun s(ex: Set<String>) = reconstruct(all, excludedArtifacts = ex).stories.single().readings.first { it.kind == "OCCURRED" }.score
        assertTrue(s(setOf("c")) > s(emptySet()))
    }

    @Test fun awayFromPlanKeepsRemoteOpen() {
        val s = reconstruct(listOf(gps(stay(home, at(9, 0), at(12, 0))), talk())).stories.single()
        assertTrue(s.readings.any { it.kind == "ELSEWHERE" && "remote" in it.title })
    }

    @Test fun contributionsRankByRealRerun() {
        val all = listOf(gps(full()), sig("v", Modality.VOICE, 10, 0, "We are in College now"))
        val r = reconstruct(all)
        val id = r.events.first { it.id.startsWith("at:college") }.id
        val c = contributions(all, emptyList(), r, id)
        assertEquals(setOf("gps#stay1", "v"), c.map { it.signalId }.toSet())
        c.forEach { x -> assertEquals(reconstruct(all, excludedArtifacts = x.artifactIds).events.firstOrNull { it.id == id }?.score?.score, x.after) }
    }

    @Test fun contributionsForAPlanMeasureWhetherItHappened() {
        val all = listOf(talk(), sig("m", Modality.CHAT, 11, 15, "Your presentation went well", "Asha"), sig("c", Modality.CHAT, 9, 0, "Project presentation is cancelled", "Ravi"))
        val c = contributions(all, emptyList(), reconstruct(all), "ev:p:PLANNED:0").associateBy { it.signalId }
        assertNull(c.getValue("m").after)
        assertTrue(c.getValue("c").after!! > c.getValue("c").before) // removing a contradiction raises support
    }

    @Test fun realityDiffReportsTheReason() {
        val all = listOf(talk(), sig("m", Modality.CHAT, 9, 0, "Project presentation starts at 10:30", "Ravi"))
        val d = realityDiff(all, emptyList(), setOf("m"))
        assertTrue(d.newConflicts.any { "10:30" in it.reason })
        assertTrue(d.storyChanges.isNotEmpty())
        assertTrue(realityDiff(all, emptyList(), emptySet()).let { it.changes.isEmpty() && it.newConflicts.isEmpty() && it.storyChanges.isEmpty() })
    }

    @Test fun suggestionsPointAtRealProblemsAndStopAfterTestimony() {
        val all = listOf(gps(full()), talk())
        val r = reconstruct(all)
        val s = recovery(r).first { it.kind == "STORY" }
        val told = reconstruct(all, listOf(UserAssertion(s.target, Choice.CORRECTION, "It happened")))
        assertEquals("It happened", told.stories.single().testimony)
        assertTrue(recovery(told).none { it.kind == "STORY" })
        assertEquals(r.stories.single().readings, told.stories.single().readings) // testimony is not evidence
    }

    @Test fun xrayEdgesMatchTheEvent() {
        val r = reconstruct(listOf(gps(full()), sig("v", Modality.VOICE, 10, 0, "We are in College now")))
        val e = r.events.first { it.id.startsWith("at:college") }
        assertEquals(e.supports.toSet(), xray(r, e.id).filter { it.type == "SUPPORTS" }.map { it.from }.toSet())
    }
}
