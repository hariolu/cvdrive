package com.cvapp.drive.house

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.cvapp.drive.LauncherIcon
import com.cvapp.drive.alert.Notify
import com.cvapp.drive.drive
import com.cvapp.drive.trip.SEALED
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/*
 * Hands sealed trips to the house. Android runs this once the phone is on an
 * unmetered network (Wi-Fi); the job then asks the house's LAN address whether it
 * is there. Not home: it tries again in five minutes, as long as trips are waiting.
 * Persisted, so a reboot does not lose it. JobScheduler is Android's own: no
 * Google, no library.
 */
class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "cvdrive-sync") {
            val again = try {
                syncAll(this)
            } catch (e: Exception) {
                Log.w(TAG, "sync: ${e.message}")
                true
            }
            jobFinished(params, false)
            if (again) schedule(this, RETRY_MS)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    companion object {
        private const val TAG = "CVDrive"
        private const val JOB_ID = 7
        const val RETRY_MS = 5 * 60_000L

        fun schedule(context: Context, delayMs: Long = 0) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, SyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setMinimumLatency(delayMs)
                .setPersisted(true)
                .build()
            context.getSystemService(JobScheduler::class.java).schedule(job)
        }

        /** Returns true if trips are still waiting and it is worth trying again later. */
        fun syncAll(context: Context): Boolean {
            val app = context.drive
            val prefs = app.prefs
            val waiting = app.store.trips(SEALED)
            if (waiting.isEmpty()) return app.recorder.active // the open one is this job's to look after
            if (prefs.houseUrl.isEmpty() || prefs.houseKey.isEmpty()) return false // not paired: nothing to try
            val house = House(prefs.houseUrl, prefs.houseKey)
            val hello = try {
                house.hello()
            } catch (e: Exception) {
                Log.i(TAG, "house not here: ${e.message}")
                return true
            }
            var left = false
            var taken = 0
            for (trip in waiting) {
                val id = trip.getString("id")
                val sent = try {
                    house.upload(id, app.store.dbFile(id), trip.getString("sha256"), hello.optBoolean("gzip"))
                } catch (e: Exception) {
                    Log.w(TAG, "upload $id: ${e.message}")
                    false
                }
                if (sent) {
                    app.store.markSynced(id, hello.optString("house"))
                    taken++
                } else left = true
                app.journal.note("trip $id " + if (sent) "handed over" else "not taken")
            }
            LauncherIcon.refresh(context)
            Notify.sent(context, taken)
            prefs.lastSync = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()) +
                if (left) " (some left)" else ""
            return left || app.recorder.active
        }
    }
}
