package dev.lifecache.engine

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

/** The five failures reported by the independent review of 3 Dec, plus close variants so wording is not special-cased. */
class VerifiedFailuresTest {
    private val z = ZoneId.of("Asia/Kolkata")
    private fun at(d: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 11, d, h, m).atZone(z).toInstant().toEpochMilli()
    private fun plan(id: String, d: Int, t: String = "Project Presentation") =
        Signal(id, id, Modality.CALENDAR, t, "raw", Span(at(d, 10), at(d, 11)), z.id, MIN, "calendar")
    private fun msg(d: Int, h: Int, t: String, who: String = "Ravi") =
        Signal("m", "m", Modality.CHAT, t, "raw", Span(at(d, h), at(d, h)), z.id, MIN, "chat:$who", sender = who)
    private fun story(id: String, vararg s: Signal) = reconstruct(s.toList()).stories.first { it.eventId.startsWith("ev:$id:") }
    private fun kinds(s: Story) = s.readings.map { it.kind }

    @Test fun f1_questionIsNotOccurrence() {
        listOf("Did the project presentation happen?", "did the project presentation happen", "Was the presentation good", "Anyone know if the presentation happened").forEach {
            val s = story("p", plan("p", 26), msg(26, 11, it))
            assertTrue("OCCURRED" !in kinds(s), "$it ${kinds(s)}")
            assertEquals(Status.UNKNOWN, s.status, it)
        }
    }

    @Test fun f2_futurePossibilityIsNotOccurrence() {
        listOf("The project presentation might happen tomorrow.", "The presentation will happen tomorrow", "Presentation may go on later").forEach {
            assertTrue("OCCURRED" !in kinds(story("p", plan("p", 26), msg(26, 11, it))), it)
        }
    }

    @Test fun f3_cancellationAppliesToOneInstance() {
        val a = plan("a", 26)
        val b = plan("b", 27)
        val m = msg(27, 8, "Today's project presentation is cancelled")
        assertTrue("CANCELLED" !in kinds(story("a", a, b, m)))
        assertTrue("CANCELLED" in kinds(story("b", a, b, m)))
        val n = msg(26, 18, "Tomorrow's project presentation is cancelled")
        assertTrue("CANCELLED" !in kinds(story("a", a, b, n)))
        assertTrue("CANCELLED" in kinds(story("b", a, b, n)))
    }

    @Test fun f3_ambiguousTargetIsNotSpread() {
        val a = plan("a", 26)
        val b = plan("b", 26).let { it.copy(span = Span(at(26, 15), at(26, 16))) }
        val m = msg(25, 12, "The project presentation is cancelled")
        assertTrue("CANCELLED" !in kinds(story("a", a, b, m)))
        assertTrue("CANCELLED" !in kinds(story("b", a, b, m)))
    }

    @Test fun f4_speculativeCancellationIsNotConfirmed() {
        listOf("The project presentation might be cancelled.", "Maybe the presentation is cancelled", "I think the presentation got called off").forEach {
            val s = story("p", plan("p", 26), msg(26, 9, it))
            assertTrue("CANCELLED" !in kinds(s), "$it ${kinds(s)}")
            assertFalse(s.headline.endsWith("was cancelled"), s.headline)
        }
    }

    @Test fun f5_rescheduledTimeIsNotActualStart() {
        val s = story("p", plan("p", 26), msg(26, 9, "Project presentation rescheduled to 12:00."))
        assertTrue(s.readings.none { "started" in it.title }, s.readings.toString())
        assertFalse("started" in s.headline, s.headline)
        assertEquals(Status.UNKNOWN, s.status)
        assertTrue("12:00" in s.headline, s.headline)
    }
}
