package dev.lifecache.engine

enum class Modality { PHOTO, SCREENSHOT, CALENDAR, GPS, CHAT, DOCUMENT, APP, VOICE }
enum class Origin { DEVICE, IMPORTED, SAMPLE }
enum class Status { OBSERVED, INFERRED, CONFLICTING, UNKNOWN }
enum class Predicate { CAPTURED, RECORDED, SAID, USED, WROTE, PLANNED, AT, STARTS_AT, CANCELLED, OCCURRED, NOT_OCCURRED, NOT_CANCELLED }
enum class ConflictType { SPATIAL, TEMPORAL, PLAN_VS_ACTUAL, SEMANTIC }
enum class Choice { PREFER_A, PREFER_B, UNCERTAIN, CORRECTION }

const val MIN = 60_000L
const val HOUR = 60 * MIN

/** Closed interval in epoch milliseconds. Uncertain instants are intervals, not guesses. */
data class Span(val start: Long, val end: Long) {
    init { require(end >= start) { "Span ends before it starts" } }
    fun overlaps(o: Span) = start <= o.end && o.start <= end
    fun gapTo(o: Span): Long = if (overlaps(o)) 0 else maxOf(start, o.start) - minOf(end, o.end)
    fun widen(ms: Long) = Span(start - ms, end + ms)
    fun shift(ms: Long) = Span(start + ms, end + ms)
}

data class Geo(val lat: Double, val lon: Double, val accuracyM: Double = 30.0)
data class TrackPoint(val time: Long, val geo: Geo)
data class Waypoint(val name: String, val geo: Geo)

/** Raw imported item. id derives from the content hash, so reimport is idempotent. */
data class Artifact(
    val id: String, val modality: Modality, val name: String, val uri: String,
    val mime: String, val sha256: String, val origin: Origin, val importedAt: Long,
    val extraction: String = "OK",
)

/** One observation extracted from an artifact. rawTime is never overwritten. */
data class Signal(
    val id: String, val artifactId: String, val modality: Modality, val text: String,
    val rawTime: String?, val span: Span?, val zone: String, val uncertaintyMs: Long,
    val sourceId: String,
    val sender: String? = null,
    val geo: Geo? = null,
    val place: String? = null,
    val cancelled: Boolean = false,
    val track: List<TrackPoint> = emptyList(),
    val waypoints: List<Waypoint> = emptyList(),
    val adjustmentMs: Long = 0,
    val adjustmentReason: String? = null,
    val provenance: String = "",
)

/** direct = the source itself records this exact fact; otherwise it is only an indication. */
data class Claim(
    val id: String, val predicate: Predicate, val topic: String, val value: String,
    val span: Span, val signalId: String, val relevance: Double, val direct: Boolean, val geo: Geo? = null,
    val named: Boolean = false,
    val planId: String? = null,          // the one calendar entry this is about
    val candidates: List<String> = emptyList(), // plausible entries when the reference is ambiguous
    val hedged: Boolean = false,
)

data class ScoreBreakdown(
    val score: Int, val reliability: Double, val corroboration: Double, val precision: Double,
    val relevance: Double, val penalty: Int, val sources: Int, val formula: String,
)

data class Hypothesis(
    val id: String, val title: String, val span: Span, val rule: String,
    val supports: List<String>, val contradicts: List<String>, val score: Int, val explanation: String,
)

data class Event(
    val id: String, val title: String, val span: Span, val status: Status, val score: ScoreBreakdown?,
    val supports: List<String>, val contradicts: List<String>, val claimIds: List<String>,
    val episodeId: String? = null, val place: String? = null, val rule: String? = null,
    val explanation: String = "", val isPlan: Boolean = false, val hypotheses: List<Hypothesis> = emptyList(),
)

data class UserAssertion(val contradictionId: String, val choice: Choice, val note: String = "")

data class Contradiction(
    val id: String, val type: ConflictType, val a: Claim, val b: Claim,
    val reason: String, val assertion: UserAssertion? = null,
)

/** Why one signal was placed with another. */
data class MergeTrace(val signalId: String, val joinedTo: String, val reason: String)

data class Episode(val id: String, val title: String, val span: Span, val signalIds: List<String>)

data class Reconstruction(
    val signals: List<Signal>, val undated: List<Signal>, val claims: List<Claim>,
    val events: List<Event>, val episodes: List<Episode>, val merges: List<MergeTrace>,
    val contradictions: List<Contradiction>, val duplicates: Map<String, String>,
    val track: List<TrackPoint> = emptyList(), val stories: List<Story> = emptyList(),
)

/** Parts that the evaluation can switch off to measure what each one contributes. The app never does. */
enum class Part { CLOCK_REPAIR, TRACK_CLEANING, COPY_DETECTION, STATEMENT_READING, EVENT_MATCHING }

/** Every tunable number lives here. Changes are logged in docs/ALGORITHMS.md. */
data class EngineConfig(
    val segmentGapMs: Long = 30 * MIN, val topicLink: Double = .10, val placeVetoM: Double = 500.0,
    val planMarginMs: Long = 15 * MIN, val maxEpisodeMs: Long = 8 * HOUR,
    val gapMs: Long = 20 * MIN, val stayRadiusM: Double = 120.0, val stayMinMs: Long = 8 * MIN,
    val trackBreakMs: Long = 15 * MIN,
    val off: Set<Part> = emptySet(),
    val wReliability: Double = .35, val wCorroboration: Double = .30, val wPrecision: Double = .20, val wRelevance: Double = .15,
    val penalty: Double = 20.0,
    val firm: Double = .85, val tentative: Double = .35, val replan: Double = .75, val presence: Double = .70,
    val mText: Double = .5, val mTime: Double = .4, val mBonus: Double = .1, val mClose: Double = .12,
    val maxAccuracyM: Double = 100.0, val maxSpeedMps: Double = 70.0, val placeNameM: Double = 150.0,
    val reliability: Map<Modality, Double> = mapOf(
        Modality.GPS to .90, Modality.PHOTO to .85, Modality.APP to .80, Modality.SCREENSHOT to .75,
        Modality.VOICE to .75, Modality.CHAT to .60, Modality.DOCUMENT to .55, Modality.CALENDAR to .50,
    ),
)
