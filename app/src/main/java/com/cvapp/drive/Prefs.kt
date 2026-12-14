package com.cvapp.drive

import android.content.Context
import com.cvapp.drive.obd.ObdMemory

/**
 * Everything CVDrive keeps between runs, in its private preferences.
 *
 * The house key can only upload trips (never an HA token),
 * so app-private storage is enough for it.
 */
class Prefs(context: Context) : ObdMemory {
    private val p = context.applicationContext.getSharedPreferences("cvdrive", Context.MODE_PRIVATE)

    /** The associated dongle's Bluetooth address, upper case, or null before pairing. */
    var dongleAddress: String?
        get() = p.getString("dongle_address", null)
        set(v) = p.edit().putString("dongle_address", v).apply()

    /** "ble", or "tcp" for a Wi-Fi dongle or the test truck: then [tcpAddress] is the dongle. */
    var dongleKind: String
        get() = p.getString("dongle_kind", "ble") ?: "ble"
        set(v) = p.edit().putString("dongle_kind", v).apply()

    var tcpAddress: String
        get() = p.getString("tcp_address", "") ?: ""
        set(v) = p.edit().putString("tcp_address", v.trim()).apply()

    var dongleName: String
        get() = p.getString("dongle_name", "") ?: ""
        set(v) = p.edit().putString("dongle_name", v).apply()

    /** CompanionDeviceManager's id for the association (Android 13 and later), -1 before. */
    var associationId: Int
        get() = p.getInt("association_id", -1)
        set(v) = p.edit().putInt("association_id", v).apply()

    override var protocol: String?
        get() = p.getString("obd_protocol", null)
        set(v) = p.edit().putString("obd_protocol", v).apply()

    override var vin: String
        get() = p.getString("vin", "") ?: ""
        set(v) = p.edit().putString("vin", v).apply()

    /** The house's address on the home network, e.g. http://192.168.1.20:8123 or http://homeassistant.local:8123. */
    var houseUrl: String
        get() = p.getString("house_url", "") ?: ""
        set(v) = p.edit().putString("house_url", v.trim().trimEnd('/')).apply()

    var houseName: String
        get() = p.getString("house_name", "") ?: ""
        set(v) = p.edit().putString("house_name", v).apply()

    var houseKey: String
        get() = p.getString("house_key", "") ?: ""
        set(v) = p.edit().putString("house_key", v).apply()

    var lastSync: String
        get() = p.getString("last_sync", "") ?: ""
        set(v) = p.edit().putString("last_sync", v).apply()
}
