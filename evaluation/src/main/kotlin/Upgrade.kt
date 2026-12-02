import dev.lifecache.engine.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.Random
import kotlin.math.abs

/** Upgrade 2 evaluation: seeded synthetic days with known truth, for places, dwell time, plans and scale. */
private val Z = ZoneId.of("Asia/Kolkata")
private val D = LocalDate.of(2026, 11, 26)
private fun at(h: Int, m: Int, d: Int = 26) = LocalDateTime.of(2026, 11, d, h, m).atZone(Z).toInstant().toEpochMilli()
private fun n(x: Double) = "%.2f".format(Locale.ROOT, x)

private val spots = listOf("Home" to Geo(18.500, 73.800), "College" to Geo(18.520, 73.850), "Cafe" to Geo(18.524, 73.853), "Library" to Geo(18.516, 73.856), "Gym" to Geo(18.508, 73.826))

private class TrueDay(val visits: List<Triple<String, Geo, Span>>, val points: List<TrackPoint>)

/** noise in metres, step in minutes, dropout as the chance of losing a sample. */
private fun makeDay(seed: Long, noise: Double, step: Int, dropout: Double): TrueDay {
    val r = Random(seed)
    var t = at(8, 0)
    val vs = mutableListOf<Triple<String, Geo, Span>>()
    val pts = mutableListOf<TrackPoint>()
    fun jig(g: Geo) = Geo(g.lat + r.nextGaussian() * noise / 111_000, g.lon + r.nextGaussian() * noise / 105_000, maxOf(5.0, noise))
    var prev: Geo? = null
    repeat(5) { i ->
        val (name, g) = spots[if (i == 4) 0 else (i + r.nextInt(2)) % spots.size].let { if (it.second == prev) spots[(spots.indexOf(it) + 1) % spots.size] else it }
        prev?.let { p ->
            val k = 12 + r.nextInt(14)
            for (m in 1 until k) if (m % step == 0 && r.nextDouble() >= dropout) pts += TrackPoint(t + m * MIN, jig(Geo(p.lat + (g.lat - p.lat) * m / k, p.lon + (g.lon - p.lon) * m / k)))
            t += k * MIN
        }
        val len = 30 + r.nextInt(90)
        vs += Triple(name, g, Span(t, t + len * MIN))
        for (m in 0..len step step) if (r.nextDouble() >= dropout) pts += TrackPoint(t + m * MIN, jig(g))
        t += len * MIN
        prev = g
    }
    return TrueDay(vs, pts)
}
private fun gps(p: List<TrackPoint>) = Signal("gps", "gps", Modality.GPS, "", "raw", Span(p.minOf { it.time }, p.maxOf { it.time }), Z.id, 0, "gpx", track = p, waypoints = spots.map { Waypoint(it.first, it.second) })

private fun stayTable(offset: Long) = buildString {
    appendLine("| Condition (20 days each) | Precision | Recall | Mean dwell error | Time counted twice |")
    appendLine("|---|---|---|---|---|")
    listOf(Triple("Clean, 2 min samples", listOf(5.0, 2.0, 0.0), 1L), Triple("GPS jitter 25 m", listOf(25.0, 2.0, 0.0), 100L), Triple("GPS jitter 60 m", listOf(60.0, 2.0, 0.0), 200L),
        Triple("30% samples missing", listOf(10.0, 2.0, .3), 300L), Triple("Sparse, 10 min samples", listOf(10.0, 10.0, .1), 400L)).forEach { (name, c, seed) ->
        var tp = 0; var fp = 0; var fn = 0; var err = 0.0; var bad = 0
        repeat(20) { i ->
            val d = makeDay(offset + seed + i, c[0], c[1].toInt(), c[2])
            val rep = dayReport(reconstruct(listOf(gps(d.points))), D, Z)
            val used = mutableSetOf<String>()
            d.visits.forEach { (nm, _, sp) ->
                val m = rep.visits.filter { it.name == nm && it.id !in used && it.span.overlaps(sp) }.maxByOrNull { minOf(it.span.end, sp.end) - maxOf(it.span.start, sp.start) }
                if (m == null) fn++ else { used += m.id; tp++; err += abs(m.dwell - (sp.end - sp.start)) / MIN.toDouble() }
            }
            fp += rep.visits.count { it.id !in used }
            if (rep.total != rep.stationary + rep.travel + rep.unobserved) bad++
        }
        appendLine("| $name | ${n(tp.toDouble() / maxOf(1, tp + fp))} | ${n(tp.toDouble() / maxOf(1, tp + fn))} | ${n(err / maxOf(1, tp))} min | $bad of 20 |")
    }
}

private fun s(id: String, m: Modality, h: Int, mi: Int, t: String, who: String? = null, until: Long? = null, place: String? = null, cancelled: Boolean = false, src: String? = null, geo: Geo? = null) =
    Signal(id, id, m, t, "raw", Span(at(h, mi), until ?: at(h, mi)), Z.id, MIN, src ?: if (m == Modality.CHAT) "chat:$who" else id, who, geo, place, cancelled)
private fun plan(t: String = "Project Presentation", place: String? = null, cancelled: Boolean = false) = s("p", Modality.CALENDAR, 10, 0, t, until = at(11, 0), place = place, cancelled = cancelled)
private fun track(g: Geo) = gps((0..90).map { TrackPoint(at(9, 0) + it * 2 * MIN, g) })
private val college = spots[1].second
private val home = spots[0].second

/** name, evidence, acceptable verdicts. Verdict is the top reading, or NONE, with ! when sources must conflict. */
private fun planCases(): List<Triple<String, List<Signal>, Set<String>>> = listOf(
    Triple("Complete, consistent evidence", listOf(plan(), s("f", Modality.PHOTO, 10, 20, "Project Presentation slide"), s("m", Modality.CHAT, 11, 15, "Your presentation went well", "Asha")), setOf("OCCURRED")),
    Triple("Photograph missing", listOf(plan(), s("m", Modality.CHAT, 11, 15, "Your presentation went well", "Asha")), setOf("OCCURRED")),
    Triple("Only location at the place", listOf(plan(place = "College"), track(college)), setOf("PRESENT")),
    Triple("Location missing", listOf(plan(place = "College"), s("v", Modality.VOICE, 10, 30, "Presentation is going on")), setOf("OCCURRED")),
    Triple("Conflicting messages", listOf(plan(), s("a", Modality.CHAT, 9, 0, "Project presentation is cancelled", "Ravi"), s("b", Modality.CHAT, 11, 20, "Your presentation went well", "Asha")), setOf("OCCURRED!", "CANCELLED!")),
    Triple("Cancelled in calendar, nothing else", listOf(plan(cancelled = true)), setOf("CANCELLED")),
    Triple("Rescheduled by message", listOf(plan(), s("a", Modality.CHAT, 9, 0, "Project presentation starts at 10:30", "Ravi")), setOf("RESCHEDULED")),
    Triple("Elsewhere by GPS", listOf(plan(place = "College"), track(home)), setOf("ELSEWHERE")),
    Triple("Nothing but the plan", listOf(plan()), setOf("NONE")),
    Triple("Unrelated chat during plan", listOf(plan(), s("a", Modality.CHAT, 10, 20, "Buy milk please", "Maa")), setOf("NONE")),
    Triple("Question about cancelling", listOf(plan(), s("a", Modality.CHAT, 9, 0, "Is the project presentation cancelled?", "Ravi")), setOf("NONE")),
    Triple("Negated cancellation", listOf(plan(), s("a", Modality.CHAT, 9, 0, "Project presentation is not cancelled", "Ravi")), setOf("NONE")),
    Triple("Two overlapping plans, evidence for one", listOf(plan("Physics Meeting"), s("q", Modality.CALENDAR, 10, 0, "Budget Meeting", until = at(11, 0)), s("f", Modality.PHOTO, 10, 20, "Budget totals")), setOf("NONE")),
    Triple("Message sent after the plan, about another topic", listOf(plan(), s("a", Modality.CHAT, 12, 0, "Dinner went well", "Asha")), setOf("NONE")),
)

private fun planTable() = buildString {
    appendLine("| Case | Expected | Got | |"); appendLine("|---|---|---|---|")
    var ok = 0
    planCases().forEach { (name, ev, want) ->
        val st = reconstruct(ev).stories.first { it.eventId == "ev:p:PLANNED:0" }
        val got = (st.readings.firstOrNull()?.kind ?: "NONE") + if (st.status == Status.CONFLICTING) "!" else ""
        val pass = got in want
        if (pass) ok++
        appendLine("| $name | ${want.joinToString(" or ")} | $got | ${if (pass) "pass" else "**fail**"} |")
    }
    appendLine(); appendLine("$ok of ${planCases().size} correct. ! means the engine must report that sources disagree.")
}

private fun robustness() = buildString {
    val base = listOf(plan(), s("f", Modality.PHOTO, 10, 20, "Project Presentation slide", src = "cam"))
    val copies = (1..10).map { s("c$it", Modality.PHOTO, 10, 20, "Project Presentation slide", src = "forward$it") }
    fun sc(l: List<Signal>) = reconstruct(l).stories.first().readings.first().score
    appendLine("- Score inflation from 10 forwarded copies of one photo: ${sc(base + copies) - sc(base)} points")
    val shuffled = (base + copies).shuffled(Random(5))
    appendLine("- Out-of-order input gives the same result: ${reconstruct(base + copies) == reconstruct(shuffled)}")
    val r = reconstruct(makeDay(7, 10.0, 2, .1).let { listOf(gps(it.points)) } + base + copies)
    val claims = r.events.filter { it.status != Status.UNKNOWN }
    appendLine("- Claims linked to at least one evidence item: ${claims.count { it.supports.isNotEmpty() }} of ${claims.size}")
    val night = reconstruct(listOf(gps((0..60).map { TrackPoint(at(23, 0) + it * 2 * MIN, home) })))
    val a = dayReport(night, D, Z); val b = dayReport(night, D.plusDays(1), Z)
    appendLine("- A two-hour stay across midnight is split into ${durationText(a.stationary)} and ${durationText(b.stationary)}")
}

private fun scale() = buildString {
    appendLine("| Dated records over days | Reconstruct median ms (5 runs) | One question ms | Peak heap MB |"); appendLine("|---|---|---|---|")
    val words = listOf("Budget", "Poster", "Lecture", "Design", "Chemistry", "Robotics", "Music", "Garden")
    listOf(100, 1000, 10000).forEach { size ->
        val mods = listOf(Modality.APP, Modality.CHAT, Modality.PHOTO, Modality.DOCUMENT, Modality.VOICE)
        val input = (0 until size).map { i ->
            val t = at(8, 0, 1) + i * 12 * MIN
            Signal("s%05d".format(i), "s$i", mods[i % 5], "${words[i / 5 % 8]} item ${i % 7}", "raw", Span(t, t), "Asia/Kolkata", MIN, "src${i % 9}", sender = "P${i % 4}")
        } + (0 until size / 50).map { i -> val t = at(9, 0, 1) + i * 10 * HOUR; Signal("p%05d".format(i), "p$i", Modality.CALENDAR, "${words[i % 8]} session $i", "raw", Span(t, t + HOUR), "Asia/Kolkata", MIN, "calendar") }
        repeat(2) { reconstruct(input) }
        val ms = (1..5).map { val a = System.nanoTime(); reconstruct(input); (System.nanoTime() - a) / 1e6 }.sorted()
        val r = reconstruct(input)
        val c = java.time.Clock.fixed(java.time.Instant.ofEpochMilli(at(12, 0, 28)), Z)
        val q0 = System.nanoTime(); answer(parseQuery("what happened in the budget yesterday", c), r, Z); val q = (System.nanoTime() - q0) / 1e6
        val heap = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1_048_576
        appendLine("| ${input.size} | ${n(ms[2])} | ${n(q)} | $heap |")
    }
}

fun upgradeReport() = buildString {
    appendLine("# Upgrade 2 evaluation")
    appendLine()
    appendLine("Generated by `gradle :evaluation:run --args=upgrade`. Do not edit by hand. Data is synthetic, seeded and written with the project,")
    appendLine("so it checks behaviour and does not measure real-world accuracy. Plan cases were written before their first run; any engine change made")
    appendLine("after seeing a failure is listed in ALGORITHMS.md.")
    appendLine(); appendLine("## Places and dwell time"); appendLine()
    appendLine("A true visit counts as found when a reported visit has its name and overlaps it. Each true day has five visits with exact known times."); appendLine()
    appendLine("Seeds used while fixing jitter (the first version scored precision .38 at 60 m jitter):"); appendLine(); append(stayTable(0)); appendLine()
    appendLine("Fresh seeds, first run after the change was finished:"); appendLine(); append(stayTable(50_000)); appendLine(); appendLine("## Plans: what does the evidence support?"); appendLine(); append(planTable())
    appendLine(); appendLine("## Robustness"); appendLine(); append(robustness())
    appendLine(); appendLine("## Scale"); appendLine()
    appendLine("JVM on an i7-13620H laptop with 16 GB RAM while an Android emulator was open, so timings are pessimistic and are not phone results."); appendLine()
    append(scale())
}
