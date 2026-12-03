package dev.lifecache.engine

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp

/** How something was said. */
enum class StatementType { ASSERTION, TESTIMONY, QUESTION, INTENTION, SUGGESTION, HYPOTHETICAL, SPECULATION, NEGATION, CANCELLATION, RESCHEDULING, UNKNOWN }

/** What it says about an event's life. NONE means: it mentions the event but establishes nothing. */
enum class Effect { OCCURRED, NOT_OCCURRED, CANCELLED, NOT_CANCELLED, RESCHEDULED, SCHEDULED, NONE }

data class Statement(val text: String, val type: StatementType, val effect: Effect, val hedged: Boolean, val ongoing: Boolean = false)

private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
private const val SUBJECT = "(i|you|we|they|he|she|it|the|your|my|our|his|her|their|this|that|there|any ?one|any ?body|someone|everyone|\\w+'s)"
private val QUESTION = rx("^(and |so |but |hey |hi |ok(ay)? )?(did|does|do|is|are|was|were|will|would|can|could|has|have|had|should|shall) $SUBJECT\\b|^(who|what|when|where|how|which|whose)\\b|^any ?(one|body)\\b.*\\b(know|if|whether)\\b|^any (idea|news|update)")
private val INDIRECT = rx("\\b(whether|wonder(ing)?|no idea|not sure|unsure|not certain|do not know|doubt|ask(ed|ing)? if)\\b")
private val WISH = rx("\\b(hope|hopefully|wish|all the best|good luck|best of luck|looking forward)\\b")
private val HYPOTHETICAL = rx("\\b(if|unless|suppose|supposing|in case|would have|could have|should have|otherwise)\\b")
private val SUGGESTION = rx("\\b(let us|lets|shall we|should we|how about|why not|we should|please|can we|could we)\\b|^(cancel|postpone|move|shift|reschedule|bring|come|attend)\\b")
private val HEDGE = rx("\\b(might|may(?! \\d)|maybe|perhaps|possibly|probably|likely|could|i think|i guess|i believe|seems?|apparently|heard|rumou?rs?|supposedly|presumably|chances|looks like|sounds like|told me|tentative(ly)?|expected)\\b")
private val CANCEL = rx("\\bcancel(l?ed|l?ing|lation)?\\b|\\bcall(ed|ing)? off\\b|\\bscrapped\\b|\\b(is|are|was) off\\b|\\b(will|is|are|might|may|could) not (going to )?(happen|take place|be held)\\b")
private val ACTUAL_NO = rx("\\b(will|is|are|might|may|could) not (going to )?(happen|take place|be held)\\b")
private val OTHER_OBJECT = rx("\\bcancel(l?ed|l?ing)? (my|his|her|their|an?) (\\w+)")
private val STILL_ON = rx("\\b(still on|back on|as planned|as scheduled|going ahead|goes ahead|reinstated|un-?cancelled)\\b")
private val WHEN_WORD = "(\\d|noon|midnight|tomorrow|today|tonight|later|next|mon|tue|wed|thu|fri|sat|sun|evening|afternoon|morning)"
private val RESCHEDULE = rx("\\b(re-?scheduled|postponed|preponed|deferred|delayed|put off|brought forward)\\b|\\b(pushed|shifted|moved|changed)\\b.*\\b(to|till|until)\\b (the )?$WHEN_WORD")
private val EVENT_WILL = rx("\\b(will|shall|going to|may|might|could) (be held|be at|happen|take place|start|begin|go on|be on)\\b|\\b(starts?|begins?|scheduled|confirmed|fixed|set)\\b.*\\b(at|for|from|on)\\b|\\bis (at|from) \\d")
private val PERSON_WILL = rx("\\b(i|we|you|he|she|they) (am |are |is )?(will|shall|going to|plan(ning)? to|want to|intend)\\b|\\b(plan(ning)? to|preparing for|about to|yet to|supposed to)\\b")
private val FUTURE = rx("\\b(will|shall|going to|tomorrow|about to|yet to|upcoming)\\b")
private val ABSENT = rx("\\b(did|does|has|have|had) not (happen|happened|take place|taken place|occur|attend|attended|make it|go to)\\b|\\bnever (happened|took place|occurred|attended|went)\\b|\\b(missed|skipped|bunked|absent)\\b|\\bcould not (attend|make it|come)\\b|\\bnot attend(ed)?\\b")
private val QUALITY = rx("\\b(was|were|is) ((really|very|so|quite|too|not|super|absolutely) )*(great|good|bad|long|short|boring|hard|easy|tough|fun|awesome|amazing|nice|interesting|terrible|fine|useful|excellent|brilliant|successful|a success|wonderful|awful)\\b")
private val FINISHED = rx("\\b(finished|ended|over|done|completed|concluded|wrapped up|started|began|begun|starting)\\b")
private val HAPPENED = rx("\\bwent (well|great|badly|fine|ok(ay)?|smoothly|good|on for|off well)\\b|\\b(happened|took place|taken place|occurred|attended|presented|was held|were held|enjoyed|loved|nailed|sat through)\\b|\\bgave (the|my|our|a)\\b|\\bwe (just )?had (the|our|a)\\b|\\bcongrat(s|ulations)\\b|\\bthanks for (coming|attending)\\b|\\b(great|good|nice) job\\b|\\bwell done\\b")
private val ONGOING = rx("\\b(is|are) (now )?(going on|starting|underway|under way|in progress|happening now|live now)\\b|\\bhappening (right )?now\\b|\\bhas (just )?(begun|started)\\b")
private val NEG_WORD = setOf("not", "never", "no", "nobody", "neither", "nor", "without", "none")
private val DENIAL = rx("\\b(not true|untrue|false that|not correct|wrong that)\\b")

private fun normal(s: String) = s.replace('’', '\'').replace(rx("\\bcan't\\b"), "can not").replace(rx("\\bwon't\\b"), "will not")
    .replace(rx("n't\\b"), " not").replace(rx("'ll\\b"), " will").replace(rx("\\bi'm\\b"), "i am").replace(rx("\\bcannot\\b"), "can not")
    .replace(rx("\\blet's\\b"), "let us").replace(rx("\\b(it|that|there)'s\\b"), "$1 is").replace(Regex("\\s+"), " ").trim()

/** Odd number of negators shortly before the key phrase, or a denial of the whole clause. */
private fun negatedBefore(s: String, at: Int): Boolean {
    val before = s.take(at).lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
    val near = before.takeLast(4).count { it in NEG_WORD } + (if (before.dropLast(4).any { it == "nobody" || it == "neither" }) 1 else 0)
    return ((if (DENIAL.containsMatchIn(s)) 1 else near) % 2) == 1
}

fun clauses(text: String): List<String> =
    text.split(Regex("(?<=[.!?;\\n])|,? \\b(?:but|however|although)\\b|, (?=(?:so|let|please|i|we)\\b)", RegexOption.IGNORE_CASE)).map { it.trim() }.filter { it.any(Char::isLetter) }

/**
 * Reads one clause with ordered rules. Anything the rules do not recognise is UNKNOWN with no effect:
 * abstaining is preferred to an unsupported conclusion. This is pattern matching, not language understanding.
 */
fun interpret(clause: String, topic: Set<String> = emptySet()): Statement {
    val s = normal(clause).trimEnd('.', '!', ' ')
    fun st(t: StatementType, e: Effect, h: Boolean = false, on: Boolean = false) = Statement(clause.trim(), t, e, h, on)
    val presupposes = rx("^why (was|were|is|did)\\b").containsMatchIn(s) // "why was it cancelled" takes the cancellation for granted
    if (!presupposes && (clause.trimEnd().endsWith("?") || QUESTION.containsMatchIn(s))) return st(StatementType.QUESTION, Effect.NONE)
    if (INDIRECT.containsMatchIn(s)) return st(StatementType.SPECULATION, Effect.NONE)
    if (WISH.containsMatchIn(s)) return st(StatementType.INTENTION, Effect.NONE)
    if (HYPOTHETICAL.containsMatchIn(s)) return st(StatementType.HYPOTHETICAL, Effect.NONE)
    if (SUGGESTION.containsMatchIn(s)) return st(StatementType.SUGGESTION, Effect.NONE)
    val hedged = HEDGE.containsMatchIn(s.replace(rx("could not (attend|make it|come)"), ""))
    val firm = if (hedged) StatementType.SPECULATION else null

    CANCEL.find(s)?.let { m ->
        OTHER_OBJECT.find(s)?.let { o -> if (o.groupValues[3].lowercase() !in topic) return st(StatementType.UNKNOWN, Effect.NONE) }
        if (rx("\\b(almost|nearly)\\b").containsMatchIn(s)) return st(StatementType.UNKNOWN, Effect.NONE)
        if (ACTUAL_NO.matches(m.value)) return st(firm ?: StatementType.CANCELLATION, Effect.CANCELLED, hedged)
        if (negatedBefore(s, m.range.first) || STILL_ON.containsMatchIn(s)) return st(StatementType.NEGATION, Effect.NOT_CANCELLED, hedged)
        // A bare "cancel" is an act only after a modal; otherwise nothing has happened yet.
        if (m.value.equals("cancel", true) && !hedged) return st(StatementType.UNKNOWN, Effect.NONE)
        return st(firm ?: StatementType.CANCELLATION, Effect.CANCELLED, hedged || FUTURE.containsMatchIn(s.take(m.range.first)) && "will" in s)
    }
    if (STILL_ON.containsMatchIn(s)) return st(StatementType.ASSERTION, Effect.NOT_CANCELLED, hedged)
    RESCHEDULE.find(s)?.let { m ->
        return if (negatedBefore(s, m.range.first)) st(StatementType.NEGATION, Effect.NOT_CANCELLED, hedged)
        else st(firm ?: StatementType.RESCHEDULING, Effect.RESCHEDULED, hedged)
    }
    if (ABSENT.containsMatchIn(s)) return st(firm ?: StatementType.NEGATION, Effect.NOT_OCCURRED, hedged)
    if (PERSON_WILL.containsMatchIn(s)) return st(StatementType.INTENTION, Effect.NONE)
    if (ONGOING.containsMatchIn(s)) return if (negatedBefore(s, ONGOING.find(s)!!.range.last)) st(StatementType.NEGATION, Effect.NONE) else st(firm ?: StatementType.ASSERTION, Effect.OCCURRED, hedged, true)
    if (EVENT_WILL.containsMatchIn(s) && !rx("\\b(started|began)\\b").containsMatchIn(s)) return st(firm ?: StatementType.ASSERTION, Effect.SCHEDULED, hedged)
    if (FUTURE.containsMatchIn(s)) return st(StatementType.INTENTION, Effect.NONE)
    val self = rx("\\b(i|we|my|our)\\b").containsMatchIn(s)
    val ok = firm ?: if (self) StatementType.TESTIMONY else StatementType.ASSERTION
    if (QUALITY.containsMatchIn(s)) return st(ok, Effect.OCCURRED, hedged)
    (HAPPENED.find(s) ?: FINISHED.find(s))?.let { m ->
        return if (negatedBefore(s, m.range.first)) st(StatementType.NEGATION, Effect.NONE) else st(ok, Effect.OCCURRED, hedged)
    }
    return st(StatementType.UNKNOWN, Effect.NONE)
}

private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

/** Explicit day in a clause, relative to when it was written; null when none is given. */
fun dateIn(clause: String, written: LocalDate, past: Boolean): LocalDate? {
    val s = clause.lowercase()
    Regex("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b").find(s)?.let { return runCatching { LocalDate.parse(it.value) }.getOrNull() }
    Regex("\\b(\\d{1,2})(?:st|nd|rd|th)? (${MONTHS.joinToString("|")})[a-z]*").find(s)?.let { m ->
        return runCatching { LocalDate.of(written.year, MONTHS.indexOf(m.groupValues[2]) + 1, m.groupValues[1].toInt()) }.getOrNull()
    }
    if ("day after tomorrow" in s) return written.plusDays(2)
    if (Regex("\\btomorrow").containsMatchIn(s)) return written.plusDays(1)
    if (Regex("\\byesterday").containsMatchIn(s)) return written.minusDays(1)
    if (Regex("\\b(today|tonight|this (morning|afternoon|evening)|right now)").containsMatchIn(s)) return written
    val day = DayOfWeek.entries.firstOrNull { Regex("\\b${it.name.lowercase()}\\b").containsMatchIn(s) } ?: return null
    val back = past || "last ${day.name.lowercase()}" in s
    return generateSequence(written) { if (back) it.minusDays(1) else it.plusDays(1) }.first { it.dayOfWeek == day }
}

private val TIME = rx("\\b(?:at|to|for|from|till|until|by)\\s+(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm)?\\b(?!\\s*(?:days?|weeks?|people|min|hours?))|\\b(noon)\\b")
fun timeIn(clause: String, near: LocalTime?): LocalTime? = TIME.find(clause)?.let { m ->
    if (m.groupValues[4].isNotEmpty()) return LocalTime.NOON
    var h = m.groupValues[1].toInt()
    val min = m.groupValues[2].ifEmpty { "0" }.toInt()
    if (h > 23 || min > 59) return null
    when (m.groupValues[3].lowercase()) {
        "pm" -> if (h < 12) h += 12
        "am" -> if (h == 12) h = 0
        else -> if (near != null && h < 12 && abs(h + 12 - near.hour) < abs(h - near.hour)) h += 12
    }
    LocalTime.of(h, min)
}

/** Best plan for a statement, or every plausible plan when none is clearly better. */
data class Match(val plan: Signal?, val candidates: List<Signal>)

class PlanIndex(val plans: List<Signal>) {
    private val words = plans.associate { it.id to tokens(it.text).toSet() }
    private val titles = words.values.toSet()
    private val use = titles.flatten().groupingBy { it }.eachCount()
    private val byWord = HashMap<String, MutableList<Signal>>().also { m -> plans.forEach { p -> words.getValue(p.id).forEach { m.getOrPut(it) { mutableListOf() } += p } } }
    val vocabulary: Set<String> get() = byWord.keys
    fun topicOf(p: Signal) = words.getValue(p.id)

    /** A word used by only one title says more than one shared by many, such as "meeting". */
    fun textScore(p: Signal, said: Set<String>): Double {
        val w = words.getValue(p.id)
        val total = w.sumOf { 1.0 / use.getValue(it) }
        return if (total == 0.0) 0.0 else w.filter(said::contains).sumOf { 1.0 / use.getValue(it) } / total
    }

    /**
     * score = .5 text + .4 time + .1 each for a matching clock time or place. A stated day is a hard limit.
     * A runner-up within .12 makes the reference ambiguous, and then it is attached to nothing.
     */
    fun resolve(said: Set<String>, st: Statement, written: Span): Match {
        val scored = said.flatMap { byWord[it].orEmpty() }.distinctBy { it.id }.mapNotNull { p ->
            val z = ZoneId.of(p.zone)
            val day = Instant.ofEpochMilli(p.span!!.start).atZone(z)
            val wrote = Instant.ofEpochMilli(written.start).atZone(z).toLocalDate()
            val past = st.effect == Effect.OCCURRED || st.effect == Effect.NOT_OCCURRED
            val stated = dateIn(st.text, wrote, past).takeUnless { st.effect == Effect.RESCHEDULED && rx("\\bto\\b.*(tomorrow|day)\\b").containsMatchIn(st.text) }
            if (stated != null && stated != day.toLocalDate()) return@mapNotNull null
            val gap = (written.start - p.span.start).toDouble()
            if (past && gap < -15 * MIN) return@mapNotNull null // it cannot have happened before it was due
            if (past && st.ongoing && !p.span.widen(30 * MIN).overlaps(written)) return@mapNotNull null
            if (abs(gap) > 7 * 24 * HOUR && stated == null) return@mapNotNull null
            if (past && gap > 48 * HOUR && stated == null) return@mapNotNull null
            var time = if (stated != null) 1.0 else exp(-abs(gap) / (24.0 * HOUR))
            if (!past && written.start > p.span.end && stated == null) time *= .6 // news about a plan usually comes before it
            val text = textScore(p, said)
            val clock = timeIn(st.text, day.toLocalTime())
            val bonus = (if (clock != null && st.effect != Effect.RESCHEDULED && clock == day.toLocalTime()) .1 else 0.0) +
                (if (p.place != null && st.text.contains(p.place, true)) .1 else 0.0)
            p to .5 * text + .4 * time + bonus
        }.sortedWith(compareBy({ -it.second }, { it.first.id }))
        val top = scored.firstOrNull() ?: return Match(null, emptyList())
        val close = scored.filter { top.second - it.second < .12 }.map { it.first }
        return if (close.size == 1) Match(top.first, close) else Match(null, close)
    }
}
