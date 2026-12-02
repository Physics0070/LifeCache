package dev.lifecache.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lifecache.engine.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Light = lightColorScheme(
    primary = Color(0xFF1B4D3E), onPrimary = Color.White, secondaryContainer = Color(0xFFDCE6E1), onSecondaryContainer = Color(0xFF12231D),
    background = Color(0xFFFAFBFA), surface = Color(0xFFFAFBFA), onSurface = Color(0xFF14201B), onBackground = Color(0xFF14201B),
    surfaceContainer = Color(0xFFEEF2F0), surfaceContainerHighest = Color(0xFFE9EEEB), surfaceContainerLow = Color(0xFFF3F6F4), error = Color(0xFFA3231B),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8ED1B5), onPrimary = Color(0xFF06281C), secondaryContainer = Color(0xFF22342C), onSecondaryContainer = Color(0xFFDCEBE4),
    background = Color(0xFF0F1513), surface = Color(0xFF0F1513), onSurface = Color(0xFFE8EFEB), onBackground = Color(0xFFE8EFEB),
    surfaceContainer = Color(0xFF18211D), surfaceContainerHighest = Color(0xFF1E2924), surfaceContainerLow = Color(0xFF141C19), error = Color(0xFFFFA198),
)

@Composable
fun LifeTheme(content: @Composable () -> Unit) =
    MaterialTheme(if (isSystemInDarkTheme()) Dark else Light) { Surface(Modifier.fillMaxSize(), content = content) }

@Composable
fun tone(s: Status): Color {
    val d = isSystemInDarkTheme()
    return when (s) {
        Status.OBSERVED -> if (d) Color(0xFF8ED1B5) else Color(0xFF1B4D3E)
        Status.INFERRED -> if (d) Color(0xFFE9BC6B) else Color(0xFF7A4B00)
        Status.CONFLICTING -> if (d) Color(0xFFFFA198) else Color(0xFFA3231B)
        Status.UNKNOWN -> if (d) Color(0xFFA9B3AE) else Color(0xFF59635E)
    }
}

fun word(e: Event) = when (e.status) {
    Status.OBSERVED -> if (e.isPlan) "Scheduled" else "Recorded"
    Status.INFERRED -> "Inferred"
    Status.CONFLICTING -> "Sources disagree"
    Status.UNKNOWN -> "Unknown"
}

private val HM = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
fun clockText(s: Span, z: ZoneId): String {
    val a = Instant.ofEpochMilli(s.start).atZone(z).format(HM)
    val b = Instant.ofEpochMilli(s.end).atZone(z).format(HM)
    return if (a == b) a else "$a–$b"
}

@Composable
fun Heading(t: String) = Text(t, Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)

@Composable
fun Fact(k: String, v: String) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    Text(k, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Text(v, Modifier.weight(1.2f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

@Composable
fun Back(title: String, onBack: () -> Unit) = Column {
    TextButton(onBack, contentPadding = PaddingValues(0.dp)) { Text("‹ Back") }
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
}

/** Shape carries the status as well as colour: solid, dashed, double or dotted hollow. */
@Composable
private fun Rail(s: Status, modifier: Modifier) {
    val c = tone(s)
    Canvas(modifier.width(14.dp)) {
        val x = size.width / 2
        fun line(px: Float, w: Float, dash: FloatArray? = null) = drawLine(c, Offset(px, 0f), Offset(px, size.height), w, pathEffect = dash?.let { PathEffect.dashPathEffect(it) })
        when (s) {
            Status.OBSERVED -> line(x, 5.dp.toPx())
            Status.INFERRED -> line(x, 3.dp.toPx(), floatArrayOf(8.dp.toPx(), 6.dp.toPx()))
            Status.CONFLICTING -> { line(x - 4.dp.toPx(), 3.dp.toPx()); line(x + 4.dp.toPx(), 3.dp.toPx()) }
            Status.UNKNOWN -> drawRect(c, Offset(x - 4.dp.toPx(), 0f), Size(8.dp.toPx(), size.height), style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 6f))))
        }
    }
}

@Composable
fun EventRow(e: Event, snippet: String?, z: ZoneId, evidenceOnly: Boolean, onClick: () -> Unit) {
    val hidden = evidenceOnly && e.status == Status.INFERRED
    val shown = if (hidden) Status.UNKNOWN else e.status
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clickable(enabled = !hidden, onClickLabel = "Show evidence", onClick = onClick).padding(vertical = 2.dp)) {
        Text(clockText(e.span, z).replace("–", "\n"), Modifier.widthIn(min = 58.dp).padding(top = 10.dp, end = 4.dp), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
        Rail(shown, Modifier.fillMaxHeight())
        Column(Modifier.weight(1f).padding(12.dp, 8.dp).heightIn(min = 48.dp)) {
            Text(if (hidden) "No direct evidence" else if (e.status == Status.UNKNOWN) "Nothing was recorded" else e.title, style = MaterialTheme.typography.titleMedium)
            val extra = if (hidden || e.score == null) "" else "  ·  support ${e.score!!.score}/100"
            Text((if (hidden) "Inference hidden" else word(e)) + extra, color = tone(shown), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (!hidden && snippet != null) Text(snippet, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (!hidden && e.hypotheses.size > 1) Text("${e.hypotheses.size} possible explanations", style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Short answer assembled from events; every line opens the evidence it came from. */
@Composable
private fun Summary(events: List<Event>, z: ZoneId, evidenceOnly: Boolean, open: (String) -> Unit) {
    val places = events.filter { it.place != null && !it.isPlan && it.id.startsWith("at:") && !(evidenceOnly && it.status == Status.INFERRED) }
    if (places.isEmpty()) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Column(Modifier.padding(16.dp, 10.dp)) {
            Text("In short", style = MaterialTheme.typography.labelLarge)
            places.take(5).forEach { e ->
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = "Show evidence") { open(e.id) }, verticalArrangement = Arrangement.Center) {
                    Text("${clockText(e.span, z)}  ${e.title}", style = MaterialTheme.typography.titleMedium)
                    Text(word(e) + " · ${e.supports.size} item${if (e.supports.size == 1) "" else "s"} of evidence", color = tone(e.status), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun CoverageBar(events: List<Event>, evidenceOnly: Boolean) {
    if (events.isEmpty()) return
    val from = events.minOf { it.span.start }
    val to = maxOf(events.maxOf { it.span.end }, from + MIN)
    val colours = Status.entries.associateWith { tone(it) }
    val counts = Status.entries.associateWith { st -> events.count { it.status == st } }
    Column {
        // Later layers win, so each moment shows one state: unknown, inferred, observed, conflicting.
        Canvas(Modifier.fillMaxWidth().height(22.dp).semantics {
            contentDescription = "Coverage: " + counts.entries.joinToString { "${it.value} ${it.key.name.lowercase()}" }
        }) {
            fun x(t: Long) = (t - from).toFloat() / (to - from) * size.width
            drawRect(colours.getValue(Status.UNKNOWN).copy(alpha = .18f))
            listOf(Status.INFERRED, Status.OBSERVED, Status.CONFLICTING).filter { !(evidenceOnly && it == Status.INFERRED) }.forEach { st ->
                events.filter { it.status == st && !it.isPlan }.forEach {
                    drawRect(colours.getValue(st), Offset(x(it.span.start), 0f), Size(maxOf(3f, x(it.span.end) - x(it.span.start)), size.height))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("${counts[Status.OBSERVED]} recorded  ·  ${counts[Status.INFERRED]} inferred  ·  ${counts[Status.CONFLICTING]} disputed  ·  ${counts[Status.UNKNOWN]} unknown",
            style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TimelineScreen(s: UiState, vm: LifeViewModel, onConflicts: () -> Unit, onWhatIf: () -> Unit, onXRay: (String) -> Unit) {
    val a = s.answer ?: return
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(contentPadding = PaddingValues(24.dp, 8.dp, 24.dp, 32.dp)) {
        item {
            Back(s.question) { vm.closeAnswer() }
            if (s.dayAnswer == null) Text("Understood as: ${a.interpretation}", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            if (s.dayAnswer == null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (a.query.topic.isNotEmpty()) AssistChip({ vm.editQuery { it.copy(topic = emptySet()) } }, { Text("Remove topic") })
                if (a.query.date != null) AssistChip({ vm.editQuery { it.copy(date = it.date?.minusDays(1)) } }, { Text("Day before") })
                if (a.query.date != null) AssistChip({ vm.editQuery { it.copy(date = null) } }, { Text("Any day") })
            }
            if (s.removed.isNotEmpty()) Text("What-if view: ${s.removed.size} source(s) temporarily ignored", color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(12.dp))
            s.dayAnswer?.let { da ->
                Text(da.interpretation, style = MaterialTheme.typography.labelLarge)
                da.lines.forEach { l ->
                    Text(l.text, Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = l.eventId != null, onClickLabel = "Show evidence") { open = l.eventId }.padding(vertical = 10.dp), style = MaterialTheme.typography.titleMedium)
                }
                return@item
            }
            Summary(a.events, vm.zone, s.evidenceOnly) { open = it }
            CoverageBar(a.events, s.evidenceOnly)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Evidence only", style = MaterialTheme.typography.titleMedium)
                    Text("Hide everything LifeCache inferred", style = MaterialTheme.typography.bodySmall)
                }
                Switch(s.evidenceOnly, { vm.setEvidenceOnly(it) }, Modifier.semantics { contentDescription = "Evidence only" })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onWhatIf, Modifier.heightIn(min = 48.dp)) { Text("What if this were wrong?") }
                val n = s.rec?.contradictions?.size ?: 0
                if (n > 0) OutlinedButton(onConflicts, Modifier.heightIn(min = 48.dp)) { Text("$n conflicts") }
            }
            a.message?.let { Text(it, Modifier.padding(vertical = 24.dp)) }
            Spacer(Modifier.height(12.dp))
        }
        items(if (s.dayAnswer != null) emptyList() else a.events, key = { it.id }) { e ->
            val snippet = e.claimIds.singleOrNull()?.takeIf { !e.isPlan && !it.contains(":AT:") }
                ?.let { id -> s.rec?.claims?.firstOrNull { it.id == id }?.value?.trim()?.replace('\n', ' ') }
                ?.takeIf { it.isNotBlank() && it !in e.title }
            EventRow(e, snippet, vm.zone, s.evidenceOnly) { open = e.id }
        }
    }
    s.rec?.events?.firstOrNull { it.id == open }?.let { EvidenceSheet(it, s, vm, { id -> open = null; onXRay(id) }) { open = null } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EvidenceSheet(e: Event, s: UiState, vm: LifeViewModel, onXRay: (String) -> Unit, onClose: () -> Unit) {
    val rec = s.rec ?: return
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp, 0.dp, 24.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(clockText(e.span, vm.zone), fontFamily = FontFamily.Monospace)
            Text(e.title, style = MaterialTheme.typography.headlineSmall)
            Text(word(e), color = tone(e.status), fontWeight = FontWeight.Bold)
            OutlinedButton({ onXRay(e.id) }, Modifier.heightIn(min = 48.dp)) { Text("Open Memory X-Ray") }
            Heading("Why does LifeCache think this?")
            Text(e.explanation)
            e.rule?.let { Fact("Inference rule", it.lowercase().replace('_', ' ')) }
            e.score?.let { b ->
                Heading("Support score ${b.score} of 100")
                Text("Strength of the available evidence. It is not a probability.", style = MaterialTheme.typography.bodySmall)
                if (b.sources > 0) {
                    Fact("Source reliability", "%.2f × 35".format(b.reliability))
                    Fact("${b.sources} independent source${if (b.sources == 1) "" else "s"}", "%.2f × 30".format(b.corroboration))
                    Fact("Time precision", "%.2f × 20".format(b.precision))
                    Fact("Relevance", "%.2f × 15".format(b.relevance))
                    Fact("Disagreement", "−${b.penalty}")
                }
                Text(b.formula, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            if (e.hypotheses.isNotEmpty()) {
                Heading("Possible explanations")
                e.hypotheses.forEach { h ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text("${h.title}  ·  ${h.score}", fontWeight = FontWeight.Medium)
                        Text("${clockText(h.span, vm.zone)}. ${h.explanation}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (e.supports.isNotEmpty()) { Heading("Evidence"); e.supports.forEach { id -> SignalCard(id, rec, s, vm) } }
            if (e.contradicts.isNotEmpty()) { Heading("Evidence against"); e.contradicts.forEach { id -> SignalCard(id, rec, s, vm) } }
        }
    }
}

@Composable
private fun SignalCard(id: String, rec: Reconstruction, s: UiState, vm: LifeViewModel) {
    val sig = rec.signals.firstOrNull { it.id == id } ?: return
    val art = s.artifacts.firstOrNull { it.id == sig.artifactId }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (sig.modality == Modality.PHOTO || sig.modality == Modality.SCREENSHOT) Thumb(sig.artifactId, vm)
            Text(art?.name ?: sig.provenance, fontWeight = FontWeight.Medium)
            if (sig.text.isNotBlank()) Text("“${sig.text.trim().replace('\n', ' ').take(240)}”")
            Text(sig.provenance, style = MaterialTheme.typography.bodySmall)
            Text("Original time: ${sig.rawTime ?: "none"}  ·  ±${sig.uncertaintyMs / MIN} min", style = MaterialTheme.typography.bodySmall)
            sig.adjustmentReason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = tone(Status.INFERRED)) }
            rec.duplicates[id]?.let { Text("Copy of another item: not counted as independent", style = MaterialTheme.typography.bodySmall) }
            art?.let { Text("${it.origin.lowercase()} · SHA-256 ${it.sha256.take(16)}…", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
}

@Composable
private fun Thumb(artifactId: String, vm: LifeViewModel) {
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, artifactId) {
        value = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(vm.file(artifactId).path, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap()
        }
    }
    bmp?.let { Image(it, "Imported image", Modifier.fillMaxWidth().heightIn(max = 200.dp), contentScale = ContentScale.Fit) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConflictScreen(s: UiState, vm: LifeViewModel, onBack: () -> Unit) {
    val rec = s.rec ?: return
    var noteFor by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(24.dp, 8.dp, 24.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Back("Where sources disagree", onBack)
            Text("Your choice is saved as your statement, not as proof. Nothing is deleted and every choice can be undone.")
        }
        items(rec.contradictions, key = { it.id }) { c ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(c.type.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }, color = tone(Status.CONFLICTING), fontWeight = FontWeight.Bold)
                    Text(c.reason, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf("A" to c.a, "B" to c.b).forEach { (l, cl) ->
                            val sig = rec.signals.firstOrNull { it.id == cl.signalId }
                            Column(Modifier.weight(1f)) {
                                Text("$l · ${sig?.modality?.name?.lowercase()}", fontWeight = FontWeight.Bold)
                                if (sig?.modality == Modality.PHOTO) Thumb(sig.artifactId, vm)
                                Text(cl.value.ifBlank { cl.topic }.trim().take(80))
                                Text(clockText(cl.span, vm.zone), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                                sig?.let { Text("Reliability ${EngineConfig().reliability[it.modality]}", style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                    val done = c.assertion
                    if (done != null) {
                        Text("You decided: " + when (done.choice) {
                            Choice.PREFER_A -> "A is right"; Choice.PREFER_B -> "B is right"
                            Choice.UNCERTAIN -> "both uncertain"; Choice.CORRECTION -> "correction: ${done.note}"
                        }, fontWeight = FontWeight.Medium)
                        TextButton({ vm.undo(c.id) }) { Text("Undo") }
                    } else {
                        Text("Unresolved", style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ vm.resolve(c.id, Choice.PREFER_A) }, Modifier.heightIn(min = 48.dp)) { Text("A is right") }
                            OutlinedButton({ vm.resolve(c.id, Choice.PREFER_B) }, Modifier.heightIn(min = 48.dp)) { Text("B is right") }
                        }
                        FlowRow {
                            TextButton({ vm.resolve(c.id, Choice.UNCERTAIN) }) { Text("Both uncertain") }
                            TextButton({ noteFor = c.id; note = "" }) { Text("Add correction") }
                        }
                    }
                }
            }
        }
    }
    noteFor?.let { id ->
        AlertDialog({ noteFor = null }, title = { Text("Your correction") }, text = { OutlinedTextField(note, { note = it.take(200) }) },
            confirmButton = { TextButton({ vm.resolve(id, Choice.CORRECTION, note.trim()); noteFor = null }, enabled = note.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton({ noteFor = null }) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WhatIfScreen(s: UiState, vm: LifeViewModel, onBack: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(24.dp, 8.dp, 24.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Back("What if this were wrong?", onBack)
            Text("This is an experiment. Ignore a source and the same engine rebuilds the day without it. Nothing is deleted.")
            if (s.removed.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Button({ vm.restore() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Restore all evidence") }
                Heading("${s.changes.size} conclusions changed")
            }
        }
        // Largest effects first; the removed item's own event naturally disappears.
        items(s.changes.sortedByDescending { kotlin.math.abs((it.before?.score?.score ?: 0) - (it.after?.score?.score ?: 0)) }, key = { "c" + it.id }) { c ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text(c.title + " · " + clockText((c.before ?: c.after)!!.span, vm.zone), style = MaterialTheme.typography.titleMedium)
                    fun d(e: Event?) = e?.let { word(it) + (it.score?.let { b -> " ${b.score}" } ?: "") }
                    Text("Before: ${d(c.before) ?: "not present"}")
                    Text("Without it: ${d(c.after) ?: "disappears"}", color = tone(c.after?.status ?: Status.UNKNOWN), fontWeight = FontWeight.Bold)
                }
            }
        }
        item {
            Heading("Ignore a whole type")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.scoped.groupBy { it.modality }.forEach { (m, l) ->
                    val off = s.removed.containsAll(l.map { it.id })
                    FilterChip(off, { vm.toggleType(m) }, { Text("${m.lowercase()} (${l.size})") })
                }
            }
        }
        item { Heading("Sources") }
        items(s.scoped, key = { it.id }) { a ->
            val on = a.id !in s.removed
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { vm.toggleRemoved(a.id) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.name)
                    Text(a.modality.lowercase() + if (on) "" else " · ignored", style = MaterialTheme.typography.bodySmall)
                }
                Switch(on, { vm.toggleRemoved(a.id) }, Modifier.semantics { contentDescription = "Use ${a.name}" })
            }
        }
    }
}
