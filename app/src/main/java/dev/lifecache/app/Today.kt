package dev.lifecache.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lifecache.engine.*
import java.time.format.DateTimeFormatter
import java.util.Locale

fun coreState(s: UiState, day: DayReport?): CoreState {
    if (s.busy != null) return CoreState.WORKING
    val ids = day?.events?.map { it.id }?.toSet() ?: return CoreState.IDLE
    val st = s.rec?.stories.orEmpty().filter { it.eventId in ids }
    return when {
        st.any { it.status == Status.CONFLICTING } -> CoreState.CONFLICT
        st.isNotEmpty() && st.all { it.status == Status.UNKNOWN } -> CoreState.UNCERTAIN
        else -> CoreState.READY
    }
}

@Composable
fun TodayScreen(s: UiState, vm: LifeViewModel, onVault: () -> Unit, onOpen: (String) -> Unit, onStory: (String) -> Unit, onMap: () -> Unit, onGaps: () -> Unit) {
    val d = s.day
    if (d == null) {
        Column(Modifier.fillMaxSize().padding(Gap.l), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            LifeCore(if (s.busy != null) CoreState.WORKING else CoreState.IDLE, s.scoped.size, 180.dp)
            Spacer(Modifier.height(Gap.l))
            if (s.busy == null) {
                Text("Nothing recorded yet", style = MaterialTheme.typography.headlineMedium)
                Soft("Add evidence, or explore an invented sample day.", Modifier.padding(vertical = Gap.s))
                Button(onVault, Modifier.heightIn(min = 48.dp)) { Text("Add evidence") }
                TextButton({ vm.loadSample() }, Modifier.heightIn(min = 48.dp)) { Text("Explore the sample day") }
            } else Text(s.busy, style = MaterialTheme.typography.titleMedium)
        }
        return
    }
    val r = s.rec ?: return
    val ids = remember(d) { d.events.map { it.id }.toSet() }
    val stories = r.stories.filter { it.eventId in ids }
    val top = remember(d, r) { insights(r, d, zone = vm.zone) }
    val gaps = remember(d, r) { missing(r, d, vm.zone) }
    var itinerary by rememberSaveable { mutableStateOf(false) }
    val wide = LocalConfiguration.current.fontScale < 1.4f
    LazyColumn(contentPadding = PaddingValues(Gap.edge, Gap.s, Gap.edge, 32.dp), verticalArrangement = Arrangement.spacedBy(Gap.m)) {
        item {
            val i = s.days.indexOf(d.date)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Soft("Offline. Computed on this phone.")
                    Text(d.date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)), style = MaterialTheme.typography.headlineMedium)
                }
                IconButton({ vm.showDay(s.days[i - 1]) }, enabled = i > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous recorded day") }
                IconButton({ vm.showDay(s.days[i + 1]) }, enabled = i in 0 until s.days.lastIndex) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next recorded day") }
            }
        }
        item {
            val st = coreState(s, d)
            @Composable fun words() = Column {
                StatusTag(when (st) { CoreState.CONFLICT -> Status.CONFLICTING; CoreState.UNCERTAIN -> Status.UNKNOWN; else -> Status.OBSERVED }, when (st) { CoreState.CONFLICT -> "Sources disagree"; CoreState.UNCERTAIN -> "Not enough evidence"; CoreState.WORKING -> "Reconstructing"; else -> "Reconstructed" })
                Spacer(Modifier.height(6.dp))
                Text(top.firstOrNull()?.text ?: "Little is recorded for this day", style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.clickable(enabled = top.firstOrNull()?.eventId != null, onClickLabel = "Open") { top.firstOrNull()?.eventId?.let(onStory) })
                Soft("${r.signals.size} dated items, ${s.recMs} ms")
            }
            if (wide) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Gap.m)) { LifeCore(st, r.signals.size, 124.dp); words() }
            else Column { LifeCore(st, r.signals.size, 110.dp); words() }
        }
        item {
            val m = Modifier
            @Composable fun coverage(mod: Modifier) = Panel(mod, onMap) { Ring(d.coverage, Modifier.size(92.dp), "of the recorded window has location"); Spacer(Modifier.height(6.dp)); Soft("location coverage") }
            val places = "${d.visits.map { it.name }.distinct().size}"
            val events = d.events.count { !it.isPlan && it.status != Status.UNKNOWN && !it.id.startsWith("at:") }
            if (wide) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    coverage(m.weight(1f))
                    Column(m.weight(1.35f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Metric(if (d.window == null) "–" else places, "places", m.weight(1f), onMap); Metric("$events", "moments", m.weight(1f)) }
                        Metric(if (d.window == null) "not recorded" else distanceText(d.metres), "travelled", m.fillMaxWidth(), onMap)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Metric(if (d.window == null) "–" else durationText(d.stationary), "at places", m.weight(1.3f))
                    Metric(if (d.window == null) "–" else durationText(d.travel), "moving", m.weight(1.2f))
                    Metric("${gaps.size}", "unresolved", m.weight(1f), onGaps)
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                coverage(m.fillMaxWidth())
                listOf(places to "places", distanceText(d.metres) to "travelled", durationText(d.stationary) to "at places", durationText(d.travel) to "moving", "$events" to "moments").forEach { (v, l) -> Metric(v, l, m.fillMaxWidth()) }
                Metric("${gaps.size}", "unresolved", m.fillMaxWidth(), onGaps)
            }
        }
        if (d.window != null) item {
            Column(Modifier.clip(Corner).background(LocalPalette.current.raised)) {
                RouteCanvas(d, Modifier.fillMaxWidth().height(250.dp), false, null, null, null, 1f, Offset.Zero, { _, _ -> }, { onMap() })
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Soft("Offline sketch", Modifier.padding(start = 8.dp))
                    TextButton(onMap) { Text("Open map and replay") }
                }
            }
        }
        if (top.size > 1) {
            item { Heading("Worth knowing") }
            items(top.drop(1).take(3)) { i ->
                Text(i.text, Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(enabled = i.eventId != null) { i.eventId?.let(onStory) }, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (stories.isNotEmpty()) {
            item { Heading("Planned, and what the evidence says") }
            items(stories, key = { it.id }) { st -> StoryPanel(st, vm) { onStory(st.eventId) } }
        }
        item { Heading("The day in words"); Spacer(Modifier.height(6.dp)); Text(d.text, style = MaterialTheme.typography.bodyLarge) }
        if (d.window != null) item { TimeBar(d) }
        item {
            TextButton({ itinerary = !itinerary }, Modifier.heightIn(min = 48.dp)) { Text(if (itinerary) "Hide stop by stop" else "Show stop by stop") }
            AnimatedVisibility(itinerary) {
                Column {
                    (d.visits.map { Triple(it.span, "${it.number}. ${it.name}, ${durationText(it.dwell)} recorded", Status.OBSERVED) } +
                        d.legs.map { Triple(it.span, "Moving, about ${distanceText(it.metres)}", Status.INFERRED) } +
                        d.gaps.map { Triple(it, "Location not recorded", Status.UNKNOWN) }).sortedBy { it.first.start }.forEach { (sp, t, st) ->
                        Row(Modifier.padding(vertical = 6.dp)) {
                            Text(clockText(sp, vm.zone), Modifier.widthIn(min = 112.dp), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                            Text(t, color = if (st == Status.UNKNOWN) tone(st) else LocalPalette.current.ink)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StoryPanel(st: Story, vm: LifeViewModel, onClick: () -> Unit) = Panel(Modifier.fillMaxWidth(), onClick) {
    Soft("${clockText(st.span, vm.zone)}  ${st.topic}")
    Spacer(Modifier.height(4.dp))
    Text(st.headline, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    StatusTag(st.status, st.lifecycle + (st.testimony?.let { ". You said: $it" } ?: ""))
    val occ = st.facets.firstOrNull { it.type == "OCCURRENCE" }
    if (occ != null) { Spacer(Modifier.height(10.dp)); SupportBar(occ.score, tone(occ.status)); Soft(if (occ.score == null) "Whether it took place: not enough evidence" else "It took place: support ${occ.score}", Modifier.padding(top = 4.dp)) }
}

@Composable
private fun TimeBar(d: DayReport) {
    val p = LocalPalette.current
    val colours = placeColours()
    val names = d.visits.map { it.name }.distinct()
    val parts = d.byPlace().map { Triple(it.key, it.value, colours[names.indexOf(it.key) % colours.size]) } + listOf(Triple("Moving", d.travel, p.soft))
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Heading("How the recorded window was spent")
        Canvas(Modifier.fillMaxWidth().height(16.dp).clip(Corner).semantics { contentDescription = (parts.map { "${it.first} ${durationText(it.second)}" } + "Not recorded ${durationText(d.unobserved)}").joinToString() }) {
            var x = 0f
            parts.forEach { (_, ms, c) -> val w = ms.toFloat() / d.total * size.width; drawRect(c, Offset(x, 0f), Size((w - 2f).coerceAtLeast(1f), size.height)); x += w }
            drawRect(p.soft, Offset(x, 1f), Size((size.width - x).coerceAtLeast(0f), size.height - 2f), style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))))
        }
        (parts + Triple("Not recorded", d.unobserved, p.line)).filter { it.second > 0 }.forEach { (n, ms, c) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.padding(end = 8.dp).size(10.dp)) { drawCircle(c) }
                Text(n, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Soft("${durationText(ms)}, ${Math.round(ms * 100.0 / d.total)}%")
            }
        }
    }
}

@Composable
fun GapScreen(s: UiState, vm: LifeViewModel, onBack: () -> Unit, onStory: (String) -> Unit, onVault: () -> Unit) {
    val d = s.day ?: return
    val r = s.rec ?: return
    val g = remember(d, r) { missing(r, d, vm.zone) }
    LazyColumn(contentPadding = PaddingValues(Gap.edge, Gap.s, Gap.edge, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Back("What is missing", onBack); Soft("An honest gap is a result. Each one says what would settle it.", Modifier.padding(top = 6.dp)) }
        items(g) { x ->
            Panel(Modifier.fillMaxWidth(), if (x.kind == "STORY") ({ onStory(x.target) }) else null) {
                Text(x.title, style = MaterialTheme.typography.titleMedium)
                listOf("Known" to x.known, "Missing" to x.missing, "Why" to x.why, "Would help" to x.help).filter { it.second.isNotBlank() }.forEach { (k, v) ->
                    Row(Modifier.padding(top = 6.dp)) { Soft(k, Modifier.widthIn(min = 92.dp)); Text(v, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        item { OutlinedButton(onVault, Modifier.heightIn(min = 48.dp)) { Text("Add evidence") } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaceSheet(v: Visit, vm: LifeViewModel, onEvent: (String) -> Unit, onClose: () -> Unit) {
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalPalette.current.raised) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(Gap.l, 0.dp, Gap.l, 40.dp), verticalArrangement = Arrangement.spacedBy(Gap.s)) {
            Text(v.name, style = MaterialTheme.typography.headlineSmall)
            fun range(sp: Span) = if (sp.end - sp.start <= 5 * MIN) "about ${clockText(Span(sp.end, sp.end), vm.zone)}" else "between ${clockText(Span(sp.start, sp.start), vm.zone)} and ${clockText(Span(sp.end, sp.end), vm.zone)}"
            Fact("Arrived", if (v.arrival.start == v.arrival.end) "before recording began" else range(v.arrival))
            Fact("Left", if (v.departure.start == v.departure.end) "after recording ended" else range(v.departure))
            Fact("Recorded stay", durationText(v.dwell))
            Fact("Location accuracy", "within about ${v.geo.accuracyM.toInt()} m")
            Soft("Being here does not by itself show what happened here.")
            TextButton({ naming = true; name = "" }) { Text("Name this place") }
            Heading("During this stay")
            v.events.forEach { e ->
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onEvent(e.id) }) {
                    Text("${clockText(e.span, vm.zone)}  ${e.title}", fontWeight = FontWeight.Medium)
                    StatusTag(e.status, word(e) + (e.score?.let { ", support ${it.score}" } ?: ""))
                }
            }
        }
    }
    if (naming) AlertDialog({ naming = false }, title = { Text("Name this place") }, text = {
        Column {
            OutlinedTextField(name, { name = it.take(40) }, singleLine = true, label = { Text("Name") })
            Row { listOf("Home", "College", "Library").forEach { n -> TextButton({ name = n }) { Text(n) } } }
            Soft("A name is your label. It is not counted as evidence.")
        }
    }, confirmButton = { TextButton({ vm.label(v.geo, name.trim()); naming = false; onClose() }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton({ naming = false }) { Text("Cancel") } })
}
