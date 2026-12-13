package com.cvapp.drive.trip

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper

/**
 * The phone's own GPS, once a second, through LocationManager: no Google Play
 * services (CVapp's rule). Runs only while a trip is open, so the phone never
 * records where it is otherwise.
 */
@SuppressLint("MissingPermission") // started only with location granted
class Gps(context: Context, private val recorder: Recorder) {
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

    fun start() {
        if (running || manager == null || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) return
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
        running = true
    }

    fun stop() {
        if (!running) return
        manager?.removeUpdates(listener)
        running = false
        recorder.gpsLost()
    }
}
