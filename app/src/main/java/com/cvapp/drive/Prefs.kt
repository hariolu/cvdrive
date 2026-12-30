package com.cvapp.drive

import android.content.Context
import com.cvapp.drive.alert.Notify
import com.cvapp.drive.alert.Rule
import com.cvapp.drive.alert.Setting
import com.cvapp.drive.obd.ObdMemory
import com.cvapp.drive.update.Release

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

    // Warnings and notices (alert/).

    fun rule(rule: Rule): Setting = Setting(p.getBoolean("warn_${rule.key}", true),
        p.getString("warn_${rule.key}_line", null)?.toDoubleOrNull() ?: rule.default)

    fun setRule(rule: Rule, setting: Setting) = p.edit().putBoolean("warn_${rule.key}", setting.on)
        .putString("warn_${rule.key}_line", rule.clamp(setting.line).toString()).apply()

    /** A new trouble code rings. */
    var codesOn: Boolean
        get() = p.getBoolean("warn_codes", true)
        set(v) = p.edit().putBoolean("warn_codes", v).apply()

    /** The stored codes last read, so only a new one rings. */
    var knownCodes: Set<String>
        get() = p.getString("known_codes", "")!!.split(",").filter { it.isNotEmpty() }.toSet()
        set(v) = p.edit().putString("known_codes", v.sorted().joinToString(",")).apply()

    fun notice(notice: Notify.Notice): Boolean = p.getBoolean("notice_${notice.key}", notice.default)
    fun setNotice(notice: Notify.Notice, on: Boolean) = p.edit().putBoolean("notice_${notice.key}", on).apply()

    // The screen.

    /** "phone" (Auto): as Android turns it; "upright" (Portrait); "sideways" (Landscape). The keys stay, the words changed. */
    var orientation: String
        get() = p.getString("screen_orientation", "phone") ?: "phone"
        set(v) = p.edit().putString("screen_orientation", v).apply()

    /** The screen stays on while the Drive tab or the night view is shown and the ECU answers. */
    var keepScreenOn: Boolean
        get() = p.getBoolean("screen_keep_on", true)
        set(v) = p.edit().putBoolean("screen_keep_on", v).apply()

    /** The Drive tab's readings in their order: the first two large. */
    var driveSlots: List<String>
        get() = p.getString("drive_slots", null)?.split(",")?.filter { it.isNotEmpty() }?.takeIf { it.size >= 2 } ?: DEFAULT_SLOTS
        set(v) = p.edit().putString("drive_slots", v.joinToString(",")).apply()

    /** The night view's readings in their order. */
    var nightSlots: List<String>
        get() = p.getString("night_slots", null)?.split(",")?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() } ?: NIGHT_SLOTS
        set(v) = p.edit().putString("night_slots", v.joinToString(",")).apply()

    /** The night view's own screen brightness, 0 to 1: low, it is for the dark. */
    var nightBrightness: Float
        get() = p.getFloat("night_brightness", NIGHT_BRIGHTNESS)
        set(v) = p.edit().putFloat("night_brightness", v).apply()

    // Updates (update/).

    var lastUpdateCheck: Long
        get() = p.getLong("update_checked", 0)
        set(v) = p.edit().putLong("update_checked", v).apply()

    /** A release found and not installed yet. */
    var pendingUpdate: Release?
        get() {
            val version = p.getString("update_version", null) ?: return null
            return Release(version, p.getString("update_notes", "") ?: "", p.getString("update_url", null) ?: return null,
                p.getString("update_name", null) ?: return null, p.getLong("update_size", 0))
        }
        set(v) = p.edit().putString("update_version", v?.versionName).putString("update_notes", v?.notes)
            .putString("update_url", v?.apkUrl).putString("update_name", v?.apkName).putLong("update_size", v?.sizeBytes ?: 0).apply()

    /** The driver is in Android's settings, allowing this app to install its updates. */
    var updateWaitsForPermission: Boolean
        get() = p.getBoolean("update_permission", false)
        set(v) = p.edit().putBoolean("update_permission", v).apply()

    /** The dongle was held when the update went to the installer; written at once, the process is about to end. */
    var heldAtUpdate: Boolean
        get() = p.getBoolean("update_held", false)
        set(v) { p.edit().putBoolean("update_held", v).commit() }

    companion object {
        val DEFAULT_SLOTS = listOf("speed", "rpm", "coolant_temp", "battery_voltage", "fuel_level", "engine_load",
            "intake_temp", "pedal_d", "mpg_instant", "maf", "timing_advance", "throttle")
        val NIGHT_SLOTS = listOf("speed", "coolant_temp", "battery_voltage", "fuel_level")
        const val NIGHT_BRIGHTNESS = 0.15f
    }
}
