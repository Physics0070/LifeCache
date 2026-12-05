package dev.lifecache.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.lifecache.engine.*

@Composable
fun ChangeRow(c: ClaimChange) = Panel(Modifier.fillMaxWidth()) {
    val up = (c.after ?: 0) > (c.before ?: 0)
    Eyebrow(c.about)
    Text(c.claim, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(Gap.s))
    SupportBar(c.after, tone(c.afterStatus), ghost = c.before)
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${c.before ?: "none"}  →  ${c.after ?: "not enough evidence"}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        StatusTag(if (c.after == null) Status.UNKNOWN else if (up) Status.OBSERVED else Status.INFERRED, if (c.after == null) "No longer supported" else if (c.before == null) "Newly supported" else if (up) "Stronger" else "Weaker")
    }
    Soft(c.reason)
}

/** Every number here comes from a second run of the real engine on the evidence left switched on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LabScreen(s: UiState, vm: LifeViewModel, onBack: () -> Unit) {
    val x = s.experiment
    LazyColumn(contentPadding = PaddingValues(Gap.edge, Gap.s, Gap.edge, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Back("What if this were wrong?", onBack)
            Row(Modifier.padding(vertical = Gap.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Gap.m)) {
                LifeCore(if (s.busy != null) CoreState.WORKING else if (s.removed.isEmpty()) CoreState.READY else coreState(s, s.day), s.rec?.signals?.size ?: 0, 92.dp)
                Column {
                    Text(if (s.removed.isEmpty()) "All evidence is in use" else "${s.removed.size} of ${s.scoped.size} sources ignored", style = MaterialTheme.typography.titleLarge)
                    Soft("An experiment. Nothing is deleted.")
                }
            }
            if (s.removed.isNotEmpty()) Button({ vm.restore() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Restore all evidence") }
        }
        if (x != null) {
            items(x.headlines) { (a, b) -> Panel(Modifier.fillMaxWidth(), tint = LocalPalette.current.unsure) {
                Eyebrow("With all evidence"); Spacer(Modifier.height(4.dp)); Text(a, style = MaterialTheme.typography.bodyLarge)
                Text("↓", Modifier.padding(vertical = 6.dp), color = LocalPalette.current.soft, fontSize = 20.sp)
                Eyebrow("In this experiment", color = LocalPalette.current.unsure); Spacer(Modifier.height(4.dp)); Text(b, style = MaterialTheme.typography.titleLarge, color = LocalPalette.current.unsure)
            } }
            item { Heading(if (x.claims.isEmpty()) "No claim changed" else "${x.claims.size} claims changed"); if (x.newConflicts + x.goneConflicts > 0) Soft("${x.goneConflicts} disagreements gone, ${x.newConflicts} new") else if (x.claims.isEmpty()) Soft("The rest of the evidence supports the same conclusions.") }
            items(x.claims, key = { it.about + it.claim }) { ChangeRow(it) }
        }
        item {
            Heading("Ignore a whole type")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                s.scoped.groupBy { it.modality }.toSortedMap().forEach { (m, l) -> FilterChip(s.removed.containsAll(l.map { it.id }), { vm.toggleType(m) }, { Text("${m.lowercase()} (${l.size})") }) }
            }
            Heading("Or single items")
        }
        items(s.scoped, key = { it.id }) { a ->
            val on = a.id !in s.removed
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { vm.toggleRemoved(a.id) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(a.name); Soft(a.modality.lowercase() + if (on) "" else ", ignored") }
                Switch(on, { vm.toggleRemoved(a.id) }, Modifier.semantics { contentDescription = "Use ${a.name}" })
            }
        }
    }
}

data class Turn(val question: String, val answer: Response)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskScreen(s: UiState, vm: LifeViewModel, onOpen: (String) -> Unit, onAction: (String, String?) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(s.turns.size) { if (s.turns.isNotEmpty()) list.animateScrollToItem(s.turns.lastIndex) }
    fun send(t: String) { if (t.isNotBlank()) { vm.ask(t.trim()); q = "" } }
    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.weight(1f), list, contentPadding = PaddingValues(Gap.edge, Gap.m), verticalArrangement = Arrangement.spacedBy(Gap.l)) {
            if (s.turns.isEmpty()) item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    LifeCore(if (s.busy != null) CoreState.WORKING else CoreState.IDLE, s.rec?.signals?.size ?: 0, 150.dp)
                    Text("Ask about a day", style = MaterialTheme.typography.headlineMedium)
                    Soft("Questions are matched by rules. Every fact comes from your evidence.", Modifier.padding(vertical = Gap.s))
                }
                Eyebrow("Try asking", Modifier.padding(top = Gap.m, bottom = 4.dp))
                listOf("What happened during my college presentation last Thursday?", "Where did I go last Thursday?", "How long was I at the cafe last Thursday?", "Which memories have the weakest evidence?", "Which part of my day is missing?").forEach { t ->
                    Panel(Modifier.fillMaxWidth().padding(vertical = 4.dp), { send(t) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) { Text(t, Modifier.weight(1f)); Text("›", color = LocalPalette.current.accent, fontSize = 22.sp) }
                    }
                }
            }
            items(s.turns) { t ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val p = LocalPalette.current
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                        Text(t.question, Modifier.fillMaxWidth(.86f).clip(Corner).background(p.accent.copy(alpha = .14f)).padding(14.dp), style = MaterialTheme.typography.titleMedium, color = p.ink)
                    }
                    val lead = t.answer.lines.mapNotNull { it.status }.let { l -> if (Status.CONFLICTING in l) Status.CONFLICTING else l.firstOrNull() }
                    Panel(Modifier.fillMaxWidth(), tint = lead?.let { tone(it) }) {
                        Eyebrow("Answer from your evidence")
                        Spacer(Modifier.height(6.dp))
                        Text(t.answer.direct, style = MaterialTheme.typography.headlineSmall)
                        val support = Regex("\\s*\\(support (\\d+)\\)")
                        t.answer.lines.forEachIndexed { k, l ->
                            HorizontalDivider(Modifier.padding(top = if (k == 0) 12.dp else 0.dp), color = p.line.copy(alpha = .5f))
                            val n = support.find(l.text)?.groupValues?.get(1)
                            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = l.eventId != null, onClickLabel = "Open evidence") { l.eventId?.let(onOpen) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(l.text.replace(support, ""), style = MaterialTheme.typography.bodyLarge)
                                    l.status?.let { st -> StatusTag(st, when (st) { Status.OBSERVED -> "recorded"; Status.INFERRED -> "inferred"; Status.CONFLICTING -> "disputed"; Status.UNKNOWN -> "unknown" }, Modifier.padding(top = 4.dp)) }
                                }
                                n?.let { Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) { Text(it, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = l.status?.let { s -> tone(s) } ?: p.ink); Text("support", fontSize = 11.sp, color = p.soft) } }
                            }
                        }
                    }
                    t.answer.uncertain?.let { StatusTag(Status.UNKNOWN, it) }
                    if (t.answer.alternatives.isNotEmpty()) { Soft("Other readings"); t.answer.alternatives.forEach { Text(it) } }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                        t.answer.actions.forEach { a -> AssistChip({ onAction(a, t.answer.topicEventId) }, { Text(mapOf("XRAY" to "Show supporting evidence", "WHATIF" to "Run an experiment", "CONFLICTS" to "Compare disagreements", "MAP" to "Open the map", "GAPS" to "See what is missing", "DIFF" to "Open Reality Diff", "TIMELINE" to "Open timeline")[a] ?: a) }, Modifier.heightIn(min = 48.dp)) }
                        if (t.answer.topicEventId != null && t === s.turns.last() && "XRAY" in t.answer.actions) listOf("Why?", "What contradicts it?").forEach { f -> AssistChip({ send(f) }, { Text(f) }, Modifier.heightIn(min = 48.dp)) }
                    }
                    Soft("Understood as: ${t.answer.understood}")
                }
            }
        }
        Row(Modifier.padding(Gap.edge, 6.dp, Gap.edge, 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
            OutlinedTextField(q, { q = it.take(200) }, Modifier.weight(1f), label = { Text("Ask LifeCache") }, singleLine = true, shape = Corner,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { send(q) }))
            Button({ send(q) }, Modifier.heightIn(min = 52.dp), enabled = q.isNotBlank() && s.rec != null) { Text("Ask") }
        }
    }
}
