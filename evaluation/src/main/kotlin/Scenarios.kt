import dev.lifecache.engine.*
import java.time.LocalDateTime
import java.time.ZoneId

/** Ground truth is written by hand and is never passed to the engine. */
data class Truth(
    val groups: List<Set<String>>,                          // signals that belong to one real-life episode
    val conflicts: Set<Pair<ConflictType, Set<String>>> = emptySet(), // type and the two signal ids
    val inferences: List<Pair<String, Span>> = emptyList(), // rule, and the interval in which it is actually true
    val unknown: List<Span> = emptyList(),                  // intervals that must stay unknown
    val times: Map<String, Long> = emptyMap(),              // true time of mis-stamped signals
    val query: Triple<String, Set<String>, Set<String>>? = null, // question, must cite, must not cite
)
data class Scenario(val name: String, val heldOut: Boolean, val input: List<Signal>, val truth: Truth)

private val Z = ZoneId.of("Asia/Kolkata")
fun tm(h: Int, m: Int, z: ZoneId = Z, day: Int = 26) = LocalDateTime.of(2026, 11, day, h, m).atZone(z).toInstant().toEpochMilli()
private fun sp(h1: Int, m1: Int, h2: Int, m2: Int) = Span(tm(h1, m1), tm(h2, m2))
private fun s(
    id: String, mod: Modality, h: Int, m: Int, text: String, src: String? = null, geo: Geo? = null, sender: String? = null,
    place: String? = null, until: Long? = null, cancelled: Boolean = false, z: ZoneId = Z,
) = Signal(
    id, id, mod, text, "raw", Span(tm(h, m, z), until ?: tm(h, m, z)), z.id, MIN,
    src ?: when (mod) {
        Modality.CHAT -> "chat:$sender"; Modality.CALENDAR -> "calendar"; Modality.APP -> "device"
        Modality.PHOTO -> "camera"; Modality.SCREENSHOT -> "phone"; Modality.VOICE -> "voice"; else -> id
    },
    sender, geo, place, cancelled,
)
private fun cal(id: String, h1: Int, m1: Int, h2: Int, m2: Int, t: String, place: String? = null, cancelled: Boolean = false) =
    s(id, Modality.CALENDAR, h1, m1, t, place = place, until = tm(h2, m2), cancelled = cancelled)
private fun app(id: String, h: Int, m: Int, t: String) = s(id, Modality.APP, h, m, t)
private fun chat(id: String, h: Int, m: Int, who: String, t: String) = s(id, Modality.CHAT, h, m, t, sender = who)
private fun voice(id: String, h: Int, m: Int, t: String) = s(id, Modality.VOICE, h, m, t)
private fun photo(id: String, h: Int, m: Int, t: String, geo: Geo? = null, src: String = "camera") = s(id, Modality.PHOTO, h, m, t, src, geo)
private fun doc(id: String, h: Int, m: Int, t: String) = s(id, Modality.DOCUMENT, h, m, t)

private val home = Geo(18.5000, 73.8000, 10.0)
private val campus = Geo(18.5200, 73.8500, 10.0)
private val park = Geo(18.5400, 73.8100, 10.0)
private fun stay(g: Geo, a: Long, b: Long) = (0..((b - a) / (2 * MIN))).map { TrackPoint(a + it * 2 * MIN, g) }
private fun move(p: Geo, q: Geo, a: Long, b: Long): List<TrackPoint> {
    val n = ((b - a) / MIN).toInt()
    return (1 until n).map { i -> TrackPoint(a + i * MIN, Geo(p.lat + (q.lat - p.lat) * i / n, p.lon + (q.lon - p.lon) * i / n, 10.0)) }
}
private fun gps(pts: List<TrackPoint>, vararg w: Pair<String, Geo>) = pts.sortedBy { it.time }.let { p ->
    Signal("gps", "gps", Modality.GPS, "", "raw", Span(p.first().time, p.last().time), Z.id, 0, "gpx", track = p, waypoints = w.map { Waypoint(it.first, it.second) })
}
private fun c(t: ConflictType, a: String, b: String) = t to setOf(a, b)

private fun lecture() = Scenario("1 Single lecture", false, listOf(
    cal("p", 10, 0, 11, 0, "Operating Systems Lecture", "Room 12"),
    app("a1", 9, 55, "Notes Operating Systems"), photo("f1", 10, 12, "Operating Systems Scheduling"),
    voice("v1", 10, 30, "Lecture on scheduling and deadlocks in operating systems"), photo("f2", 10, 50, "Deadlocks summary"),
    chat("m1", 10, 58, "Neha", "That scheduling lecture was long"),
), Truth(listOf(setOf("p", "a1", "f1", "v1", "f2", "m1")),
    inferences = listOf("SCHEDULED" to sp(10, 0, 11, 0), "CONTINUATION" to sp(10, 0, 11, 0)),
    query = Triple("What happened during the lecture on 2026-11-26?", setOf("v1", "f1"), emptySet())))

private fun twoMeetings() = Scenario("2 Two adjacent meetings", false, listOf(
    cal("p1", 9, 0, 10, 0, "Budget Review"), app("a1", 9, 2, "Sheets Budget"), voice("v1", 9, 25, "Budget review, travel costs are too high"),
    photo("f1", 9, 48, "Budget 2027 Totals"),
    cal("p2", 10, 5, 11, 0, "Design Workshop"), app("a2", 10, 8, "Whiteboard Design"), photo("f2", 10, 25, "Design Workshop Sketches"),
    voice("v2", 10, 50, "Design workshop ended, choose sketch three"),
), Truth(listOf(setOf("p1", "a1", "v1", "f1"), setOf("p2", "a2", "f2", "v2")),
    inferences = listOf("SCHEDULED" to sp(9, 0, 10, 0), "SCHEDULED" to sp(10, 5, 11, 0), "CONTINUATION" to sp(9, 0, 10, 0), "CONTINUATION" to sp(10, 5, 11, 0)),
    query = Triple("What happened in the design workshop on 2026-11-26?", setOf("f2", "v2"), setOf("v1"))))

private fun overlap() = Scenario("3 Unrelated signals overlap", false, listOf(
    cal("p", 14, 0, 15, 0, "Physics Lab"), app("a1", 14, 3, "Timer Physics Lab"), photo("f1", 14, 10, "Physics Lab Pendulum"),
    chat("x1", 14, 14, "Maa", "Buy vegetables on the way"), chat("x2", 14, 16, "Me", "Okay vegetables and milk"),
    voice("v1", 14, 22, "Pendulum period measured in physics lab"), photo("f2", 14, 45, "Pendulum results"),
), Truth(listOf(setOf("p", "a1", "f1", "v1", "f2"), setOf("x1", "x2")),
    inferences = listOf("SCHEDULED" to sp(14, 0, 15, 0), "CONTINUATION" to sp(14, 0, 15, 0)),
    query = Triple("What happened in the physics lab on 2026-11-26?", setOf("f1", "v1"), setOf("x1"))))

private fun cancelled() = Scenario("4 Cancelled plan and copies", false, listOf(
    cal("p", 16, 0, 17, 0, "Debate Practice", "Hall B", cancelled = true),
    chat("m1", 15, 20, "Ravi", "Debate practice is cancelled today"), photo("f1", 16, 10, "Cricket Ground Scoreboard"),
    photo("f1copy", 16, 10, "Cricket Ground Scoreboard", src = "forwarded"), chat("m2", 16, 15, "Me", "Scoreboard says we need nine runs at cricket"),
    photo("f2", 16, 35, "Cricket Ground Trophy"),
), Truth(listOf(setOf("p", "m1"), setOf("f1", "m2", "f2")),
    unknown = listOf(sp(15, 25, 16, 5)),
    query = Triple("What happened with the debate on 2026-11-26?", setOf("p", "m1"), setOf("f2"))))

private fun skew() = Scenario("5 Camera clock three hours fast", false, listOf(
    gps(stay(home, tm(8, 0), tm(8, 30)) + move(home, campus, tm(8, 30), tm(9, 0)) + stay(campus, tm(9, 0), tm(10, 30)), "Home" to home, "Campus" to campus),
    photo("f1", 11, 45, "Bus window", Geo(18.51, 73.825), "oldcam"), photo("f2", 12, 5, "Poster Wall", campus, "oldcam"),
    photo("f3", 13, 10, "Poster Prize", campus, "oldcam"), app("a1", 9, 10, "Poster Viewer"), chat("m1", 9, 30, "Neha", "Your poster looks good"),
), Truth(listOf(setOf("f2", "a1", "m1", "f3"), setOf("f1")),
    conflicts = setOf(c(ConflictType.TEMPORAL, "f1", "gps")),
    inferences = listOf("ARRIVAL" to sp(8, 55, 9, 5), "DEPARTURE" to sp(8, 25, 8, 35), "CONTINUATION" to sp(9, 0, 10, 30)),
    times = mapOf("f1" to tm(8, 45), "f2" to tm(9, 5), "f3" to tm(10, 10)),
    query = Triple("What happened with the poster on 2026-11-26?", setOf("f2", "a1"), emptySet())))

private fun venue() = Scenario("6 Plan differs from reality", false, listOf(
    gps(stay(campus, tm(9, 30), tm(9, 34)), "Main Auditorium" to campus, "Library" to Geo(18.5230, 73.8530, 10.0)),
    cal("p", 10, 0, 11, 0, "Seminar Talk", "Library"), chat("m1", 9, 0, "Asha", "Seminar Talk moved to Main Auditorium"),
    voice("v1", 10, 5, "We are in the Main Auditorium, the seminar talk begins"), photo("f1", 10, 20, "Main Auditorium Seminar"),
    chat("m2", 10, 40, "Asha", "Great seminar talk"),
), Truth(listOf(setOf("p", "v1", "f1", "m2"), setOf("m1")),
    conflicts = setOf(c(ConflictType.PLAN_VS_ACTUAL, "p", "v1"), c(ConflictType.PLAN_VS_ACTUAL, "p", "f1"), c(ConflictType.SEMANTIC, "p", "m1")),
    inferences = listOf("SCHEDULED" to sp(10, 0, 11, 0), "CONTINUATION" to sp(10, 0, 11, 0)),
    unknown = listOf(sp(9, 5, 9, 55)),
    query = Triple("Where was I on 2026-11-26 at 10:10?", setOf("v1"), emptySet())))

private fun sparse() = Scenario("7 Sparse day", false, listOf(
    app("a1", 8, 0, "Weather"), app("a2", 11, 0, "Music"), chat("m1", 13, 30, "Maa", "Call me"), app("a3", 18, 0, "Reader"),
    doc("d1", 9, 0, "Undated idea").copy(span = null),
), Truth(listOf(setOf("a1"), setOf("a2"), setOf("m1"), setOf("a3")),
    unknown = listOf(sp(8, 5, 10, 55), sp(11, 5, 13, 25), sp(13, 35, 17, 55)),
    query = Triple("What happened at the wedding on 2026-11-26?", emptySet(), setOf("a1", "a2", "m1", "a3"))))

// ---- HELD OUT: frozen before tuning and never loaded by the tuner. ----
private fun park() = Scenario("8 Park outing with impossible photo", true, listOf(
    gps(stay(home, tm(7, 0), tm(7, 30)) + move(home, park, tm(7, 30), tm(7, 55)) + stay(park, tm(7, 55), tm(9, 0)) +
        move(park, home, tm(9, 0), tm(9, 25)) + stay(home, tm(9, 25), tm(10, 0)), "Home" to home, "City Park" to park),
    app("a1", 7, 5, "Alarm"), photo("f1", 8, 5, "City Park Entrance", park), chat("m1", 8, 20, "Dev", "Running near the park lake, join me"),
    photo("f2", 8, 40, "Lake Trail City Park", park), photo("bad", 8, 30, "Receipt", campus, "friendcam"), app("a2", 9, 40, "Recipes"),
), Truth(listOf(setOf("a1"), setOf("f1", "m1", "f2"), setOf("bad"), setOf("a2")),
    conflicts = setOf(c(ConflictType.SPATIAL, "gps#stay1", "bad")),
    inferences = listOf("ARRIVAL" to sp(7, 50, 8, 0), "DEPARTURE" to sp(7, 25, 7, 35), "DEPARTURE" to sp(8, 55, 9, 5),
        "ARRIVAL" to sp(9, 20, 9, 30), "TRANSIT" to sp(7, 28, 7, 58), "TRANSIT" to sp(8, 58, 9, 28)),
    query = Triple("What happened at the park on 2026-11-26?", setOf("f1", "f2"), setOf("a2"))))

private fun zones() = Scenario("9 Call across time zones", true, listOf(
    s("p", Modality.CALENDAR, 13, 0, "London Project Call", until = tm(14, 0, ZoneId.of("Europe/London")), z = ZoneId.of("Europe/London")),
    chat("m1", 17, 50, "Ravi", "London Project Call starts at 7 pm"), app("a1", 18, 32, "Meet London Project"),
    voice("v1", 18, 45, "Project call with London about the release"), doc("d1", 19, 20, "London project call minutes: release on Monday"),
    chat("x1", 21, 30, "Maa", "Did you eat"),
), Truth(listOf(setOf("p", "a1", "v1", "d1"), setOf("m1"), setOf("x1")),
    conflicts = setOf(c(ConflictType.SEMANTIC, "p", "m1")),
    inferences = listOf("SCHEDULED" to sp(18, 30, 19, 30), "CONTINUATION" to sp(18, 30, 19, 30)),
    unknown = listOf(sp(19, 35, 21, 25)),
    query = Triple("What happened in the London call on 2026-11-26?", setOf("a1", "v1", "d1"), setOf("x1"))))

private fun exam() = Scenario("10 Study, missed club, exam", true, listOf(
    doc("d1", 8, 10, "Chemistry exam revision: bonding"), app("a1", 8, 40, "Flashcards Chemistry"), s("sc", Modality.SCREENSHOT, 9, 5, "Chemistry exam past paper"),
    cal("p1", 9, 45, 11, 0, "Chemistry Exam", "Hall C"), chat("m1", 11, 10, "Neha", "Chemistry exam was hard"),
    chat("m2", 11, 14, "Me", "Question four of the chemistry exam was bonding"),
    cal("p2", 12, 0, 13, 0, "Music Club"), app("a2", 12, 20, "Pharmacy Delivery"), chat("x1", 12, 45, "Maa", "Rest if you have fever"),
), Truth(listOf(setOf("d1", "a1", "sc"), setOf("p1", "m1", "m2"), setOf("p2"), setOf("a2", "x1")),
    inferences = listOf("PREPARATION" to sp(8, 10, 9, 45), "CONTINUATION" to sp(8, 10, 9, 45), "SCHEDULED" to sp(9, 45, 11, 0)),
    unknown = listOf(sp(11, 20, 11, 55)),
    query = Triple("What happened in the chemistry exam on 2026-11-26?", setOf("m1", "m2"), setOf("x1"))))

fun devScenarios() = listOf(lecture(), twoMeetings(), overlap(), cancelled(), skew(), venue(), sparse())
fun heldOutScenarios() = listOf(park(), zones(), exam())
