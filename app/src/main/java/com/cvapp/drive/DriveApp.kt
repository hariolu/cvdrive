package com.cvapp.drive

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.cvapp.drive.house.SyncJob
import com.cvapp.drive.map.MapStore
import com.cvapp.drive.map.UsState
import com.cvapp.drive.trip.Recorder
import com.cvapp.drive.trip.SEALED
import com.cvapp.drive.trip.TripStore
import java.io.File

class DriveApp : Application() {
    lateinit var store: TripStore
        private set
    lateinit var recorder: Recorder
        private set
    lateinit var prefs: Prefs
        private set
    /** The downloaded maps, one file for every state. */
    val maps: MapStore by lazy { MapStore(File(filesDir, "maps/maps.mbtiles")) }
    /** The states a map can be downloaded for. */
    val states: List<UsState> by lazy { UsState.parseAll(assets.open("map/states.json").bufferedReader().use { it.readText() }) }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        store = TripStore(File(filesDir, "trips"))
        // A new process has no trip open: whatever is open was left by a killed one.
        store.recover()
        store.prune()
        // Trips summed up by 0.3 and older counted the hold's GPS and voltage as the trip.
        Thread { store.upgrade() }.start()
        recorder = Recorder(store)
        recorder.onSealed = { SyncJob.schedule(this) }

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_DRIVE, "Recording", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while CVDrive holds the dongle or records a trip"
                setShowBadge(false)
            }
        )
        if (store.trips(SEALED).isNotEmpty()) SyncJob.schedule(this)
    }

    companion object {
        const val CHANNEL_DRIVE = "drive"
    }
}

val android.content.Context.drive: DriveApp get() = applicationContext as DriveApp
