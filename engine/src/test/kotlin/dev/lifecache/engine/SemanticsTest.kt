package dev.lifecache.engine

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.*

class SemanticsTest {
    private val z = ZoneId.of("Asia/Kolkata")
    private fun at(d: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 11, d, h, m).atZone(z).toInstant().toEpochMilli()
    private fun plan(id: String, d: Int, h: Int, t: String, place: String? = null) =
        Signal(id, id, Modality.CALENDAR, t, "raw", Span(at(d, h), at(d, h + 1)), z.id, MIN, "calendar", place = place)
    private fun say(id: String, d: Int, h: Int, t: String, who: String = "Ravi", m: Int = 0) =
        Signal(id, id, Modality.CHAT, t, "raw", Span(at(d, h, m), at(d, h, m)), z.id, MIN, "chat:$who", sender = who)
    private fun shot(id: String, d: Int, h: Int, t: String, m: Modality = Modality.PHOTO) =
        Signal(id, id, m, t, "raw", Span(at(d, h, 20), at(d, h, 20)), z.id, MIN, id)
    private fun kinds(id: String, vararg s: Signal) = reconstruct(s.toList()).stories.first { it.eventId.startsWith("ev:$id:") }.readings.map { it.kind }

    /** 44 development sentences: effect, and "~" when it must be marked uncertain. */
    private val table = """
        I will attend the lecture = NONE
        Did you attend the lecture? = NONE
        I attended the lecture = OCCURRED
        I might have attended the lecture = ~OCCURRED
        The lecture was postponed = RESCHEDULED
        The lecture wasn't cancelled = NOT_CANCELLED
        The lecture was cancelled = CANCELLED
        The lecture might be cancelled = ~CANCELLED
        The lecture is not cancelled = NOT_CANCELLED
        The lecture was never cancelled = NOT_CANCELLED
        It is not true that the lecture is not cancelled = NOT_CANCELLED
        The lecture didn't happen = NOT_OCCURRED
        We had the lecture today = OCCURRED
        The lecture went well = OCCURRED
        The lecture did not go badly, it was great = OCCURRED
        Was the lecture cancelled? = NONE
        is the lecture cancelled = NONE
        Let's cancel the lecture = NONE
        Should we cancel the lecture = NONE
        If the lecture is cancelled call me = NONE
        The lecture would have been cancelled = NONE
        The lecture starts at 11 = SCHEDULED
        The lecture has started = OCCURRED
        The lecture has not started = NONE
        The lecture is going on = OCCURRED
        The lecture will start at 11 = SCHEDULED
        Lecture moved to 4 pm = RESCHEDULED
        Lecture moved to Room 12 = NONE
        Lecture rescheduled to 12:00 = RESCHEDULED
        Maybe the lecture is rescheduled to 12:00 = ~RESCHEDULED
        The lecture may be on 5 = ~SCHEDULED
        I skipped the lecture = NOT_OCCURRED
        I couldn't attend the lecture = NOT_OCCURRED
        Hope the lecture goes well = NONE
        Preparing for the lecture = NONE
        Lecture notes attached = NONE
        I cancelled my order during the lecture = NONE
        Lecture called off = CANCELLED
        Lecture is still on = NOT_CANCELLED
        I heard the lecture is cancelled = ~CANCELLED
        I doubt the lecture is cancelled = NONE
        The lecture finished = OCCURRED
        The lecture is not over = NONE
        Great job at the lecture = OCCURRED
    """.trimIndent().lines()

    @Test fun developmentSentences() {
        val wrong = table.mapNotNull { row ->
            val (text, want) = row.split(" = ")
            val s = interpret(text, setOf("lecture"))
            val got = (if (s.hedged && s.effect != Effect.NONE) "~" else "") + s.effect
            if (got == want) null else "$text: wanted $want, got $got"
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
        assertTrue(table.size >= 40)
    }

    @Test fun questionsWithoutTheOrAQuestionMark() {
        listOf("Is physics class cancelled", "was physics class good", "has physics class started", "is today physics class cancelled").forEach {
            assertEquals(Effect.NONE, interpret(it, setOf("physics", "class")).effect, it)
        }
        assertEquals(Effect.OCCURRED, interpret("Was great, physics class finished", setOf("physics", "class")).effect)
    }

    @Test fun aCopyOfACopyIsStillACopy() {
        val l = listOf(say("a", 26, 9, "Project demo went well", m = 0), say("b", 26, 9, "Project demo went well", "Asha", m = 2), say("c", 26, 9, "Project demo went well", "Neha", m = 3))
        assertEquals(setOf("b", "c"), duplicates(l).keys)
    }

    @Test fun types() {
        fun t(s: String) = interpret(s).type
        assertEquals(StatementType.QUESTION, t("Did you attend?"))
        assertEquals(StatementType.INTENTION, t("I will attend"))
        assertEquals(StatementType.TESTIMONY, t("I attended the lecture"))
        assertEquals(StatementType.SPECULATION, t("It might be cancelled"))
        assertEquals(StatementType.SUGGESTION, t("Let's postpone it"))
        assertEquals(StatementType.HYPOTHETICAL, t("If it is cancelled"))
        assertEquals(StatementType.CANCELLATION, t("It got cancelled"))
        assertEquals(StatementType.RESCHEDULING, t("It was postponed"))
        assertEquals(StatementType.NEGATION, t("It was not cancelled"))
        assertEquals(StatementType.UNKNOWN, t("Blue umbrella"))
    }

    @Test fun datesAndTimes() {
        val thu = LocalDate.of(2026, 11, 26)
        assertEquals(thu.plusDays(1), dateIn("tomorrow's lecture", thu, false))
        assertEquals(thu.minusDays(1), dateIn("yesterday", thu, true))
        assertEquals(LocalDate.of(2026, 11, 30), dateIn("on Monday", thu, false))
        assertEquals(LocalDate.of(2026, 11, 23), dateIn("on Monday", thu, true))
        assertEquals(LocalDate.of(2026, 11, 28), dateIn("on 28 Nov", thu, false))
        assertNull(dateIn("lecture", thu, false))
        assertEquals(LocalTime.of(15, 30), timeIn("moved to 3:30 pm", null))
        assertNull(timeIn("moved to Room 12", null))
        assertNull(timeIn("at 99", null))
    }

    @Test fun weeklyMeetingsStaySeparate() {
        val a = plan("a", 19, 10, "Team Meeting")
        val b = plan("b", 26, 10, "Team Meeting")
        val m = say("m", 26, 12, "Team meeting went well")
        assertEquals(emptyList(), kinds("a", a, b, m))
        assertEquals(listOf("OCCURRED"), kinds("b", a, b, m))
    }

    @Test fun oldNewsDoesNotTouchTheNextClass() {
        val a = plan("a", 26, 10, "Physics Class")
        val b = plan("b", 27, 10, "Physics Class")
        val m = say("m", 27, 8, "Yesterday's physics class was cancelled")
        assertTrue("CANCELLED" in kinds("a", a, b, m))
        assertTrue("CANCELLED" !in kinds("b", a, b, m))
    }

    @Test fun statedWeekdayPicksTheInstance() {
        val a = plan("a", 26, 10, "Physics Class")
        val b = plan("b", 27, 10, "Physics Class")
        assertTrue("CANCELLED" in kinds("b", a, b, say("m", 25, 9, "Friday's physics class is cancelled")))
        assertTrue("CANCELLED" !in kinds("a", a, b, say("m", 25, 9, "Friday's physics class is cancelled")))
    }

    @Test fun similarNamesUseTheirOwnWords() {
        val a = plan("a", 26, 10, "Budget Meeting")
        val b = plan("b", 26, 11, "Design Meeting")
        val m = say("m", 26, 13, "Design meeting was great")
        assertEquals(emptyList(), kinds("a", a, b, m))
        assertEquals(listOf("OCCURRED"), kinds("b", a, b, m))
    }

    @Test fun sharedWordAloneIsAmbiguous() {
        val a = plan("a", 26, 10, "Budget Meeting")
        val b = plan("b", 26, 11, "Design Meeting")
        val r = reconstruct(listOf(a, b, say("m", 26, 9, "The meeting is cancelled")))
        assertTrue(r.stories.all { s -> s.readings.none { it.kind == "CANCELLED" } })
        assertTrue(r.stories.all { it.unplaced == listOf("m") }) // kept, not hidden
    }

    @Test fun unrelatedDayIsNotMatched() = assertEquals(emptyList(), kinds("a", plan("a", 10, 10, "Physics Class"), say("m", 26, 9, "Physics class was great")))

    @Test fun praiseBeforeTheEventProvesNothing() = assertTrue("OCCURRED" !in kinds("a", plan("a", 26, 10, "Project Demo"), say("m", 26, 8, "The project demo was great")))

    @Test fun pronounRefersBack() {
        val a = plan("a", 26, 10, "Project Demo")
        assertTrue("CANCELLED" in kinds("a", a, say("m", 26, 8, "About the project demo. It is cancelled.")))
        assertEquals(emptyList(), kinds("a", a, say("m", 26, 8, "It is cancelled.")))
    }

    @Test fun mixedClausesAreReadSeparately() =
        assertTrue("CANCELLED" in kinds("a", plan("a", 26, 10, "Project Demo"), say("m", 26, 8, "Project demo is cancelled, so let us meet for lunch")))

    @Test fun mentionsAreNotSupport() {
        val a = plan("a", 26, 10, "Project Demo")
        listOf("Project demo slides attached", "Who is coming to the project demo", "Ready for the project demo", "Project demo room has a projector").forEach {
            assertTrue("OCCURRED" !in kinds("a", a, say("m", 26, 10, it, m = 30)), it)
        }
    }

    @Test fun screenshotOfSlidesIsNotOccurrence() = assertTrue("OCCURRED" !in kinds("a", plan("a", 26, 10, "Project Demo"), shot("s", 26, 10, "Project Demo slide 4", Modality.SCREENSHOT)))

    @Test fun photoOfACancellationNoticeIsACancellation() {
        val k = kinds("a", plan("a", 26, 10, "Project Demo"), shot("f", 26, 10, "Project Demo cancelled"))
        assertEquals(listOf("CANCELLED"), k)
    }

    @Test fun delayedMessageStillFindsItsDay() = assertEquals(listOf("OCCURRED"), kinds("a", plan("a", 26, 10, "Project Demo"), say("m", 27, 9, "Yesterday's project demo went well")))

    @Test fun laterDenialConflicts() {
        val s = reconstruct(listOf(plan("a", 26, 10, "Project Demo"), say("m", 26, 12, "Project demo went well"), say("n", 26, 13, "The project demo did not happen", "Asha"))).stories.single()
        assertEquals(Status.CONFLICTING, s.status)
        assertEquals("Disputed", s.lifecycle)
    }

    @Test fun claimsHaveSeparateSupport() {
        val f = reconstruct(listOf(plan("a", 26, 10, "Project Demo"), say("m", 26, 12, "Project demo went well"))).stories.single().facets.associateBy { it.type }
        assertEquals(Status.INFERRED, f.getValue("OCCURRENCE").status)
        assertEquals(Status.UNKNOWN, f.getValue("START").status)
        assertNull(f.getValue("DURATION").score)
        assertEquals(Status.UNKNOWN, f.getValue("LOCATION").status)
        assertEquals(Status.OBSERVED, f.getValue("SCHEDULE").status)
        assertTrue(f.values.all { it.why.isNotBlank() && it.limits.isNotBlank() && it.missing.isNotBlank() })
    }

    @Test fun rescheduledTimeIsNeverTheActualStart() {
        val f = reconstruct(listOf(plan("a", 26, 10, "Project Demo"), say("m", 26, 9, "Project demo rescheduled to 12:00"), say("n", 26, 13, "Project demo went well", "Asha"))).stories.single()
        assertEquals(Status.UNKNOWN, f.facets.first { it.type == "START" }.status)
        assertEquals(listOf("OCCURRED", "RESCHEDULED"), f.readings.map { it.kind }.sorted())
    }

    @Test fun everyReadingCitesEvidence() {
        val r = reconstruct(listOf(plan("a", 26, 10, "Project Demo"), say("m", 26, 12, "Project demo may have happened"), say("n", 26, 8, "Project demo might be cancelled", "Asha")))
        val s = r.stories.single()
        assertEquals(setOf("MAYBE_OCCURRED", "MAYBE_CANCELLED"), s.readings.map { it.kind }.toSet())
        assertTrue(s.readings.all { x -> x.supports.isNotEmpty() && x.supports.all { id -> r.signals.any { it.id == id } } })
        assertEquals(Status.UNKNOWN, s.status)
    }
}
