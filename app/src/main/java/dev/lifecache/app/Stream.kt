package dev.lifecache.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lifecache.engine.*
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun StreamScreen(s: UiState, vm: LifeViewModel, onConflicts: () -> Unit, onLab: () -> Unit, onDiff: () -> Unit, onOpen: (String) -> Unit, onStory: (String) -> Unit) {
    val d = s.day
    val r = s.rec
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var type by rememberSaveable { mutableStateOf<String?>(null) }
    var place by rememberSaveable { mutableStateOf<String?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val mods = remember(r) { r?.signals?.associate { it.id to it }.orEmpty() }
    val hours = remember(d, r, status, type, place, s.evidenceOnly) {
        d?.events.orEmpty().filter { e ->
            (status == null || e.status.name == status) && (type == null || e.supports.any { mods[it]?.modality?.name == type }) &&
                (place == null || d!!.visits.any { it.name == place && it.span.overlaps(e.span) }) && !(s.evidenceOnly && e.status == Status.INFERRED)
        }.groupBy { Instant.ofEpochMilli(it.span.start).atZone(vm.zone).hour }
    }
    LazyColumn(contentPadding = PaddingValues(Gap.edge, 12.dp, Gap.edge, 32.dp)) {
        item {
            Text("Timeline", style = MaterialTheme.typography.headlineMedium)
            Soft(d?.date?.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH)) ?: "Nothing recorded yet")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 14.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                Button(onLab, Modifier.heightIn(min = 48.dp)) { Text("What if?") }
                remember(r) { groupConflicts(r?.contradictions.orEmpty()).size }.takeIf { it > 0 }?.let { OutlinedButton(onConflicts, Modifier.heightIn(min = 48.dp)) { Text("$it conflict${if (it == 1) "" else "s"}") } }
                if (vm.batches().size > 1) OutlinedButton(onDiff, Modifier.heightIn(min = 48.dp)) { Text("Reality Diff") }
            }
            Panel(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Evidence only", style = MaterialTheme.typography.titleMedium); Soft("Hide everything LifeCache inferred") }
                    Switch(s.evidenceOnly, { vm.setEvidenceOnly(it) }, Modifier.semantics { contentDescription = "Evidence only" })
                }
                Eyebrow("Filter", Modifier.padding(top = 12.dp, bottom = 4.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                    Status.entries.forEach { st -> FilterChip(status == st.name, { status = if (status == st.name) null else st.name }, { Text(when (st) { Status.OBSERVED -> "Recorded"; Status.INFERRED -> "Inferred"; Status.CONFLICTING -> "Disputed"; Status.UNKNOWN -> "Unknown" }) }) }
                    mods.values.map { it.modality.name }.distinct().sorted().forEach { m -> FilterChip(type == m, { type = if (type == m) null else m }, { Text(m.lowercase()) }) }
                    d?.visits.orEmpty().map { it.name }.distinct().forEach { n -> FilterChip(place == n, { place = if (place == n) null else n }, { Text(n) }) }
                }
            }
            if (d != null && hours.isEmpty()) Soft("Nothing matches these filters.", Modifier.padding(vertical = Gap.l))
        }
        hours.toSortedMap().forEach { (h, list) ->
            item(key = "h$h") {
                val where = d?.visits?.firstOrNull { v -> list.any { it.span.overlaps(v.span) } }?.name
                Row(Modifier.padding(top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chip("%02d:00".format(Locale.ROOT, h))
                    where?.let { Text("  $it", style = MaterialTheme.typography.titleMedium) }
                }
            }
            items(list, key = { it.id }) { e ->
                MemoryRow(e, s, vm, mods, open == e.id, { open = if (open == e.id) null else e.id }, { if (e.isPlan) onStory(e.id) else onOpen(e.id) })
            }
        }
    }
}

@Composable
private fun MemoryRow(e: Event, s: UiState, vm: LifeViewModel, mods: Map<String, Signal>, open: Boolean, onToggle: () -> Unit, onDetail: () -> Unit) {
    val c = tone(e.status)
    val calm = LocalCalm.current
    val story = s.rec?.stories?.firstOrNull { it.eventId == e.id }
    val sig = e.supports.firstNotNullOfOrNull { mods[it] }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clickable(onClickLabel = if (open) "Collapse" else "Expand", onClick = onToggle)) {
        Text(clockText(Span(e.span.start, e.span.start), vm.zone), Modifier.widthIn(min = 54.dp).padding(top = 10.dp), fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = LocalPalette.current.soft)
        Canvas(Modifier.width(22.dp).fillMaxHeight()) {
            val x = size.width / 2
            val y = 18.dp.toPx()
            drawLine(c.copy(alpha = .5f), Offset(x, 0f), Offset(x, size.height), 2.dp.toPx(), pathEffect = when (e.status) { Status.INFERRED -> PathEffect.dashPathEffect(floatArrayOf(10f, 8f)); Status.UNKNOWN -> PathEffect.dashPathEffect(floatArrayOf(3f, 9f)); else -> null })
            if (e.status == Status.CONFLICTING) drawLine(c.copy(alpha = .5f), Offset(x + 5.dp.toPx(), 0f), Offset(x + 5.dp.toPx(), size.height), 2.dp.toPx())
            if (e.status != Status.UNKNOWN) drawCircle(c, 5.dp.toPx(), Offset(x, y))
        }
        Column(Modifier.weight(1f).padding(8.dp, 8.dp, 0.dp, 12.dp).then(if (calm) Modifier else Modifier.animateContentSize())) {
            Text(if (e.status == Status.UNKNOWN) "Nothing was recorded, ${durationText(e.span.end - e.span.start)}" else e.title, style = MaterialTheme.typography.titleMedium, color = if (e.status == Status.UNKNOWN) LocalPalette.current.soft else LocalPalette.current.ink)
            StatusTag(story?.status ?: e.status, story?.lifecycle ?: word(e))
            if (sig != null && (sig.modality == Modality.PHOTO || sig.modality == Modality.SCREENSHOT) && !e.id.startsWith("at:")) { Spacer(Modifier.height(6.dp)); Thumb(sig.artifactId, vm, 96.dp) }
            else if (sig != null && sig.text.isNotBlank() && !e.isPlan && !e.id.startsWith("at:") && sig.text !in e.title) Text(sig.text.trim().replace('\n', ' '), style = MaterialTheme.typography.bodyMedium, maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis)
            AnimatedVisibility(open) {
                Column(Modifier.padding(top = Gap.s), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Soft(story?.headline ?: e.explanation)
                    e.score?.let { SupportBar(it.score, c); Soft("Support ${it.score} of 100, ${e.supports.size} item${if (e.supports.size == 1) "" else "s"}" + if (e.contradicts.isEmpty()) "" else ", ${e.contradicts.size} against") }
                    TextButton(onDetail, contentPadding = PaddingValues(0.dp)) { Text(if (e.isPlan) "Open Memory X-Ray" else "Open evidence") }
                }
            }
        }
    }
}
