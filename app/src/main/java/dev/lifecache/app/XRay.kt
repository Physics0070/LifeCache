package dev.lifecache.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lifecache.engine.*

private fun status(type: String) = when (type) {
    "SUPPORTS" -> Status.OBSERVED
    "CONTRADICTS" -> Status.CONFLICTING
    "INFERRED_FROM" -> Status.INFERRED
    else -> Status.UNKNOWN
}
private fun words(type: String) = when (type) {
    "SUPPORTS" -> "supports"; "CONTRADICTS" -> "contradicts"; "INFERRED_FROM" -> "inferred from"
    "OCCURRED_AT" -> "at"; else -> "then"
}

/** Evidence on the left, the claim on the right; line style and a word repeat what the colour says. */
@Composable
fun XRayScreen(eventId: String, s: UiState, vm: LifeViewModel, onBack: () -> Unit, onWhatIf: () -> Unit) {
    val rec = s.rec ?: return
    val e = rec.events.firstOrNull { it.id == eventId }
    val effect by produceState<List<Contribution>?>(null, eventId, rec) { value = vm.contributions(eventId) }
    LazyColumn(contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Back("Memory X-Ray", onBack) }
        if (e == null) { item { Text("This claim no longer exists with the current evidence.") }; return@LazyColumn }
        item {
            Text(e.title, style = MaterialTheme.typography.titleLarge)
            Text(word(e) + (e.score?.let { " · support ${it.score}/100" } ?: ""), color = tone(e.status), fontWeight = FontWeight.Bold)
        }
        val edges = xray(rec, eventId)
        item {
            val measure = rememberTextMeasurer()
            val ink = MaterialTheme.colorScheme.onSurface
            val colours = edges.associate { it.type to tone(status(it.type)) }
            fun name(id: String): String {
                val sig = rec.signals.firstOrNull { it.id == id }
                return sig?.let { x -> s.artifacts.firstOrNull { it.id == x.artifactId }?.name ?: x.provenance } ?: rec.events.firstOrNull { it.id == id }?.title ?: id
            }
            if (edges.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
                Canvas(Modifier.fillMaxWidth().height((edges.size * 58 + 24).dp).padding(12.dp)
                    .semantics { contentDescription = edges.joinToString(". ") { "${name(it.from)} ${words(it.type)} ${name(it.to)}" } }) {
                    val hub = Offset(size.width - 26.dp.toPx(), size.height / 2)
                    val step = size.height / edges.size
                    edges.forEachIndexed { i, g ->
                        val other = if (g.from == e.id) g.to else g.from
                        val y = step * (i + .5f)
                        val c = colours.getValue(g.type)
                        val lab = measure.measure(name(other), TextStyle(ink, 13.sp, FontWeight.Medium), TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = (size.width * .44f).toInt()))
                        val from = Offset(size.width * .46f, y)
                        drawLine(c, from, hub, 3.dp.toPx(), pathEffect = if (g.type == "SUPPORTS") null else PathEffect.dashPathEffect(if (g.type == "CONTRADICTS") floatArrayOf(4f, 8f) else floatArrayOf(14f, 10f)))
                        drawCircle(c, 5.dp.toPx(), from)
                        drawText(lab, topLeft = Offset(0f, y - lab.size.height))
                        drawText(measure.measure(words(g.type), TextStyle(c, 12.sp, FontWeight.Bold)), topLeft = Offset(0f, y))
                    }
                    drawCircle(ink, 20.dp.toPx(), hub)
                }
            } else Text("No evidence is connected to this: it is unknown.")
        }
        item {
            Button(onWhatIf, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("What if this were wrong?") }
            Heading("Which evidence matters most")
            rec.stories.firstOrNull { it.eventId == eventId }?.readings?.firstOrNull()?.let { Text("For the leading reading: ${it.title}", fontWeight = FontWeight.Medium) }
            Text("Each item is removed in turn and the real engine runs again.", style = MaterialTheme.typography.bodySmall)
            if (effect == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        items(effect.orEmpty()) { c ->
            val sig = rec.signals.firstOrNull { it.id == c.signalId }
            val n = s.artifacts.firstOrNull { it.id == sig?.artifactId }?.name ?: sig?.provenance ?: c.signalId
            Column(Modifier.fillMaxWidth()) {
                Text(n + if (c.artifactIds.size > 1) " and its copy" else "", fontWeight = FontWeight.Medium)
                Text(when {
                    c.after == null -> "Without it: this disappears"
                    c.after == c.before -> "Without it: no change"
                    else -> "Without it: ${c.before} to ${c.after}"
                }, color = tone(if (c.after == null) Status.CONFLICTING else if (c.after != c.before) Status.INFERRED else Status.UNKNOWN))
            }
        }
        rec.stories.firstOrNull { it.eventId == eventId }?.let { st ->
            item { Heading("Possible readings"); Text("Support for each reading. They can overlap, so they do not add up to 100.", style = MaterialTheme.typography.bodySmall) }
            items(st.readings) { r ->
                Column(Modifier.fillMaxWidth()) {
                    Text("${r.title}  ·  ${r.score}", style = MaterialTheme.typography.titleMedium)
                    Text("${r.why} ${r.supports.size} items for, ${r.contradicts.size} against.", style = MaterialTheme.typography.bodyMedium)
                    Text("Would help: ${r.wouldHelp}", style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                Text(st.testimony?.let { "Your testimony: $it. It is recorded as your word, not as evidence." } ?: "Do you remember?", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (st.testimony == null) {
                        OutlinedButton({ vm.resolve(st.id, Choice.CORRECTION, "It happened") }, Modifier.heightIn(min = 48.dp)) { Text("It happened") }
                        OutlinedButton({ vm.resolve(st.id, Choice.CORRECTION, "It did not happen") }, Modifier.heightIn(min = 48.dp)) { Text("It did not") }
                    } else TextButton({ vm.undo(st.id) }) { Text("Undo") }
                }
            }
        }
    }
}

@Composable
fun DiffScreen(s: UiState, vm: LifeViewModel, onBack: () -> Unit) {
    val d by produceState<RealityDiff?>(null, s.rec) { value = vm.lastDiff() }
    LazyColumn(contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Back("Reality Diff", onBack)
            Text("What changed when your latest import arrived. The earlier version is rebuilt from the earlier evidence, so nothing is overwritten.")
            Heading("New evidence")
        }
        items(vm.lastBatch()) { Text(it.name) }
        val x = d
        if (x == null) { item { LinearProgressIndicator(Modifier.fillMaxWidth()) }; return@LazyColumn }
        items(x.storyChanges) { (a, b) ->
            Column { Text("Before: ${a?.headline ?: "not known"}"); Text("Now: ${b?.headline ?: "no longer present"}", color = tone(b?.status ?: Status.UNKNOWN), fontWeight = FontWeight.Bold) }
        }
        if (x.newConflicts.isNotEmpty()) item { Heading("New disagreements") }
        items(x.newConflicts) { Text(it.reason, color = tone(Status.CONFLICTING)) }
        if (x.goneConflicts.isNotEmpty()) item { Heading("No longer in disagreement") }
        items(x.goneConflicts) { Text(it.reason) }
        item { Heading("${x.changes.size} claims changed") }
        items(x.changes.take(40)) { c ->
            fun t(e: Event?) = e?.let { word(it) + (it.score?.let { b -> " ${b.score}" } ?: "") + " " + clockText(it.span, vm.zone) } ?: "not present"
            Column { Text(c.title, fontWeight = FontWeight.Medium); Text("${t(c.before)}  →  ${t(c.after)}", style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
