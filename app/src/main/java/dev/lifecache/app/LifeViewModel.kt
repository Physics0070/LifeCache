package dev.lifecache.app

import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.lifecache.engine.*
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class UiState(
    val ready: Boolean = false, val onboarded: Boolean = false, val sample: Boolean = true,
    val artifacts: List<ArtifactRow> = emptyList(), val rec: Reconstruction? = null, val recMs: Long = 0,
    val turns: List<Turn> = emptyList(), val experiment: Experiment? = null,
    val evidenceOnly: Boolean = false, val removed: Set<String> = emptySet(),
    val days: List<java.time.LocalDate> = emptyList(), val day: DayReport? = null,
    val recording: Boolean = false, val samples: Int = 0, val busy: String? = null, val results: List<ImportResult> = emptyList(), val dbBytes: Long = 0, val hasNetwork: Boolean = false,
    val lockOn: Boolean = false, val locked: Boolean = false, val lockNote: String? = null,
) {
    val scoped get() = artifacts.filter { (it.origin == Origin.SAMPLE.name) == sample }
}

class LifeViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = LifeDb.get(app).dao()
    private val importer = Importer(app, dao)
    private val prefs = app.getSharedPreferences("ui", 0)
    private val lock = Mutex()
    private var labels = emptyList<Waypoint>()
    private val tracker: Tracker = Tracker(app) { n -> _s.update { it.copy(samples = n, recording = isRecording()) } }
    private fun isRecording(): Boolean = tracker.running
    private var signals = emptyList<Signal>()
    private var assertions = emptyList<UserAssertion>()
    private val _s = MutableStateFlow(UiState())
    val state = _s.asStateFlow()

    val zone: ZoneId get() = if (_s.value.sample) ZoneId.of("Asia/Kolkata") else ZoneId.systemDefault()
    val clock: Clock get() = if (_s.value.sample) Clock.fixed(Instant.parse("2026-12-03T06:30:00Z"), zone) else Clock.system(zone)
    private val origin get() = if (_s.value.sample) "SAMPLE" else "REAL"

    init {
        _s.update { it.copy(sample = prefs.getBoolean("sample", true), onboarded = prefs.getBoolean("onboarded", false)).let { s -> prefs.getBoolean("lock", false).let { l -> s.copy(lockOn = l, locked = l) } } }
        work(null) {}
    }

    fun file(id: String): File = importer.file(id)
    /** The lock only changes what is shown; it is a user choice, never evidence. */
    fun setLock(on: Boolean) { prefs.edit().putBoolean("lock", on).apply(); _s.update { it.copy(lockOn = on, locked = false, lockNote = null) } }
    fun lockNow() { _s.update { if (it.lockOn) it.copy(locked = true) else it } }
    fun unlocked() { _s.update { it.copy(locked = false, lockNote = null) } }
    fun lockNote(t: String?) { _s.update { it.copy(lockNote = t) } }
    fun finishOnboarding() { prefs.edit().putBoolean("onboarded", true).apply(); _s.update { it.copy(onboarded = true) } }

    /** All writes run one at a time, then everything shown is recomputed from stored evidence. */
    private fun work(label: String?, block: suspend () -> Unit) = viewModelScope.launch {
        lock.withLock {
            _s.update { it.copy(busy = label) }
            try { block() } finally { refresh(); _s.update { it.copy(busy = null, ready = true) } }
        }
    }

    private suspend fun refresh() = withContext(Dispatchers.Default) {
        val st = _s.value
        signals = dao.signals(st.sample).map { it.toSignal() }
        assertions = dao.assertions(origin).map { UserAssertion(it.contradictionId, Choice.valueOf(it.choice), it.note) }
        labels = dao.labels(origin).map { Waypoint(it.name, Geo(it.lat, it.lon)) }
        val arts = dao.artifacts()
        val t0 = System.nanoTime()
        val removed = st.removed intersect arts.map { it.id }.toSet()
        val full = reconstruct(signals, assertions, labels = labels)
        val rec = if (removed.isEmpty()) full else reconstruct(signals, assertions, removed, labels = labels)
        val experiment = if (removed.isEmpty()) null else compare(full, rec)
        val ms = (System.nanoTime() - t0) / 1_000_000
        val ctx = getApplication<Application>()
        val db = ctx.getDatabasePath("life.db").parentFile?.listFiles()?.filter { it.name.startsWith("life.db") }?.sumOf { it.length() } ?: 0
        val net = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
            .contains("android.permission.INTERNET")
        val days = daysIn(rec, zone)
        val date = st.day?.date?.takeIf { it in days } ?: days.lastOrNull()
        val report = date?.let { dayReport(rec, it, zone) }
        _s.update {
            it.copy(days = days, day = report, artifacts = arts, rec = rec, recMs = ms, experiment = experiment, removed = removed, dbBytes = db, hasNetwork = net)
        }
    }

    /** The plan discussed last lets a short follow-up such as "why?" make sense. */
    fun ask(q: String) = viewModelScope.launch(Dispatchers.Default) {
        val rec = _s.value.rec ?: return@launch
        val a = respond(q, rec, clock, zone, _s.value.turns.lastOrNull()?.answer?.topicEventId)
        _s.update { it.copy(turns = (it.turns + Turn(q, a)).takeLast(20)) }
    }
    fun clearTurns() = _s.update { it.copy(turns = emptyList()) }
    fun setEvidenceOnly(on: Boolean) = _s.update { it.copy(evidenceOnly = on) }
    fun setSample(on: Boolean) {
        prefs.edit().putBoolean("sample", on).apply()
        _s.update { it.copy(sample = on, day = null, turns = emptyList(), removed = emptySet(), results = emptyList()) }
        work(null) {}
    }
    fun loadSample() {
        if (!_s.value.sample) setSample(true)
        work("Reading sample files on this device") { importer.newBatch(); val r = importer.importSample(); _s.update { it.copy(results = r) } }
    }
    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (_s.value.sample) setSample(false)
        work("Importing ${uris.size} file${if (uris.size == 1) "" else "s"}") {
            importer.newBatch()
            val r = uris.map { importer.importUri(it) }
            _s.update { it.copy(results = r) }
        }
    }
    fun importCalendar() {
        if (_s.value.sample) setSample(false)
        work("Reading device calendar") { importer.newBatch(); val r = importer.importCalendar(); _s.update { it.copy(results = listOf(r)) } }
    }
    fun note(r: ImportResult) = _s.update { it.copy(results = listOf(r)) }
    fun toggleRemoved(id: String) {
        work(null) {
            val set = withCopies(id, reconstruct(signals))
            _s.update { it.copy(removed = if (id in it.removed) it.removed - set else it.removed + set) }
        }
    }
    /** Ignore or use every item of one type. */
    fun toggleType(modality: String) = work(null) {
        val ids = _s.value.scoped.filter { it.modality == modality }.map { it.id }.toSet()
        _s.update { it.copy(removed = if (it.removed.containsAll(ids)) it.removed - ids else it.removed + ids) }
    }
    fun restore() { _s.update { it.copy(removed = emptySet()) }; work(null) {} }
    fun resolve(id: String, choice: Choice, note: String = "") = work(null) { dao.putAssertion(AssertionRow(id, origin, choice.name, note)) }
    fun showDay(d: java.time.LocalDate) = _s.update { it.copy(day = it.rec?.let { r -> dayReport(r, d, zone) }) }
    fun label(g: Geo, name: String) = work(null) { dao.clearLabel(g.lat, g.lon, origin); dao.putLabel(LabelRow(g.lat, g.lon, origin, name)) }
    fun addSampleUpdate() = work("Reading new sample evidence") { importer.newBatch(); val r = importer.importSampleUpdate(); _s.update { it.copy(results = r) } }
    fun resetSample() {
        work("Resetting the sample") {
            dao.artifacts().filter { it.origin == "SAMPLE" }.forEach { importer.delete(it.id) }
            dao.assertions("SAMPLE").forEach { dao.undo(it.contradictionId, "SAMPLE") }
            dao.labels("SAMPLE").forEach { dao.clearLabel(it.lat, it.lon, "SAMPLE") }
            _s.update { it.copy(turns = emptyList(), removed = emptySet(), day = null) }
        }
        loadSample()
    }
    /** Imports in order. Files chosen together are one import. */
    fun batches(): List<List<ArtifactRow>> = _s.value.scoped.groupBy { it.importedAt }.toSortedMap().values.toList()
    suspend fun diff(at: Int): Pair<RealityDiff, Experiment>? = withContext(Dispatchers.Default) {
        val b = batches()
        if (at !in 1..b.lastIndex) null
        else historyDiff(signals, assertions, b.drop(at).flatten().map { it.id }.toSet(), b.drop(at + 1).flatten().map { it.id }.toSet(), labels)
    }
    suspend fun contributions(id: String): List<Contribution> = withContext(Dispatchers.Default) {
        _s.value.rec?.let { contributions(signals, assertions, it, id) }.orEmpty()
    }
    fun startRecording() {
        if (_s.value.sample) setSample(false)
        tracker.start()?.let { note(ImportResult("Location recording", false, it)) }
    }
    fun stopRecording() {
        if (!tracker.running) return
        val csv = tracker.stop()
        if (csv == null) note(ImportResult("Location recording", false, "Too few samples were recorded."))
        else work("Saving location recording") { importer.newBatch(); val r = importer.importRecording(csv); _s.update { it.copy(results = listOf(r)) } }
    }
    override fun onCleared() { tracker.stop() }
    fun resolveAll(choices: Map<String, Choice>, note: String = "") = work(null) { choices.forEach { (id, c) -> dao.putAssertion(AssertionRow(id, origin, c.name, note)) } }
    fun undoAll(ids: List<String>) = work(null) { ids.forEach { dao.undo(it, origin) } }
    fun undo(id: String) = work(null) { dao.undo(id, origin) }
    fun delete(id: String) = work("Deleting") { importer.delete(id) }
    fun deleteAll() = work("Deleting everything") { importer.deleteAll(); _s.update { it.copy(turns = emptyList(), results = emptyList(), removed = emptySet(), day = null) } }
}
