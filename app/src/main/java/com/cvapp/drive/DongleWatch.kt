package com.cvapp.drive

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import android.util.Log

/**
 * Android binds this when the associated dongle comes into reach or leaves it
 * (CompanionDeviceManager.startObservingDevicePresence). Being a companion app is
 * what lets CVDrive start its foreground service from the background.
 *
 * "Leaves" is not to be taken at its word, and a return may not be told at all: see [Reach].
 */
class DongleWatch : CompanionDeviceService() {
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        Log.i(TAG, "dongle in reach")
        // Called on Android 13 and later only; the check is for lint.
        val address = if (Build.VERSION.SDK_INT >= 33) associationInfo.deviceMacAddress?.toString() else null
        DriveService.send(this, DriveService.ACTION_PRESENT, address)
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        Log.i(TAG, "dongle out of reach")
        DriveService.send(this, DriveService.ACTION_GONE)
    }

    @Deprecated("Android 12")
    override fun onDeviceAppeared(address: String) {
        Log.i(TAG, "dongle in reach (12)")
        DriveService.send(this, DriveService.ACTION_PRESENT, address)
    }

    @Deprecated("Android 12")
    override fun onDeviceDisappeared(address: String) {
        Log.i(TAG, "dongle out of reach (12)")
        DriveService.send(this, DriveService.ACTION_GONE)
    }

    companion object {
        private const val TAG = "CVDrive"
    }
}
