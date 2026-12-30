package com.cvapp.drive.vehicle

import org.json.JSONArray
import org.json.JSONObject

/*
 * A vehicle profile: the car, the OBD adapter plugged into it, and its alert limits.
 * The app connects to one at a time, the current one (Prefs.current). The make, model
 * and year fill themselves in from the VIN (VinDecoder, Lookup) unless typed by hand;
 * the limits come from the make's defaults (Defaults) until one is changed by hand.
 *
 * Pure data with its JSON, so it is tested without a phone.
 */

/** One alert's setting: on or off and its limit; [custom] once changed by hand, so the make's defaults leave it alone. */
data class Limit(val on: Boolean, val line: Double, val custom: Boolean = false)

class Vehicle(val id: String) {
    /** Typed by hand; empty: the year, make and model stand for it. */
    var name = ""
    var make = ""
    var model = ""
    var year: Int? = null
    /** "4.0L V6". */
    var engine = ""
    /** NHTSA's primary fuel type: "Gasoline", "Diesel", "Electric"… */
    var fuel = ""
    var vin = ""
    var protocol: String? = null

    /** "ble", or "tcp" for a Wi-Fi adapter or the test truck. */
    var adapterKind = "ble"
    /** The Bluetooth address, upper case; null before pairing. */
    var adapterAddress: String? = null
    var adapterName = ""
    /** CompanionDeviceManager's id for the pairing (Android 13 and later), -1 before. */
    var associationId = -1
    var tcpAddress = ""

    val limits = mutableMapOf<String, Limit>()
    /** A new trouble code rings. */
    var codesOn = true
    /** The stored codes last read, so only a new one rings. */
    var knownCodes: Set<String> = emptySet()
    /** Fields typed by hand: "name", "make", "model", "year". The VIN never overwrites them. */
    val typed = mutableSetOf<String>()
    /** The VIN last looked up online, so it is asked once. */
    var lookedUp = ""

    val hasAdapter: Boolean get() = adapterKind == "tcp" && tcpAddress.isNotEmpty() || adapterAddress != null

    /** What the screen calls it: the name, or "2018 Nissan Frontier", or the make, or "My vehicle". */
    val title: String
        get() = name.ifEmpty { described.ifEmpty { "My vehicle" } }

    /** For tight places, such as a chip: its name, else the model ("Frontier"), else the make. */
    val short: String
        get() = name.ifEmpty { model.ifEmpty { make.ifEmpty { "My vehicle" } } }

    /** "2018 Nissan Frontier". */
    val described: String
        get() = listOfNotNull(year?.toString(), make.ifEmpty { null }, model.ifEmpty { null }).joinToString(" ")

    /** The adapter in words: its name, or the test truck's address. */
    val adapterTitle: String
        get() = when {
            adapterKind == "tcp" -> "Test adapter · $tcpAddress"
            adapterAddress == null -> ""
            else -> adapterName.ifEmpty { "OBD adapter" }
        }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("make", make).put("model", model).put("year", year ?: JSONObject.NULL)
        .put("engine", engine).put("fuel", fuel).put("vin", vin).put("protocol", protocol ?: JSONObject.NULL)
        .put("adapter_kind", adapterKind).put("adapter_address", adapterAddress ?: JSONObject.NULL)
        .put("adapter_name", adapterName).put("association_id", associationId).put("tcp_address", tcpAddress)
        .put("limits", JSONObject().apply {
            for ((k, l) in limits) put(k, JSONObject().put("on", l.on).put("line", l.line).put("custom", l.custom))
        })
        .put("codes_on", codesOn).put("known_codes", JSONArray(knownCodes.sorted()))
        .put("typed", JSONArray(typed.sorted())).put("looked_up", lookedUp)

    companion object {
        fun fromJson(o: JSONObject): Vehicle = Vehicle(o.getString("id")).apply {
            name = o.optString("name")
            make = o.optString("make")
            model = o.optString("model")
            year = if (o.isNull("year")) null else o.optInt("year").takeIf { it > 0 }
            engine = o.optString("engine")
            fuel = o.optString("fuel")
            vin = o.optString("vin")
            protocol = if (o.isNull("protocol")) null else o.optString("protocol").ifEmpty { null }
            adapterKind = o.optString("adapter_kind", "ble")
            adapterAddress = if (o.isNull("adapter_address")) null else o.optString("adapter_address").ifEmpty { null }
            adapterName = o.optString("adapter_name")
            associationId = o.optInt("association_id", -1)
            tcpAddress = o.optString("tcp_address")
            o.optJSONObject("limits")?.let { all ->
                for (k in all.keys()) all.optJSONObject(k)?.let { l ->
                    limits[k] = Limit(l.optBoolean("on", true), l.optDouble("line"), l.optBoolean("custom"))
                }
            }
            codesOn = o.optBoolean("codes_on", true)
            knownCodes = o.optJSONArray("known_codes")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
            o.optJSONArray("typed")?.let { a -> (0 until a.length()).forEach { typed += a.getString(it) } }
            lookedUp = o.optString("looked_up")
        }

        fun listFromJson(text: String?): List<Vehicle> = runCatching {
            val a = JSONArray(text ?: return emptyList())
            (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())

        fun listToJson(list: List<Vehicle>): String = JSONArray(list.map { it.toJson() }).toString()
    }
}
