package com.cvapp.drive.vehicle

import org.json.JSONObject
import java.util.Calendar

/*
 * What a VIN says without a network: the make, from its first three characters (the
 * World Manufacturer Identifier, looked up in assets/vehicles/wmi.json, built from
 * NHTSA's vPIC by tools/wmi.py), and the model year, from its tenth.
 *
 * The year letter repeats every 30 years. For vehicles built for North America (a VIN
 * starting 1–5) the seventh character tells the two apart: a letter there means 2010
 * or later. Elsewhere the later year that is not in the future is taken.
 */
class VinDecoder(wmiJson: String) {
    private val table: Map<String, List<String>> = JSONObject(wmiJson).let { o ->
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } } }
    }

    /** The makes the VIN's manufacturer builds under that code, most likely first; empty if unknown. */
    fun makes(vin: String): List<String> = if (valid(vin)) table[vin.substring(0, 3).uppercase()].orEmpty() else emptyList()

    fun make(vin: String): String = makes(vin).firstOrNull()?.let(::tidy) ?: ""

    companion object {
        private const val YEARS = "ABCDEFGHJKLMNPRSTVWXY123456789"

        fun valid(vin: String): Boolean = vin.length == 17 && vin.uppercase().all { it in '0'..'9' || it in 'A'..'Z' && it !in "IOQ" }

        /** The model year, or null when the VIN does not say. */
        fun year(vin: String, thisYear: Int = Calendar.getInstance().get(Calendar.YEAR)): Int? {
            if (!valid(vin)) return null
            val v = vin.uppercase()
            val i = YEARS.indexOf(v[9]).takeIf { it >= 0 } ?: return null
            val early = 1980 + i
            val late = early + 30
            if (v[0] in '1'..'5') return if (v[6].isLetter()) late else early
            return if (late <= thisYear + 1) late else early
        }

        /** vPIC writes makes in capitals: "NISSAN" → "Nissan", "BMW" stays, "MERCEDES-BENZ" → "Mercedes-Benz". */
        fun tidy(make: String): String {
            val m = make.trim()
            NAMES[m.uppercase()]?.let { return it }
            if (m.length <= 3) return m.uppercase()
            return m.lowercase().split(" ").joinToString(" ") { w ->
                w.split("-").joinToString("-") { it.replaceFirstChar(Char::uppercase) }
            }
        }

        /** How the makes write themselves where capitals or title case would be wrong. */
        private val NAMES = mapOf("BMW" to "BMW", "GMC" to "GMC", "MINI" to "MINI", "RAM" to "Ram", "KIA" to "Kia", "FIAT" to "Fiat",
            "SRT" to "SRT", "MERCEDES-BENZ" to "Mercedes-Benz", "ROLLS-ROYCE" to "Rolls-Royce", "ALFA ROMEO" to "Alfa Romeo")
    }
}
