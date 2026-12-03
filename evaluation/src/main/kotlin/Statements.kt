import dev.lifecache.engine.*
import java.io.File
import java.util.Locale

private data class Row(val text: String, val effect: Effect, val hedged: Boolean)
private fun load(f: String) = File("evaluation/frozen/$f").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { l ->
    val (t, e, h) = l.split("|").map { it.trim() }
    Row(t, Effect.valueOf(e), h == "yes")
}

/** The earlier keyword rules, kept as a baseline: any mention during the plan counted as occurrence. */
private fun keywordBaseline(t: String): Effect = when {
    t.trimEnd().endsWith("?") -> Effect.NONE
    Regex("\\b(not|never|isn't|wasn't)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) -> Effect.OCCURRED
    Regex("cancel(l)?ed", RegexOption.IGNORE_CASE).containsMatchIn(t) -> Effect.CANCELLED
    Regex("\\b(starts?|begins?|rescheduled|postponed|moved)\\s+(at|to)\\s+\\d", RegexOption.IGNORE_CASE).containsMatchIn(t) -> Effect.RESCHEDULED
    else -> Effect.OCCURRED
}

private fun n(x: Double) = "%.2f".format(Locale.ROOT, x)

private fun table(name: String, rows: List<Row>) = buildString {
    val got = rows.map { it to interpret(it.text, tokens(it.text).filter { w -> w in setOf("seminar", "workshop") }.toSet()) }
    val ok = got.count { (r, s) -> s.effect == r.effect && (s.hedged == r.hedged || r.effect == Effect.NONE) }
    val base = rows.count { keywordBaseline(it.text) == it.effect }
    val firm = setOf(Effect.OCCURRED, Effect.CANCELLED, Effect.NOT_OCCURRED)
    val unsupported = got.count { (r, s) -> s.effect in firm && !s.hedged && (r.effect != s.effect || r.hedged) }
    val baseUnsupported = rows.count { r -> keywordBaseline(r.text).let { it in firm && (it != r.effect || r.hedged) } }
    val abstain = got.count { (_, s) -> s.effect == Effect.NONE }
    val missed = got.count { (r, s) -> r.effect != Effect.NONE && s.effect == Effect.NONE }
    appendLine("### $name (${rows.size} sentences)"); appendLine()
    appendLine("| | LifeCache | Old keyword rules |"); appendLine("|---|---|---|")
    appendLine("| Effect and certainty correct | $ok of ${rows.size} (${n(ok.toDouble() / rows.size)}) | $base of ${rows.size} (${n(base.toDouble() / rows.size)}), certainty ignored |")
    appendLine("| Unsupported firm conclusions | $unsupported | $baseUnsupported |")
    appendLine("| Abstained | $abstain (of which $missed should have said something) | |")
    val bad = got.filter { (r, s) -> s.effect != r.effect || s.hedged != r.hedged && r.effect != Effect.NONE }
    if (bad.isNotEmpty()) { appendLine(); appendLine("Errors:"); bad.forEach { (r, s) -> appendLine("- \"${r.text}\": expected ${r.effect}${if (r.hedged) " (uncertain)" else ""}, got ${s.effect}${if (s.hedged) " (uncertain)" else ""}") } }
    appendLine()
}

fun statements(set: String) = table("Frozen set $set", load("statements_$set.txt"))

class Instances(val right: Int, val wrong: Int, val spread: Int, val abstained: Int, val total: Int)

/** Recurring classes and one message each, from a seed. Truth is the class the message was generated for. */
fun instanceRun(cfg: EngineConfig = EngineConfig()): Instances {
    val z = java.time.ZoneId.of("Asia/Kolkata")
    fun at(d: Int, h: Int) = java.time.LocalDateTime.of(2026, 11, d, h, 0).atZone(z).toInstant().toEpochMilli()
    val r = java.util.Random(303)
    var right = 0; var wrong = 0; var abstained = 0; var spread = 0; val total = 200
    repeat(total) { k ->
        val titles = listOf("Physics Class", "Design Meeting", "Budget Meeting", "Robotics Club").shuffled(r).take(2)
        val plans = titles.flatMapIndexed { t, n -> (0..4).map { d -> Signal("p$t$d", "p$t$d", Modality.CALENDAR, n, "raw", Span(at(16 + d, 10 + 3 * t), at(16 + d, 11 + 3 * t)), z.id, MIN, "calendar") } }
        val want = plans[r.nextInt(plans.size)]
        val day = java.time.Instant.ofEpochMilli(want.span!!.start).atZone(z)
        val title = want.text.lowercase()
        val (text, whenMs) = when (k % 5) {
            0 -> "today's $title is cancelled" to at(day.dayOfMonth, 8)
            1 -> "tomorrow's $title is cancelled" to at(day.dayOfMonth - 1, 18)
            2 -> "$title went well" to want.span!!.end + 30 * MIN
            3 -> "${day.dayOfWeek.name.lowercase()}'s $title is cancelled" to at(15, 12)
            else -> "$title is cancelled" to want.span!!.start - 2 * HOUR
        }
        val m = Signal("m", "m", Modality.CHAT, text, "raw", Span(whenMs, whenMs), z.id, MIN, "chat:a", sender = "Asha")
        val hit = reconstruct(plans + m, cfg = cfg).claims.filter { it.signalId == "m" && it.predicate in setOf(Predicate.CANCELLED, Predicate.OCCURRED) && it.planId != null }.map { it.planId }.distinct()
        when { hit.size > 1 -> spread++; hit.isEmpty() -> abstained++; hit.single() == want.id -> right++; else -> wrong++ }
    }
    return Instances(right, wrong, spread, abstained, total)
}

private fun instances() = buildString {
    val x = instanceRun()
    appendLine("## Which event is meant? (${x.total} generated cases, seed 303, first run)"); appendLine()
    appendLine("Ten plans each: two titles on five consecutive days. Messages use today, tomorrow, a weekday, or no date."); appendLine()
    appendLine("| Correct instance | Wrong instance | Attached to several | Abstained |"); appendLine("|---|---|---|---|"); appendLine("| ${x.right} | ${x.wrong} | ${x.spread} | ${x.abstained} |"); appendLine()
}

private fun timing() = buildString {
    val z = java.time.ZoneId.of("Asia/Kolkata")
    val base = java.time.LocalDateTime.of(2026, 11, 1, 8, 0).atZone(z).toInstant().toEpochMilli()
    val mods = listOf(Modality.APP, Modality.CHAT, Modality.PHOTO, Modality.DOCUMENT, Modality.VOICE)
    appendLine("## Experiment time (JVM on the development PC, not a phone)"); appendLine()
    appendLine("| Records | One experiment: rebuild and compare, median of 5 |"); appendLine("|---|---|")
    listOf(100, 1000, 5000).forEach { n ->
        val l = (0 until n).map { i -> val t = base + i * 12 * MIN; Signal("s%05d".format(i), "s$i", mods[i % 5], "Budget item ${i % 9}", "raw", Span(t, t), z.id, MIN, "x${i % 9}", sender = "P${i % 4}") }
        val full = reconstruct(l)
        repeat(2) { compare(full, reconstruct(l, excludedArtifacts = setOf("s3"))) }
        val ms = (1..5).map { val a = System.nanoTime(); compare(full, reconstruct(l, excludedArtifacts = setOf("s3"))); (System.nanoTime() - a) / 1e6 }.sorted()[2]
        appendLine("| $n | ${n(ms)} ms |")
    }
}

fun semanticsReport() = buildString {
    appendLine("# Statement and event-matching evaluation"); appendLine()
    appendLine("Generated by `gradle :evaluation:run --args=semantics`. Do not edit by hand."); appendLine()
    appendLine("All sentences were written by the project author with AI help, so none of these sets is independent.")
    appendLine("- A and B were committed before the rules, but by the same author in the same hour. Their perfect scores mainly show the rules do what was intended.")
    appendLine("- C is informal texting, committed before its first run. First run: 11 of 30 correct, 2 unsupported firm conclusions. The rules were then changed, so the result below is a development result.")
    appendLine("- D is a second informal set, committed before those changes were run. **D is the fairest number here.**")
    appendLine("- An unsupported firm conclusion is a definite occurred, not attended or cancelled that the label does not allow."); appendLine()
    append("## Reading statements\n\n"); listOf("A", "B", "C", "D").forEach { append(statements(it)) }
    append(instances()); append(timing())
}
