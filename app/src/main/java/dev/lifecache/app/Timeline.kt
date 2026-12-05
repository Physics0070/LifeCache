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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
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
    Row(Modifier.clip(Pillshape).clickable(onClickLabel = "Back", onClick = onBack).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, Modifier.size(32.dp).padding(4.dp), tint = LocalPalette.current.accent)
        Text("Back", color = LocalPalette.current.accent, style = MaterialTheme.typography.labelLarge)
    }
    Spacer(Modifier.height(6.dp))
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EvidenceSheet(e: Event, s: UiState, vm: LifeViewModel, onXRay: (String) -> Unit, onClose: () -> Unit) {
    val rec = s.rec ?: return
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalPalette.current.raised) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp, 0.dp, 24.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Eyebrow(clockText(e.span, vm.zone))
            Text(e.title, style = MaterialTheme.typography.headlineSmall)
            Pill(e.status, word(e))
            OutlinedButton({ onXRay(e.id) }, Modifier.heightIn(min = 48.dp)) { Text("Open Memory X-Ray") }
            Heading("Why does LifeCache think this?")
            Text(e.explanation)
            e.rule?.let { Fact("Inference rule", it.lowercase().replace('_', ' ')) }
            e.score?.let { b ->
                var how by rememberSaveable { mutableStateOf(false) }
                Panel(Modifier.fillMaxWidth(), tint = tone(e.status)) {
                    Eyebrow("Support")
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("${b.score}", fontSize = 40.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, fontFamily = Till, color = tone(e.status))
                        Text(" of 100", color = LocalPalette.current.soft, modifier = Modifier.padding(bottom = 5.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    SupportBar(b.score, tone(e.status))
                    Soft("How strong the evidence is. It is not a probability.", Modifier.padding(top = 8.dp))
                }
                TextButton({ how = !how }, contentPadding = PaddingValues(0.dp)) { Text(if (how) "Hide how the score is made" else "How the score is made") }
                if (how && b.sources > 0) {
                    Fact("Source reliability", "%.2f × 35".format(b.reliability))
                    Fact("${b.sources} independent source${if (b.sources == 1) "" else "s"}", "%.2f × 30".format(b.corroboration))
                    Fact("Time precision", "%.2f × 20".format(b.precision))
                    Fact("Relevance", "%.2f × 15".format(b.relevance))
                    Fact("Disagreement", "−${b.penalty}")
                }
                if (how) Text(b.formula, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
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
    Panel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Eyebrow(sig.modality.name.lowercase())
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
    val groups = remember(rec) { groupConflicts(rec.contradictions) }
    var noteFor by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(Gap.edge, Gap.s, Gap.edge, 32.dp), verticalArrangement = Arrangement.spacedBy(Gap.m)) {
        item {
            Back("Where sources disagree", onBack)
            Soft("Your choice is saved as your statement, not as proof. Nothing is deleted and every choice can be undone.")
        }
        items(groups, key = { it.id }) { g ->
            Panel(Modifier.fillMaxWidth(), tint = LocalPalette.current.bad) {
                Pill(Status.CONFLICTING, g.type.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() })
                Text(g.reason, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(Gap.m)) {
                    SideColumn("A", g.left, rec, s, vm, Modifier.weight(1f))
                    SideColumn("B", g.right, rec, s, vm, Modifier.weight(1f))
                }
                if (g.touched) {
                    Text("You decided: " + when (g.decision) {
                        "LEFT" -> "A is right"; "RIGHT" -> "B is right"; "UNCERTAIN" -> "both uncertain"
                        "CORRECTION" -> "correction: ${g.pairs.first().assertion?.note}"; else -> "only part of this, so new evidence still needs a choice"
                    }, Modifier.padding(top = Gap.s), fontWeight = FontWeight.Medium)
                    TextButton({ vm.undoAll(g.pairs.map { it.id }) }) { Text("Undo") }
                } else {
                    FlowRow(Modifier.padding(top = Gap.s), horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                        OutlinedButton({ vm.resolveAll(g.pairs.associate { it.id to g.choice(it, true) }) }, Modifier.heightIn(min = 48.dp)) { Text("A is right") }
                        OutlinedButton({ vm.resolveAll(g.pairs.associate { it.id to g.choice(it, false) }) }, Modifier.heightIn(min = 48.dp)) { Text("B is right") }
                        TextButton({ vm.resolveAll(g.pairs.associate { it.id to Choice.UNCERTAIN }) }) { Text("Both uncertain") }
                        TextButton({ noteFor = g.id; note = "" }) { Text("Add correction") }
                    }
                }
            }
        }
    }
    groups.firstOrNull { it.id == noteFor }?.let { g ->
        AlertDialog({ noteFor = null }, title = { Text("Your correction") }, text = { OutlinedTextField(note, { note = it.take(200) }) },
            confirmButton = { TextButton({ vm.resolveAll(g.pairs.associate { it.id to Choice.CORRECTION }, note.trim()); noteFor = null }, enabled = note.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton({ noteFor = null }) { Text("Cancel") } })
    }
}

/** One side of a disagreement: a headline value, then every item behind it. */
@Composable
private fun SideColumn(letter: String, claims: List<Claim>, rec: Reconstruction, s: UiState, vm: LifeViewModel, modifier: Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("$letter, ${claims.size} item${if (claims.size == 1) "" else "s"}", fontWeight = FontWeight.Bold)
    claims.take(4).forEach { cl ->
        val sig = rec.signals.firstOrNull { it.id == cl.signalId } ?: return@forEach
        if (sig.modality == Modality.PHOTO) Thumb(sig.artifactId, vm, 80.dp)
        Text(cl.value.ifBlank { cl.topic }.trim().replace('\n', ' ').take(70), style = MaterialTheme.typography.bodyMedium)
        Soft("${sig.modality.name.lowercase()}, ${clockText(cl.span, vm.zone)}")
    }
    if (claims.size > 4) Soft("and ${claims.size - 4} more")
}
