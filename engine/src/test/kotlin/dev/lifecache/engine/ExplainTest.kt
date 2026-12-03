package dev.lifecache.engine

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

class ExplainTest {
    private val z = ZoneId.of("Asia/Kolkata")
    private val d = LocalDate.of(2026, 11, 26)
    private val clock = Clock.fixed(Instant.parse("2026-12-03T06:30:00Z"), z)
    private fun at(h: Int, m: Int = 0) = LocalDateTime.of(2026, 11, 26, h, m).atZone(z).toInstant().toEpochMilli()
    private val home = Geo(18.5, 73.8, 10.0)
    private val college = Geo(18.52, 73.85, 10.0)
    private fun stay(g: Geo, a: Long, b: Long) = (0..(b - a) / (2 * MIN)).map { TrackPoint(a + it * 2 * MIN, g) }
    private val track = (stay(home, at(8), at(9)) + stay(college, at(9, 40), at(13))).let { p ->
        Signal("gps", "gps", Modality.GPS, "", "raw", Span(p.first().time, p.last().time), z.id, 0, "gpx", track = p, waypoints = listOf(Waypoint("Home", home), Waypoint("College", college)))
    }
    private fun s(id: String, m: Modality, h: Int, t: String, who: String? = null, mi: Int = 0) = Signal(id, id, m, t, "raw", Span(at(h, mi), at(h, mi)), z.id, MIN, if (who != null) "chat:$who" else id, sender = who)
    private val plan = Signal("p", "p", Modality.CALENDAR, "Project Presentation", "raw", Span(at(10), at(11)), z.id, MIN, "calendar", place = "College")
    private val all = listOf(track, plan, s("m", Modality.CHAT, 11, "Your presentation went well", "Asha", 15), s("f", Modality.PHOTO, 10, "Project Presentation slide", mi = 20))
    private fun ask(q: String, ctx: String? = null, l: List<Signal> = all) = respond(q, reconstruct(l), clock, z, ctx)

    @Test fun experimentSeparatesPresenceFromOccurrence() {
        val x = compare(reconstruct(all), reconstruct(all, excludedArtifacts = setOf("m", "f")))
        val occ = x.claims.first { it.claim == "It took place" }
        assertNull(occ.after)
        assertEquals(Status.UNKNOWN, occ.afterStatus)
        assertTrue("all 2 supporting items were removed" in occ.reason.lowercase(), occ.reason)
        assertTrue(x.claims.none { it.claim.startsWith("You were at") }) // presence is untouched
        assertTrue(x.headlines.single().second.contains("whether Project Presentation happened is unknown"))
    }

    @Test fun removingOppositionStrengthens() {
        val l = all + s("c", Modality.CHAT, 9, "Project presentation is cancelled", "Ravi")
        val c = compare(reconstruct(l), reconstruct(l, excludedArtifacts = setOf("c"))).claims.first { it.claim == "It took place" }
        assertTrue(c.after!! > c.before!!)
        assertTrue("opposing" in c.reason)
    }

    @Test fun twoVisitsToOnePlaceAreNeverConfused() {
        val late = (stay(home, at(8), at(9)) + stay(college, at(15), at(17))).let { p -> track.copy(track = p, span = Span(p.first().time, p.last().time)) }
        val l = listOf(late, s("v", Modality.VOICE, 10, "We are in the College now"))
        val x = compare(reconstruct(l), reconstruct(l, excludedArtifacts = setOf("v"))).claims.filter { it.claim == "At College" }
        assertEquals(1, x.size, x.toString()) // only the morning visit changed
        assertNull(x.single().after)
        assertTrue(diffEvents(reconstruct(l), reconstruct(l, excludedArtifacts = setOf("v"))).filter { it.title == "At College" }.all { it.after == null })
    }

    @Test fun nothingRemovedNothingChanges() = compare(reconstruct(all), reconstruct(all)).let { assertTrue(it.claims.isEmpty() && it.headlines.isEmpty()) }

    @Test fun historyCanCompareAnyTwoImports() {
        val (diff, x) = historyDiff(all, emptyList(), setOf("m", "f"), setOf("f"))
        assertTrue(diff.storyChanges.isNotEmpty() && x.claims.any { it.before == null && it.after != null })
    }

    @Test fun gapsSayWhatIsKnownAndMissing() {
        val r = reconstruct(listOf(track, plan))
        val g = missing(r, dayReport(r, d, z), z)
        assertTrue(g.any { it.kind == "STORY" } && g.any { it.kind == "GAP" } && g.any { it.kind == "ARRIVAL" })
        assertTrue(g.all { it.known.isNotBlank() && it.missing.isNotBlank() && it.why.isNotBlank() && it.help.isNotBlank() }, g.toString())
    }

    @Test fun insightsAreRankedAndComputed() {
        val r = reconstruct(all + s("c", Modality.CHAT, 9, "Project presentation is cancelled", "Ravi"))
        val i = insights(r, dayReport(r, d, z), zone = z)
        assertEquals("Sources disagree about Project Presentation", i.first().text)
        assertTrue(i.any { "College" in it.text })
        val none = reconstruct(listOf(plan))
        assertTrue(insights(none, dayReport(none, d, z), zone = z).none { "stay" in it.text })
    }

    @Test fun replayNeverInventsAPositionInAGap() {
        val r = reconstruct(all)
        val rep = dayReport(r, d, z)
        assertEquals(Seen.MISSING, replayAt(r, rep, at(9, 20)).seen)
        assertNull(replayAt(r, rep, at(9, 20)).geo)
        assertEquals(Seen.SAMPLED, replayAt(r, rep, at(8, 30)).seen)
        assertEquals(Seen.ESTIMATED, replayAt(r, rep, at(8, 31)).seen)
        assertEquals("College", replayAt(r, rep, at(10)).visit?.name)
    }

    @Test fun answersGiveDirectUncertainAndActions() {
        val a = ask("What happened during my presentation last Thursday?")
        assertTrue(a.direct.startsWith("Project Presentation probably took place"))
        assertTrue("when it actually started" in a.uncertain!!)
        assertTrue("XRAY" in a.actions)
        val ids = reconstruct(all).events.map { it.id }.toSet()
        assertTrue(a.lines.mapNotNull { it.eventId }.all { it in ids })
    }

    @Test fun namedPlaceAnswersWhereEvenWithoutCoordinates() {
        val p = plan.copy(place = "Room 204")
        val v = s("v", Modality.VOICE, 10, "We are in the College now", mi = 5)
        val f = reconstruct(listOf(track.copy(track = track.track.take(2)), p, v)).stories.single().facets.first { it.type == "LOCATION" }
        assertEquals("You were at College", f.text)
    }

    @Test fun quotesCarryTheirOwnEvent() {
        val r = reconstruct(all)
        respond("What happened during my presentation last Thursday?", r, clock, z).lines.filter { "“" in it.text }.forEach { l -> assertTrue(l.eventId!!.startsWith("ev:"), l.toString()) }
    }

    private fun disputed() = all + s("c", Modality.CHAT, 9, "Project presentation is cancelled", "Ravi") + s("n", Modality.CHAT, 12, "The project presentation was great", "Dev") + s("k", Modality.VOICE, 10, "The project presentation is going on", mi = 30)

    @Test fun repeatedDisagreementsBecomeOneGroup() {
        val r = reconstruct(disputed())
        val took = groupConflicts(r.contradictions).filter { "another says it took place" in it.reason }
        assertEquals(1, took.size)
        assertEquals(3, took.single().pairs.size)
        assertEquals(1, minOf(took.single().left.size, took.single().right.size))
        assertEquals(r.contradictions.map { it.id }.toSet(), groupConflicts(r.contradictions).flatMap { g -> g.pairs.map { it.id } }.toSet()) // none lost
    }

    @Test fun groupChoiceFavoursOneSideInEveryPair() {
        val r = reconstruct(disputed())
        groupConflicts(r.contradictions).forEach { g ->
            listOf(true to "LEFT", false to "RIGHT").forEach { (left, name) ->
                val r2 = reconstruct(disputed(), g.pairs.map { UserAssertion(it.id, g.choice(it, left)) })
                assertEquals(name, groupConflicts(r2.contradictions).first { it.id == g.id }.decision)
            }
        }
    }

    @Test fun laterEvidenceReopensAGroup() {
        val g = groupConflicts(reconstruct(disputed()).contradictions).first { it.pairs.size == 3 }
        val told = g.pairs.map { UserAssertion(it.id, g.choice(it, true)) }
        val more = disputed() + s("z", Modality.CHAT, 13, "The project presentation went well", "Neha")
        val again = groupConflicts(reconstruct(more, told).contradictions).first { it.id == g.id }
        assertTrue(again.touched)
        assertNull(again.decision)
    }

    @Test fun differentDaysAreNeverGrouped() {
        fun on(id: String, d: Int) = plan.copy(id = id, artifactId = id, span = Span(plan.span!!.start + d * 24 * HOUR, plan.span!!.end + d * 24 * HOUR))
        val l = listOf(on("p", 0), on("q", 1), s("c", Modality.CHAT, 8, "Today's project presentation is cancelled", "Ravi"), s("n", Modality.CHAT, 12, "Today's project presentation was great", "Dev")).toMutableList()
        l += l[2].copy(id = "c2", artifactId = "c2", span = l[2].span!!.shift(24 * HOUR)); l += l[3].copy(id = "n2", artifactId = "n2", span = l[3].span!!.shift(24 * HOUR))
        assertEquals(2, groupConflicts(reconstruct(l).contradictions).size)
    }

    @Test fun followUpUsesContext() {
        assertEquals("ev:p:PLANNED:0", ask("Why?", "ev:p:PLANNED:0").topicEventId)
        assertTrue(ask("What contradicts it?", "ev:p:PLANNED:0").direct.startsWith("No evidence contradicts"))
    }

    @Test fun otherQuestions() {
        assertTrue(ask("Which memories have the weakest evidence?").direct.startsWith("The weakest claim"))
        assertEquals(listOf("DIFF"), ask("What changed after importing this message?").actions)
        assertTrue("WHATIF" in ask("What would change if this photo was unavailable?").actions)
        assertTrue(ask("Where did I go last Thursday?").lines.isNotEmpty())
        assertTrue(ask("What happened at the wedding last Thursday?").direct.startsWith("No evidence"))
    }

    @Test fun recurringCalendarEntriesBecomeSeparateInstances() {
        val ics = "BEGIN:VEVENT\nSUMMARY:Physics Class\nDTSTART:20261123T043000Z\nDTEND:20261123T053000Z\nRRULE:FREQ=WEEKLY;COUNT=3\nEND:VEVENT\n"
        val l = parseText("a.ics", ics.toByteArray(), "a", z, null).second
        assertEquals(3, l.map { it.id }.distinct().size)
        assertEquals(7 * 24 * HOUR, l[1].span!!.start - l[0].span!!.start)
        val daily = ics.replace("WEEKLY;COUNT=3", "DAILY;UNTIL=20261125T235959Z")
        assertEquals(3, parseText("a.ics", daily.toByteArray(), "a", z, null).second.size)
        assertEquals(1, parseText("a.ics", ics.replace("WEEKLY;COUNT=3", "YEARLY").toByteArray(), "a", z, null).second.size)
    }
}
