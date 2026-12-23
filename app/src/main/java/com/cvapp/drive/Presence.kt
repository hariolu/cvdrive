package com.cvapp.drive

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.companion.CompanionDeviceManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

/*
 * What wakes the app when the dongle comes into reach and no service is there to look.
 *
 * Two of them. Android's watch for a companion device ([DongleWatch]) lives through
 * reboots and needs nothing from us, but it can hold the dongle for near when it is not,
 * and then says nothing on its return ([Reach]). So while the service is gone the app
 * keeps a scan of its own too: the same kind Android's watch uses, kept by the phone's
 * Bluetooth and not by a process, and started afresh each time, so it holds no old belief.
 */
object Presence {
    private const val TAG = "CVDrive"

    /** Ask Android to watch for the dongle; it remembers until told otherwise. */
    fun watch(context: Context) {
        val address = dongle(context) ?: return
        runCatching {
            @Suppress("DEPRECATION")
            context.getSystemService(CompanionDeviceManager::class.java).startObservingDevicePresence(address)
        }.onFailure { Log.w(TAG, "observing the dongle: ${it.message}") }
    }

    fun mayScan(context: Context) =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    /** The service is going: wake it at the dongle's first advertisement. */
    @SuppressLint("MissingPermission") // mayScan
    fun standWatch(context: Context) {
        val address = dongle(context) ?: return
        if (!mayScan(context)) return context.drive.journal.note("no watch of its own: Nearby devices not allowed in full")
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH)
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .build()
        val answer = runCatching {
            scanner.startScan(listOf(ScanFilter.Builder().setDeviceAddress(address).build()), settings, heard(context))
        }.getOrElse { Log.w(TAG, "own watch: ${it.message}"); -1 }
        context.drive.journal.note("on watch" + if (answer == 0) "" else ": refused ($answer)")
    }

    @SuppressLint("MissingPermission")
    fun standDown(context: Context) {
        if (!mayScan(context)) return
        runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(heard(context))
        }
    }

    private fun dongle(context: Context): String? =
        context.drive.prefs.let { if (it.dongleKind == "ble") it.dongleAddress else null }

    /** Mutable, because Bluetooth writes what it heard into it; explicit, so it can only come here. */
    private fun heard(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 2, Intent(context, DongleHeard::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
}

/** The app's own watch heard the dongle. */
class DongleHeard : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.drive.journal.note("own watch: dongle in reach")
        Presence.standDown(context)
        runCatching { DriveService.send(context, DriveService.ACTION_PRESENT) }
            .onFailure { context.drive.journal.note("start refused: ${it.message}") }
    }
}
