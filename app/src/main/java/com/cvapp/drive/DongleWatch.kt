package com.cvapp.drive

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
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
        DriveService.send(this, DriveService.ACTION_PRESENT)
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        Log.i(TAG, "dongle out of reach")
        DriveService.send(this, DriveService.ACTION_GONE)
    }

    @Deprecated("Android 12")
    override fun onDeviceAppeared(address: String) {
        Log.i(TAG, "dongle in reach (12)")
        DriveService.send(this, DriveService.ACTION_PRESENT)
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
