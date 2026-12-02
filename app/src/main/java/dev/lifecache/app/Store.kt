package dev.lifecache.app

import android.content.Context
import androidx.room.*
import androidx.room.Query
import dev.lifecache.engine.*
import org.json.JSONArray
import org.json.JSONObject

/** Only raw evidence and user decisions are stored. Conclusions are always recomputed. */
@Entity(tableName = "artifact")
data class ArtifactRow(
    @PrimaryKey val id: String, val modality: String, val name: String, val mime: String, val sha256: String,
    val origin: String, val importedAt: Long, val extraction: String, val sizeBytes: Long, val millis: Long,
)

@Entity(
    tableName = "signal", indices = [Index("artifactId"), Index("start")],
    foreignKeys = [ForeignKey(ArtifactRow::class, ["id"], ["artifactId"], onDelete = ForeignKey.CASCADE)],
)
data class SignalRow(@PrimaryKey val id: String, val artifactId: String, val start: Long?, val json: String)

@Entity(tableName = "assertion", primaryKeys = ["contradictionId", "origin"])
data class AssertionRow(val contradictionId: String, val origin: String, val choice: String, val note: String)

/** A user's name for a place. A label, never evidence. */
@Entity(tableName = "label", primaryKeys = ["lat", "lon", "origin"])
data class LabelRow(val lat: Double, val lon: Double, val origin: String, val name: String)

@Dao
interface LifeDao {
    @Query("SELECT * FROM artifact ORDER BY importedAt, name") suspend fun artifacts(): List<ArtifactRow>
    @Query("SELECT s.* FROM signal s JOIN artifact a ON a.id = s.artifactId WHERE (a.origin = 'SAMPLE') = :sample")
    suspend fun signals(sample: Boolean): List<SignalRow>
    @Query("SELECT * FROM assertion WHERE origin = :origin") suspend fun assertions(origin: String): List<AssertionRow>
    @Query("SELECT COUNT(*) FROM artifact WHERE id = :id") suspend fun has(id: String): Int
    @Insert suspend fun addArtifact(a: ArtifactRow)
    @Insert suspend fun addSignals(s: List<SignalRow>)
    @Upsert suspend fun putAssertion(a: AssertionRow)
    @Query("DELETE FROM assertion WHERE contradictionId = :id AND origin = :origin") suspend fun undo(id: String, origin: String)
    @Query("DELETE FROM artifact WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM artifact") suspend fun deleteArtifacts()
    @Query("DELETE FROM assertion") suspend fun deleteAssertions()
    @Query("SELECT * FROM label WHERE origin = :origin") suspend fun labels(origin: String): List<LabelRow>
    @Upsert suspend fun putLabel(l: LabelRow)
    @Query("DELETE FROM label WHERE origin = :origin AND abs(lat - :lat) < 0.001 AND abs(lon - :lon) < 0.001") suspend fun clearLabel(lat: Double, lon: Double, origin: String)
    @Query("DELETE FROM label") suspend fun deleteLabels()

    /** Content-derived id plus one transaction: importing the same file twice is a no-op. */
    @Transaction
    suspend fun add(a: ArtifactRow, s: List<SignalRow>): Boolean {
        if (has(a.id) > 0) return false
        addArtifact(a)
        addSignals(s)
        return true
    }
}

private val V2 = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) =
        db.execSQL("CREATE TABLE IF NOT EXISTS `label` (`lat` REAL NOT NULL, `lon` REAL NOT NULL, `origin` TEXT NOT NULL, `name` TEXT NOT NULL, PRIMARY KEY(`lat`, `lon`, `origin`))")
}

@Database(entities = [ArtifactRow::class, SignalRow::class, AssertionRow::class, LabelRow::class], version = 2, exportSchema = false)
abstract class LifeDb : RoomDatabase() {
    abstract fun dao(): LifeDao
    companion object {
        @Volatile private var db: LifeDb? = null
        fun get(c: Context): LifeDb = db ?: synchronized(this) {
            db ?: Room.databaseBuilder(c.applicationContext, LifeDb::class.java, "life.db").addMigrations(V2).build().also { db = it }
        }
    }
}

fun Signal.toRow() = SignalRow(id, artifactId, span?.start, JSONObject().apply {
    put("m", modality.name); put("t", text); put("raw", rawTime); put("z", zone); put("u", uncertaintyMs); put("src", sourceId)
    put("snd", sender); put("pl", place); put("cx", cancelled); put("pv", provenance)
    span?.let { put("s", it.start); put("e", it.end) }
    geo?.let { put("g", it.json()) }
    put("trk", JSONArray(track.map { it.geo.json().put("t", it.time) }))
    put("wp", JSONArray(waypoints.map { it.geo.json().put("n", it.name) }))
}.toString())

private fun Geo.json() = JSONObject().put("a", lat).put("o", lon).put("c", accuracyM)
private fun JSONObject.geo() = Geo(getDouble("a"), getDouble("o"), getDouble("c"))
private fun JSONObject.str(k: String): String? = if (has(k)) getString(k) else null
private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

fun SignalRow.toSignal(): Signal = JSONObject(json).run {
    Signal(
        id, artifactId, Modality.valueOf(getString("m")), getString("t"), str("raw"),
        if (has("s")) Span(getLong("s"), getLong("e")) else null, getString("z"), getLong("u"), getString("src"),
        str("snd"), if (has("g")) getJSONObject("g").geo() else null, str("pl"), getBoolean("cx"),
        getJSONArray("trk").objects().map { TrackPoint(it.getLong("t"), it.geo()) },
        getJSONArray("wp").objects().map { Waypoint(it.getString("n"), it.geo()) },
        provenance = getString("pv"),
    )
}
