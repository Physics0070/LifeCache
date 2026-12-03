package dev.lifecache.engine

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Random
import kotlin.test.*

/**
 * 300 seeded random days. No expected answers are written down: each test states a rule that must hold for any evidence,
 * usually by changing the input in a known way and comparing two runs.
 */
class RandomWorldTest {
    private val z = ZoneId.of("Asia/Kolkata")
    private val d = LocalDate.of(2026, 11, 26)
    /** SEED_BASE runs the same rules on days never seen before. */
    private val seeds = (System.getenv("SEED_BASE")?.toLongOrNull() ?: 1L).let { it until it + 300 }
    private fun at(h: Int, m: Int) = LocalDateTime.of(2026, 11, 26, h, m).atZone(z).toInstant().toEpochMilli()
    private val spots = listOf("Home" to Geo(18.500, 73.800, 10.0), "College" to Geo(18.520, 73.850, 10.0), "Cafe" to Geo(18.524, 73.856, 10.0), "Library" to Geo(18.512, 73.862, 10.0))
    private val topics = listOf("Physics Class", "Design Meeting", "Project Demo", "Robotics Club")
    private val says = listOf("%s was great", "%s is cancelled", "%s might be cancelled", "Did %s happen?", "%s rescheduled to 4 pm", "%s is going on", "We will attend %s", "%s was not cancelled",
        "I missed %s", "Is %s cancelled", "%s notes attached", "Buy milk", "Maybe %s happened", "%s just ended", "If %s is cancelled call me")

    private fun s(id: String, m: Modality, t: Long, text: String, src: String, who: String? = null, geo: Geo? = null, until: Long = t, place: String? = null) =
        Signal(id, id, m, text, "raw", Span(t, until), z.id, MIN, src, sender = who, geo = geo, place = place)

    private fun world(seed: Long, sentences: List<String> = says): List<Signal> {
        val r = Random(seed)
        val out = mutableListOf<Signal>()
        var t = at(8, 0)
        val pts = mutableListOf<TrackPoint>()
        repeat(2 + r.nextInt(3)) {
            val g = spots[r.nextInt(spots.size)].second
            repeat(5 + r.nextInt(30)) { if (r.nextDouble() > .15) pts += TrackPoint(t, Geo(g.lat + r.nextGaussian() * 2e-4, g.lon + r.nextGaussian() * 2e-4, 5 + r.nextInt(60).toDouble())); t += 2 * MIN }
            if (r.nextInt(4) == 0) t += (20 + r.nextInt(60)) * MIN
        }
        if (pts.size > 2 && r.nextInt(6) > 0) out += Signal("gps", "gps", Modality.GPS, "", "raw", Span(pts.first().time, pts.last().time), z.id, 0, "gpx", track = pts, waypoints = spots.map { Waypoint(it.first, it.second) })
        repeat(1 + r.nextInt(3)) { i -> val a = at(9 + r.nextInt(7), 0); out += s("p$i", Modality.CALENDAR, a, topics[r.nextInt(topics.size)], "calendar", until = a + HOUR, place = spots[r.nextInt(4)].first) }
        repeat(3 + r.nextInt(10)) { i -> out += s("m$i", Modality.CHAT, at(8 + r.nextInt(11), r.nextInt(60)), sentences[r.nextInt(sentences.size)].format(topics[r.nextInt(topics.size)].lowercase()), "chat:${"ABCM"[r.nextInt(4)]}", listOf("Asha", "Ravi", "Neha", "Me")[r.nextInt(4)]) }
        repeat(r.nextInt(5)) { i -> out += s("f$i", Modality.PHOTO, at(9 + r.nextInt(8), r.nextInt(60)), listOf(topics[r.nextInt(4)], "College", "Window", "")[r.nextInt(4)], "cam", geo = if (r.nextBoolean()) spots[r.nextInt(4)].second else null) }
        repeat(r.nextInt(3)) { i -> out += s("v$i", Modality.VOICE, at(9 + r.nextInt(8), r.nextInt(60)), listOf("We are in the College now", "${topics[r.nextInt(4)]} is starting", "Remember to call")[r.nextInt(3)], "voice") }
        repeat(r.nextInt(4)) { i -> out += s("a$i", Modality.APP, at(8 + r.nextInt(10), r.nextInt(60)), listOf("Slides Design", "Music", "Notes Physics")[r.nextInt(3)], "device") }
        return out
    }
    private fun each(check: (Long, List<Signal>) -> Unit) {
        val bad = mutableListOf<String>()
        for (k in seeds) runCatching { check(k, world(k)) }.onFailure { bad += "seed $k: ${it.message?.take(300)}" }
        assertTrue(bad.isEmpty(), "${bad.size} of 300 failed\n" + bad.take(4).joinToString("\n"))
    }

    @Test fun orderAndReimportNeverMatter() = each { k, w -> assertEquals(reconstruct(w), reconstruct((w + w).shuffled(Random(k)))) }

    @Test fun removingEqualsNeverImporting() = each { k, w ->
        val x = w[Random(k).nextInt(w.size)]
        assertEquals(reconstruct(w - x), reconstruct(w, excludedArtifacts = setOf(x.artifactId)))
    }

    @Test fun copiesNeverChangeAnyConclusion() = each { k, w ->
        val x = w.filter { (it.modality == Modality.PHOTO || it.modality == Modality.CHAT) && it.text.isNotBlank() }.let { if (it.isEmpty()) return@each; it[Random(k).nextInt(it.size)] }
        val copy = x.copy(id = "zz-copy", artifactId = "zz-copy", sourceId = "forwarded", span = x.span!!.shift(30_000))
        val a = reconstruct(w)
        val b = reconstruct(w + copy)
        assertEquals(a.stories.map { it.headline to it.readings.map { r -> r.kind to r.score } }, b.stories.map { it.headline to it.readings.map { r -> r.kind to r.score } })
        assertEquals(a.events.map { it.id to it.score?.score }, b.events.map { it.id to it.score?.score })
    }

    @Test fun dayTimeAlwaysAddsUp() = each { _, w ->
        val r = dayReport(reconstruct(w), d, z)
        assertEquals(r.total, r.stationary + r.travel + r.unobserved)
        assertTrue(r.visits.zipWithNext().all { (a, b) -> a.span.end <= b.span.start })
    }

    @Test fun everyClaimIsTraceable() = each { _, w ->
        val r = reconstruct(w)
        val ids = r.signals.map { it.id }.toSet()
        r.events.forEach { e ->
            assertTrue((e.supports + e.contradicts).all { it in ids }, e.title)
            if (e.status == Status.UNKNOWN) assertNull(e.score) else assertTrue(e.supports.isNotEmpty(), e.title)
            if (e.status == Status.OBSERVED) assertTrue(r.claims.any { it.id in e.claimIds && it.direct }, e.title)
            if (e.status == Status.INFERRED) assertTrue(e.rule != null && e.score!!.score <= 60, e.title)
        }
        r.stories.forEach { s -> s.readings.forEach { x -> assertTrue(x.supports.isNotEmpty() && (x.supports + x.contradicts).all { it in ids }) }; s.facets.forEach { f -> assertEquals(f.supports.isEmpty(), f.score == null) } }
    }

    @Test fun talkThatAssertsNothingSettlesNothing() {
        val empty = listOf("Did %s happen?", "Is %s cancelled", "%s might be cancelled", "We will attend %s", "Maybe %s happened", "If %s is cancelled call me", "%s notes attached", "Buy milk")
        val bad = seeds.filter { k ->
            val w = world(k, empty).filter { it.modality == Modality.CALENDAR || it.modality == Modality.CHAT }
            reconstruct(w).stories.any { s -> s.readings.any { it.kind in setOf("OCCURRED", "CANCELLED", "NOT_OCCURRED") } }
        }
        assertTrue(bad.isEmpty(), "seeds $bad")
    }

    @Test fun sameDayAWeekLaterReadsTheSame() = each { _, w ->
        val week = 7 * 24 * HOUR
        fun shape(r: Reconstruction) = r.events.map { Triple(it.title, it.status, it.score?.score) } to r.stories.map { it.headline }
        val later = w.map { it.copy(span = it.span!!.shift(week), track = it.track.map { p -> p.copy(time = p.time + week) }) }
        assertEquals(shape(reconstruct(w)), shape(reconstruct(later)))
    }

    @Test fun moreSupportNeverLowersSupportBeforePenalty() = each { k, w ->
        val r = reconstruct(w)
        r.stories.forEach { s ->
            val top = s.facets.first { it.type == "OCCURRENCE" }
            if (top.supports.size < 2) return@forEach
            val x = top.supports[Random(k).nextInt(top.supports.size)]
            val art = r.signals.first { it.id == x }.artifactId
            val f = reconstruct(w, excludedArtifacts = withCopies(art, r)).stories.firstOrNull { it.id == s.id }?.facets?.first { it.type == "OCCURRENCE" } ?: return@forEach
            if (f.contradicts == top.contradicts) assertTrue((f.score ?: 0) <= top.score!!, "${s.topic}: ${top.score} to ${f.score} without $x")
        }
    }

    @Test fun conflictsAreSymmetricAndGroupedWithoutLoss() = each { _, w ->
        val c = reconstruct(w).contradictions
        assertTrue(c.all { it.a.id < it.b.id } && c.map { it.id }.distinct().size == c.size)
        val g = groupConflicts(c)
        assertEquals(c.map { it.id }.sorted(), g.flatMap { x -> x.pairs.map { it.id } }.sorted())
        g.forEach { x -> x.pairs.forEach { p -> assertTrue(x.left.any { it.id == p.a.id } != x.left.any { it.id == p.b.id }, x.reason) } }
    }

    @Test fun experimentWithNothingRemovedChangesNothing() = each { _, w -> compare(reconstruct(w), reconstruct(w)).let { assertTrue(it.claims.isEmpty() && it.headlines.isEmpty()) } }

    @Test fun losingAllSupportNeverLooksStronger() = each { k, w ->
        val a = reconstruct(w)
        val gone = w.filter { Random(k + it.id.hashCode()).nextInt(3) == 0 }.map { it.artifactId }.toSet()
        compare(a, reconstruct(w, excludedArtifacts = gone)).claims.forEach { c ->
            val m = Regex("(\\d+) of (\\d+) supporting").find(c.reason) ?: return@forEach
            if (m.groupValues[1] == m.groupValues[2]) assertNull(c.after, c.toString())
        }
    }

    @Test fun replayNeverShowsAPositionInsideAGap() = each { k, w ->
        val r = reconstruct(w)
        val rep = dayReport(r, d, z)
        rep.gaps.forEach { g -> assertNull(replayAt(r, rep, g.start + (g.end - g.start) / 2).geo) }
    }
}
