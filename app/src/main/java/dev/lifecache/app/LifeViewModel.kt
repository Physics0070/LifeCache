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
    val question: String = "", val answer: Answer? = null, val recent: List<String> = emptyList(),
    val evidenceOnly: Boolean = false, val removed: Set<String> = emptySet(), val changes: List<Change> = emptyList(),
    val days: List<java.time.LocalDate> = emptyList(), val day: DayReport? = null, val dayAnswer: DayAnswer? = null,
    val recording: Boolean = false, val samples: Int = 0, val busy: String? = null, val results: List<ImportResult> = emptyList(), val dbBytes: Long = 0, val hasNetwork: Boolean = false,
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
        _s.update { it.copy(sample = prefs.getBoolean("sample", true), onboarded = prefs.getBoolean("onboarded", false)) }
        work(null) {}
    }

    fun file(id: String): File = importer.file(id)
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
        val (rec, diff) = if (removed.isEmpty()) reconstruct(signals, assertions, labels = labels) to emptyList() else whatIf(signals, assertions, removed, labels = labels)
        val ms = (System.nanoTime() - t0) / 1_000_000
        val ctx = getApplication<Application>()
        val db = ctx.getDatabasePath("life.db").parentFile?.listFiles()?.filter { it.name.startsWith("life.db") }?.sumOf { it.length() } ?: 0
        val net = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
            .contains("android.permission.INTERNET")
        val days = daysIn(rec, zone)
        val date = st.day?.date?.takeIf { it in days } ?: days.lastOrNull()
        val report = date?.let { dayReport(rec, it, zone) }
        _s.update {
            it.copy(days = days, day = report, artifacts = arts, rec = rec, recMs = ms, changes = diff, removed = removed, dbBytes = db, hasNetwork = net,
                answer = it.answer?.let { a -> answer(a.query, rec, zone) })
        }
    }

    fun ask(q: String) {
        val rec = _s.value.rec ?: return
        if (q.isBlank()) return
        val da = askDays(q, rec, clock, zone)
        val a = answer(parseQuery(q, clock), rec, zone)
        _s.update { it.copy(question = q, answer = a, dayAnswer = da, recent = (listOf(q) + it.recent).distinct().take(4)) }
    }

    /** Lets the user correct how the question was understood. */
    fun editQuery(change: (dev.lifecache.engine.Query) -> dev.lifecache.engine.Query) = _s.update {
        val rec = it.rec
        val a = it.answer
        if (rec == null || a == null) it else it.copy(answer = answer(change(a.query), rec, zone))
    }

    fun closeAnswer() = _s.update { it.copy(answer = null, dayAnswer = null, question = "") }
    fun setEvidenceOnly(on: Boolean) = _s.update { it.copy(evidenceOnly = on) }
    fun setSample(on: Boolean) {
        prefs.edit().putBoolean("sample", on).apply()
        _s.update { it.copy(sample = on, day = null, dayAnswer = null, answer = null, question = "", removed = emptySet(), recent = emptyList(), results = emptyList()) }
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
            _s.update { it.copy(answer = null, dayAnswer = null, removed = emptySet(), day = null) }
        }
        loadSample()
    }
    fun lastBatch(): List<ArtifactRow> { val a = _s.value.scoped; val t = a.maxOfOrNull { it.importedAt }; return a.filter { it.importedAt == t }.takeIf { it.size < a.size }.orEmpty() }
    suspend fun lastDiff(): RealityDiff = withContext(Dispatchers.Default) { realityDiff(signals, assertions, lastBatch().map { it.id }.toSet(), labels = labels) }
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
    fun undo(id: String) = work(null) { dao.undo(id, origin) }
    fun delete(id: String) = work("Deleting") { importer.delete(id) }
    fun deleteAll() = work("Deleting everything") { importer.deleteAll(); _s.update { it.copy(answer = null, results = emptyList(), removed = emptySet()) } }
}
