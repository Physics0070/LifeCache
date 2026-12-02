package dev.lifecache.app

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.CalendarContract
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.lifecache.engine.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class ImportResult(val name: String, val ok: Boolean, val message: String)

class Importer(private val c: Context, private val dao: LifeDao) {
    /** Files imported together share one time, which is what Reality Diff compares. */
    private var batch = 0L
    fun newBatch() { batch = System.currentTimeMillis() }
    private val files = File(c.filesDir, "artifacts").apply { mkdirs() }
    fun file(id: String) = File(files, id)

    suspend fun importUri(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        var name = uri.lastPathSegment ?: "file"
        var modified: Long? = null
        try {
            c.contentResolver.query(uri, null, null, null, null)?.use { q ->
                if (q.moveToFirst()) {
                    q.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = q.getString(it) ?: name }
                    q.getColumnIndex("last_modified").takeIf { it >= 0 }?.let { modified = q.getLong(it) }
                    q.getColumnIndex("datetaken").takeIf { it >= 0 }?.let { if (q.getLong(it) > 0) modified = q.getLong(it) }
                }
            }
            val bytes = c.contentResolver.openInputStream(uri)?.use { s ->
                val b = s.readNBytesCompat(MAX_BYTES + 1)
                if (b.size > MAX_BYTES) throw BadFile("File is larger than 20 MB")
                b
            } ?: throw BadFile("File could not be opened")
            importBytes(name, c.contentResolver.getType(uri) ?: "", bytes, Origin.IMPORTED, modified, ZoneId.systemDefault())
        } catch (e: BadFile) {
            ImportResult(name, false, e.message ?: "Unreadable file")
        } catch (e: Exception) {
            ImportResult(name, false, "Could not read this file")
        }
    }

    suspend fun importRecording(bytes: ByteArray): ImportResult = withContext(Dispatchers.IO) {
        try { importBytes("recording.csv", "text/csv", bytes, Origin.DEVICE, null, ZoneId.systemDefault()) }
        catch (e: BadFile) { ImportResult("Recording", false, e.message ?: "Nothing usable was recorded") }
    }

    /** Extra evidence kept out of the first sample load, so Reality Diff can be demonstrated on real input. */
    suspend fun importSampleUpdate(): List<ImportResult> = withContext(Dispatchers.IO) {
        c.assets.list("sample-update").orEmpty().sorted().map { n ->
            importBytes(n, "", c.assets.open("sample-update/$n").use { it.readBytes() }, Origin.SAMPLE, null, ZoneId.of("Asia/Kolkata"))
        }
    }

    suspend fun importSample(): List<ImportResult> = withContext(Dispatchers.IO) {
        c.assets.list("sample").orEmpty().sorted().map { n ->
            val b = c.assets.open("sample/$n").use { it.readBytes() }
            try {
                importBytes(n, "", b, Origin.SAMPLE, null, ZoneId.of("Asia/Kolkata"))
            } catch (e: BadFile) {
                ImportResult(n, false, e.message ?: "Unreadable file")
            }
        }
    }

    private suspend fun importBytes(name: String, mime: String, bytes: ByteArray, origin: Origin, modified: Long?, zone: ZoneId): ImportResult {
        val t0 = System.nanoTime()
        val hash = sha256(bytes)
        val id = origin.name.take(1) + hash.take(24) // sample and real copies of one file stay separate
        if (dao.has(id) > 0) return ImportResult(name, true, "Already imported")
        val image = mime.startsWith("image/") || name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp")
        file(id).writeBytes(bytes)
        try {
            val (modality, signals) = if (image) image(id, name, mime, zone, modified) else parseText(name, bytes, id, zone, modified)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val note = if (signals.any { it.span == null }) "Undated" else "OK"
            dao.add(ArtifactRow(id, modality.name, name, mime, hash, origin.name, batch, note, bytes.size.toLong(), ms),
                signals.map { it.toRow() })
            return ImportResult(name, true, "${signals.size} signal${if (signals.size == 1) "" else "s"} in $ms ms")
        } catch (e: Exception) {
            file(id).delete()
            throw e
        }
    }

    private suspend fun image(id: String, name: String, mime: String, zone: ZoneId, libraryTime: Long?): Pair<Modality, List<Signal>> {
        val f = file(id)
        val exif = ExifInterface(f)
        val ocr = ocr(f)
        // The photo picker hides real names, so a PNG with no camera recorded is treated as a screenshot.
        val shot = name.contains("screenshot", ignoreCase = true) ||
            ((mime == "image/png" || name.endsWith(".png", true)) && exif.getAttribute(ExifInterface.TAG_MODEL) == null)
        val geo = exif.latLong?.let { Geo(it[0], it[1], 20.0) }
        val s = photoSignal(id, name, exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
            geo, ocr, exif.getAttribute(ExifInterface.TAG_MODEL), shot, zone, libraryTime)
        return s.modality to listOf(s)
    }

    /** Bundled on-device model: reads the actual image bytes and needs no network. */
    private suspend fun ocr(f: File): String {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) throw BadFile("Not a readable image")
        val sample = generateSequence(1) { it * 2 }.first { maxOf(o.outWidth, o.outHeight) / it <= 2400 }
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw BadFile("Not a readable image")
        val rot = ExifInterface(f).rotationDegrees
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            return suspendCancellableCoroutine { k ->
                client.process(InputImage.fromBitmap(bmp, rot))
                    .addOnSuccessListener { k.resume(it.text) }
                    .addOnFailureListener { k.resumeWithException(it) }
            }
        } finally {
            client.close()
        }
    }

    /** Device calendar: last 30 days, read only after the user grants permission. Each event is one artifact. */
    suspend fun importCalendar(): ImportResult = withContext(Dispatchers.IO) {
        val now = batch
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().let {
            android.content.ContentUris.appendId(it, now - 30 * 24 * HOUR)
            android.content.ContentUris.appendId(it, now + 24 * HOUR)
            it.build()
        }
        var n = 0
        try {
            c.contentResolver.query(uri, arrayOf("title", "begin", "end", "eventLocation", "eventStatus"), null, null, "begin")?.use { q ->
                while (q.moveToNext()) {
                    val title = q.getString(0) ?: "Untitled plan"
                    val start = q.getLong(1)
                    val end = maxOf(start, q.getLong(2))
                    val bytes = "$title|$start|$end|${q.getString(3)}|${q.getInt(4)}".toByteArray()
                    val hash = sha256(bytes)
                    val id = "D" + hash.take(24)
                    val s = Signal("$id:0", id, Modality.CALENDAR, title, Instant.ofEpochMilli(start).toString(), Span(start, end),
                        ZoneId.systemDefault().id, MIN, "calendar", place = q.getString(3)?.takeIf { it.isNotBlank() },
                        cancelled = q.getInt(4) == CalendarContract.Events.STATUS_CANCELED, provenance = "Device calendar")
                    if (dao.add(ArtifactRow(id, Modality.CALENDAR.name, title, "", hash, Origin.DEVICE.name, now, "OK", bytes.size.toLong(), 0), listOf(s.toRow()))) n++
                }
            }
            ImportResult("Device calendar", true, "$n new plans")
        } catch (e: SecurityException) {
            ImportResult("Device calendar", false, "Permission was not granted. You can import an .ics file instead.")
        }
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) { dao.delete(id); file(id).delete() }
    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        dao.deleteArtifacts(); dao.deleteAssertions(); dao.deleteLabels(); files.listFiles()?.forEach { it.delete() }
    }
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
