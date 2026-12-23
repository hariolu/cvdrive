package com.cvapp.drive.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.cvapp.drive.DriveService
import com.cvapp.drive.Presence
import com.cvapp.drive.drive

/**
 * Runs once in the new version. The update stopped the service, and Android tells
 * of the dongle only when it comes into reach: one that was held all along would
 * stay unheard until the truck had left and come back.
 */
class Updated : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Updater.clean(context)
        val prefs = context.drive.prefs
        Presence.watch(context)
        if (!prefs.heldAtUpdate) return
        prefs.heldAtUpdate = false
        runCatching { DriveService.send(context, DriveService.ACTION_RESUME) }
            .onFailure { Log.w("CVDrive", "start after the update: ${it.message}") }
    }
}
