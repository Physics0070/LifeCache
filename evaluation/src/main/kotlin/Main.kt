import dev.lifecache.engine.*
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

class Count(var tp: Int = 0, var fp: Int = 0, var fn: Int = 0) {
    val p get() = if (tp + fp == 0) null else tp.toDouble() / (tp + fp)
    val r get() = if (tp + fn == 0) null else tp.toDouble() / (tp + fn)
    val f get() = if (2 * tp + fp + fn == 0) null else 2.0 * tp / (2 * tp + fp + fn)
    operator fun plusAssign(o: Count) { tp += o.tp; fp += o.fp; fn += o.fn }
}

class Result {
    val cluster = Count(); val baseline = Count(); val conflict = Count()
    var inferred = 0; var falseInferred = 0; var unknownHit = 0; var unknownTotal = 0
    var cited = 0; var citable = 0; var queryOk = 0; var queries = 0
    val timeErrors = mutableListOf<Double>(); val rawErrors = mutableListOf<Double>()
    val failures = mutableListOf<String>()
    fun add(o: Result) {
        cluster += o.cluster; baseline += o.baseline; conflict += o.conflict
        inferred += o.inferred; falseInferred += o.falseInferred; unknownHit += o.unknownHit; unknownTotal += o.unknownTotal
        cited += o.cited; citable += o.citable; queryOk += o.queryOk; queries += o.queries
        timeErrors += o.timeErrors; rawErrors += o.rawErrors; failures += o.failures
    }
}

/** Same-episode pairs among labelled signals only; copies and GPS stays are not labelled. */
private fun pairs(groups: List<Collection<String>>, labelled: Set<String>): Set<Set<String>> = groups.flatMap { g ->
    val l = g.filter { it in labelled }
    l.indices.flatMap { i -> (i + 1 until l.size).map { j -> setOf(l[i], l[j]) } }
}.toSet()

private fun compare(pred: Set<Set<String>>, truth: Set<Set<String>>) =
    Count((pred intersect truth).size, (pred - truth).size, (truth - pred).size)

fun evaluate(s: Scenario, cfg: EngineConfig): Result {
    val r = reconstruct(s.input, cfg = cfg)
    val t = s.truth
    val out = Result()
    val labelled = t.groups.flatten().toSet()
    val truth = pairs(t.groups, labelled)
    out.cluster += compare(pairs(r.episodes.map { it.signalIds }, labelled), truth)
    out.baseline += compare(pairs(clusterTimeOnly(r.signals.filter { it.id in labelled }), labelled), truth)
    val found = r.contradictions.map { it.type to setOf(it.a.signalId, it.b.signalId) }.toSet()
    // A clock conflict is one finding per camera; which GPS stay it cites is not part of the label.
    val norm = found.map { (k, ids) -> if (k == ConflictType.TEMPORAL) k to ids.map { it.substringBefore('#') }.toSet() else k to ids }.toSet()
    out.conflict += Count((norm intersect t.conflicts).size, (norm - t.conflicts).size, (t.conflicts - norm).size)
    (norm - t.conflicts).forEach { out.failures += "${s.name}: unexpected conflict $it" }
    (t.conflicts - norm).forEach { out.failures += "${s.name}: missed conflict $it" }
    r.events.filter { it.status == Status.INFERRED && it.rule != "VISIBLE_TEXT" }.forEach { e ->
        out.inferred++
        if (t.inferences.none { (rule, sp) -> rule == e.rule && e.span.start >= sp.start - 5 * MIN && e.span.end <= sp.end + 5 * MIN }) {
            out.falseInferred++
            out.failures += "${s.name}: unsupported inference ${e.rule} \"${e.title}\""
        }
    }
    t.unknown.forEach { u ->
        out.unknownTotal++
        val ok = r.events.any { it.status == Status.UNKNOWN && it.span.start <= u.start && it.span.end >= u.end }
        if (ok) out.unknownHit++ else out.failures += "${s.name}: gap was not left unknown"
    }
    t.times.forEach { (id, true_) ->
        val sig = r.signals.first { it.id == id }
        out.timeErrors += abs(sig.span!!.start - true_) / MIN.toDouble()
        out.rawErrors += abs(sig.span!!.start - sig.adjustmentMs - true_) / MIN.toDouble()
    }
    t.query?.let { (q, must, mustNot) ->
        val z = ZoneId.of("Asia/Kolkata")
        val a = answer(parseQuery(q, Clock.fixed(Instant.parse("2026-12-03T06:30:00Z"), z)), r, z)
        val ids = a.sentences.flatMap { it.evidence }.toSet()
        out.queries++
        if (ids.containsAll(must) && ids.none { it in mustNot } && (must.isNotEmpty() || a.events.isEmpty())) out.queryOk++
        else out.failures += "${s.name}: query missing ${must - ids}, wrongly cited ${mustNot intersect ids}"
        val unknown = r.events.filter { it.status == Status.UNKNOWN }.map { it.id }.toSet()
        a.sentences.filter { it.eventId !in unknown }.forEach { out.citable++; if (it.evidence.isNotEmpty()) out.cited++ }
    }
    return out
}

private fun n(d: Double?) = d?.let { "%.2f".format(Locale.ROOT, it) } ?: "n/a"
private fun total(l: List<Scenario>, cfg: EngineConfig) = Result().also { sum -> l.forEach { sum.add(evaluate(it, cfg)) } }

private fun table(l: List<Scenario>, cfg: EngineConfig, clusterOnly: Boolean = false): String {
    if (clusterOnly) return buildString {
        appendLine("| Case | P | R | F1 | Time-only F1 |")
        appendLine("|---|---|---|---|---|")
        (l.map { it.name to evaluate(it, cfg) } + ("**Total**" to total(l, cfg))).forEach { (k, r) ->
            appendLine("| $k | ${n(r.cluster.p)} | ${n(r.cluster.r)} | ${n(r.cluster.f)} | ${n(r.baseline.f)} |")
        }
    }
    return fullTable(l, cfg)
}

private fun fullTable(l: List<Scenario>, cfg: EngineConfig) = buildString {
    appendLine("| Scenario | Cluster P | R | F1 | Time-only F1 | Conflict F1 | False inferences | Unknown kept | Query |")
    appendLine("|---|---|---|---|---|---|---|---|---|")
    fun row(name: String, r: Result) = appendLine("| $name | ${n(r.cluster.p)} | ${n(r.cluster.r)} | ${n(r.cluster.f)} | ${n(r.baseline.f)} | ${n(r.conflict.f)} | ${r.falseInferred}/${r.inferred} | ${r.unknownHit}/${r.unknownTotal} | ${r.queryOk}/${r.queries} |")
    l.forEach { row(it.name, evaluate(it, cfg)) }
    val t = total(l, cfg)
    row("**Total**", t)
    appendLine()
    appendLine("- Citation coverage: ${t.cited}/${t.citable} answer sentences")
    if (t.timeErrors.isNotEmpty()) appendLine("- Mean time error of mis-stamped signals: ${n(t.rawErrors.average())} min before alignment, ${n(t.timeErrors.average())} min after")
    appendLine("- Conflict precision ${n(t.conflict.p)}, recall ${n(t.conflict.r)}")
    if (t.failures.isNotEmpty()) { appendLine(); appendLine("Failures:"); t.failures.forEach { appendLine("- $it") } }
}

private fun latency(size: Int): String {
    val words = listOf("Budget", "Poster", "Lecture", "Design", "Chemistry", "Robotics", "Music", "Garden")
    val input = (0 until size).map { i ->
        val t = tm(8, 0, day = 1) + i * 12 * MIN
        Signal("s$i", "s$i", Modality.entries[i % 3 + 4].let { if (it == Modality.CALENDAR || it == Modality.GPS) Modality.APP else it },
            "${words[i / 5 % 8]} item ${i % 7}", "raw", Span(t, t), "Asia/Kolkata", MIN, "src${i % 9}", sender = "P${i % 4}")
    }
    repeat(3) { reconstruct(input) }
    val ms = (1..15).map { val a = System.nanoTime(); reconstruct(input); (System.nanoTime() - a) / 1e6 }.sorted()
    return "| $size | ${n(ms[7])} | ${n(ms.last())} |"
}

fun main(args: Array<String>) {
    when (args.firstOrNull() ?: "dev") {
        "dev" -> println(table(devScenarios(), EngineConfig()))
        "tune" -> { // sees development scenarios only
            val grid = listOf(20L, 25L, 30L, 40L).flatMap { g -> listOf(.02, .05, .10, .15, .20).map { t -> EngineConfig(segmentGapMs = g * MIN, topicLink = t) } }
            grid.map { it to total(devScenarios(), it) }.sortedByDescending { it.second.cluster.f ?: 0.0 }.take(12).forEach { (c, r) ->
                println("gap=${c.segmentGapMs / MIN} topic=${c.topicLink} F1=${n(r.cluster.f)} P=${n(r.cluster.p)} R=${n(r.cluster.r)} falseInf=${r.falseInferred}/${r.inferred} query=${r.queryOk}/${r.queries}")
            }
        }
        "upgrade" -> upgradeReport().let { File("docs/EVALUATION_UPGRADE.md").writeText(it); println(it) }
        "robustness" -> robustnessReport().let { File("docs/EVALUATION_ROBUSTNESS.md").writeText(it); println(it) }
        "semantics" -> semanticsReport().let { File("docs/EVALUATION_SEMANTICS.md").writeText(it); println(it) }
        "statements" -> println(statements(args[1]))
        "report" -> {
            val cfg = EngineConfig()
            val text = buildString {
                appendLine("# Evaluation report")
                appendLine()
                appendLine("Generated by `gradle :evaluation:run --args=report`. Do not edit by hand.")
                appendLine()
                appendLine("Data is synthetic and was written by the project author, so these numbers do not show real-world accuracy.")
                appendLine("Cases 8-10 were held out for the first clustering design, which lost to the baseline (F1 .72 vs .86; see ALGORITHMS.md). They are now seen, so for the redesign they are regression cases, not unseen evidence.")
                appendLine("Clustering is scored on same-episode pairs of labelled signals. An inference counts as false unless a label allows that rule in that interval (5 min tolerance).")
                appendLine()
                appendLine("## Development scenarios (used for tuning)")
                appendLine(); append(table(devScenarios(), cfg)); appendLine()
                appendLine("## Previously held-out scenarios (already seen)")
                appendLine(); append(table(heldOutScenarios(), cfg)); appendLine()
                val fresh = freshScenarios()
                if (fresh.isNotEmpty()) {
                    appendLine("## Fresh cases written by the student (clustering labels only)")
                    appendLine(); append(table(fresh, cfg, clusterOnly = true)); appendLine()
                }
                appendLine("## Engine latency on the development PC (JVM, not a phone)")
                appendLine()
                appendLine("| Signals | Median ms | Worst of 15 ms |"); appendLine("|---|---|---|")
                appendLine(latency(100)); appendLine(latency(1000))
                appendLine()
                appendLine("Configuration: segmentGapMin=${cfg.segmentGapMs / MIN}, topicLink=${cfg.topicLink}, placeVetoM=${cfg.placeVetoM}")
            }
            File("docs/EVALUATION.md").writeText(text)
            println(text)
        }
    }
}
