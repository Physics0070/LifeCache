package dev.lifecache.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlin.math.*

@Composable
fun placeColours(): List<Color> = LocalPalette.current.let { p -> listOf(p.accent, p.second, p.good, p.unsure, Color(0xFF0E6E78), Color(0xFF4B5563)) }

/** Flat projection around the day's own centre; accurate enough at city scale and needs no map service. */
private class Projection(all: List<Geo>, private val w: Float, private val h: Float, pad: Float) {
    private val k = cos(Math.toRadians(all.map { it.lat }.average()))
    private val cx = (all.minOf { it.lon * k } + all.maxOf { it.lon * k }) / 2
    private val cy = (all.minOf { it.lat } + all.maxOf { it.lat }) / 2
    val scale = minOf((w - 2 * pad) / (all.maxOf { it.lon * k } - all.minOf { it.lon * k }).coerceAtLeast(2e-3), (h - 2 * pad) / (all.maxOf { it.lat } - all.minOf { it.lat }).coerceAtLeast(2e-3))
    val pixelsPerMetre get() = scale / 111_320.0
    fun at(g: Geo) = Offset((w / 2 + (g.lon * k - cx) * scale).toFloat(), (h / 2 - (g.lat - cy) * scale).toFloat())
}

private fun DrawScope.arrow(a: Offset, b: Offset, c: Color) {
    val m = (a + b) / 2f
    val len = hypot(b.x - a.x, b.y - a.y)
    if (len < 1f) return
    val u = (b - a) / len
    val s = 6.dp.toPx()
    drawPath(Path().apply {
        moveTo(m.x + u.x * s, m.y + u.y * s); lineTo(m.x - u.x * s - u.y * s * .8f, m.y - u.y * s + u.x * s * .8f); lineTo(m.x - u.x * s + u.y * s * .8f, m.y - u.y * s - u.x * s * .8f); close()
    }, c)
}

/** Draws the route. until limits it to what had happened by that moment, for replay. */
@Composable
fun RouteCanvas(d: DayReport, modifier: Modifier, interactive: Boolean, selected: String?, until: Long?, frame: ReplayFrame?, zoom: Float, pan: Offset, onTransform: (Float, Offset) -> Unit, onTap: (String) -> Unit) {
    val all = d.visits.map { it.geo } + d.legs.flatMap { it.path } + d.fixes.map { it.first }
    if (all.isEmpty()) return
    val p = LocalPalette.current
    val colours = placeColours()
    val names = d.visits.map { it.name }.distinct()
    fun colour(n: String) = colours[names.indexOf(n).coerceAtLeast(0) % colours.size]
    val measure = rememberTextMeasurer()
    val zoomNow by rememberUpdatedState(zoom)
    val panNow by rememberUpdatedState(pan)
    fun move(o: Offset, w: Float, h: Float) = Offset((o.x - w / 2) * zoomNow + w / 2 + panNow.x, (o.y - h / 2) * zoomNow + h / 2 + panNow.y)

    /** Overlapping markers are pushed apart; a thin line leads back to the true position. */
    fun markers(pr: Projection, w: Float, h: Float, room: Float): Map<String, Offset> {
        val first = d.visits.distinctBy { it.name }
        val pos = first.associate { it.name to move(pr.at(it.geo), w, h) }.toMutableMap()
        repeat(40) {
            for (i in first.indices) for (j in i + 1 until first.size) {
                val a = pos.getValue(first[i].name)
                val b = pos.getValue(first[j].name)
                val dist = hypot(a.x - b.x, a.y - b.y)
                if (dist >= room) continue
                val u = if (dist < 1f) Offset(1f, .4f * (j - i)) else (b - a) / dist
                pos[first[i].name] = a - u * ((room - dist) / 2)
                pos[first[j].name] = b + u * ((room - dist) / 2)
            }
        }
        return pos
    }
    Canvas(modifier.clipToBounds().semantics { contentDescription = "Route: " + d.visits.joinToString(", then ") { "${it.number} ${it.name}" } + ". The same stops are listed on this screen." }
        .then(if (interactive) Modifier.pointerInput(d) { detectTransformGestures { _, drag, z, _ -> onTransform(z, drag) } } else Modifier)
        .pointerInput(d) {
            detectTapGestures { t ->
                val pr = Projection(all, size.width.toFloat(), size.height.toFloat(), 44.dp.toPx())
                markers(pr, size.width.toFloat(), size.height.toFloat(), 62.dp.toPx()).minByOrNull { (_, o) -> hypot(o.x - t.x, o.y - t.y) }
                    ?.takeIf { (_, o) -> hypot(o.x - t.x, o.y - t.y) < 30.dp.toPx() }?.let { (n, _) -> onTap(d.visits.filter { it.name == n }.maxBy { it.dwell }.id) }
            }
        }) {
        val w = size.width
        val h = size.height
        val pr = Projection(all, w, h, 44.dp.toPx())
        fun at(g: Geo) = move(pr.at(g), w, h)
        val stepG = 48.dp.toPx() // a quiet grid gives scale to the empty ground
        var gx = panNow.x % stepG
        while (gx < w) { drawLine(p.line.copy(alpha = .45f), Offset(gx, 0f), Offset(gx, h), 1f); gx += stepG }
        var gy = panNow.y % stepG
        while (gy < h) { drawLine(p.line.copy(alpha = .45f), Offset(0f, gy), Offset(w, gy), 1f); gy += stepG }

        for (g in d.gaps.filter { until == null || it.start < until }) {
            val a = d.visits.lastOrNull { it.span.start <= g.start }
            val b = d.visits.firstOrNull { it.span.end >= g.end }
            if (a != null && b != null && a.name != b.name) drawLine(p.soft.copy(alpha = .7f), at(a.geo), at(b.geo), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 14f)))
        }
        d.legs.filter { until == null || it.span.start < until }.forEach { l ->
            // Samples far apart in space are an estimate of the path, so they are drawn lighter and dashed.
            l.path.zipWithNext().forEachIndexed { i, (a, b) ->
                val share = (i + 1f) / l.path.size
                if (until != null && l.span.start + ((l.span.end - l.span.start) * share).toLong() > until) return@forEachIndexed
                val far = haversine(a, b) > 600
                drawLine(p.ink.copy(alpha = if (far) .55f else .9f), at(a), at(b), 3.dp.toPx(), StrokeCap.Round, if (far) PathEffect.dashPathEffect(floatArrayOf(16f, 10f)) else null)
            }
            val mid = l.path.size / 2
            if (until == null && l.path.size > 2) arrow(at(l.path[mid - 1]), at(l.path[mid]), p.ink)
        }
        d.fixes.forEach { (g, _) -> val o = at(g); drawRect(p.second, o - Offset(4.dp.toPx(), 4.dp.toPx()), Size(8.dp.toPx(), 8.dp.toPx()), style = Stroke(2.dp.toPx())) }
        val pos = markers(pr, w, h, 62.dp.toPx())
        d.visits.filter { until == null || it.span.start <= until }.groupBy { it.name }.forEach { (n, vs) ->
            val c = pos.getValue(n)
            if (c.x !in -20f..w + 20f || c.y !in -20f..h + 20f) return@forEach
            val truth = at(vs.first().geo)
            val on = vs.any { it.id == selected } || frame?.visit?.name == n
            val rad = (if (on) 18 else 14).dp.toPx()
            if (hypot(c.x - truth.x, c.y - truth.y) > 4f) { drawLine(colour(n), truth, c, 1.5.dp.toPx()); drawCircle(colour(n), 4.dp.toPx(), truth) }
            if (on) drawCircle(colour(n).copy(alpha = .25f), rad * 1.7f, c)
            drawCircle(p.ground, rad + 2.dp.toPx(), c)
            drawCircle(colour(n), rad, c)
            val num = measure.measure(vs.joinToString(",") { "${it.number}" }, TextStyle(p.ground, (if (vs.size > 2) 10 else 13).sp, FontWeight.Bold))
            drawText(num, topLeft = c - Offset(num.size.width / 2f, num.size.height / 2f))
            val ends = listOfNotNull("start".takeIf { vs.any { it.number == 1 } }, "end".takeIf { vs.any { it.number == d.visits.size } })
            val lab = measure.measure(n.take(18) + if (ends.isEmpty()) "" else " (${ends.joinToString(", ")})", TextStyle(p.ink, 12.sp, FontWeight.Medium))
            val lx = (c.x - lab.size.width / 2).coerceIn(4f, (w - lab.size.width - 4).coerceAtLeast(4f))
            drawRect(p.raised.copy(alpha = .85f), Offset(lx - 4f, c.y + rad + 3f), Size(lab.size.width + 8f, lab.size.height.toFloat()))
            drawText(lab, topLeft = Offset(lx, c.y + rad + 3f))
        }
        frame?.geo?.let { g ->
            val o = at(g)
            drawCircle(p.accent.copy(alpha = .25f), 16.dp.toPx(), o)
            drawCircle(p.ink, 7.dp.toPx(), o, style = if (frame.seen == Seen.SAMPLED) androidx.compose.ui.graphics.drawscope.Fill else Stroke(3.dp.toPx()))
        }
        // Distance scale: the largest round length that fits a third of the width.
        val ppm = pr.pixelsPerMetre * zoomNow
        val len = listOf(5000, 2000, 1000, 500, 200, 100, 50, 20).firstOrNull { it * ppm < w / 3 } ?: 10
        val y = h - 14.dp.toPx()
        drawLine(p.ink, Offset(14.dp.toPx(), y), Offset(14.dp.toPx() + (len * ppm).toFloat(), y), 2.dp.toPx())
        drawText(measure.measure(if (len >= 1000) "${len / 1000} km" else "$len m", TextStyle(p.ink, 12.sp)), topLeft = Offset(14.dp.toPx(), y - 20.dp.toPx()))
        drawText(measure.measure("N ↑", TextStyle(p.soft, 12.sp)), topLeft = Offset(w - 34.dp.toPx(), y - 14.dp.toPx()))
    }
}

/** Full map with pinch, drag, buttons and a day replay. */
@Composable
fun MapScreen(s: UiState, vm: LifeViewModel, onBack: () -> Unit, onEvent: (String) -> Unit) {
    val d = s.day ?: return
    val r = s.rec ?: return
    val win = d.window
    val p = LocalPalette.current
    val calm = LocalCalm.current
    var zoom by remember(d.date) { mutableFloatStateOf(1f) }
    var pan by remember(d.date) { mutableStateOf(Offset.Zero) }
    var replay by rememberSaveable(d.date.toString()) { mutableStateOf(false) }
    var time by rememberSaveable(d.date.toString()) { mutableLongStateOf(win?.start ?: 0L) }
    var playing by remember { mutableStateOf(false) }
    var place by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(playing, calm) {
        if (!playing || win == null) return@LaunchedEffect
        if (time >= win.end) time = win.start
        if (calm) while (time < win.end) { kotlinx.coroutines.delay(500); time = (time + 10 * MIN).coerceAtMost(win.end) }
        else {
            var last = withFrameMillis { it }
            while (time < win.end) withFrameMillis { now -> time = (time + (now - last) * (win.end - win.start) / 24_000).coerceAtMost(win.end); last = now }
        }
        playing = false
    }
    val frame = if (replay && win != null) replayAt(r, d, time) else null
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = Gap.edge)) { Back("Life map", onBack) }
        Box(Modifier.weight(1f).fillMaxWidth().padding(Gap.s).clip(Corner).background(p.raised)) {
            RouteCanvas(d, Modifier.fillMaxSize(), true, place, if (replay) time else null, frame, zoom, pan,
                { z, drag -> zoom = (zoom * z).coerceIn(1f, 24f); pan += drag }, { place = it })
        }
        Column(Modifier.padding(Gap.edge, Gap.s), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (frame != null && win != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(clockText(Span(time, time), vm.zone), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.width(Gap.m))
                    when (frame.seen) {
                        Seen.SAMPLED -> StatusTag(Status.OBSERVED, frame.visit?.let { "At ${it.name}" } ?: "Recorded position")
                        Seen.ESTIMATED -> StatusTag(Status.INFERRED, frame.visit?.let { "At ${it.name}, between samples" } ?: "Estimated between samples")
                        Seen.MISSING -> StatusTag(Status.UNKNOWN, "Location not recorded")
                    }
                }
                Slider(time.toFloat() - win.start, { time = win.start + it.toLong(); playing = false }, valueRange = 0f..(win.end - win.start).toFloat(), modifier = Modifier.semantics { contentDescription = "Time of day" })
                frame.events.lastOrNull()?.let { e -> TextButton({ onEvent(e.id) }) { Text("${clockText(e.span, vm.zone)}  ${e.title}") } } ?: Spacer(Modifier.height(48.dp))
            } else Soft("Solid: recorded. Long dashes: estimated between distant samples. Dots: not recorded. Squares: geotagged photos. An offline sketch from real coordinates, without streets.")
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                fun scaleBy(f: Float) { val old = zoom; zoom = (zoom * f).coerceIn(1f, 24f); pan *= zoom / old }
                listOf("+" to "Zoom in", "−" to "Zoom out", "Fit" to "Show the whole day").forEach { (t, desc) ->
                    FilledTonalButton({ when (t) { "+" -> scaleBy(1.6f); "−" -> scaleBy(1 / 1.6f); else -> { zoom = 1f; pan = Offset.Zero } } },
                        Modifier.widthIn(min = 52.dp).heightIn(min = 48.dp).semantics { contentDescription = desc }, contentPadding = PaddingValues(8.dp)) { Text(t) }
                }
                if (win == null) return@FlowRow
                if (replay) Button({ playing = !playing }, Modifier.heightIn(min = 48.dp)) { Text(if (playing) "Pause" else "Play") }
                OutlinedButton({ replay = !replay; playing = false; time = win.start }, Modifier.heightIn(min = 48.dp)) { Text(if (replay) "Leave replay" else "Replay the day") }
            }
        }
    }
    d.visits.firstOrNull { it.id == place }?.let { PlaceSheet(it, vm, { e -> place = null; onEvent(e) }) { place = null } }
}
