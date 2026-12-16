package com.cvapp.drive.update

import android.companion.CompanionDeviceManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.cvapp.drive.DriveService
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
        val address = prefs.dongleAddress
        if (address != null && prefs.dongleKind == "ble") runCatching {
            @Suppress("DEPRECATION")
            context.getSystemService(CompanionDeviceManager::class.java).startObservingDevicePresence(address)
        }.onFailure { Log.w("CVDrive", "observing after the update: ${it.message}") }
        if (!prefs.heldAtUpdate) return
        prefs.heldAtUpdate = false
        runCatching { DriveService.send(context, DriveService.ACTION_RESUME) }
            .onFailure { Log.w("CVDrive", "start after the update: ${it.message}") }
    }
}
