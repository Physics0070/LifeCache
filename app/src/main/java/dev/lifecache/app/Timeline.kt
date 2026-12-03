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
import androidx.compose.ui.draw.clip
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
fun Fact(k: String, v: String) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    Text(k, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Text(v, Modifier.weight(1.2f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

@Composable
fun Back(title: String, onBack: () -> Unit) = Column {
    TextButton(onBack, contentPadding = PaddingValues(0.dp)) { Text("‹ Back") }
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EvidenceSheet(e: Event, s: UiState, vm: LifeViewModel, onXRay: (String) -> Unit, onClose: () -> Unit) {
    val rec = s.rec ?: return
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalPalette.current.raised) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp, 0.dp, 24.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(clockText(e.span, vm.zone), fontFamily = FontFamily.Monospace)
            Text(e.title, style = MaterialTheme.typography.headlineSmall)
            StatusTag(e.status, word(e))
            OutlinedButton({ onXRay(e.id) }, Modifier.heightIn(min = 48.dp)) { Text("Open Memory X-Ray") }
            Heading("Why does LifeCache think this?")
            Text(e.explanation)
            e.rule?.let { Fact("Inference rule", it.lowercase().replace('_', ' ')) }
            e.score?.let { b ->
                Heading("Support score ${b.score} of 100")
                SupportBar(b.score, tone(e.status))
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
fun SignalCard(id: String, rec: Reconstruction, s: UiState, vm: LifeViewModel) {
    val sig = rec.signals.firstOrNull { it.id == id } ?: return
    val art = s.artifacts.firstOrNull { it.id == sig.artifactId }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (sig.modality == Modality.PHOTO || sig.modality == Modality.SCREENSHOT) Thumb(sig.artifactId, vm)
            Text(art?.name ?: sig.provenance, fontWeight = FontWeight.Medium)
            if (sig.modality == Modality.CHAT || sig.modality == Modality.VOICE || sig.modality == Modality.PHOTO) clauses(sig.text).map { interpret(it) }.filter { it.type != StatementType.UNKNOWN }.take(3).forEach {
                Soft("Read as: ${it.type.name.lowercase()}" + (if (it.effect == Effect.NONE) ", establishes nothing" else ", ${it.effect.name.lowercase().replace('_', ' ')}") + if (it.hedged) " (uncertain)" else "")
            }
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
fun Thumb(artifactId: String, vm: LifeViewModel, height: androidx.compose.ui.unit.Dp = 200.dp) {
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, artifactId) {
        value = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(vm.file(artifactId).path, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap()
        }
    }
    bmp?.let { Image(it, "Imported image", Modifier.heightIn(max = height).clip(Corner), contentScale = ContentScale.Fit) }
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

