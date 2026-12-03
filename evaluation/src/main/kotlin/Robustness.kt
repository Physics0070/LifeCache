import dev.lifecache.engine.*
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.Random
import kotlin.math.abs

private val Z = ZoneId.of("Asia/Kolkata")
private fun n(x: Double) = "%.2f".format(Locale.ROOT, x)
private fun pct(a: Int, b: Int) = if (b == 0) "n/a" else "%.1f%%".format(Locale.ROOT, 100.0 * a / b)

/** Every case with something to conclude: 10 scenarios, 14 plan cases and the text half of the sample day. */
private fun corpus(): List<Pair<String, List<Signal>>> =
    (devScenarios() + heldOutScenarios()).map { it.name to it.input } + planCases().map { it.first to it.second } +
        listOf("Sample day, text files" to File("app/src/main/assets/sample").listFiles()!!.filter { it.extension !in setOf("jpg", "png") }.sorted().flatMap { f -> parseText(f.name, f.readBytes(), f.name, Z, null).second })

private fun vary(r: Random, by: Double): EngineConfig {
    fun f() = 1 - by + 2 * by * r.nextDouble()
    val c = EngineConfig()
    val w = listOf(c.wReliability * f(), c.wCorroboration * f(), c.wPrecision * f(), c.wRelevance * f()).let { l -> l.map { it / l.sum() } }
    return c.copy(
        wReliability = w[0], wCorroboration = w[1], wPrecision = w[2], wRelevance = w[3], penalty = c.penalty * f(), firm = minOf(1.0, c.firm * f()), tentative = c.tentative * f(),
        replan = minOf(1.0, c.replan * f()), presence = minOf(1.0, c.presence * f()), mText = c.mText * f(), mTime = c.mTime * f(), mBonus = c.mBonus * f(), mClose = c.mClose * f(),
        reliability = c.reliability.mapValues { minOf(1.0, it.value * f()) },
    )
}

private fun sensitivity() = buildString {
    val cases = corpus()
    val base = cases.map { reconstruct(it.second) }
    appendLine("## Do the chosen weights matter?"); appendLine()
    appendLine("All 21 weights (four support weights, penalty, four reading strengths, four matching weights, eight source reliabilities) were changed together, each by a random amount,")
    appendLine("in 400 settings per row, over ${cases.size} cases with ${base.sumOf { it.stories.size }} plans and ${base.sumOf { it.events.size }} events."); appendLine()
    appendLine("| Each weight changed by up to | Plan headline unchanged | Leading reading unchanged | Event status unchanged | Mean score change | Settings where every headline stayed |"); appendLine("|---|---|---|---|---|---|")
    val moved = HashMap<String, Int>()
    for (by in listOf(.1, .2, .5)) {
        val r = Random(777)
        var stories = 0; var head = 0; var lead = 0; var events = 0; var same = 0; var shift = 0.0; var scored = 0; var clean = 0
        repeat(400) {
            val cfg = vary(r, by)
            var all = true
            cases.forEachIndexed { i, (name, input) ->
                val x = reconstruct(input, cfg = cfg)
                base[i].stories.zip(x.stories).forEach { (a, b) ->
                    stories++
                    if (a.headline == b.headline) head++ else { all = false; if (by == .2) moved.merge("$name: ${a.headline}", 1, Int::plus) }
                    if (a.readings.firstOrNull()?.kind == b.readings.firstOrNull()?.kind) lead++
                }
                val e = x.events.associateBy { it.id }
                base[i].events.forEach { a -> events++; val b = e[a.id]; if (b?.status == a.status) same++; val sa = a.score; val sb = b?.score; if (sa != null && sb != null) { scored++; shift += abs(sa.score - sb.score) } }
            }
            if (all) clean++
        }
        appendLine("| ${(by * 100).toInt()}% | ${pct(head, stories)} | ${pct(lead, stories)} | ${pct(same, events)} | ${n(shift / scored)} points | $clean of 400 |")
    }
    appendLine()
    if (moved.isEmpty()) appendLine("No headline changed at 20%.") else { appendLine("Headlines that changed at 20%:"); moved.entries.sortedByDescending { it.value }.take(6).forEach { appendLine("- ${it.key} (${it.value} of 400)") } }
    appendLine()
    appendLine("Matching under pressure: the 200 recurring-event cases have ten rival plans each, 40 settings per row."); appendLine()
    appendLine("| Each weight changed by up to | Right event | Wrong event | Abstained |"); appendLine("|---|---|---|---|")
    for (by in listOf(.2, .5)) {
        val r = Random(778)
        val l = (1..40).map { instanceRun(vary(r, by)) }
        val t = l.sumOf { it.total }
        appendLine("| ${(by * 100).toInt()}% | ${pct(l.sumOf { it.right }, t)} | ${pct(l.sumOf { it.wrong + it.spread }, t)} | ${pct(l.sumOf { it.abstained }, t)} |")
    }
    appendLine()
    appendLine("Status comes from rules about what kind of evidence exists, so it should barely depend on weights; scores should move. Grouping thresholds, varied one at a time:"); appendLine()
    appendLine("| Threshold | -50% | -20% | chosen | +20% | +50% |"); appendLine("|---|---|---|---|---|---|")
    fun f1(c: EngineConfig) = n(Result().also { s -> (devScenarios() + heldOutScenarios()).forEach { s.add(evaluate(it, c)) } }.cluster.f ?: 0.0)
    val m = listOf(.5, .8, 1.0, 1.2, 1.5)
    appendLine("| Pause that ends a run (30 min) | " + m.joinToString(" | ") { f1(EngineConfig(segmentGapMs = (30 * MIN * it).toLong())) } + " |")
    appendLine("| Topic link (.10) | " + m.joinToString(" | ") { f1(EngineConfig(topicLink = .10 * it)) } + " |")
    appendLine("| Place veto (500 m) | " + m.joinToString(" | ") { f1(EngineConfig(placeVetoM = 500 * it)) } + " |")
    appendLine("| Stay radius (120 m) | " + m.joinToString(" | ") { f1(EngineConfig(stayRadiusM = 120 * it)) } + " |")
    appendLine(); appendLine("Cells are clustering F1 over all ten scenarios.")
    appendLine()
}

/** A day with three stays plus faults a real receiver produces: impossible jumps and very inaccurate samples. */
private fun spikyDistanceError(cfg: EngineConfig): Double {
    val spots = listOf(Geo(18.500, 73.800, 8.0), Geo(18.520, 73.850, 8.0), Geo(18.508, 73.826, 8.0))
    val start = LocalDateTime.of(2026, 11, 26, 8, 0).atZone(Z).toInstant().toEpochMilli()
    return (1L..20L).map { seed ->
        val r = Random(seed)
        var t = start
        val clean = mutableListOf<TrackPoint>()
        spots.forEachIndexed { i, g ->
            if (i > 0) { val p = spots[i - 1]; for (k in 1 until 20) { clean += TrackPoint(t, Geo(p.lat + (g.lat - p.lat) * k / 20, p.lon + (g.lon - p.lon) * k / 20, 8.0)); t += MIN } }
            repeat(30) { clean += TrackPoint(t, g); t += MIN }
        }
        val bad = clean.toMutableList()
        repeat(4) { val k = 5 + r.nextInt(clean.size - 10); bad[k] = bad[k].copy(geo = Geo(19.5 + r.nextDouble(), 75.0, 8.0)) }
        repeat(4) { val k = 5 + r.nextInt(clean.size - 10); bad[k] = bad[k].copy(geo = Geo(18.6, 73.95, 900.0)) }
        fun d(p: List<TrackPoint>, c: EngineConfig) = dayReport(reconstruct(listOf(Signal("gps", "gps", Modality.GPS, "", "raw", Span(p.first().time, p.last().time), Z.id, 0, "g", track = p)), cfg = c), LocalDate.of(2026, 11, 26), Z, c).metres
        abs(d(bad, cfg) - d(clean, EngineConfig())) / 1000
    }.average()
}

private fun ablation() = buildString {
    val off = { p: Part -> EngineConfig(off = setOf(p)) }
    val variants = listOf("Full engine" to EngineConfig(), "Without statement reading" to off(Part.STATEMENT_READING), "Without event matching" to off(Part.EVENT_MATCHING), "Without copy detection" to off(Part.COPY_DETECTION),
        "Without clock repair" to off(Part.CLOCK_REPAIR), "Without track cleaning" to off(Part.TRACK_CLEANING), "Without topic links (time only)" to EngineConfig(topicLink = 0.0), "Without place veto" to EngineConfig(placeVetoM = 1e9))
    appendLine("## What does each part contribute?"); appendLine()
    appendLine("One part is switched off at a time; everything else stays. Bold marks a result worse than the full engine."); appendLine()
    appendLine("| Variant | Plan verdicts | Wrong firm verdicts | Right event | Wrong or several events | Score added by 10 copies | Clock error | Distance error | Conflict F1 | Clustering F1 |")
    appendLine("|---|---|---|---|---|---|---|---|---|---|")
    var ref: List<Double>? = null
    for ((name, cfg) in variants) {
        val plans = planCases()
        var ok = 0; var wrong = 0
        plans.forEach { (_, ev, want) ->
            val s = reconstruct(ev, cfg = cfg).stories.first { it.eventId == "ev:p:PLANNED:0" }
            val got = (s.readings.firstOrNull()?.kind ?: "NONE") + if (s.status == Status.CONFLICTING) "!" else ""
            if (got in want) ok++ else if (got.trimEnd('!') in setOf("OCCURRED", "CANCELLED", "NOT_OCCURRED")) wrong++
        }
        val inst = instanceRun(cfg)
        val base = listOf(Signal("p", "p", Modality.CALENDAR, "Project Presentation", "raw", Span(tm(10, 0), tm(11, 0)), Z.id, MIN, "calendar"), Signal("f", "f", Modality.PHOTO, "Project Presentation slide", "raw", Span(tm(10, 20), tm(10, 20)), Z.id, MIN, "cam"))
        val copies = (1..10).map { base[1].copy(id = "c$it", artifactId = "c$it", sourceId = "fwd$it") }
        fun sc(l: List<Signal>) = reconstruct(l, cfg = cfg).stories.first().readings.firstOrNull()?.score ?: 0
        val r = Result().also { x -> (devScenarios() + heldOutScenarios()).forEach { x.add(evaluate(it, cfg)) } }
        val v = listOf(ok.toDouble(), -wrong.toDouble(), inst.right.toDouble(), -(inst.wrong + inst.spread).toDouble(), -(sc(base + copies) - sc(base)).toDouble(), -r.timeErrors.average(), -spikyDistanceError(cfg), r.conflict.f ?: 0.0, r.cluster.f ?: 0.0)
        if (ref == null) ref = v
        val text = listOf("$ok of ${plans.size}", "$wrong", "${inst.right} of 200", "${inst.wrong + inst.spread}", "${sc(base + copies) - sc(base)}", "${n(r.timeErrors.average())} min", "${n(spikyDistanceError(cfg))} km", n(r.conflict.f ?: 0.0), n(r.cluster.f ?: 0.0))
        appendLine("| $name | " + text.mapIndexed { i, t -> if (v[i] < ref!![i] - 1e-9) "**$t**" else t }.joinToString(" | ") + " |")
    }
    appendLine()
}

fun robustnessReport() = buildString {
    appendLine("# Robustness: sensitivity and ablation"); appendLine()
    appendLine("Generated by `gradle :evaluation:run --args=robustness`. Do not edit by hand. Same synthetic cases as the other reports, by the same author,")
    appendLine("so this measures how the design behaves on those cases, not accuracy on real lives."); appendLine()
    append(sensitivity()); append(ablation())
    appendLine("## Random days"); appendLine()
    appendLine("`RandomWorldTest` checks 11 rules on 300 seeded random days with every test run. Its first run failed two rules: \"Is physics class cancelled\" was read as a")
    appendLine("cancellation, and a copy of a copy counted as new evidence. Both were reproduced as tests and fixed.")
    appendLine("900 further days then exposed a third: a forwarded copy of a photo whose camera clock was repaired counted as a second witness (3 days). After that fix,")
    appendLine("those 900 and 900 more unseen days passed all 11 rules (run on 3 Dec with SEED_BASE 100001, 500001, 900001, 2000001, 3000001, 4000001).")
}
