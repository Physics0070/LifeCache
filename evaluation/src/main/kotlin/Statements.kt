import dev.lifecache.engine.*
import java.io.File
import java.util.Locale

private data class Row(val text: String, val effect: Effect, val hedged: Boolean)
private fun load(f: String) = File("evaluation/frozen/$f").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { l ->
    val (t, e, h) = l.split("|").map { it.trim() }
    Row(t, Effect.valueOf(e), h == "yes")
}

/** The keyword rules used before Prompt 3: any mention during the plan counted as occurrence. */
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
