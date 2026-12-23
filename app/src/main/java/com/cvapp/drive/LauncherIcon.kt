package com.cvapp.drive

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.cvapp.drive.trip.SEALED

/*
 * The launcher's icon tells where the trips are: the teal one when the house has them all,
 * the sand one while a trip waits on the phone. Android has no way to change an icon, only
 * two launcher entries (activity aliases in the manifest) of which one is enabled. Disabling
 * the entry the app was opened from closes its screen, so the change waits until nobody looks.
 */
object LauncherIcon {
    private const val HOME = "com.cvapp.drive.MainActivity"
    private const val WAITING = "com.cvapp.drive.TripsWaiting"

    /** The app's screen is in view: [refresh] then waits for the screen's leaving, which calls it again. */
    @Volatile var inView = false

    fun refresh(context: Context) {
        if (inView) return
        val app = context.drive
        show(app, app.prefs.houseKey.isNotEmpty() && app.store.trips(SEALED).isNotEmpty())
    }

    @Synchronized
    private fun show(app: DriveApp, waiting: Boolean) {
        val (on, off) = if (waiting) WAITING to HOME else HOME to WAITING
        val pm = app.packageManager
        fun state(name: String) = pm.getComponentEnabledSetting(ComponentName(app, name))
        fun shown(name: String) = when (state(name)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> name == HOME
            else -> false
        }
        if (shown(on) && !shown(off)) return
        // The new one first: at no moment is the app without an entry.
        pm.setComponentEnabledSetting(ComponentName(app, on), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(ComponentName(app, off), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        Log.i("CVDrive", "icon: " + if (waiting) "trips wait" else "all at the house")
    }
}
