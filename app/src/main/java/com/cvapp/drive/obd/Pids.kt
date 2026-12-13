package com.cvapp.drive.obd

import kotlin.math.roundToLong

/*
 * The mode 01 PID table, ported from Blackbox's elm327.py.
 *
 * It names every PID the J1979 standard defines, whether a given truck answers it
 * or not. Which ones a truck answers is learnt by asking (Elm327.supportedPids),
 * and everything it names is read: a PID with no decoder here is still read and
 * kept raw, so it can be understood later. Units are American: °F, mph, psi, mi.
 */

const val FAST = 0.2
const val MEDIUM = 1.0
const val NORMAL = 5.0
const val SLOW = 8.0
const val RARE = 30.0
const val UNKNOWN_PERIOD = 15.0

/** Mode 01 data lengths in bytes, the most each can be. Grouped answers are split by these. */
val MODE01_SIZES: Map<Int, Int> = buildMap {
    putAll(mapOf(
        0x00 to 4, 0x01 to 4, 0x02 to 2, 0x03 to 2, 0x04 to 1, 0x05 to 1, 0x06 to 2, 0x07 to 2, 0x08 to 2,
        0x09 to 2, 0x0A to 1, 0x0B to 1, 0x0C to 2, 0x0D to 1, 0x0E to 1, 0x0F to 1, 0x10 to 2, 0x11 to 1,
        0x12 to 1, 0x13 to 1, 0x1C to 1, 0x1D to 1, 0x1E to 1, 0x1F to 2, 0x20 to 4, 0x21 to 2, 0x22 to 2,
        0x23 to 2, 0x2C to 1, 0x2D to 1, 0x2E to 1, 0x2F to 1, 0x30 to 1, 0x31 to 2, 0x32 to 2, 0x33 to 1,
        0x40 to 4, 0x41 to 4, 0x42 to 2, 0x43 to 2, 0x44 to 2, 0x45 to 1, 0x46 to 1, 0x47 to 1, 0x48 to 1,
        0x49 to 1, 0x4A to 1, 0x4B to 1, 0x4C to 1, 0x4D to 2, 0x4E to 2, 0x4F to 4, 0x50 to 4, 0x51 to 1,
        0x52 to 1, 0x53 to 2, 0x54 to 2, 0x55 to 2, 0x56 to 2, 0x57 to 2, 0x58 to 2, 0x59 to 2, 0x5A to 1,
        0x5B to 1, 0x5C to 1, 0x5D to 2, 0x5E to 2, 0x5F to 1, 0x60 to 4, 0x61 to 1, 0x62 to 1, 0x63 to 2,
    ))
    for (code in 0x14..0x1B) put(code, 2)
    for (code in 0x24..0x2B) put(code, 4)
    for (code in 0x34..0x3B) put(code, 4)
    for (code in 0x3C..0x3F) put(code, 2)
}

/** Mode 01's own "which PIDs do you have" questions. */
val SUPPORT_BASES = setOf(0x00, 0x20, 0x40, 0x60, 0x80, 0xA0, 0xC0, 0xE0)

private fun ByteArray.u(i: Int) = this[i].toInt() and 0xFF
private fun cToF(c: Double) = c * 9 / 5 + 32
private fun word(d: ByteArray) = (d.u(0) * 256 + d.u(1)).toDouble()
private fun pct(d: ByteArray) = d.u(0) * 100.0 / 255
private fun trim(d: ByteArray) = (d.u(0) - 128) * 100.0 / 128
private fun temp(d: ByteArray) = cToF(d.u(0) - 40.0)
private fun lambda(d: ByteArray) = word(d) * 2 / 65536
private fun catalyst(d: ByteArray) = cToF(word(d) / 10 - 40)
private fun o2Volts(d: ByteArray) = d.u(0) / 200.0
private fun signedWord(d: ByteArray): Double { val v = word(d); return if (v > 32767) v - 65536 else v }
private fun kmToMi(d: ByteArray) = word(d) * 0.621371
private fun torque(d: ByteArray) = d.u(0) - 125.0
private fun odometer(d: ByteArray): Double {
    var v = 0L
    for (i in 0 until 4) v = v * 256 + d.u(i)
    return v / 10.0 * 0.621371
}
/** PID 41, this drive cycle: B's high bits and D's say which monitors are not done. */
private fun unfinishedMonitors(d: ByteArray) =
    (Integer.bitCount((d.u(1) shr 4) and 7) + Integer.bitCount(d.u(2) and d.u(3))).toDouble()

// What the real truck sends when it has no reading, as opposed to a low one.
private val NO_TIMING = listOf(byteArrayOf(0xFF.toByte()))                 // 63.5° with the engine stopped
private val NO_CATALYST = listOf(byteArrayOf(0x01, 0x90.toByte()))         // exactly 0 °C until its model starts

class Pid(
    val code: Int,
    val name: String,
    /** Seconds between reads, if the pipe allows; see [Poller]. */
    val period: Double,
    val decode: ((ByteArray) -> Double)? = null,
    val unit: String = "",
    /** Means nothing unless the engine is turning: the real truck says 100 % load as it stops. */
    val runningOnly: Boolean = false,
    private val noReading: List<ByteArray> = emptyList(),
) {
    /** The decoded number, or null if there is no decoder, no reading or the reply is odd. */
    fun value(data: ByteArray?): Double? {
        val decoder = decode ?: return null
        if (data == null || noReading.any { it.contentEquals(data) }) return null
        return try {
            val v = decoder(data)
            if (v.isNaN() || v.isInfinite()) null else (v * 1000).roundToLong() / 1000.0
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }
}

private val RAW_ONLY = mapOf(
    0x64 to "torque_points", 0x65 to "aux_inputs_outputs", 0x66 to "maf_sensor", 0x67 to "coolant_sensor",
    0x68 to "intake_sensor", 0x69 to "egr_commanded_actual", 0x6A to "diesel_intake_air_control", 0x6B to "egr_temp",
    0x6C to "throttle_actuator_control", 0x6D to "fuel_pressure_control", 0x6E to "injection_pressure_control",
    0x6F to "turbo_inlet_pressure", 0x70 to "boost_pressure_control", 0x71 to "vgt_control", 0x72 to "wastegate_control",
    0x73 to "exhaust_pressure", 0x74 to "turbo_rpm", 0x75 to "turbo_temp_a", 0x76 to "turbo_temp_b",
    0x77 to "charge_air_cooler_temp", 0x78 to "exhaust_temp_bank_1", 0x79 to "exhaust_temp_bank_2", 0x7A to "dpf_bank_1",
    0x7B to "dpf_bank_2", 0x7C to "dpf_temp", 0x7D to "nox_nte_status", 0x7E to "pm_nte_status",
    0x7F to "engine_run_time_total", 0x81 to "aecd_run_time_1", 0x82 to "aecd_run_time_2", 0x83 to "nox_sensor",
    0x84 to "manifold_surface_temp", 0x85 to "nox_reagent_system", 0x86 to "pm_sensor",
    0x87 to "intake_manifold_pressure_wide", 0x88 to "scr_inducement", 0x89 to "aecd_run_time_3", 0x8A to "aecd_run_time_4",
    0x8B to "diesel_aftertreatment", 0x8C to "o2_sensor_wide_range", 0x8F to "pm_sensor_bank", 0x90 to "wwh_obd_info_1",
    0x91 to "wwh_obd_info_2", 0x92 to "fuel_system_control", 0x93 to "wwh_obd_counters", 0x94 to "nox_warning",
    0x98 to "exhaust_temp_sensor_1", 0x99 to "exhaust_temp_sensor_2", 0x9A to "hybrid_ev_data", 0x9B to "def_sensor",
    0x9C to "o2_sensor_data", 0x9D to "engine_fuel_rate", 0x9E to "exhaust_flow_rate", 0x9F to "fuel_system_use",
    0xA1 to "nox_sensor_corrected", 0xA3 to "evap_vapor_pressure_wide", 0xA4 to "transmission_gear", 0xA5 to "def_dosing",
    0xA7 to "nox_sensor_2", 0xA8 to "nox_sensor_corrected_2", 0xA9 to "abs_disable_switch",
)

object Pids {
    val all: List<Pid>
    val byCode: Map<Int, Pid>
    val byName: Map<String, Pid>

    init {
        val t = mutableListOf(
            Pid(0x01, "monitor_dtc_count", RARE, { d -> (d.u(0) and 0x7F).toDouble() }),
            Pid(0x02, "freeze_frame_dtc", RARE),
            Pid(0x03, "fuel_system_status", NORMAL, { d -> d.u(0).toDouble() }),
            Pid(0x04, "engine_load", MEDIUM, ::pct, "%", runningOnly = true),
            Pid(0x05, "coolant_temp", SLOW, ::temp, "°F"),
            Pid(0x06, "short_fuel_trim_1", NORMAL, ::trim, "%"),
            Pid(0x07, "long_fuel_trim_1", SLOW, ::trim, "%"),
            Pid(0x08, "short_fuel_trim_2", NORMAL, ::trim, "%"),
            Pid(0x09, "long_fuel_trim_2", SLOW, ::trim, "%"),
            Pid(0x0A, "fuel_pressure", SLOW, { d -> d.u(0) * 3 * 0.145038 }, "psi"),
            Pid(0x0B, "manifold_pressure", MEDIUM, { d -> d.u(0).toDouble() }, "kPa"),
            Pid(0x0C, "rpm", FAST, { d -> word(d) / 4 }, "rpm"),
            Pid(0x0D, "speed", FAST, { d -> d.u(0) * 0.621371 }, "mph"),
            Pid(0x0E, "timing_advance", MEDIUM, { d -> d.u(0) / 2.0 - 64 }, "°", noReading = NO_TIMING),
            Pid(0x0F, "intake_temp", SLOW, ::temp, "°F"),
            Pid(0x10, "maf", MEDIUM, { d -> word(d) / 100 }, "g/s", runningOnly = true),
            Pid(0x11, "throttle", MEDIUM, ::pct, "%"),
            Pid(0x12, "secondary_air_status", RARE, { d -> d.u(0).toDouble() }),
            Pid(0x13, "o2_sensors_present", RARE, { d -> d.u(0).toDouble() }),
            Pid(0x1C, "obd_standard", RARE, { d -> d.u(0).toDouble() }),
            Pid(0x1D, "o2_sensors_present_alt", RARE, { d -> d.u(0).toDouble() }),
            Pid(0x1E, "aux_input_status", SLOW, { d -> (d.u(0) and 1).toDouble() }),
            Pid(0x1F, "run_time", SLOW, ::word, "s"),
            Pid(0x21, "distance_with_mil", RARE, ::kmToMi, "mi"),
            Pid(0x22, "fuel_rail_pressure_vacuum", SLOW, { d -> word(d) * 0.079 }, "kPa"),
            Pid(0x23, "fuel_rail_pressure", SLOW, { d -> word(d) * 10 }, "kPa"),
            Pid(0x2C, "commanded_egr", SLOW, ::pct, "%"),
            Pid(0x2D, "egr_error", SLOW, ::trim, "%"),
            Pid(0x2E, "commanded_evap_purge", SLOW, ::pct, "%"),
            Pid(0x2F, "fuel_level", SLOW, ::pct, "%"),
            Pid(0x30, "warmups_since_clear", RARE, { d -> d.u(0).toDouble() }),
            Pid(0x31, "distance_since_clear", RARE, ::kmToMi, "mi"),
            Pid(0x32, "evap_vapor_pressure", SLOW, { d -> signedWord(d) / 4 }, "Pa"),
            Pid(0x33, "barometric_pressure", RARE, { d -> d.u(0).toDouble() }, "kPa"),
            Pid(0x3C, "catalyst_temp_b1s1", SLOW, ::catalyst, "°F", noReading = NO_CATALYST),
            Pid(0x3D, "catalyst_temp_b2s1", SLOW, ::catalyst, "°F", noReading = NO_CATALYST),
            Pid(0x3E, "catalyst_temp_b1s2", SLOW, ::catalyst, "°F", noReading = NO_CATALYST),
            Pid(0x3F, "catalyst_temp_b2s2", SLOW, ::catalyst, "°F", noReading = NO_CATALYST),
            Pid(0x41, "monitors_unfinished_now", RARE, ::unfinishedMonitors),
            Pid(0x42, "control_module_voltage", MEDIUM, { d -> word(d) / 1000 }, "V"),
            Pid(0x43, "absolute_load", NORMAL, { d -> word(d) * 100 / 255 }, "%", runningOnly = true),
            // Above 1 is rich: the real truck commands 1.37 cranking cold.
            Pid(0x44, "commanded_mixture", NORMAL, ::lambda),
            Pid(0x45, "relative_throttle", NORMAL, ::pct, "%"),
            Pid(0x46, "ambient_temp", RARE, ::temp, "°F"),
            Pid(0x47, "throttle_b", NORMAL, ::pct, "%"),
            Pid(0x48, "throttle_c", NORMAL, ::pct, "%"),
            Pid(0x49, "pedal_d", FAST, ::pct, "%"),
            Pid(0x4A, "pedal_e", NORMAL, ::pct, "%"),
            Pid(0x4B, "pedal_f", NORMAL, ::pct, "%"),
            Pid(0x4C, "commanded_throttle", NORMAL, ::pct, "%"),
            Pid(0x4D, "time_with_mil", RARE, ::word, "min"),
            Pid(0x4E, "time_since_clear", RARE, ::word, "min"),
            Pid(0x4F, "max_values", RARE),
            Pid(0x50, "max_maf", RARE),
            Pid(0x51, "fuel_type", RARE, { d -> d.u(0).toDouble() }),
            Pid(0x52, "ethanol_percent", RARE, ::pct, "%"),
            Pid(0x53, "evap_pressure_absolute", SLOW, { d -> word(d) / 200 }, "kPa"),
            Pid(0x54, "evap_pressure_wide", SLOW, ::signedWord, "Pa"),
            Pid(0x55, "short_secondary_o2_trim_1", NORMAL, ::trim, "%"),
            Pid(0x56, "long_secondary_o2_trim_1", SLOW, ::trim, "%"),
            Pid(0x57, "short_secondary_o2_trim_2", NORMAL, ::trim, "%"),
            Pid(0x58, "long_secondary_o2_trim_2", SLOW, ::trim, "%"),
            Pid(0x59, "fuel_rail_absolute", SLOW, { d -> word(d) * 10 }, "kPa"),
            Pid(0x5A, "relative_pedal", NORMAL, ::pct, "%"),
            Pid(0x5B, "hybrid_battery_life", SLOW, ::pct, "%"),
            Pid(0x5C, "oil_temp", SLOW, ::temp, "°F"),
            Pid(0x5D, "injection_timing", NORMAL, { d -> word(d) / 128 - 210 }, "°"),
            Pid(0x5E, "fuel_rate", MEDIUM, { d -> word(d) / 20 }, "L/h"),
            Pid(0x5F, "emission_requirements", RARE),
            Pid(0x61, "driver_demand_torque", NORMAL, ::torque, "%"),
            Pid(0x62, "actual_torque", NORMAL, ::torque, "%"),
            Pid(0x63, "reference_torque", RARE, ::word, "Nm"),
            Pid(0x8D, "throttle_g", NORMAL, ::pct, "%"),
            Pid(0x8E, "friction_torque", NORMAL, ::torque, "%"),
            Pid(0xA2, "cylinder_fuel_rate", NORMAL, { d -> word(d) / 32 }, "mg"),
            Pid(0xA6, "odometer", RARE, ::odometer, "mi"),
        )
        // Oxygen sensors, in the order PID 13 lays them out: bank 1 sensors 1-4, then bank 2.
        val places = (1..2).flatMap { bank -> (1..4).map { sensor -> "b${bank}s$sensor" } }
        places.forEachIndexed { i, place -> t += Pid(0x14 + i, "o2_${place}_volts", NORMAL, ::o2Volts, "V") }
        // Wide-band sensors: 24-2B by voltage, 34-3B by current; both give lambda first.
        places.forEachIndexed { i, place -> t += Pid(0x24 + i, "wideband_${place}_lambda", NORMAL, ::lambda, runningOnly = true) }
        places.forEachIndexed { i, place ->
            t += Pid(0x34 + i, "wideband_current_${place}_lambda", NORMAL, ::lambda, runningOnly = true)
        }
        // The standard's more specialised ones: named so they can be listed, kept raw until met.
        for ((code, name) in RAW_ONLY) t += Pid(code, name, UNKNOWN_PERIOD)
        all = t.sortedBy { it.code }
        byCode = all.associateBy { it.code }
        byName = all.associateBy { it.name }
    }

    /** The table's PID, or a raw-only one: a truck may answer things no decoder here knows. */
    fun forCode(code: Int): Pid = byCode[code] ?: Pid(code, "pid_%02X".format(code), UNKNOWN_PERIOD)
}
