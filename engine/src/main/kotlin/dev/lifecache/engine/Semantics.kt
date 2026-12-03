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
private val QUESTION = rx("^(and |so |but |hey |hi |ok(ay)? )?(did|does|do|is|are|was|were|will|would|can|could|has|have|had|should|shall) $SUBJECT\\b|^(who|what|when|where|how|which|whose)\\b|^any ?(one|body)\\b.*\\b(know|if|whether)\\b|^any (idea|news|update)|\\bor (what|not)\\b")
private val INDIRECT = rx("\\b(whether|wonder(ing)?|no idea|not sure|unsure|not certain|do not know|doubt|ask(ed|ing)? if)\\b")
private val RETRACTED = rx("\\b(jk|just kidding|kidding|joking)\\b")
private val WISH = rx("\\b(hope|hopefully|wish|all the best|good luck|best of luck|looking forward)\\b")
private val HYPOTHETICAL = rx("\\b(if|unless|suppose|supposing|in case|would have|could have|should have|otherwise)\\b")
private val SUGGESTION = rx("\\b(let us|lets|shall we|should we|how about|why not|we should|please|can we|could we)\\b|^(cancel|postpone|move|shift|reschedule|bring|come|attend)\\b")
private val HEDGE = rx("\\b(might|may(?! \\d)|maybe|perhaps|possibly|probably|likely|could|i think|i guess|i believe|seems?|apparently|heard|rumou?rs?|supposedly|presumably|chances|looks like|sounds like|told me|tentative(ly)?|expected|mostly|ig)\\b")
private val CANCEL = rx("\\bcancel(l?ed|l?ing|lation)?\\b|\\bcall(ed|ing)? off\\b|\\bscrapped\\b|\\b(is|are|was) off\\b|\\b(will|is|are|might|may|could) not (going to )?(happen(ing)?|take place|taking place|be held|hold)\\b")
private val ACTUAL_NO = rx("\\b(will|is|are|might|may|could) not (going to )?(happen(ing)?|take place|taking place|be held|hold)\\b")
private val OTHER_OBJECT = rx("\\bcancel(l?ed|l?ing)? (my|his|her|their|an?) (\\w+)")
private val STILL_ON = rx("\\b(still on|back on|as planned|as scheduled|going ahead|goes ahead|reinstated|un-?cancelled)\\b")
private val WHEN_WORD = "(\\d|noon|midnight|tomorrow|today|tonight|later|next|mon|tue|wed|thu|fri|sat|sun|evening|afternoon|morning)"
private val RESCHEDULE = rx("\\b(re-?scheduled|postponed|preponed|deferred|delayed|put off|brought forward)\\b|\\bshifted online\\b|\\b(pushed|shifted|moved|changed?)\\b.*\\b(to|till|until)\\b (the )?$WHEN_WORD")
private val EVENT_WILL = rx("\\b(will|shall|going to|may|might|could) (be held|be at|happen|take place|start|begin|go on|be on)\\b|\\b(starts?|begins?|scheduled|confirmed|fixed|set)\\b.*\\b(at|for|from|on)\\b|\\bis (at|from) \\d")
private val PERSON_WILL = rx("\\b(i|we|you|he|she|they) (am |are |is )?(will|shall|going to|plan(ning)? to|want to|intend)\\b|\\b(plan(ning)? to|preparing for|about to|yet to|supposed to)\\b")
private val FUTURE = rx("\\b(will|shall|going to|tomorrow|about to|yet to|upcoming)\\b")
private val ABSENT = rx("\\b(did|does|has|have|had) not (happen|happened|take place|taken place|occur|attend|attended|make it|go to)\\b|\\bnever (happened|took place|occurred|attended|went)\\b|\\b(missed|skipped|bunked|absent)\\b|\\bcould not (attend|make it|come)\\b|\\bnot attend(ed)?\\b")
private val QUALITY = rx("\\b(was|were|is) ((really|very|so|quite|too|not|super|absolutely|that|mad) )*(great|good|bad|long|short|boring|hard|easy|tough|fun|awesome|amazing|nice|interesting|terrible|fine|useful|excellent|brilliant|successful|a success|wonderful|awful|lit)\\b")
private val FINISHED = rx("\\b(finished|ended|over|done|completed|concluded|wrapped up|started|began|begun|starting)\\b")
private val HAPPENED = rx("\\bwent (well|great|badly|fine|ok(ay)?|smoothly|good|on for|off well)\\b|\\b(happened|took place|taken place|occurred|attended|presented|was held|were held|enjoyed|loved|nailed|sat through)\\b|\\bgave (the|my|our|a)\\b|\\bwe (just )?had (the|our|a)\\b|\\bcongrat(s|ulations)\\b|\\bthanks for (coming|attending)\\b|\\b(great|good|nice) job\\b|\\bwell done\\b|\\b(came|got|just) (out of|done with)\\b|\\b(got over|stopped midway|reached late|stuck in|halfway)\\b")
private val ONGOING = rx("\\b(is|are) (now )?(going on|starting|underway|under way|in progress|happening now|live now)\\b|\\bis happening\\b|\\bhappening (right )?now\\b|\\b(we|i) (are|am) in the\\b.*\\bnow\\b|\\bhas (just )?(begun|started)\\b")
private val NEG_WORD = setOf("not", "never", "no", "nobody", "neither", "nor", "without", "none")
private val AUXILIARY = rx("^(and |so |but |hey )?(did|does|is|are|was|were|has|have|had|will|would|can|could)\\b")
private val QUALITY_WORD = rx("great|good|bad|long|short|boring|hard|easy|fun|awesome|amazing|nice|really|very|so|not|a|an")
private val COULD_NOT = rx("could not (attend|make it|come)")
private val ALMOST = rx("\\b(almost|nearly)\\b")
private val WHY = rx("^why (was|were|is|did)\\b")
private val BEGAN = rx("\\b(started|began)\\b")
private val SELF = rx("\\b(i|we|my|our)\\b")
private val DENIAL = rx("\\b(not true|untrue|false that|not correct|wrong that)\\b")

private val NORMAL = listOf(
    rx("\\bcan'?t\\b") to "can not", rx("\\bwon'?t\\b") to "will not", rx("\\bcannot\\b") to "can not",
    rx("\\b(did|does|do|is|are|was|were|has|have|had|could|would|should)n'?t\\b") to "$1 not",
    rx("'ll\\b") to " will", rx("\\bi'?m\\b") to "i am", rx("\\blet's\\b") to "let us", rx("\\b(it|that|there)'s\\b") to "$1 is", Regex("\\s+") to " ",
)
private fun normal(s: String) = NORMAL.fold(s.replace('’', '\'')) { t, (x, y) -> x.replace(t, y) }.trim()

/** Odd number of negators shortly before the key phrase, or a denial of the whole clause. */
private fun negatedBefore(s: String, at: Int): Boolean {
    val before = s.take(at).lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
    val near = before.takeLast(4).count { it in NEG_WORD } + (if (before.dropLast(4).any { it == "nobody" || it == "neither" }) 1 else 0)
    return ((if (DENIAL.containsMatchIn(s)) 1 else near) % 2) == 1
}

private val SPLIT = rx("(?<=[.!?;\\n])|,? \\b(?:but|however|although)\\b|, (?=(?:so|let|please|i|we)\\b)")
fun clauses(text: String): List<String> = text.split(SPLIT).map { it.trim() }.filter { it.any(Char::isLetter) }

/**
 * Reads one clause with ordered rules. Anything the rules do not recognise is UNKNOWN with no effect:
 * abstaining is preferred to an unsupported conclusion. This is pattern matching, not language understanding.
 */
fun interpret(clause: String, topic: Set<String> = emptySet()): Statement {
    val s = normal(clause).trimEnd('.', '!', ' ')
    fun st(t: StatementType, e: Effect, h: Boolean = false, on: Boolean = false) = Statement(clause.trim(), t, e, h, on)
    val presupposes = WHY.containsMatchIn(s) // "why was it cancelled" takes the cancellation for granted
    if (!presupposes && (clause.trimEnd().endsWith("?") || QUESTION.containsMatchIn(s))) return st(StatementType.QUESTION, Effect.NONE)
    // "Is physics class cancelled": an auxiliary, then the event's own name, with no question mark.
    if (!presupposes && topic.isNotEmpty() && AUXILIARY.find(s)?.let { m -> s.substring(m.range.last + 1).lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.take(3) }
            ?.let { next -> next.any(topic::contains) && !QUALITY_WORD.matches(next.first()) } == true) return st(StatementType.QUESTION, Effect.NONE)
    if (INDIRECT.containsMatchIn(s)) return st(StatementType.SPECULATION, Effect.NONE)
    if (RETRACTED.containsMatchIn(s)) return st(StatementType.UNKNOWN, Effect.NONE)
    if (WISH.containsMatchIn(s)) return st(StatementType.INTENTION, Effect.NONE)
    if (HYPOTHETICAL.containsMatchIn(s)) return st(StatementType.HYPOTHETICAL, Effect.NONE)
    if (SUGGESTION.containsMatchIn(s)) return st(StatementType.SUGGESTION, Effect.NONE)
    val hedged = HEDGE.containsMatchIn(s.replace(COULD_NOT, ""))
    val firm = if (hedged) StatementType.SPECULATION else null

    // "no seminar today": the event's own name directly after "no".
    if (topic.isNotEmpty() && Regex("(?i)\\bno (\\w+ )?(" + topic.joinToString("|") { Regex.escape(it) } + ")\\b").containsMatchIn(s))
        return st(firm ?: StatementType.CANCELLATION, Effect.CANCELLED, hedged)
    CANCEL.find(s)?.let { m ->
        OTHER_OBJECT.find(s)?.let { o -> if (o.groupValues[3].lowercase() !in topic) return st(StatementType.UNKNOWN, Effect.NONE) }
        if (ALMOST.containsMatchIn(s)) return st(StatementType.UNKNOWN, Effect.NONE)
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
    if (EVENT_WILL.containsMatchIn(s) && !BEGAN.containsMatchIn(s)) return st(firm ?: StatementType.ASSERTION, Effect.SCHEDULED, hedged)
    if (FUTURE.containsMatchIn(s)) return st(StatementType.INTENTION, Effect.NONE)
    val self = SELF.containsMatchIn(s)
    val ok = firm ?: if (self) StatementType.TESTIMONY else StatementType.ASSERTION
    if (QUALITY.containsMatchIn(s)) return st(ok, Effect.OCCURRED, hedged)
    (HAPPENED.find(s) ?: FINISHED.find(s))?.let { m ->
        return if (negatedBefore(s, m.range.first)) st(StatementType.NEGATION, Effect.NONE) else st(ok, Effect.OCCURRED, hedged)
    }
    return st(StatementType.UNKNOWN, Effect.NONE)
}

/** For the ablation study only: what plain keywords would conclude. */
fun keywordStatement(clause: String): Statement {
    val s = clause.lowercase()
    val e = if ("cancel" in s || "called off" in s) Effect.CANCELLED else if ("rescheduled" in s || "postponed" in s || "moved to" in s) Effect.RESCHEDULED else Effect.OCCURRED
    return Statement(clause, StatementType.ASSERTION, e, false)
}

private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

private val ISO_DAY = Regex("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b")
private val MONTH_DAY = Regex("\\b(\\d{1,2})(?:st|nd|rd|th)? (${MONTHS.joinToString("|")})[a-z]*")
private val THIS_DAY = Regex("\\b(today|tonight|this (morning|afternoon|evening)|right now)")
private val WEEKDAY = Regex("\\b(" + DayOfWeek.entries.joinToString("|") { it.name.lowercase() } + ")\\b")

/** Explicit day in a clause, relative to when it was written; null when none is given. */
fun dateIn(clause: String, written: LocalDate, past: Boolean): LocalDate? {
    val s = clause.lowercase()
    ISO_DAY.find(s)?.let { return runCatching { LocalDate.parse(it.value) }.getOrNull() }
    MONTH_DAY.find(s)?.let { m -> return runCatching { LocalDate.of(written.year, MONTHS.indexOf(m.groupValues[2]) + 1, m.groupValues[1].toInt()) }.getOrNull() }
    if ("day after tomorrow" in s) return written.plusDays(2)
    if ("tomorrow" in s) return written.plusDays(1)
    if ("yesterday" in s) return written.minusDays(1)
    if (THIS_DAY.containsMatchIn(s)) return written
    val day = WEEKDAY.find(s)?.let { DayOfWeek.valueOf(it.value.uppercase()) } ?: return null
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

private val TO_DAY = rx("\\bto\\b.*(tomorrow|day)\\b")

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
    /** For the ablation study only: the closest plan in time that shares any word. */
    fun nearest(said: Set<String>, written: Span): Match =
        said.flatMap { byWord[it].orEmpty() }.distinctBy { it.id }.minWithOrNull(compareBy({ it.span!!.gapTo(written) }, { it.id })).let { Match(it, listOfNotNull(it)) }

    fun resolve(said: Set<String>, st: Statement, written: Span, cfg: EngineConfig = EngineConfig()): Match {
        val past = st.effect == Effect.OCCURRED || st.effect == Effect.NOT_OCCURRED
        val toDay = st.effect == Effect.RESCHEDULED && TO_DAY.containsMatchIn(st.text) // that day is the new one, not the one meant
        val week = 7 * 24 * HOUR
        val scored = said.flatMap { byWord[it].orEmpty() }.distinctBy { it.id }.mapNotNull { p ->
            val gap = (written.start - p.span!!.start).toDouble()
            if (abs(gap) > 5 * week || past && gap < -15 * MIN) return@mapNotNull null // it cannot have happened before it was due
            val z = ZoneId.of(p.zone)
            val day = Instant.ofEpochMilli(p.span.start).atZone(z)
            val stated = if (toDay) null else dateIn(st.text, Instant.ofEpochMilli(written.start).atZone(z).toLocalDate(), past)
            if (stated != null && stated != day.toLocalDate()) return@mapNotNull null
            if (past && st.ongoing && !p.span.widen(30 * MIN).overlaps(written)) return@mapNotNull null
            if (stated == null && (abs(gap) > week || past && gap > 48 * HOUR)) return@mapNotNull null
            var time = if (stated != null) 1.0 else exp(-abs(gap) / (24.0 * HOUR))
            if (!past && written.start > p.span.end && stated == null) time *= .6 // news about a plan usually comes before it
            val text = textScore(p, said)
            val clock = timeIn(st.text, day.toLocalTime())
            val bonus = (if (clock != null && st.effect != Effect.RESCHEDULED && clock == day.toLocalTime()) cfg.mBonus else 0.0) +
                (if (p.place != null && st.text.contains(p.place, true)) cfg.mBonus else 0.0)
            p to cfg.mText * text + cfg.mTime * time + bonus
        }.sortedWith(compareBy({ -it.second }, { it.first.id }))
        val top = scored.firstOrNull() ?: return Match(null, emptyList())
        val close = scored.filter { top.second - it.second < cfg.mClose }.map { it.first }
        return if (close.size == 1) Match(top.first, close) else Match(null, close)
    }
}
