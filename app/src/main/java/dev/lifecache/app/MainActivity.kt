package dev.lifecache.app

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.lifecache.engine.Status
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT), androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        setContent { LifeTheme { App() } }
    }

    @Deprecated("Needed for the device-credential screen on Android 8 and 9")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        AppLock.result(requestCode, resultCode == RESULT_OK)
    }
}

@Composable
private fun App(vm: LifeViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var sub by rememberSaveable { mutableStateOf(listOf<String>()) } // a small back stack: conflicts, lab, diff, map, gaps, xray:<event>
    var event by rememberSaveable { mutableStateOf<String?>(null) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) { // recording never continues once the app is left
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) { vm.stopRecording(); vm.lockNow() } }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val act = LocalContext.current as android.app.Activity
    LaunchedEffect(s.lockOn) { // with the lock on, the app's screens are hidden from screenshots and the recent-apps view
        if (s.lockOn) act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }
    if (!s.ready) return
    if (s.locked) {
        // If the phone's own screen lock was removed, there is nothing to check against; turn the app lock off rather than lock the user out.
        if (!AppLock.available(act)) { LaunchedEffect(Unit) { vm.setLock(false) }; return }
        LockScreen(s.lockNote) { AppLock.ask(act, vm::unlocked) { vm.lockNote(it) } }
        return
    }
    if (!s.onboarded) {
        Onboarding(onSample = { vm.finishOnboarding(); vm.loadSample() }, onOwn = { vm.finishOnboarding(); vm.setSample(false); tab = 3 })
        return
    }
    fun go(x: String) { sub = sub + x }
    fun back() { sub = sub.dropLast(1) }
    fun story(id: String) = go("xray:$id")
    BackHandler(sub.isNotEmpty() || tab != 0) { if (sub.isNotEmpty()) back() else if (tab == 2 && s.turns.isNotEmpty()) vm.clearTurns() else tab = 0 }
    val calm = LocalCalm.current
    Scaffold(
        containerColor = LocalPalette.current.ground,
        bottomBar = {
            NavigationBar(containerColor = LocalPalette.current.raised) {
                listOf("Today" to Icons.Default.Place, "Timeline" to Icons.AutoMirrored.Filled.List, "Ask" to Icons.Default.Search, "Vault" to Icons.Default.Lock).forEachIndexed { i, (t, ic) ->
                    NavigationBarItem(tab == i, { tab = i; sub = emptyList() }, { Icon(ic, null) }, label = { Text(t, maxLines = 1, softWrap = false, fontSize = (12 / maxOf(1f, androidx.compose.ui.platform.LocalConfiguration.current.fontScale / 1.4f)).sp) })
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (s.sample) SampleBanner()
            if (s.recording) Row(Modifier.fillMaxWidth().padding(Gap.edge, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusTag(Status.CONFLICTING, "Recording location, ${s.samples} samples", Modifier.weight(1f))
                TextButton({ vm.stopRecording() }) { Text("Stop") }
            }
            s.busy?.let { b -> LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = b }) }
            if (s.removed.isNotEmpty() && sub.lastOrNull() != "lab") Row(Modifier.fillMaxWidth().padding(Gap.edge, 2.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusTag(Status.INFERRED, "Experiment: ${s.removed.size} source(s) ignored", Modifier.weight(1f))
                TextButton({ vm.restore() }) { Text("Restore") }
            }
            val screen = sub.lastOrNull() ?: "tab$tab"
            AnimatedContent(screen, transitionSpec = { if (calm) EnterTransition.None togetherWith ExitTransition.None else fadeIn(tween(Motion.normal)) togetherWith fadeOut(tween(Motion.quick)) }, label = "screen") { at ->
                when {
                    at == "conflicts" -> ConflictScreen(s, vm, ::back)
                    at == "lab" -> LabScreen(s, vm, ::back)
                    at == "diff" -> DiffScreen(s, vm, ::back)
                    at == "map" -> MapScreen(s, vm, ::back) { event = it }
                    at == "gaps" -> GapScreen(s, vm, ::back, ::story) { sub = emptyList(); tab = 3 }
                    at.startsWith("xray:") -> XRayScreen(at.removePrefix("xray:"), s, vm, ::back) { go("lab") }
                    at == "tab0" -> TodayScreen(s, vm, { tab = 3 }, { event = it }, ::story, { go("map") }, { go("gaps") })
                    at == "tab1" -> StreamScreen(s, vm, { go("conflicts") }, { go("lab") }, { go("diff") }, { event = it }, ::story)
                    at == "tab2" -> AskScreen(s, vm, { id -> if (s.rec?.stories?.any { it.eventId == id } == true) story(id) else event = id }) { a, id ->
                        when (a) { "XRAY" -> id?.let(::story); "WHATIF" -> go("lab"); "CONFLICTS" -> go("conflicts"); "MAP" -> go("map"); "GAPS" -> go("gaps"); "DIFF" -> if (vm.batches().size > 1) go("diff"); "TIMELINE" -> tab = 1 }
                    }
                    else -> VaultScreen(s, vm)
                }
            }
        }
    }
    s.rec?.events?.firstOrNull { it.id == event }?.let { EvidenceSheet(it, s, vm, { id -> event = null; story(id) }) { event = null } }
}

@Composable
private fun Onboarding(onSample: () -> Unit, onOwn: () -> Unit) {
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        LifeCore(CoreState.IDLE, 9, 190.dp, Modifier.align(Alignment.CenterHorizontally))
        Text("LifeCache", style = MaterialTheme.typography.displaySmall)
        Text("Your memories, with receipts.", style = MaterialTheme.typography.headlineSmall, color = LocalPalette.current.accent)
        Text("LifeCache doesn't just tell you what happened. It shows what supports that conclusion, what contradicts it, and what changes when the evidence changes.", style = MaterialTheme.typography.bodyLarge)
        Soft("Everything is processed on this phone. The app has no internet permission.")
        Button(onSample, Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Explore a sample day") }
        OutlinedButton(onOwn, Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Use my own files") }
        Soft("The sample day is invented and always labelled.")
    }
}

@Composable
private fun LockScreen(note: String?, onUnlock: () -> Unit) {
    LaunchedEffect(Unit) { onUnlock() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        LifeCore(CoreState.IDLE, 9, 170.dp)
        Spacer(Modifier.height(Gap.l))
        Text("LifeCache is locked", style = MaterialTheme.typography.headlineMedium)
        Soft("Unlock with your fingerprint or screen lock.", Modifier.padding(top = Gap.s))
        note?.let { Soft(it, Modifier.padding(top = Gap.s)) }
        Spacer(Modifier.height(Gap.l))
        Button(onUnlock, Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text("Unlock") }
    }
}

@Composable
private fun SampleBanner() = Row(Modifier.fillMaxWidth().padding(Gap.edge, 8.dp, Gap.edge, 0.dp), horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
    Chip("Sample day, invented", LocalPalette.current.second)
    Chip("Today is Thu 3 Dec 2026", LocalPalette.current.soft)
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
            val act = LocalContext.current as android.app.Activity
            val can = AppLock.available(act)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Heading("App lock")
                    Text(if (can) "Ask for your fingerprint or screen lock when LifeCache opens. Android checks it; LifeCache never sees it." else "Set a screen lock in Android settings first. LifeCache uses the phone's own lock and has no password of its own.", style = MaterialTheme.typography.bodySmall)
                }
                // Turning the lock on needs one successful unlock, so it cannot be enabled by someone who does not know the phone's lock.
                Switch(s.lockOn, { on -> if (on) AppLock.ask(act, { vm.setLock(true) }) { vm.note(ImportResult("App lock", false, it)) } else vm.setLock(false) }, enabled = can || s.lockOn,
                    modifier = Modifier.semantics { contentDescription = "App lock" })
            }
        }
        item {
            Heading("Privacy facts")
            Fact("Internet permission", if (s.hasNetwork) "PRESENT" else "Absent in installed app")
            Fact("Processing", "On this device")
            Fact("App lock", if (s.lockOn) "On, uses Android authentication" else "Off")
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
