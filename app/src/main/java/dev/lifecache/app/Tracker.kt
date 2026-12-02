package dev.lifecache.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import java.time.Instant
import java.util.Locale

/**
 * Foreground only: samples while the app is open and the user has pressed Start, and stops when the app is left.
 * The recording becomes a CSV and goes through the same import path as any other location file.
 */
class Tracker(private val c: Context, private val onChange: (Int) -> Unit) : LocationListener {
    private val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val rows = mutableListOf<String>()
    var running = false
        private set

    /** Null on success, otherwise the reason to show. */
    fun start(): String? {
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return "Location permission was not granted. You can still import a GPX, CSV or JSON file."
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return "GPS is turned off on this device."
        rows.clear()
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10_000L, 0f, this)
        running = true
        onChange(0)
        return null
    }

    /** Returns the CSV, or null when too little was recorded. */
    fun stop(): ByteArray? {
        if (!running) return null
        lm.removeUpdates(this)
        running = false
        onChange(0)
        return if (rows.size < 2) null else ("time,lat,lon,accuracy\n" + rows.joinToString("\n") + "\n").toByteArray()
    }

    override fun onLocationChanged(l: Location) {
        rows += "%s,%.6f,%.6f,%.1f".format(Locale.ROOT, Instant.ofEpochMilli(l.time), l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else 30f)
        onChange(rows.size)
    }

    @Deprecated("Required by old Android versions") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}
}
