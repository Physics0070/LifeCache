package dev.lifecache.engine

import java.time.*
import kotlin.math.abs
import kotlin.test.*

private val Z: ZoneId = ZoneId.of("Asia/Kolkata")
private fun at(h: Int, m: Int) = LocalDateTime.of(2026, 11, 26, h, m).atZone(Z).toInstant().toEpochMilli()
private fun sig(
    id: String, mod: Modality, h: Int, m: Int, text: String, src: String = id, geo: Geo? = null, sender: String? = null,
    place: String? = null, until: Pair<Int, Int>? = null,
) = Signal(
    id, id, mod, text, "raw-$id", Span(at(h, m), until?.let { at(it.first, it.second) } ?: at(h, m)), Z.id, MIN, src,
    sender, geo, place,
)

private val home = Geo(18.5000, 73.8000, 10.0)
private val campus = Geo(18.5200, 73.8500, 10.0)
private fun between(i: Int) = Geo(18.5 + .02 * i / 7, 73.8 + .05 * i / 7, 10.0)
private fun track(): Signal {
    val pts = (0..10).map { TrackPoint(at(8, 30) + it * MIN, home) } +
        (1..6).map { TrackPoint(at(8, 40) + it * 5 * MIN, between(it)) } +
        (0..24).map { TrackPoint(at(9, 15) + it * 5 * MIN, campus) } +
        listOf(TrackPoint(at(11, 25), Geo(18.51, 73.82, 10.0)))
    return Signal(
        "gps", "gps", Modality.GPS, "", "raw", Span(pts.first().time, pts.last().time), Z.id, 0, "gpx", track = pts,
        waypoints = listOf(Waypoint("Home", home), Waypoint("Main Auditorium", campus)), provenance = "walk.gpx",
    )
}
private fun stub() = track().let { it.copy(track = it.track.take(2)) } // too short for a stay, keeps waypoint names
private fun day() = listOf(
    track(),
    sig("cal", Modality.CALENDAR, 10, 0, "Capstone presentation", place = "Room 204", until = 11 to 0),
    sig("app", Modality.APP, 9, 40, "Slides capstone"),
    sig("voice", Modality.VOICE, 10, 3, "We are in the Main Auditorium for the capstone presentation"),
    sig("photo", Modality.PHOTO, 10, 21, "Main Auditorium Capstone", src = "camera"),
    sig("chat", Modality.CHAT, 10, 45, "Sharing the capstone report", sender = "Asha", src = "chat:Asha"),
)
private fun Reconstruction.ev(prefix: String) = events.first { it.id.startsWith(prefix) }
private const val HALL = "at:main-auditorium"
private val clock = Clock.fixed(Instant.parse("2026-12-03T06:30:00Z"), Z)

class EngineTest {
    @Test fun haversineKnownDistance() = assertTrue(abs(haversine(Geo(0.0, 0.0), Geo(0.0, 1.0)) - 111_195) < 100)

    @Test fun tfidfRanksRelatedTextHigher() {
        val t = TfIdf(listOf("capstone presentation slides", "capstone presentation hall", "buy milk"))
        assertTrue(t.cosine("capstone presentation slides", "capstone presentation hall") > t.cosine("capstone presentation slides", "buy milk"))
    }

    @Test fun dstAmbiguityBecomesInterval() {
        val s = localToSpan(LocalDateTime.of(2026, 11, 1, 1, 30), ZoneId.of("America/New_York"))
        assertEquals(HOUR, s.end - s.start)
    }

    @Test fun clockSkewCorrectedAndOriginalKept() {
        val late = listOf(
            sig("p1", Modality.PHOTO, 11, 55, "a", src = "cam", geo = between(3)), // truly 08:55
            sig("p2", Modality.PHOTO, 11, 37, "b", src = "cam", geo = home),       // truly about 08:37
        )
        val out = alignClocks(listOf(track()) + late, EngineConfig()).filter { it.modality == Modality.PHOTO }
        assertTrue(out.all { abs(it.adjustmentMs + 180 * MIN) <= 3 * MIN }, out.map { it.adjustmentMs / MIN }.toString())
        assertEquals("raw-p1", out.first { it.id == "p1" }.rawTime)
        assertNotNull(out.first().adjustmentReason)
    }

    @Test fun forwardedCopyOfAMisclockedPhotoIsStillACopy() {
        val late = listOf(
            sig("p1", Modality.PHOTO, 11, 55, "poster", src = "cam", geo = between(3)),
            sig("p2", Modality.PHOTO, 11, 37, "gate", src = "cam", geo = home),
        )
        val base = reconstruct(listOf(track()) + late)
        listOf("aa-copy", "zz-copy").forEach { id -> // whichever id sorts first, the repaired original must stay the representative
            val r = reconstruct(listOf(track()) + late + late[0].copy(id = id, artifactId = id, sourceId = "forwarded", geo = null))
            assertEquals("p1", r.duplicates[id])
            assertEquals(base.events.map { it.id to it.score?.score }, r.events.map { it.id to it.score?.score })
        }
    }

    @Test fun badCameraClockDoesNotPenaliseGps() {
        val late = listOf(
            sig("p1", Modality.PHOTO, 11, 55, "a", src = "cam", geo = between(3)),
            sig("p2", Modality.PHOTO, 11, 37, "b", src = "cam", geo = home),
        )
        val r = reconstruct(listOf(track()) + late)
        assertTrue(r.contradictions.any { it.type == ConflictType.TEMPORAL })
        assertEquals(0, r.ev("at:home").score!!.penalty)
    }

    @Test fun noCorrectionFromOnePhoto() {
        val one = sig("p1", Modality.PHOTO, 14, 0, "a", src = "cam", geo = home)
        assertEquals(0, alignClocks(listOf(track(), one), EngineConfig()).last().adjustmentMs)
    }

    @Test fun undatedSignalsAreKeptButNotPlaced() {
        val r = reconstruct(day() + sig("u", Modality.DOCUMENT, 9, 0, "note").copy(span = null))
        assertEquals(listOf("u"), r.undated.map { it.id })
        assertTrue(r.events.none { "u" in it.supports })
    }

    @Test fun calendarAloneNeverProvesAttendance() {
        val r = reconstruct(listOf(day()[1]))
        assertTrue(r.events.filter { it.status == Status.OBSERVED }.all { it.isPlan })
        assertTrue(r.events.none { it.id.startsWith("at:") })
    }

    @Test fun observedAlwaysHasDirectEvidence() {
        val r = reconstruct(day())
        r.events.filter { it.status == Status.OBSERVED }.forEach { e ->
            assertTrue(r.claims.any { it.id in e.claimIds && it.direct }, e.title)
        }
    }

    @Test fun inferredAlwaysNamesRuleAndSupport() {
        val inf = reconstruct(day()).events.filter { it.status == Status.INFERRED }
        assertTrue(inf.isNotEmpty())
        inf.forEach {
            assertNotNull(it.rule)
            assertTrue(it.supports.isNotEmpty(), it.title)
            assertTrue(it.score!!.score <= 60, "${it.title} ${it.score}")
        }
    }

    @Test fun photoSignAloneIsInferredNotObserved() {
        val e = reconstruct(listOf(stub(), day()[4])).ev(HALL)
        assertEquals(Status.INFERRED, e.status)
        assertTrue(e.score!!.score <= 60)
    }

    @Test fun copiesDoNotCorroborate() {
        val base = reconstruct(day()).ev(HALL).score!!.sources
        val r = reconstruct(day() + day()[4].copy(id = "photo2", artifactId = "photo2", sourceId = "whatsapp"))
        assertEquals(base, r.ev(HALL).score!!.sources)
        assertTrue("photo2" in r.ev(HALL).supports)
    }

    @Test fun reimportIsIdempotentAndOrderDoesNotMatter() =
        assertEquals(reconstruct(day()), reconstruct((day() + day()).shuffled()))

    @Test fun planVersusActualIsDetectedAndReversible() {
        val r = reconstruct(day())
        assertTrue(r.contradictions.any { it.type == ConflictType.PLAN_VS_ACTUAL && "Room 204" in it.reason })
        assertEquals(Status.CONFLICTING, r.ev(HALL).status)
        val picks = r.contradictions.map { x ->
            UserAssertion(x.id, if (x.a.predicate == Predicate.AT) Choice.PREFER_A else Choice.PREFER_B)
        }
        val resolved = reconstruct(day(), picks)
        assertEquals(Status.OBSERVED, resolved.ev(HALL).status)
        assertTrue(resolved.ev(HALL).score!!.score > r.ev(HALL).score!!.score)
        assertEquals(r.contradictions.size, resolved.contradictions.size) // never discarded
        assertEquals(r, reconstruct(day())) // undo
    }

    @Test fun spatialConflictNeedsDifferentSourcesAndRealDistance() {
        val far = sig("far", Modality.PHOTO, 10, 30, "x", src = "cam2", geo = home)
        assertTrue(reconstruct(day() + far).contradictions.any { it.type == ConflictType.SPATIAL })
        assertTrue(reconstruct(day() + far.copy(geo = campus)).contradictions.none { it.type == ConflictType.SPATIAL })
    }

    @Test fun semanticConflictOnStartTimeOnly() {
        val m = sig("m", Modality.CHAT, 8, 0, "Capstone presentation starts at 10:30", sender = "Ravi")
        assertTrue(reconstruct(day() + m).contradictions.any { it.type == ConflictType.SEMANTIC })
        assertTrue(reconstruct(day() + m.copy(text = "Capstone presentation starts at 10:00")).contradictions.none { it.type == ConflictType.SEMANTIC })
    }

    @Test fun negationAndOtherPeopleAreNotPresenceClaims() {
        val r = reconstruct(
            listOf(
                stub(), sig("v", Modality.VOICE, 10, 0, "We are not in the Main Auditorium"),
                sig("n", Modality.VOICE, 9, 0, "Reached campus, I am near Main Auditorium"),
                sig("c", Modality.CHAT, 10, 5, "I am in the Main Auditorium", sender = "Asha"),
            ),
        )
        assertTrue(r.claims.none { it.predicate == Predicate.AT })
    }

    @Test fun cancelledPlanWithIndependentRecordingsConflicts() {
        val c = sig("c", Modality.CHAT, 7, 0, "Capstone presentation is cancelled", sender = "Ravi")
        assertTrue(reconstruct(day() + c).contradictions.any { it.reason.startsWith("Marked cancelled") })
    }

    @Test fun unexplainedGapStaysUnknown() {
        val r = reconstruct(listOf(sig("a", Modality.APP, 14, 0, "Notes"), sig("b", Modality.CHAT, 15, 0, "hello", sender = "Asha")))
        assertEquals(Status.UNKNOWN, r.ev("unknown:").status)
    }

    @Test fun transitIsNotInferredAcrossALongGpsOutage() {
        fun gps(resume: Int) = track().let { t ->
            val pts = (0..10).map { TrackPoint(at(9, 0) + it * MIN, home) } + (0..10).map { TrackPoint(at(resume, 0) + it * MIN, campus) }
            t.copy(track = pts, span = Span(pts.first().time, pts.last().time))
        }
        val acts = listOf(sig("a", Modality.APP, 9, 12, "Notes"), sig("b", Modality.APP, 9, 58, "Music"))
        assertTrue(reconstruct(acts + gps(10)).events.any { it.rule == "TRANSIT" })
        assertTrue(reconstruct(acts + gps(12)).events.none { it.rule == "TRANSIT" })
    }

    @Test fun shortPlanDoesNotLabelWholeGap() {
        val r = reconstruct(listOf(
            sig("a", Modality.APP, 14, 0, "Notes"), sig("b", Modality.CHAT, 19, 0, "hello", sender = "Asha"),
            sig("p", Modality.CALENDAR, 17, 0, "Dentist", place = "Clinic", until = 17 to 30),
        ))
        assertEquals(Span(at(17, 0), at(17, 30)), r.ev("gap:").span)
        assertEquals(2, r.events.count { it.status == Status.UNKNOWN })
    }

    @Test fun inferredIntervalsAreBoundedByEvidence() {
        val r = reconstruct(day())
        val arr = r.events.first { it.rule == "ARRIVAL" }
        assertTrue(arr.span.start >= at(8, 45) && arr.span.end <= at(9, 20))
        r.events.filter { it.id.startsWith("gap:") }.forEach { g ->
            g.hypotheses.forEach { assertTrue(it.span.start >= g.span.start && it.span.end <= g.span.end) }
        }
    }

    @Test fun whatIfChangesConclusionsAndRestores() {
        val diff = whatIf(day(), emptyList(), setOf("photo")).second
        assertTrue(diff.any { it.id.startsWith(HALL) && it.before!!.score!!.score > it.after!!.score!!.score }, diff.toString())
        val all = whatIf(day(), emptyList(), setOf("photo", "voice", "gps")).second
        assertTrue(all.any { it.id.startsWith(HALL) && it.after == null })
        assertTrue(whatIf(day(), emptyList(), emptySet()).second.isEmpty())
    }

    /** Property over every subset of support: support before penalties never rises. The final score may rise only if a conflict vanished too. */
    @Test fun removingSupportNeverRaisesTheScore() {
        val sources = listOf("gps", "voice", "photo", "photo3")
        val all = day() + day()[4].copy(id = "photo3", artifactId = "photo3", sourceId = "cam3", text = "Main Auditorium stage")
        fun hall(removed: Set<String>) = reconstruct(all, excludedArtifacts = removed).events.filter { it.id.startsWith(HALL) }.maxByOrNull { it.score!!.score }?.score
        for (mask in 0 until 16) {
            val removed = sources.filterIndexed { i, _ -> mask shr i and 1 == 1 }.toSet()
            (sources - removed).filter { it != "gps" }.forEach { x -> // gps also names the places, so it is not only support
val b = hall(removed) ?: return@forEach
                val a = hall(removed + x) ?: return@forEach
                assertTrue(a.score + a.penalty <= b.score + b.penalty, "removing $x after $removed: $b to $a")
                if (a.penalty == b.penalty) assertTrue(a.score <= b.score, "removing $x after $removed")
            }
        }
    }

    @Test fun whatIfTakesCopiesToo() {
        val all = day() + day()[4].copy(id = "photo2", artifactId = "photo2", sourceId = "whatsapp")
        assertEquals(setOf("photo", "photo2"), withCopies("photo2", reconstruct(all)))
        assertEquals(setOf("voice"), withCopies("voice", reconstruct(all)))
    }

    @Test fun removalEqualsNeverImported() =
        assertEquals(reconstruct(day().filter { it.artifactId != "photo" }), reconstruct(day(), excludedArtifacts = setOf("photo")))

    @Test fun clusteringSeparatesUnrelatedActivity() {
        val r = reconstruct(day() + sig("eve", Modality.CHAT, 21, 0, "Dinner with family", sender = "Maa"))
        assertEquals(1, r.episodes.first { "eve" in it.signalIds }.signalIds.size)
        assertTrue(r.episodes.any { it.signalIds.containsAll(listOf("voice", "photo")) }, r.episodes.toString())
    }

    @Test fun planWithoutMatchingEvidenceDoesNotAbsorbActivity() {
        val r = reconstruct(listOf(
            sig("p", Modality.CALENDAR, 12, 0, "Music Club", until = 13 to 0),
            sig("a", Modality.APP, 12, 20, "Pharmacy Delivery"), sig("m", Modality.CHAT, 12, 30, "Rest well", sender = "Maa"),
        ))
        assertEquals(3, r.episodes.size)
    }

    @Test fun distantPlacesNeverMerge() {
        val r = reconstruct(listOf(
            sig("x", Modality.PHOTO, 10, 0, "Poster", geo = home), sig("y", Modality.PHOTO, 10, 5, "Poster", src = "c2", geo = campus),
        ))
        assertEquals(2, r.episodes.size)
    }

    @Test fun everyMergeHasAReason() {
        val m = reconstruct(day()).merges
        assertTrue(m.isNotEmpty() && m.all { it.reason.isNotBlank() })
    }

    @Test fun queryResolvesLastThursdayAndCitesEverySentence() {
        val q = parseQuery("What happened during my college presentation last Thursday?", clock)
        assertEquals(LocalDate.of(2026, 11, 26), q.date)
        assertEquals(setOf("presentation"), q.topic)
        val r = reconstruct(day())
        val events = r.events.associateBy { it.id }
        val a = answer(q, r, Z)
        assertTrue(a.sentences.isNotEmpty())
        a.sentences.forEach { s ->
            assertEquals(events.getValue(s.eventId).supports, s.evidence)
            if (events.getValue(s.eventId).status != Status.UNKNOWN) assertTrue(s.evidence.isNotEmpty())
        }
    }

    @Test fun queryTimesAndIntents() {
        val q = parseQuery("What happened between 9 AM and noon on 2026-11-26?", clock)
        assertEquals(LocalTime.of(9, 0) to LocalTime.NOON, q.from to q.to)
        assertEquals(Intent.WHERE, parseQuery("Where was I at 10:15 AM?", clock).intent)
        assertEquals(Intent.CONFLICTS, parseQuery("Show all contradictions", clock).intent)
        assertEquals(Intent.GAPS, parseQuery("Which part of my day is missing?", clock).intent)
    }

    @Test fun unknownTopicInventsNothing() {
        val a = answer(parseQuery("What happened at the wedding last Thursday?", clock), reconstruct(day()), Z)
        assertTrue(a.events.isEmpty() && a.message != null)
    }
}
