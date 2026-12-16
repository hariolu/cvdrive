package com.cvapp.drive

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.cvapp.drive.obd.BleLink
import com.cvapp.drive.obd.Elm327
import com.cvapp.drive.obd.ObdSession
import com.cvapp.drive.obd.TcpLink
import com.cvapp.drive.trip.DriveState
import com.cvapp.drive.trip.Gps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/*
 * Holds the dongle while it is in reach and records while the ECU answers.
 *
 * Started by DongleWatch when Android sees the dongle (Companion Device Manager),
 * or by hand from the screen. It stays while any of these holds: the dongle is in
 * reach, the link is up, a trip is open (including its 10-minute hold). Then it
 * stops by itself.
 *
 * A BLE peripheral often stops advertising once connected, so Android may say the
 * dongle is gone while the link is fine: "gone" only stops the retries once the
 * link itself drops.
 */
class DriveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var linkJob: Job? = null
    private var tickJob: Job? = null
    @Volatile private var present = false
    @Volatile private var byHand = false
    @Volatile private var linkUp = false
    /** After an update the dongle is tried until then; if it answers no more, the service lets go by itself. */
    @Volatile private var resumeUntil = 0L
    private val wanted: Boolean get() = present || byHand || SystemClock.elapsedRealtime() < resumeUntil
    private lateinit var gps: Gps
    private var shown: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        gps = Gps(this, drive.recorder)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground(text(drive.recorder.state.value))
        when (intent?.action) {
            ACTION_PRESENT -> present = true
            ACTION_GONE -> {
                present = false
                resumeUntil = 0
            }
            ACTION_RESUME -> resumeUntil = SystemClock.elapsedRealtime() + RESUME_MS
            ACTION_START -> byHand = true
            ACTION_STOP -> {
                byHand = false
                present = false
                resumeUntil = 0
                linkJob?.cancel()
            }
            else -> present = true // restarted by the system: try, and stop if nothing is there
        }
        Log.i(TAG, "start: ${intent?.action} present=$present byHand=$byHand")
        if (wanted && linkJob?.isActive != true) linkJob = scope.launch { holdDongle() }
        if (tickJob?.isActive != true) tickJob = scope.launch { tick() }
        return START_NOT_STICKY
    }

    private suspend fun holdDongle() {
        val prefs = drive.prefs
        val recorder = drive.recorder
        while (scope.isActive && wanted) {
            val tcp = prefs.dongleKind == "tcp" && prefs.tcpAddress.isNotEmpty()
            val address = if (tcp) prefs.tcpAddress else prefs.dongleAddress
            if (address == null) {
                recorder.dongle("error", "No dongle paired", null)
                return
            }
            val link = if (tcp) TcpLink(address) else BleLink(this, address)
            try {
                recorder.dongle("connecting", if (tcp) address else prefs.dongleName, null)
                link.open()
                linkUp = true
                val elm = Elm327(link, onRaw = recorder::raw)
                ObdSession(recorder, prefs).run(elm)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "dongle: ${e.message}")
                recorder.dongle("error", e.message ?: e.javaClass.simpleName, null)
            } finally {
                linkUp = false
                link.close()
                recorder.ecuGone()
            }
            delay(RETRY_MS)
        }
        recorder.dongle("idle", "", null)
    }

    private suspend fun tick() {
        val recorder = drive.recorder
        while (scope.isActive) {
            recorder.step()
            recorder.flush()
            val active = recorder.active
            val recording = recorder.recording
            launch(Dispatchers.Main) { if (recording) gps.start() else gps.stop() }
            val state = recorder.state.value
            val line = text(state)
            if (line != shown) goForeground(line)
            if (!wanted && !linkUp && !active && linkJob?.isActive != true) {
                Log.i(TAG, "nothing to hold: stopping")
                launch(Dispatchers.Main) { gps.stop(); stopSelf() }
                return
            }
            delay(1000)
        }
    }

    private fun launch(context: kotlin.coroutines.CoroutineContext, block: suspend CoroutineScope.() -> Unit) =
        scope.launch(context, block = block)

    private fun text(s: DriveState): String = when {
        s.tripId != null && s.holding -> "Engine off: the trip stays open 10 min"
        s.tripId != null -> "Recording" + (s.speedMph?.let { " · %.0f mph".format(it) } ?: "") +
            (if (!gps.allowed) " · no route, location not allowed" else if (!s.gpsFix) " · no GPS yet" else "")
        s.dongle == "connecting" -> "Connecting to the dongle"
        s.dongle == "no-ecu" -> "Dongle connected, waiting for the ignition"
        s.dongle == "connected" -> "The ECU answers"
        s.dongle == "error" -> "Dongle: ${s.detail}"
        else -> "Waiting for the dongle"
    }

    private fun goForeground(text: String) {
        shown = text
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, DriveApp.CHANNEL_DRIVE)
            .setSmallIcon(R.drawable.ic_stat_drive)
            .setContentTitle("CVDrive")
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
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        // Nothing steps a trip once the service is gone, so an open one is sealed now
        // (the service stops by itself only with no trip open; this is for a kill).
        drive.recorder.seal()
        gps.stop()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CVDrive"
        private const val NOTIFICATION_ID = 1
        private const val RETRY_MS = 5_000L
        private const val RESUME_MS = 2 * 60_000L
        const val ACTION_PRESENT = "com.cvapp.drive.PRESENT"
        const val ACTION_GONE = "com.cvapp.drive.GONE"
        const val ACTION_START = "com.cvapp.drive.START"
        /** The app was replaced by its update while it held the dongle. */
        const val ACTION_RESUME = "com.cvapp.drive.RESUME"
        const val ACTION_STOP = "com.cvapp.drive.STOP"

        fun send(context: Context, action: String) {
            context.startForegroundService(Intent(context, DriveService::class.java).setAction(action))
        }
    }
}
