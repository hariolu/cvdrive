package com.cvapp.drive.map

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.util.Log
import com.cvapp.drive.DriveApp
import com.cvapp.drive.MainActivity
import com.cvapp.drive.R
import com.cvapp.drive.drive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/*
 * Downloads the states asked for, one at a time, in the foreground so the screen
 * going dark does not stop it. Wi-Fi only: a state is a hundred megabytes or more.
 */
class MapService : Service() {
    private val queue = ArrayDeque<String>()
    private val stop = AtomicBoolean(false)
    /** A worker is taking states off [queue]; read and written under its lock. */
    private var running = false
    @Volatile private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        when (intent?.action) {
            ACTION_GET -> {
                // Started with startForegroundService: in the foreground before anything else.
                foreground("Maps", null)
                val code = intent.getStringExtra(EXTRA_CODE)
                val start = synchronized(queue) {
                    if (code != null && code !in queue) queue.addLast(code)
                    (!running).also { running = true }
                }
                if (start) thread(name = "cvdrive-maps") { work() }
            }
            ACTION_STOP -> {
                stop.set(true)
                val idle = synchronized(queue) { queue.clear(); asked.clear(); !running }
                if (idle) stopSelf(startId)
            }
            else -> if (synchronized(queue) { !running }) stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** Android 15 allows a download six hours a day; what came is kept and Resume goes on. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stop.set(true)
        synchronized(queue) { queue.clear(); asked.clear() }
        stopSelf()
    }

    private fun work() {
        val store = drive.maps
        while (true) {
            val code = synchronized(queue) {
                queue.removeFirstOrNull().also { if (it == null) running = false }
            } ?: break
            stop.set(false)
            val state = drive.states.firstOrNull { it.code == code } ?: continue
            working = code
            try {
                if (!unmetered(this)) {
                    store.region(code)?.let { store.mark(code, MapStore.STOPPED, "Waiting for Wi-Fi") }
                    continue
                }
                foreground(state.name, 0)
                val old = store.region(code)
                val plan = MapDownload.cached(code)
                    ?: runCatching { MapDownload.plan(state, old?.build?.takeIf { old.state != MapStore.DONE && it.isNotEmpty() }) }
                        .recover { if (it is Protomaps.GoneException) MapDownload.plan(state) else throw it }.getOrThrow()
                var shown = -1
                MapDownload.run(store, plan, stop) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    if (pct != shown) { shown = pct; foreground(state.name, pct) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "map of $code: ${e.message}")
                if (store.region(code) != null) store.mark(code, MapStore.FAILED, e.message ?: e.javaClass.simpleName)
            } finally {
                working = null
                asked.remove(code)
            }
        }
        // A state asked for after the queue ran dry started its own worker and a newer start id.
        if (stopSelfResult(lastStart)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun foreground(what: String, pct: Int?) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopIntent = PendingIntent.getService(this, 1, Intent(this, MapService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, DriveApp.CHANNEL_DRIVE)
            .setSmallIcon(R.drawable.ic_stat_drive)
            .setContentTitle("Downloading the map")
            .setContentText(if (pct == null) what else "$what · $pct %")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { if (pct != null) setProgress(100, pct, false) }
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .build()
        startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        private const val TAG = "CVDrive"
        private const val NOTIFICATION_ID = 2
        const val ACTION_GET = "com.cvapp.drive.MAP_GET"
        const val ACTION_STOP = "com.cvapp.drive.MAP_STOP"
        const val EXTRA_CODE = "code"

        /** States asked for and not yet done with, and the one being downloaded now. */
        val asked: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile var working: String? = null
            private set

        fun get(context: Context, code: String) {
            asked += code
            context.startForegroundService(Intent(context, MapService::class.java).setAction(ACTION_GET).putExtra(EXTRA_CODE, code))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, MapService::class.java).setAction(ACTION_STOP))
        }

        fun unmetered(context: Context): Boolean {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }
}
