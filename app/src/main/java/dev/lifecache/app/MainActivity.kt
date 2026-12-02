package dev.lifecache.app

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { LifeTheme { App() } }
    }
}

@Composable
private fun App(vm: LifeViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var sub by rememberSaveable { mutableStateOf("") } // "", "conflicts", "whatif", "diff" or "xray:<event>"
    var event by rememberSaveable { mutableStateOf<String?>(null) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) { // recording never continues once the app is left
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) vm.stopRecording() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    if (!s.ready) return
    if (!s.onboarded) {
        Onboarding(onSample = { vm.finishOnboarding(); vm.loadSample() }, onOwn = { vm.finishOnboarding(); vm.setSample(false); tab = 3 })
        return
    }
    BackHandler(sub.isNotEmpty() || tab != 0 || s.answer != null) {
        when {
            sub.isNotEmpty() -> sub = ""
            tab == 2 && s.answer != null -> vm.closeAnswer()
            else -> tab = 0
        }
    }
    Scaffold(
        bottomBar = {
            NavigationBar {
                listOf("Today" to Icons.Default.Place, "Timeline" to Icons.AutoMirrored.Filled.List, "Explore" to Icons.Default.Search, "Vault" to Icons.Default.Lock).forEachIndexed { i, (t, ic) ->
                    NavigationBarItem(tab == i, { tab = i; sub = "" }, { Icon(ic, null) }, label = { Text(t, maxLines = 1, softWrap = false) })
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (s.sample) SampleBanner()
            if (s.recording) Surface(color = MaterialTheme.colorScheme.errorContainer) {
                Row(Modifier.fillMaxWidth().padding(20.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Recording location · ${s.samples} samples", Modifier.weight(1f))
                    TextButton({ vm.stopRecording() }) { Text("Stop") }
                }
            }
            s.busy?.let {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(it, Modifier.padding(20.dp, 8.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (s.removed.isNotEmpty() && sub != "whatif") Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(20.dp, 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Experiment: ${s.removed.size} source(s) ignored", Modifier.weight(1f))
                    TextButton({ vm.restore() }) { Text("Restore") }
                }
            }
            when {
                sub == "conflicts" -> ConflictScreen(s, vm) { sub = "" }
                sub == "whatif" -> WhatIfScreen(s, vm) { sub = "" }
                sub == "diff" -> DiffScreen(s, vm) { sub = "" }
                sub.startsWith("xray:") -> XRayScreen(sub.removePrefix("xray:"), s, vm, { sub = "" }) { sub = "whatif" }
                tab == 0 -> TodayScreen(s, vm, { tab = 3 }, { event = it }, { sub = "conflicts" })
                tab == 1 -> DayTimeline(s, vm, { sub = "conflicts" }, { sub = "whatif" }, { sub = "diff" }) { event = it }
                tab == 3 -> VaultScreen(s, vm)
                s.answer != null -> TimelineScreen(s, vm, { sub = "conflicts" }, { sub = "whatif" }) { sub = "xray:$it" }
                else -> AskScreen(s, vm, onImport = { tab = 3 })
            }
        }
    }
    s.rec?.events?.firstOrNull { it.id == event }?.let { EvidenceSheet(it, s, vm, { id -> event = null; sub = "xray:$id" }) { event = null } }
}

@Composable
private fun DayTimeline(s: UiState, vm: LifeViewModel, onConflicts: () -> Unit, onWhatIf: () -> Unit, onDiff: () -> Unit, onOpen: (String) -> Unit) {
    val d = s.day
    LazyColumn(contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 32.dp)) {
        item {
            Text(d?.date?.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM", java.util.Locale.ENGLISH)) ?: "Timeline", style = MaterialTheme.typography.headlineMedium)
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Evidence only", style = MaterialTheme.typography.titleMedium); Text("Hide everything LifeCache inferred", style = MaterialTheme.typography.bodySmall) }
                Switch(s.evidenceOnly, { vm.setEvidenceOnly(it) })
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onWhatIf, Modifier.heightIn(min = 48.dp)) { Text("What if?") }
                s.rec?.contradictions?.size?.takeIf { it > 0 }?.let { OutlinedButton(onConflicts, Modifier.heightIn(min = 48.dp)) { Text("$it conflicts") } }
                if (vm.lastBatch().isNotEmpty()) OutlinedButton(onDiff, Modifier.heightIn(min = 48.dp)) { Text("Reality Diff") }
            }
            if (d == null) Text("Nothing recorded yet.", Modifier.padding(vertical = 20.dp))
        }
        items(d?.events.orEmpty(), key = { it.id }) { e ->
            val snippet = e.claimIds.singleOrNull()?.takeIf { !e.isPlan && !it.contains(":AT:") }
                ?.let { id -> s.rec?.claims?.firstOrNull { it.id == id }?.value?.trim()?.replace('\n', ' ') }?.takeIf { it.isNotBlank() && it !in e.title }
            EventRow(e, snippet, vm.zone, s.evidenceOnly) { onOpen(e.id) }
        }
    }
}

@Composable
private fun Onboarding(onSample: () -> Unit, onOwn: () -> Unit) {
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Spacer(Modifier.height(48.dp))
        Text("LifeCache", style = MaterialTheme.typography.displaySmall)
        Text("Your memories, with receipts.", style = MaterialTheme.typography.headlineSmall)
        Text("Photos, calendar, location, chats and notes each hold part of a day. LifeCache lines them up and shows the evidence behind every line.")
        Text("It also shows what it is guessing, where sources disagree, and what nobody recorded.")
        Text("Everything is processed on this phone. The app has no internet permission.", color = MaterialTheme.colorScheme.primary)
        Button(onSample, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Explore a sample day") }
        OutlinedButton(onOwn, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Use my own files") }
        Text("The sample day is invented and always labelled.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SampleBanner() = Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
    Text("SAMPLE DATA · today is Thu 3 Dec 2026", Modifier.padding(24.dp, 8.dp), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
}

@Composable
private fun AskScreen(s: UiState, vm: LifeViewModel, onImport: () -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text("What do you want to remember?", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                q, { q = it }, Modifier.fillMaxWidth(), label = { Text("Ask about a day, place or event") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { vm.ask(q) }), singleLine = true,
            )
            Spacer(Modifier.height(10.dp))
            Button({ vm.ask(q) }, enabled = q.isNotBlank() && s.scoped.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Reconstruct") }
        }
        if (s.scoped.isEmpty()) item {
            Text("No evidence yet. Import a few files, or load the sample day.")
            TextButton(onImport) { Text("Import evidence") }
        } else {
            item { Heading("Try asking") }
            val samples = listOf(
                "What happened during my college presentation last Thursday?", "Where did I go last Thursday?", "Why does LifeCache think the presentation happened?",
                "How long was I at the cafe last Thursday?", "What was my longest stay last Thursday?", "Show all contradictions", "Which part of my day is missing?",
            )
            items((s.recent + samples).distinct()) { t ->
                Card({ q = t; vm.ask(t) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(t, Modifier.padding(16.dp)) }
            }
            s.rec?.let { r ->
                item {
                    Heading("On this device")
                    Text("${s.scoped.size} files  ·  ${r.signals.size} dated signals  ·  ${r.contradictions.size} disagreements  ·  ${r.undated.size} undated")
                }
                items(r.episodes.filter { it.signalIds.size > 1 }) { e -> Text("${clockText(e.span, vm.zone)}   ${e.title}") }
            }
        }
    }
}

@Composable
private fun VaultScreen(s: UiState, vm: LifeViewModel) {
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { vm.import(it) }
    val docs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.import(it) }
    val cal = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.importCalendar() else vm.note(ImportResult("Device calendar", false, "Permission denied. You can import an .ics file instead."))
    }
    val loc = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { g ->
        if (g[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.startRecording()
        else vm.note(ImportResult("Location recording", false, "Precise location was not granted. You can still import a GPX, CSV or JSON file."))
    }
    var confirm by remember { mutableStateOf(false) }
    val m = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Vault", style = MaterialTheme.typography.headlineMedium)
            Text("Your evidence, on this device. You choose each item; nothing is collected in the background.")
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, m, enabled = s.busy == null) { Text("Photos and screenshots") }
                OutlinedButton({ docs.launch(arrayOf("*/*")) }, m, enabled = s.busy == null) { Text("Files: GPX, CSV, JSON, ICS, chat, text") }
                OutlinedButton({ cal.launch(Manifest.permission.READ_CALENDAR) }, m, enabled = s.busy == null) { Text("Device calendar, last 30 days") }
                if (!s.recording) OutlinedButton({ loc.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }, m, enabled = s.busy == null) { Text("Record location while app is open") }
                else Button({ vm.stopRecording() }, m) { Text("Stop recording") }
                Text("Recording uses GPS only while LifeCache is open, and stops when you leave it.", style = MaterialTheme.typography.bodySmall)
                TextButton({ vm.loadSample() }, m, enabled = s.busy == null) { Text("Load sample day") }
                if (s.sample && s.scoped.isNotEmpty()) {
                    TextButton({ vm.addSampleUpdate() }, m, enabled = s.busy == null) { Text("Add late sample evidence") }
                    TextButton({ vm.resetSample() }, m, enabled = s.busy == null) { Text("Reset sample day") }
                }
                Text("The photo picker may hide location. Choosing the original through Files may keep it.", style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Heading("Show sample data")
                    Text("Sample and personal evidence never mix.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(s.sample, { vm.setSample(it) })
            }
        }
        if (s.results.isNotEmpty()) {
            item { Heading("Last import") }
            items(s.results) { r ->
                Text(
                    (if (r.ok) "Imported: " else "Not imported: ") + r.name + "\n" + r.message,
                    color = if (r.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                )
            }
        }
        item {
            Heading("Privacy facts")
            Fact("Internet permission", if (s.hasNetwork) "PRESENT" else "Absent in installed app")
            Fact("Processing", "On this device")
            Fact("Text recognition", "Bundled ML Kit model")
            Fact("Cloud backup", "Disabled")
            Fact("Stored files", "${s.artifacts.size}")
            Fact("Database", "${s.dbBytes / 1024} KB")
            Fact("Last reconstruction", "${s.recMs} ms")
            s.rec?.let { Fact("Duplicate signals", "${it.duplicates.size}") }
            Text("A content hash shows that a file has not changed since import. It does not prove the file is truthful.", style = MaterialTheme.typography.bodySmall)
        }
        item { Heading("Sources") }
        items(s.scoped, key = { it.id }) { a ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.name)
                    Text("${a.modality.lowercase()} · ${a.origin.lowercase()} · ${a.extraction} · ${a.millis} ms", style = MaterialTheme.typography.bodySmall)
                }
                TextButton({ vm.delete(a.id) }, enabled = s.busy == null) { Text("Delete") }
            }
        }
        item {
            OutlinedButton({ confirm = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = s.artifacts.isNotEmpty()) { Text("Delete everything") }
        }
        }
    if (confirm) AlertDialog(
        { confirm = false }, title = { Text("Delete everything?") },
        text = { Text("All imported copies, results and your decisions will be removed. This cannot be undone. Your originals are not touched.") },
        confirmButton = { TextButton({ confirm = false; vm.deleteAll() }) { Text("Delete everything") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Keep") } },
    )
}
