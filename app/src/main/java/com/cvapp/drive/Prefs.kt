package com.cvapp.drive

import android.content.Context
import com.cvapp.drive.alert.Notify
import com.cvapp.drive.alert.Rule
import com.cvapp.drive.alert.Setting
import com.cvapp.drive.obd.ObdMemory
import com.cvapp.drive.update.Release
import com.cvapp.drive.vehicle.Defaults
import com.cvapp.drive.vehicle.Limit
import com.cvapp.drive.vehicle.Vehicle

/**
 * Everything CVDrive keeps between runs, in its private preferences.
 *
 * The house key can only upload trips (never an HA token),
 * so app-private storage is enough for it.
 */
class Prefs(context: Context) : ObdMemory {
    private val p = context.applicationContext.getSharedPreferences("cvdrive", Context.MODE_PRIVATE)

    // Vehicles (vehicle/): every one with its adapter and limits; the app connects to the current one.

    private val lock = Any()
    private var cache: MutableList<Vehicle>? = null

    /** Told when the current vehicle's VIN is read for the first time or changes: it is identified then. */
    var onVin: ((Vehicle) -> Unit)? = null

    private fun load(): MutableList<Vehicle> {
        cache?.let { return it }
        var list = Vehicle.listFromJson(p.getString("vehicles", null)).toMutableList()
        if (list.isEmpty()) {
            list = mutableListOf(migrate())
            p.edit().putString("vehicles", Vehicle.listToJson(list)).putString("vehicle_current", list[0].id).apply()
        }
        cache = list
        return list
    }

    private fun save() {
        val list = cache ?: return
        p.edit().putString("vehicles", Vehicle.listToJson(list)).apply()
    }

    /** Before 0.8 the one dongle, the VIN and the warnings were kept loose: they become the first vehicle. */
    private fun migrate(): Vehicle = Vehicle(newId()).apply {
        adapterAddress = p.getString("dongle_address", null)
        adapterKind = p.getString("dongle_kind", "ble") ?: "ble"
        tcpAddress = p.getString("tcp_address", "") ?: ""
        adapterName = p.getString("dongle_name", "") ?: ""
        associationId = p.getInt("association_id", -1)
        protocol = p.getString("obd_protocol", null)
        vin = p.getString("vin", "") ?: ""
        for (rule in Rule.values()) {
            // Written only once changed in Settings: those were the driver's own.
            val line = p.getString("warn_${rule.key}_line", null)?.toDoubleOrNull()
            if (line != null || p.contains("warn_${rule.key}")) {
                limits[rule.key] = Limit(p.getBoolean("warn_${rule.key}", true), line ?: rule.default, custom = true)
            }
        }
        codesOn = p.getBoolean("warn_codes", true)
        knownCodes = p.getString("known_codes", "")!!.split(",").filter { it.isNotEmpty() }.toSet()
    }

    private fun newId() = "v" + java.lang.Long.toString(System.currentTimeMillis(), 36) +
        java.lang.Integer.toString((Math.random() * 1296).toInt(), 36)

    val vehicles: List<Vehicle> get() = synchronized(lock) { load().toList() }

    /** The vehicle the app connects to and shows. */
    val current: Vehicle
        get() = synchronized(lock) {
            val all = load()
            val id = p.getString("vehicle_current", null)
            all.firstOrNull { it.id == id } ?: all.first()
        }

    fun vehicle(id: String?): Vehicle? = synchronized(lock) { load().firstOrNull { it.id == id } }

    fun select(id: String) = synchronized(lock) {
        if (load().any { it.id == id }) p.edit().putString("vehicle_current", id).apply()
    }

    /** Changes a vehicle (the current one by default) and keeps it. */
    fun edit(id: String = current.id, change: (Vehicle) -> Unit) = synchronized(lock) {
        load().firstOrNull { it.id == id }?.let(change)
        save()
    }

    fun addVehicle(): Vehicle = synchronized(lock) {
        val v = Vehicle(newId())
        load() += v
        save()
        v
    }

    /** The last one is never removed: it is emptied instead. */
    fun removeVehicle(id: String) = synchronized(lock) {
        val all = load()
        if (all.size <= 1) {
            all[0] = Vehicle(newId())
            p.edit().putString("vehicle_current", all[0].id).apply()
        } else {
            all.removeAll { it.id == id }
            if (p.getString("vehicle_current", null) == id) p.edit().putString("vehicle_current", all[0].id).apply()
        }
        save()
    }

    /** The vehicle a trip was recorded in: by its tag, by its VIN, or the first (trips older than 0.8). */
    fun vehicleOf(trip: org.json.JSONObject): Vehicle = synchronized(lock) {
        val all = load()
        all.firstOrNull { it.id == trip.optString("vehicle") }
            ?: trip.optString("vin").takeIf { it.isNotEmpty() }?.let { vin -> all.firstOrNull { it.vin == vin } }
            ?: all.first()
    }

    /** The vehicle whose adapter has this Bluetooth address. */
    fun vehicleWithAdapter(address: String?): Vehicle? = synchronized(lock) {
        address?.let { a -> load().firstOrNull { it.adapterAddress.equals(a, ignoreCase = true) } }
    }

    /** Make, model and year looked up online by VIN (NHTSA). */
    var lookupOnline: Boolean
        get() = p.getBoolean("lookup_online", true)
        set(v) = p.edit().putBoolean("lookup_online", v).apply()

    // The current vehicle's adapter and what the ECU said, as the service and the OBD session use them.

    var dongleAddress: String?
        get() = current.adapterAddress
        set(v) = edit { it.adapterAddress = v }

    /** "ble", or "tcp" for a Wi-Fi dongle or the test truck: then [tcpAddress] is the dongle. */
    var dongleKind: String
        get() = current.adapterKind
        set(v) = edit { it.adapterKind = v }

    var tcpAddress: String
        get() = current.tcpAddress
        set(v) = edit { it.tcpAddress = v.trim() }

    var dongleName: String
        get() = current.adapterName
        set(v) = edit { it.adapterName = v }

    var associationId: Int
        get() = current.associationId
        set(v) = edit { it.associationId = v }

    override var protocol: String?
        get() = current.protocol
        set(v) = edit { it.protocol = v }

    override var vin: String
        get() = current.vin
        set(v) {
            var changed: Vehicle? = null
            edit { if (it.vin != v) { it.vin = v; changed = it } }
            changed?.let { onVin?.invoke(it) }
        }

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

    // Alerts (alert/): the current vehicle's limits; the make's defaults until one is changed.

    fun rule(rule: Rule): Setting = rule(current, rule)

    fun rule(vehicle: Vehicle, rule: Rule): Setting = vehicle.limits[rule.key]?.let { Setting(it.on, it.line) }
        ?: Defaults.of(vehicle.make, vehicle.fuel).let { Setting(it.on(rule), it.line(rule)) }

    fun setRule(rule: Rule, setting: Setting, id: String = current.id) =
        edit(id) { it.limits[rule.key] = Limit(setting.on, rule.clamp(setting.line), custom = true) }

    /** A new trouble code rings. */
    var codesOn: Boolean
        get() = current.codesOn
        set(v) = edit { it.codesOn = v }

    /** The stored codes last read, so only a new one rings. */
    var knownCodes: Set<String>
        get() = current.knownCodes
        set(v) = edit { it.knownCodes = v }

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
