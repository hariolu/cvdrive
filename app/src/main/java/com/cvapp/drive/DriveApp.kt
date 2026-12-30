package com.cvapp.drive

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.cvapp.drive.alert.Notify
import com.cvapp.drive.alert.Watch
import com.cvapp.drive.house.SyncJob
import com.cvapp.drive.map.MapStore
import com.cvapp.drive.map.UsState
import com.cvapp.drive.trip.Recorder
import com.cvapp.drive.trip.SEALED
import com.cvapp.drive.trip.TripStore
import com.cvapp.drive.vehicle.Garage
import java.io.File
import kotlin.concurrent.thread

class DriveApp : Application() {
    lateinit var store: TripStore
        private set
    lateinit var recorder: Recorder
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var journal: Journal
        private set
    /** The warnings and notices, judged from the service's tick. */
    lateinit var watch: Watch
        private set
    /** The downloaded maps, one file for every state. */
    val maps: MapStore by lazy { MapStore(File(filesDir, "maps/maps.mbtiles")) }
    /** The states a map can be downloaded for. */
    val states: List<UsState> by lazy { UsState.parseAll(assets.open("map/states.json").bufferedReader().use { it.readText() }) }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        prefs.onVin = { Garage.identify(this, it.id) }
        journal = Journal(File(filesDir, "journal.txt"))
        journal.started(this, BuildConfig.VERSION_NAME)
        store = TripStore(File(filesDir, "trips"))
        // A new process has no trip open: whatever is open was left by a killed one.
        store.recover().forEach { journal.note("trip $it closed after the fact") }
        store.prune()
        // Trips summed up by 0.3 and older counted the hold's GPS and voltage as the trip.
        Thread { store.upgrade() }.start()
        recorder = Recorder(store)
        recorder.journal = { journal.tail() }
        recorder.onOpened = { id ->
            journal.note("trip $id opened")
            store.tag(id, "vehicle", prefs.current.id)
            // If the process dies with the trip open, this job starts it again: the trip is closed and handed over.
            SyncJob.schedule(this, SyncJob.RETRY_MS)
        }
        watch = Watch(this)
        recorder.onSealed = {
            journal.note("trip ${it.optString("id")} closed, ${it.optDouble("distance_mi")} mi")
            LauncherIcon.refresh(this)
            SyncJob.schedule(this)
            // A notice is never worth a trip: whatever it does, the trip is sealed and handed over.
            runCatching { watch.sealed(it) }.onFailure { e -> Log.w("CVDrive", "trip notice: $e") }
        }
        recorder.onCodes = { codes -> runCatching { watch.codes(codes) }.onFailure { e -> Log.w("CVDrive", "codes notice: $e") } }

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_DRIVE, "Connection status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while CVDrive is connected to the OBD adapter or recording a trip"
                setShowBadge(false)
            }
        )
        Notify.channels(this)
        thread { Garage.catchUp(this) }
        if (store.trips(SEALED).isNotEmpty()) SyncJob.schedule(this)
        // Not at once: a tap on the icon may be what started the process, and its screen comes next.
        Handler(Looper.getMainLooper()).postDelayed({ thread { LauncherIcon.refresh(this) } }, 3000)
    }

    companion object {
        const val CHANNEL_DRIVE = "drive"
    }
}

val android.content.Context.drive: DriveApp get() = applicationContext as DriveApp
