package com.cvapp.drive.trip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.util.Log

/**
 * The phone's own GPS, once a second, through LocationManager: no Google Play
 * services (CVapp's rule). Runs only while a trip is open, so the phone never
 * records where it is otherwise.
 */
@SuppressLint("MissingPermission") // start() asks first
class Gps(private val context: Context, private val recorder: Recorder) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var running = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            recorder.fix(
                Fix(
                    utc = location.time / 1000.0,
                    lat = location.latitude,
                    lon = location.longitude,
                    alt = if (location.hasAltitude()) location.altitude else null,
                    speedMph = if (location.hasSpeed()) location.speed * 2.23694 else null,
                    heading = if (location.hasBearing()) location.bearing.toDouble() else null,
                    sats = location.extras?.getInt("satellites")?.takeIf { it > 0 },
                    accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
                )
            )
        }

        override fun onProviderDisabled(provider: String) {
            recorder.gpsLost()
        }

        override fun onProviderEnabled(provider: String) {}
    }

    val allowed get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Asked again every second of a trip: without the permission the trip goes on with no route,
     *  and gets one from the moment location is allowed. */
    fun start() {
        if (running || manager == null || !allowed || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) return
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
            running = true
        } catch (e: SecurityException) {
            Log.w("CVDrive", "no location: ${e.message}")
        }
    }

    fun stop() {
        if (!running) return
        manager?.removeUpdates(listener)
        running = false
        recorder.gpsLost()
    }
}
