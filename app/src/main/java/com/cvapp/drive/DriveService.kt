package com.cvapp.drive

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.cvapp.drive.obd.BleLink
import com.cvapp.drive.obd.Elm327
import com.cvapp.drive.obd.ObdSession
import com.cvapp.drive.obd.TcpLink
import com.cvapp.drive.trip.DriveState
import com.cvapp.drive.trip.Gps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Holds the dongle while it is in reach and records while the ECU answers.
 *
 * Started by DongleWatch when Android sees the dongle (Companion Device Manager),
 * or by hand from the screen. Once the link has been up it finds the dongle again by
 * itself after every loss, for hours ([Reach] says how and why). It stays while any of
 * these holds: the link is up, the dongle is looked for, a trip is open (including its
 * 10-minute hold). Then it stops by itself.
 */
class DriveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var linkJob: Job? = null
    private var tickJob: Job? = null
    private val reach = Reach(SystemClock::elapsedRealtime)
    @Volatile private var linkUp = false
    /** The wait for the dongle that is on now, to be cut short when Android hears it. */
    @Volatile private var waiting: BleLink? = null
    @Volatile private var lastStart = 0
    private val bluetoothOn = MutableStateFlow(true)
    private lateinit var gps: Gps
    private var shown: String? = null

    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = readBluetooth()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        Presence.standDown(this)
        gps = Gps(this, drive.recorder)
        registerReceiver(bluetooth, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        readBluetooth()
    }

    private fun readBluetooth() {
        val on = getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        if (on != bluetoothOn.value) drive.journal.note(if (on) "Bluetooth on" else "Bluetooth off")
        bluetoothOn.value = on
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (!goForeground(text(drive.recorder.state.value))) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        drive.journal.note("start: ${intent?.action?.substringAfterLast('.') ?: "by the system"}")
        when (intent?.action) {
            ACTION_PRESENT -> {
                switchTo(drive.prefs.vehicleWithAdapter(intent.getStringExtra(EXTRA_ADDRESS)))
                reach.heard()
                waiting?.giveUp()
            }
            ACTION_SWITCH -> {
                // The screen chose another vehicle: let go of the old adapter, the loop takes the new one.
                if (!drive.recorder.active) {
                    linkJob?.cancel()
                    reach.heard()
                }
            }
            ACTION_GONE -> reach.gone()
            ACTION_START -> {
                reach.asked()
                waiting?.giveUp()
            }
            ACTION_STOP -> {
                reach.stopped()
                linkJob?.cancel()
            }
            else -> reach.resumed() // ACTION_RESUME, or restarted by the system after it ended the process
        }
        Log.i(TAG, "start: ${intent?.action} wanted=${reach.wanted}")
        hold()
        if (tickJob?.isActive != true) tickJob = scope.launch { tick() }
        return START_STICKY
    }

    /**
     * Android heard the adapter of another vehicle than the current one: that one becomes
     * current, unless a trip is open in this one. The link to the old adapter, if any, is let go.
     */
    private fun switchTo(vehicle: com.cvapp.drive.vehicle.Vehicle?) {
        val prefs = drive.prefs
        if (vehicle == null || vehicle.id == prefs.current.id || drive.recorder.active) return
        drive.journal.note("adapter of another vehicle in reach: switching")
        prefs.select(vehicle.id)
        linkJob?.cancel()
    }

    @Synchronized
    private fun hold() {
        val last = linkJob
        if (!reach.wanted || last?.isActive == true) return
        linkJob = scope.launch {
            last?.join() // one that was cancelled is still closing its link
            holdDongle()
        }
    }

    private suspend fun holdDongle() {
        val prefs = drive.prefs
        val recorder = drive.recorder
        var misses = 0
        while (reach.wanted) {
            val tcp = prefs.dongleKind == "tcp" && prefs.tcpAddress.isNotEmpty()
            val address = if (tcp) prefs.tcpAddress else prefs.dongleAddress
            if (address == null) {
                recorder.dongle("error", "no OBD adapter paired", null)
                reach.stopped()
                return
            }
            if (!tcp && !bluetoothOn.value) {
                recorder.dongle("looking", "Bluetooth is off", null)
                bluetoothOn.first { it }
            }
            val attempt = if (tcp) Reach.Attempt(false, 0) else reach.next()
            val link = if (tcp) TcpLink(address) else BleLink(this, address, attempt.background, attempt.ms)
            val began = SystemClock.elapsedRealtime()
            var upSince = 0L
            try {
                if (attempt.background || misses > 0) recorder.dongle("looking", "", null)
                else recorder.dongle("connecting", if (tcp) address else prefs.dongleName, null)
                waiting = (link as? BleLink)?.takeIf { attempt.background }
                link.open()
                waiting = null
                upSince = SystemClock.elapsedRealtime()
                misses = 0
                linkUp = true
                reach.linked()
                drive.journal.note("link up" + if (attempt.background) " (waited)" else "")
                val elm = Elm327(link, onRaw = recorder::raw)
                ObdSession(recorder, prefs).run(elm)
            } catch (e: Exception) {
                // Only a stopped service is a cancellation; a timeout dressed as one is a broken link.
                currentCoroutineContext().ensureActive()
                if (upSince != 0L) {
                    Log.w(TAG, "dongle: ${e.message}")
                    drive.journal.note("link lost: ${e.message}")
                    // The ECU was answering: no key turned off, the recording stopped mid-drive.
                    if (recorder.recording) drive.watch.lost()
                }
                // Not in reach is no error once it is looked for; the first tries say what went wrong.
                recorder.dongle(if (reach.wanted) "looking" else "error", e.message ?: e.javaClass.simpleName, null)
            } finally {
                waiting = null
                val useful = recorder.state.value.ignition
                linkUp = false
                // A stopped service is cancelled, and a cancelled close would leave the link open and the trip recording.
                withContext(NonCancellable) { link.close() }
                recorder.ecuGone()
                if (upSince != 0L) {
                    if (currentCoroutineContext().isActive) reach.lost(SystemClock.elapsedRealtime() - upSince, useful)
                    else reach.dropped()
                }
            }
            // A try that ran its time goes straight on to the next: between two of them nothing listens.
            misses++
            if (upSince != 0L) rest(reach.pause())
            else if (SystemClock.elapsedRealtime() - began < 1000) {
                // Refused at once. A few times is Android settling; for ever is not worth staying awake for.
                if (misses <= 5) rest(REFUSED_MS) else delay(REFUSED_MS)
            } else if (tcp) delay(REFUSED_MS)
        }
        recorder.dongle("idle", "", null)
    }

    /** A pause that is really this long: asleep, the phone would stretch it to minutes with nobody listening. */
    private suspend fun rest(ms: Long) {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cvdrive:retry")
        lock.acquire(ms + 1000)
        try {
            delay(ms)
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private suspend fun tick() {
        val recorder = drive.recorder
        while (scope.isActive) {
            recorder.step()
            recorder.flush()
            try {
                drive.watch.tick()
            } catch (e: Exception) {
                Log.w(TAG, "watch: ${e.message}")
            }
            val active = recorder.active
            val recording = recorder.recording
            launch(Dispatchers.Main) { if (recording) gps.start() else gps.stop() }
            val state = recorder.state.value
            val line = text(state)
            if (line != shown) goForeground(line)
            if (reach.wanted) {
                hold()
            } else if (!linkUp) {
                linkJob?.cancel()
                if (!active && withContext(Dispatchers.Main) { letGo() }) return
            }
            delay(1000)
        }
    }

    /** Stop, unless a start is on its way: Android would drop that one with the service. */
    private fun letGo(): Boolean {
        if (reach.wanted || !stopSelfResult(lastStart)) return false
        Log.i(TAG, "nothing to hold: stopping")
        drive.journal.note("nothing to hold: stopped")
        drive.recorder.dongle("idle", "", null)
        gps.stop()
        if (!reach.stoppedByHand) Presence.standWatch(this)
        return true
    }

    private fun launch(context: kotlin.coroutines.CoroutineContext, block: suspend CoroutineScope.() -> Unit) =
        scope.launch(context, block = block)

    private fun text(s: DriveState): String = when {
        s.tripId != null && s.holding -> "Engine off · trip ends in 10 min"
        s.tripId != null -> "Recording" + (s.speedMph?.let { " · %.0f mph".format(it) } ?: "") +
            (if (!gps.allowed) " · no location permission" else if (!s.gpsFix) " · waiting for GPS" else "")
        s.dongle == "connecting" -> "Connecting to the OBD adapter…"
        s.dongle == "looking" -> if (bluetoothOn.value) "Searching for the OBD adapter…" else "Bluetooth is off"
        s.dongle == "no-ecu" -> "Connected · ignition off"
        s.dongle == "connected" -> "Connected"
        s.dongle == "error" -> "Can't connect: ${s.detail}"
        else -> "Waiting for the OBD adapter"
    }

    /** False if Android does not let the service run now. */
    private fun goForeground(text: String): Boolean {
        shown = text
        val open = PendingIntent.getActivity(this, 0, Intent(this, HomeActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, DriveApp.CHANNEL_DRIVE)
            .setSmallIcon(R.drawable.ic_stat_drive)
            .setContentTitle(drive.prefs.current.title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            (if (gps.allowed) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        try {
            startForeground(NOTIFICATION_ID, notification, types)
        } catch (e: Exception) {
            // Android 14 refuses a type whose permission is missing; record without the GPS rather than not at all.
            Log.w(TAG, "foreground with $types refused: ${e.message}")
            try {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } catch (e: Exception) {
                drive.journal.note("refused by Android: ${e.message}")
                return false
            }
        }
        return true
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        unregisterReceiver(bluetooth)
        // Nothing steps a trip once the service is gone, so an open one is sealed now
        // (the service stops by itself only with no trip open; this is for a kill).
        drive.recorder.seal()
        gps.stop()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CVDrive"
        private const val NOTIFICATION_ID = 1
        private const val REFUSED_MS = 5_000L
        const val ACTION_PRESENT = "com.cvapp.drive.PRESENT"
        const val ACTION_GONE = "com.cvapp.drive.GONE"
        const val ACTION_START = "com.cvapp.drive.START"
        /** The app was replaced by its update while it held the dongle. */
        const val ACTION_RESUME = "com.cvapp.drive.RESUME"
        const val ACTION_STOP = "com.cvapp.drive.STOP"
        /** The screen chose another vehicle. */
        const val ACTION_SWITCH = "com.cvapp.drive.SWITCH"
        /** With PRESENT: the adapter Android heard, when it says. */
        const val EXTRA_ADDRESS = "address"

        @Volatile private var running = false

        fun send(context: Context, action: String, address: String? = null) {
            // "Gone" and a vehicle chosen have nothing to say to a service that is not there.
            if ((action == ACTION_GONE || action == ACTION_SWITCH) && !running) return
            context.startForegroundService(Intent(context, DriveService::class.java).setAction(action)
                .apply { if (address != null) putExtra(EXTRA_ADDRESS, address.uppercase()) })
        }
    }
}
