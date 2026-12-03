package dev.lifecache.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lifecache.engine.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** link: how evidence relates to the leading reading (or to the event when there is no plan). */
private class Node(val id: String, val label: String, val link: Status, val word: String, val signalIds: List<String>)

private fun nodes(e: Event, st: Story?, rec: Reconstruction, open: String?): List<Node> {
    val top = st?.readings?.firstOrNull()
    val for_ = if (st != null) top?.supports.orEmpty() else e.supports
    val against = if (st != null) top?.contradicts.orEmpty() else e.contradicts
    val other = st?.readings.orEmpty().drop(1).flatMap { it.supports + it.contradicts }.filter { it !in for_ && it !in against }.distinct()
    val context = st?.unplaced.orEmpty()
    val byId = rec.signals.associateBy { it.id }
    val link = (for_.map { it to (Status.OBSERVED to "supports") } + against.map { it to (Status.CONFLICTING to "contradicts") } +
        other.map { it to (Status.INFERRED to "supports another reading") } + context.map { it to (Status.UNKNOWN to "unclear which event") }).distinctBy { it.first }.filter { it.first in byId }
    // Many items are grouped by kind and relation; opening a group shows its members. Order never depends on selection.
    val groups = link.groupBy { (id, l) -> byId.getValue(id).modality.name + "|" + l.second }
    return groups.toSortedMap().flatMap { (k, l) ->
        if (l.size > 1 && link.size > 7 && open != k) listOf(Node(k, "${l.size} ${k.substringBefore('|').lowercase()}s", l[0].second.first, l[0].second.second, l.map { it.first }))
        else l.map { (id, x) -> Node(id, byId.getValue(id).modality.name.lowercase().replaceFirstChar { c -> c.uppercase() }, x.first, x.second, listOf(id)) }
    }
}

@Composable
fun XRayScreen(eventId: String, s: UiState, vm: LifeViewModel, onBack: () -> Unit, onWhatIf: () -> Unit) {
    val rec = s.rec ?: return
    val e = rec.events.firstOrNull { it.id == eventId }
    val st = rec.stories.firstOrNull { it.eventId == eventId }
    var asList by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val effect by produceState<List<Contribution>?>(null, eventId, rec) { value = vm.contributions(eventId) }
    fun name(id: String) = rec.signals.firstOrNull { it.id == id }?.let { x -> s.artifacts.firstOrNull { it.id == x.artifactId }?.name ?: x.provenance } ?: id
    LazyColumn(contentPadding = PaddingValues(Gap.edge, Gap.s, Gap.edge, 32.dp), verticalArrangement = Arrangement.spacedBy(Gap.m)) {
        item { Back("Memory X-Ray", onBack) }
        if (e == null) { item { Text("This claim no longer exists with the current evidence.") }; return@LazyColumn }
        item {
            Text(st?.headline ?: e.title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            StatusTag(st?.status ?: e.status, st?.lifecycle ?: word(e))
            st?.readings?.firstOrNull()?.let { Soft("Links show the leading reading: ${it.title}, support ${it.score}.", Modifier.padding(top = 6.dp)) }
        }
        val ns = nodes(e, st, rec, group)
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Soft("${ns.sumOf { it.signalIds.size }} evidence items")
                TextButton({ asList = !asList }) { Text(if (asList) "Show as graph" else "Show as list") }
            }
            if (ns.isEmpty()) Soft("No evidence is connected to this. It is unknown.")
            else if (!asList) Graph(st?.topic ?: e.title, ns, chosen, { n -> if (n.signalIds.size > 1) group = n.id else chosen = n.id })
            else Column { ns.forEach { n -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { if (n.signalIds.size > 1) group = n.id else chosen = n.id }, verticalAlignment = Alignment.CenterVertically) { Text(if (n.signalIds.size > 1) n.label else name(n.id), Modifier.weight(1f)); StatusTag(n.link, n.word) } } }
            if (group != null) TextButton({ group = null; chosen = null }) { Text("Group again") }
        }
        ns.firstOrNull { it.id == chosen }?.let { n -> item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusTag(n.link, n.word.replaceFirstChar { it.uppercase() })
                effect?.firstOrNull { n.id == it.signalId || rec.signals.firstOrNull { x -> x.id == n.id }?.artifactId in it.artifactIds }?.let { Text("Without it: " + effectText(it), style = MaterialTheme.typography.bodyMedium) }
                SignalCard(n.id, rec, s, vm)
            }
        } }
        st?.let { story ->
            item { Heading("What is known, claim by claim"); Soft("Each claim has its own support. A strong one lends nothing to another.") }
            items(story.facets, key = { it.id }) { f -> FacetRow(f) }
            item { Heading("Possible readings"); Soft("Readings can overlap, so support does not add up to 100.") }
            items(story.readings) { r ->
                Column {
                    Text(r.title, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    SupportBar(r.score, LocalPalette.current.accent)
                    Soft("Support ${r.score}. ${r.supports.size} for, ${r.contradicts.size} against. ${r.why}", Modifier.padding(top = 4.dp))
                    Soft("Would help: ${r.wouldHelp}")
                }
            }
            if (story.unplaced.isNotEmpty()) item { Soft("${story.unplaced.size} statement(s) could be about this or another event, so they were attached to neither.") }
            item {
                Text(story.testimony?.let { "Your testimony: $it. It is recorded as your word, not as evidence." } ?: "Do you remember?")
                Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                    if (story.testimony == null) {
                        OutlinedButton({ vm.resolve(story.id, Choice.CORRECTION, "It happened") }, Modifier.heightIn(min = 48.dp)) { Text("It happened") }
                        OutlinedButton({ vm.resolve(story.id, Choice.CORRECTION, "It did not happen") }, Modifier.heightIn(min = 48.dp)) { Text("It did not") }
                    } else TextButton({ vm.undo(story.id) }) { Text("Undo") }
                }
            }
        }
        item {
            Button(onWhatIf, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("What if some of this were wrong?") }
            Heading("Which evidence matters most")
            Soft("Each item is removed in turn and the real engine runs again.")
            if (effect == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Gap.s))
        }
        items(effect.orEmpty().take(8)) { c -> Row(Modifier.fillMaxWidth()) { Text(name(c.signalId) + if (c.artifactIds.size > 1) " and its copy" else "", Modifier.weight(1f)); Soft(effectText(c)) } }
    }
}

private fun effectText(c: Contribution) = when { c.after == null -> "${c.before}, then gone"; c.after == c.before -> "no change"; else -> "${c.before} to ${c.after}" }

@Composable
fun FacetRow(f: Facet) = Column(Modifier.fillMaxWidth()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(f.text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        StatusTag(f.status, when (f.status) { Status.OBSERVED -> "Recorded"; Status.INFERRED -> "Supported"; Status.CONFLICTING -> "Disputed"; Status.UNKNOWN -> "Not established" })
    }
    Spacer(Modifier.height(6.dp))
    SupportBar(f.score, tone(f.status))
    Soft(f.why + (f.score?.let { " Support $it." } ?: ""), Modifier.padding(top = 4.dp))
    Soft(if (f.status == Status.UNKNOWN) "Would help: ${f.missing}" else f.limits)
}

@Composable
private fun Graph(centre: String, ns: List<Node>, chosen: String?, onTap: (Node) -> Unit) {
    val p = LocalPalette.current
    val calm = LocalCalm.current
    val grow by animateFloatAsState(1f, if (calm) snap() else tween(Motion.slow), label = "grow")
    BoxWithConstraints(Modifier.fillMaxWidth().height(350.dp).clip(Corner).background(p.raised)) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val node = 54.dp
        val px = with(LocalDensity.current) { node.toPx() }
        // Fixed angle per position in a sorted list, so nodes do not jump when one is selected.
        fun at(i: Int): Offset { val a = -PI / 2 + i * 2 * PI / ns.size; return Offset(w / 2 + (cos(a) * (w / 2 - px * .85f) * grow).toFloat(), h / 2 + (sin(a) * (h / 2 - px * .95f) * grow).toFloat()) }
        Canvas(Modifier.fillMaxSize()) {
            ns.forEachIndexed { i, n ->
                val c = when (n.link) { Status.OBSERVED -> p.good; Status.CONFLICTING -> p.bad; Status.INFERRED -> p.unsure; Status.UNKNOWN -> p.soft }
                drawLine(c, at(i), Offset(w / 2, h / 2), (if (n.id == chosen) 5 else 2.5f.toInt()).dp.toPx(), pathEffect = when (n.link) { Status.OBSERVED -> null; Status.CONFLICTING -> PathEffect.dashPathEffect(floatArrayOf(16f, 10f)); else -> PathEffect.dashPathEffect(floatArrayOf(4f, 10f)) })
            }
        }
        Box(Modifier.align(Alignment.Center).size(124.dp).clip(CircleShape).background(p.panel).border(1.5.dp, p.accent, CircleShape).padding(10.dp), contentAlignment = Alignment.Center) {
            Text(centre, textAlign = TextAlign.Center, fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        ns.forEachIndexed { i, n ->
            val o = at(i)
            val c = when (n.link) { Status.OBSERVED -> p.good; Status.CONFLICTING -> p.bad; Status.INFERRED -> p.unsure; Status.UNKNOWN -> p.soft }
            Box(Modifier.offset { IntOffset((o.x - px / 2).roundToInt(), (o.y - px / 2).roundToInt()) }.size(node).clip(CircleShape).background(if (n.id == chosen) c else p.panel).border(2.dp, c, CircleShape)
                .clickable(onClickLabel = "Show") { onTap(n) }.semantics { contentDescription = "${n.label}, ${n.word}" }, contentAlignment = Alignment.Center) {
                Text(n.label, fontSize = 10.sp, lineHeight = 11.sp, textAlign = TextAlign.Center, maxLines = 2, color = if (n.id == chosen) p.ground else p.ink)
            }
        }
    }
    Soft("Solid green supports. Red dashes contradict. Amber dots support another reading. Grey dots are unclear.", Modifier.padding(top = 6.dp))
}

@Composable
fun DiffScreen(s: UiState, vm: LifeViewModel, onBack: () -> Unit) {
    val b = vm.batches()
    var at by rememberSaveable { mutableIntStateOf(b.lastIndex) }
    val d by produceState<Pair<RealityDiff, Experiment>?>(null, s.rec, at) { value = null; value = vm.diff(at) }
    LazyColumn(contentPadding = PaddingValues(Gap.edge, Gap.s, Gap.edge, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Back("Reality Diff", onBack)
            Soft("What one import changed. Both versions are rebuilt from the evidence you had at the time, so nothing is overwritten.")
            Row(horizontalArrangement = Arrangement.spacedBy(Gap.s), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ at-- }, Modifier.heightIn(min = 48.dp), enabled = at > 1) { Text("Earlier") }
                Text("Import ${at + 1} of ${b.size}")
                OutlinedButton({ at++ }, Modifier.heightIn(min = 48.dp), enabled = at < b.lastIndex) { Text("Later") }
            }
            Heading("New evidence")
        }
        items(b.getOrNull(at).orEmpty().take(8)) { Text(it.name) }
        val x = d
        if (x == null) { item { LinearProgressIndicator(Modifier.fillMaxWidth()) }; return@LazyColumn }
        items(x.first.storyChanges) { (o, n) ->
            Panel(Modifier.fillMaxWidth()) { Soft("Before"); Text(o?.headline ?: "Not known"); Spacer(Modifier.height(8.dp)); Soft("Now"); Text(n?.headline ?: "No longer present", color = tone(n?.status ?: Status.UNKNOWN), style = MaterialTheme.typography.titleMedium) }
        }
        items(x.second.claims) { ChangeRow(it) }
        if (x.first.newConflicts.isNotEmpty()) item { Heading("New disagreements") }
        items(groupConflicts(x.first.newConflicts)) { StatusTag(Status.CONFLICTING, it.reason) }
        if (x.first.goneConflicts.isNotEmpty()) item { Heading("No longer in disagreement") }
        items(groupConflicts(x.first.goneConflicts)) { Text(it.reason) }
        s.rec?.stories?.filter { it.status != Status.INFERRED }?.takeIf { it.isNotEmpty() }?.let { l ->
            item { Heading("Still unresolved") }
            items(l) { Text(it.headline) }
        }
    }
}
