package dev.lifecache.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lifecache.engine.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot

/** One colour per place, repeated on the map, the bar and the list. */
@Composable
private fun palette(): List<Color> = if (androidx.compose.foundation.isSystemInDarkTheme())
    listOf(Color(0xFF8ED1B5), Color(0xFF9DB7F5), Color(0xFFE9BC6B), Color(0xFFE3A0C2), Color(0xFFB7C97A), Color(0xFF8FC9DB))
else listOf(Color(0xFF1B4D3E), Color(0xFF2F4FA3), Color(0xFF8A5200), Color(0xFF8A2B5C), Color(0xFF52640F), Color(0xFF0F5F75))

@Composable
fun TodayScreen(s: UiState, vm: LifeViewModel, onImport: () -> Unit, onOpen: (String) -> Unit, onConflicts: () -> Unit) {
    val d = s.day
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    if (d == null) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Nothing recorded yet", style = MaterialTheme.typography.headlineMedium)
            Text("Import evidence, or explore the invented sample day.")
            Button(onImport, Modifier.heightIn(min = 48.dp)) { Text("Add evidence") }
            OutlinedButton({ vm.loadSample() }, Modifier.heightIn(min = 48.dp)) { Text("Explore the sample day") }
        }
        return
    }
    val colours = palette()
    val names = d.visits.map { it.name }.distinct()
    fun colour(n: String) = colours[names.indexOf(n).coerceAtLeast(0) % colours.size]
    LazyColumn(contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            val i = s.days.indexOf(d.date)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ vm.showDay(s.days[i - 1]) }, enabled = i > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous recorded day") }
                Text(d.date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                IconButton({ vm.showDay(s.days[i + 1]) }, enabled = i in 0 until s.days.lastIndex) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next recorded day") }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Figure("${names.size}", if (names.size == 1) "place" else "places")
                Figure(distanceText(d.metres), "travelled")
                Figure(durationText(d.stationary), "at places")
                Figure("${d.coverage}%", "recorded")
            }
        }
        if (d.window != null) item { DayMap(d, ::colour) { open = it } }
        item { Text(d.text, style = MaterialTheme.typography.bodyLarge) }
        if (d.window != null) item { TimeBar(d, ::colour) }
        if (s.rec?.stories.orEmpty().any { st -> d.events.any { it.id == st.eventId } }) {
            item { Heading("What the evidence says") }
            items(s.rec!!.stories.filter { st -> d.events.any { it.id == st.eventId } }, key = { it.id }) { st -> StoryRow(st) { onOpen(st.eventId) } }
        }
        item { Heading("Your day, stop by stop") }
        val rows: List<Pair<Long, Any>> = (d.visits.map { it.span.start to it } + d.gaps.map { it.start to it } + d.legs.map { it.span.start to it }).sortedBy { it.first }
        items(rows) { (_, r) ->
            when (r) {
                is Visit -> Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClickLabel = "Open place") { open = r.id }, verticalAlignment = Alignment.CenterVertically) {
                    Text(clockText(r.span, vm.zone).replace("–", "\n"), Modifier.widthIn(min = 62.dp), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                    Column(Modifier.weight(1f)) {
                        Text("${r.number}. ${r.name}", style = MaterialTheme.typography.titleMedium, color = colour(r.name))
                        Text("${durationText(r.dwell)} recorded · ${r.events.count { !it.id.startsWith("at:") }} events", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                is Leg -> Text("${clockText(r.span, vm.zone)}   moving, about ${distanceText(r.metres)}", style = MaterialTheme.typography.bodyMedium)
                is Span -> Text("${clockText(r, vm.zone)}   location not recorded", color = tone(Status.UNKNOWN), style = MaterialTheme.typography.bodyMedium)
            }
        }
        val tips = s.rec?.let { recovery(it) }.orEmpty()
        if (tips.isNotEmpty()) {
            item { Heading("Help LifeCache be more certain") }
            items(tips.take(5)) { t ->
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { if (t.kind == "CONFLICT") onConflicts() else if (t.kind == "STORY") onOpen(s.rec!!.stories.first { it.id == t.target }.eventId) else if (t.kind == "UNDATED") onImport() else onOpen(t.target) }) {
                    Text(t.title, fontWeight = FontWeight.Medium)
                    Text(t.why, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    d.visits.firstOrNull { it.id == open }?.let { PlaceSheet(it, s, vm, { e -> open = null; onOpen(e) }) { open = null } }
}

@Composable
private fun Figure(v: String, k: String) = Column(horizontalAlignment = Alignment.Start) {
    Text(v, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Text(k, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun StoryRow(st: Story, onClick: () -> Unit) = Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(vertical = 4.dp)) {
    Text(st.headline, style = MaterialTheme.typography.titleMedium)
    Text(when (st.status) { Status.INFERRED -> "Inferred"; Status.CONFLICTING -> "Sources disagree"; Status.OBSERVED -> "Recorded"; Status.UNKNOWN -> "Unknown" } +
        " · ${st.readings.size} possible reading${if (st.readings.size == 1) "" else "s"}" + (st.testimony?.let { " · you said: $it" } ?: ""),
        color = tone(st.status), style = MaterialTheme.typography.bodyMedium)
}

/** Schematic map from real coordinates, drawn on the phone. It has no streets because it downloads nothing. */
@Composable
private fun DayMap(d: DayReport, colour: (String) -> Color, onTap: (String) -> Unit) {
    val all = d.visits.map { it.geo } + d.legs.flatMap { it.path } + d.fixes.map { it.first }
    if (all.isEmpty()) return
    val measure = rememberTextMeasurer()
    val ink = MaterialTheme.colorScheme.onSurface
    val paper = MaterialTheme.colorScheme.surface
    val quiet = tone(Status.UNKNOWN)
    val density = LocalDensity.current
    val k = cos(Math.toRadians(all.map { it.lat }.average()))
    val minX = all.minOf { it.lon * k }; val maxX = all.maxOf { it.lon * k }
    val minY = all.minOf { it.lat }; val maxY = all.maxOf { it.lat }
    val pad = with(density) { 44.dp.toPx() }
    fun place(g: Geo, w: Float, h: Float): Offset {
        val sc = minOf((w - 2 * pad) / (maxX - minX).coerceAtLeast(1e-4), (h - 2 * pad) / (maxY - minY).coerceAtLeast(1e-4))
        return Offset((w / 2 + (g.lon * k - (minX + maxX) / 2) * sc).toFloat(), (h / 2 - (g.lat - (minY + maxY) / 2) * sc).toFloat())
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column {
            Canvas(Modifier.fillMaxWidth().height(260.dp)
                .semantics { contentDescription = "Route map: " + d.visits.joinToString(", then ") { "${it.number} ${it.name}" } + ". The same stops are listed below." }
                .pointerInput(d) {
                    detectTapGestures { t ->
                        d.visits.minByOrNull { v -> place(v.geo, size.width.toFloat(), size.height.toFloat()).let { hypot(it.x - t.x, it.y - t.y) } }
                            ?.takeIf { v -> place(v.geo, size.width.toFloat(), size.height.toFloat()).let { hypot(it.x - t.x, it.y - t.y) } < 36.dp.toPx() }?.let { onTap(it.id) }
                    }
                }) {
                fun p(g: Geo) = place(g, size.width, size.height)
                for (g in d.gaps) {
                    val a = d.visits.lastOrNull { it.span.start <= g.start }
                    val b = d.visits.firstOrNull { it.span.end >= g.end }
                    if (a != null && b != null) drawLine(quiet, p(a.geo), p(b.geo), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 10f)))
                }
                d.legs.forEach { l -> l.path.zipWithNext { a, b -> drawLine(ink, p(a), p(b), 3.dp.toPx(), StrokeCap.Round) } }
                d.fixes.forEach { (g, _) -> drawRect(ink, p(g) - Offset(4.dp.toPx(), 4.dp.toPx()), Size(8.dp.toPx(), 8.dp.toPx()), style = Stroke(2.dp.toPx())) }
                d.visits.groupBy { it.name }.forEach { (n, vs) ->
                    val c = p(vs.first().geo)
                    val r = 17.dp.toPx()
                    drawCircle(paper, r + 2.dp.toPx(), c)
                    drawCircle(colour(n), r, c)
                    val num = measure.measure(vs.joinToString(",") { "${it.number}" }, TextStyle(paper, if (vs.size > 2) 11.sp else 14.sp, FontWeight.Bold))
                    drawText(num, topLeft = c - Offset(num.size.width / 2f, num.size.height / 2f))
                    val lab = measure.measure(n.take(22), TextStyle(ink, 13.sp, FontWeight.Medium))
                    val x = (c.x - lab.size.width / 2).coerceIn(4f, (size.width - lab.size.width - 4).coerceAtLeast(4f))
                    drawText(lab, topLeft = Offset(x, if (c.y > size.height / 2) c.y + r + 2.dp.toPx() else c.y - r - lab.size.height - 2.dp.toPx()))
                }
            }
            Text("Solid: recorded path · dashed: not recorded · square: geotagged photo. Offline sketch, north up.",
                Modifier.padding(14.dp, 0.dp, 14.dp, 10.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TimeBar(d: DayReport, colour: (String) -> Color) {
    val travel = MaterialTheme.colorScheme.outline
    val none = tone(Status.UNKNOWN)
    val parts = d.byPlace().map { Triple(it.key, it.value, colour(it.key)) } + listOf(Triple("Travelling", d.travel, travel))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("How the recorded window was spent", style = MaterialTheme.typography.titleMedium)
        Canvas(Modifier.fillMaxWidth().height(18.dp).semantics { contentDescription = (parts.map { "${it.first} ${durationText(it.second)}" } + "Not recorded ${durationText(d.unobserved)}").joinToString() }) {
            var x = 0f
            parts.forEach { (_, ms, c) -> val w = ms.toFloat() / d.total * size.width; drawRect(c, Offset(x, 0f), Size(w, size.height)); x += w }
            drawRect(none, Offset(x, 1f), Size((size.width - x).coerceAtLeast(0f), size.height - 2f), style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))))
        }
        (parts + Triple("Not recorded", d.unobserved, none)).filter { it.second > 0 }.forEach { (n, ms, c) ->
            Row {
                Canvas(Modifier.padding(top = 5.dp, end = 8.dp).size(10.dp)) { drawRect(c) }
                Text(n, Modifier.weight(1f))
                Text("${durationText(ms)} · ${Math.round(ms * 100.0 / d.total)}%")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaceSheet(v: Visit, s: UiState, vm: LifeViewModel, onEvent: (String) -> Unit, onClose: () -> Unit) {
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp, 0.dp, 24.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(v.name, style = MaterialTheme.typography.headlineSmall)
            fun range(sp: Span) = if (sp.end - sp.start <= 5 * MIN) "about ${clockText(Span(sp.end, sp.end), vm.zone)}" else "between ${clockText(Span(sp.start, sp.start), vm.zone)} and ${clockText(Span(sp.end, sp.end), vm.zone)}"
            Fact("Arrived", if (v.arrival.start == v.arrival.end) "before recording began" else range(v.arrival))
            Fact("Left", if (v.departure.start == v.departure.end) "after recording ended" else range(v.departure))
            Fact("Recorded stay", durationText(v.dwell))
            Fact("Location accuracy", "within about ${v.geo.accuracyM.toInt()} m")
            Text("Being here does not by itself show what happened here.", style = MaterialTheme.typography.bodySmall)
            TextButton({ naming = true; name = "" }) { Text("Name this place") }
            Heading("During this stay")
            v.events.forEach { e ->
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onEvent(e.id) }) {
                    Text("${clockText(e.span, vm.zone)}  ${e.title}", fontWeight = FontWeight.Medium)
                    Text(word(e) + (e.score?.let { " · support ${it.score}" } ?: ""), color = tone(e.status), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    if (naming) AlertDialog({ naming = false }, title = { Text("Name this place") }, text = {
        Column {
            OutlinedTextField(name, { name = it.take(40) }, singleLine = true, label = { Text("Name") })
            Row { listOf("Home", "College", "Library").forEach { n -> TextButton({ name = n }) { Text(n) } } }
            Text("A name is your label. It is not counted as evidence.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton({ vm.label(v.geo, name.trim()); naming = false; onClose() }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton({ naming = false }) { Text("Cancel") } })
}
