package com.cvapp.drive.vehicle

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/*
 * The model, engine and fuel of a VIN from NHTSA's vPIC decoder, a free public service
 * of the US government: https://vpic.nhtsa.dot.gov/api/. Only the VIN is sent. Asked
 * once per VIN, when the phone is online and Settings allow it.
 */
object Lookup {
    data class Found(val make: String, val model: String, val year: Int?, val engine: String, val fuel: String)

    fun fetch(vin: String): Found? {
        val url = URL("https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/$vin?format=json")
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "CVDrive")
        return try {
            if (c.responseCode != 200) null else parse(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    /** vPIC's answer read; null when it found no make. */
    fun parse(text: String): Found? {
        val r = JSONObject(text).optJSONArray("Results")?.optJSONObject(0) ?: return null
        fun s(key: String) = r.optString(key).trim().takeUnless { it.isEmpty() || it == "null" || it == "Not Applicable" } ?: ""
        val make = s("Make").ifEmpty { return null }
        return Found(VinDecoder.tidy(make), s("Model"), s("ModelYear").toIntOrNull(),
            engine(s("DisplacementL"), s("EngineConfiguration"), s("EngineCylinders")), s("FuelTypePrimary"))
    }

    /** "4.0", "V-Shaped", "6" → "4.0L V6"; whatever of it vPIC knows. */
    fun engine(litres: String, layout: String, cylinders: String): String {
        val l = litres.toDoubleOrNull()?.let { "%.1fL".format(java.util.Locale.US, it) }
        val n = cylinders.toIntOrNull()
        val shape = when {
            n == null -> null
            layout.startsWith("V") -> "V$n"
            layout.startsWith("In-Line", ignoreCase = true) -> "I$n"
            layout.contains("Opposed", ignoreCase = true) || layout.startsWith("Flat") -> "H$n"
            else -> "$n cyl"
        }
        return listOfNotNull(l, shape).joinToString(" ")
    }
}
