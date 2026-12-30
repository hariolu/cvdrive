package com.cvapp.drive.ui

import com.cvapp.drive.R
import com.cvapp.drive.obd.Pids
import java.util.Locale

/** The parts a car's readings fall into, in the order they are shown. */
enum class Group(val label: String, val icon: Int) {
    DRIVING("Driving", R.drawable.ic_mdi_speedometer),
    FUEL("Fuel and mixture", R.drawable.ic_mdi_gas_station),
    HEAT("Temperatures", R.drawable.ic_mdi_thermometer),
    ELECTRIC("Electrical", R.drawable.ic_mdi_car_battery),
    EXHAUST("Exhaust", R.drawable.ic_mdi_sine_wave),
    CAR("Vehicle info", R.drawable.ic_mdi_car_info),
}

/**
 * How a channel is shown: its name, its MDI icon, its unit, how many decimals are worth it,
 * the part it belongs to. A [main] one is seen at once; the rest of its part wait behind
 * "more": the throttle and the pedal come in five near copies, and most drives need none.
 */
class Channel(val name: String, val label: String, val icon: Int, val unit: String, val decimals: Int,
              val group: Group, val main: Boolean = false) {
    /** Says what the car is or counts up: told in words, never drawn. */
    val fact get() = group == Group.CAR
    fun format(v: Double?): String = if (v == null) "—" else "%.${decimals}f".format(v)
    fun withUnit(v: Double?): String = when {
        v == null -> "—"
        fact -> Channels.words(name, v)
        else -> format(v) + gap + unit
    }
    /** What stands between a number and its unit: nothing before a bare degree sign, a space otherwise. */
    val gap: String get() = if (unit.isEmpty() || unit == "°") "" else " "
}

object Channels {
    private val known = listOf(
        Channel("speed", "Speed", R.drawable.ic_mdi_speedometer, "mph", 0, Group.DRIVING, true),
        Channel("rpm", "Engine RPM", R.drawable.ic_mdi_gauge, "rpm", 0, Group.DRIVING, true),
        Channel("pedal_d", "Accelerator", R.drawable.ic_mdi_car_cruise_control, "%", 0, Group.DRIVING, true),
        Channel("engine_load", "Engine load", R.drawable.ic_mdi_engine_outline, "%", 0, Group.DRIVING, true),
        Channel("maf", "Mass air flow", R.drawable.ic_mdi_weather_windy, "g/s", 1, Group.DRIVING),
        Channel("throttle", "Throttle", R.drawable.ic_mdi_car_cruise_control, "%", 0, Group.DRIVING),
        Channel("timing_advance", "Timing advance", R.drawable.ic_mdi_flash, "°", 1, Group.DRIVING),
        Channel("absolute_load", "Absolute load", R.drawable.ic_mdi_engine_outline, "%", 0, Group.DRIVING),
        Channel("fuel_level", "Fuel level", R.drawable.ic_mdi_gas_station, "%", 0, Group.FUEL, true),
        Channel("mpg_instant", "Instant MPG", R.drawable.ic_mdi_leaf, "mpg", 1, Group.FUEL, true),
        Channel("long_fuel_trim_1", "Long-term trim B1", R.drawable.ic_mdi_sine_wave, "%", 1, Group.FUEL, true),
        Channel("long_fuel_trim_2", "Long-term trim B2", R.drawable.ic_mdi_sine_wave, "%", 1, Group.FUEL, true),
        Channel("short_fuel_trim_1", "Short-term trim B1", R.drawable.ic_mdi_sine_wave, "%", 1, Group.FUEL),
        Channel("short_fuel_trim_2", "Short-term trim B2", R.drawable.ic_mdi_sine_wave, "%", 1, Group.FUEL),
        Channel("commanded_mixture", "Commanded lambda", R.drawable.ic_mdi_water_outline, "λ", 3, Group.FUEL),
        Channel("coolant_temp", "Coolant temp", R.drawable.ic_mdi_coolant_temperature, "°F", 0, Group.HEAT, true),
        Channel("oil_temp", "Oil temp", R.drawable.ic_mdi_thermometer, "°F", 0, Group.HEAT, true),
        Channel("intake_temp", "Intake air temp", R.drawable.ic_mdi_air_filter, "°F", 0, Group.HEAT, true),
        Channel("ambient_temp", "Ambient temp", R.drawable.ic_mdi_thermometer, "°F", 0, Group.HEAT),
        Channel("battery_voltage", "Battery", R.drawable.ic_mdi_car_battery, "V", 2, Group.ELECTRIC, true),
        Channel("control_module_voltage", "ECU voltage", R.drawable.ic_mdi_car_battery, "V", 2, Group.ELECTRIC),
        Channel("dongle_voltage", "Adapter voltage", R.drawable.ic_mdi_car_battery, "V", 1, Group.ELECTRIC),
        Channel("catalyst_temp_b1s1", "Catalyst temp B1", R.drawable.ic_mdi_thermometer, "°F", 0, Group.EXHAUST),
        Channel("catalyst_temp_b2s1", "Catalyst temp B2", R.drawable.ic_mdi_thermometer, "°F", 0, Group.EXHAUST),
        Channel("trouble_codes", "Trouble codes", R.drawable.ic_mdi_car_wrench, "", 0, Group.CAR),
        Channel("run_time", "Run time", R.drawable.ic_mdi_timer_outline, "", 0, Group.CAR),
    ).associateBy { it.name }
    private val order = known.keys.withIndex().associate { it.value to it.index }

    /** The readings named here, in their order: what the Drive tab offers before the truck has said more. */
    val names: List<String> get() = known.keys.toList()

    /** Where the rest of the standard parameters go; what is named nowhere is a reading of the engine's. */
    private val fuel = setOf("fuel_pressure", "fuel_rail_pressure_vacuum", "fuel_rail_pressure", "fuel_rail_absolute", "fuel_rate",
        "cylinder_fuel_rate", "injection_timing", "commanded_evap_purge", "evap_vapor_pressure", "evap_pressure_absolute",
        "evap_pressure_wide", "ethanol_percent")
    private val exhaust = listOf("o2_b", "wideband_", "catalyst_", "commanded_egr", "egr_error", "short_secondary_o2", "long_secondary_o2")
    private val car = setOf("obd_standard", "fuel_type", "fuel_system_status", "o2_sensors_present", "o2_sensors_present_alt",
        "monitor_dtc_count", "monitors_unfinished_now", "freeze_frame_dtc", "secondary_air_status", "aux_input_status",
        "distance_with_mil", "time_with_mil", "distance_since_clear", "time_since_clear", "warmups_since_clear",
        "barometric_pressure", "emission_requirements", "max_values", "max_maf", "reference_torque", "odometer")

    /** Names for the rest of the standard parameters. */
    private val labels = mapOf(
        "monitor_dtc_count" to "Stored codes", "freeze_frame_dtc" to "Freeze frame code",
        "fuel_system_status" to "Fuel system", "fuel_pressure" to "Fuel pressure", "manifold_pressure" to "Manifold pressure",
        "secondary_air_status" to "Secondary air", "o2_sensors_present" to "O2 sensors", "obd_standard" to "OBD standard",
        "o2_sensors_present_alt" to "O2 sensors (4 banks)", "aux_input_status" to "PTO", "distance_with_mil" to "Distance with MIL on",
        "fuel_rail_pressure_vacuum" to "Fuel rail pressure (vacuum)", "fuel_rail_pressure" to "Fuel rail pressure",
        "commanded_egr" to "Commanded EGR", "egr_error" to "EGR error", "commanded_evap_purge" to "Commanded EVAP purge",
        "warmups_since_clear" to "Warm-ups since codes cleared", "distance_since_clear" to "Distance since codes cleared",
        "evap_vapor_pressure" to "EVAP vapor pressure", "barometric_pressure" to "Barometric pressure",
        "catalyst_temp_b1s2" to "Catalyst temp B1S2", "catalyst_temp_b2s2" to "Catalyst temp B2S2",
        "monitors_unfinished_now" to "Monitors incomplete", "relative_throttle" to "Relative throttle",
        "throttle_b" to "Throttle position B", "throttle_c" to "Throttle position C", "pedal_e" to "Accelerator position E", "pedal_f" to "Accelerator position F",
        "commanded_throttle" to "Commanded throttle", "time_with_mil" to "Time with MIL on",
        "time_since_clear" to "Time since codes cleared", "max_values" to "Maximum values", "max_maf" to "Maximum MAF",
        "fuel_type" to "Fuel type", "ethanol_percent" to "Ethanol", "evap_pressure_absolute" to "EVAP pressure, absolute",
        "evap_pressure_wide" to "EVAP pressure", "short_secondary_o2_trim_1" to "Secondary O2 short trim 1",
        "long_secondary_o2_trim_1" to "Secondary O2 long trim 1", "short_secondary_o2_trim_2" to "Secondary O2 short trim 2",
        "long_secondary_o2_trim_2" to "Secondary O2 long trim 2", "fuel_rail_absolute" to "Fuel rail pressure, absolute",
        "relative_pedal" to "Relative pedal", "hybrid_battery_life" to "Hybrid battery", "oil_temp" to "Oil temp",
        "injection_timing" to "Injection timing", "fuel_rate" to "Fuel rate", "emission_requirements" to "Emission standard",
        "driver_demand_torque" to "Demanded torque", "actual_torque" to "Torque", "reference_torque" to "Reference torque",
        "throttle_g" to "Throttle G", "friction_torque" to "Friction torque", "cylinder_fuel_rate" to "Cylinder fuel rate",
        "odometer" to "Odometer", "manifold_pressure" to "Manifold pressure",
    )

    fun of(name: String): Channel = known[name] ?: run {
        val pid = Pids.byName[name]
        val group = when {
            name in car -> Group.CAR
            name in fuel -> Group.FUEL
            exhaust.any { name.startsWith(it) } -> Group.EXHAUST
            name == "hybrid_battery_life" -> Group.ELECTRIC
            else -> Group.DRIVING
        }
        Channel(name, labels[name] ?: sensor(name) ?: name.replace('_', ' ').replaceFirstChar { it.uppercase() },
            if ("throttle" in name || "pedal" in name) R.drawable.ic_mdi_car_cruise_control else group.icon,
            pid?.unit ?: "", when (pid?.unit) { "V", "", null -> 2; "%" -> if ("trim" in name || "o2" in name) 1 else 0; else -> 1 }, group)
    }

    /** o2_b1s2_volts, wideband_b2s1_lambda: the sensor by its bank and place. */
    private fun sensor(name: String): String? = Regex("(o2|wideband|wideband_current)_b(\\d)s(\\d)_(volts|lambda)").matchEntire(name)?.let {
        val (kind, bank, place) = it.destructured
        (if (kind == "o2") "O2 sensor" else "Wideband O2") + " B${bank}S$place"
    }

    /** [names] by their parts, the known first in the order above, the rest by name. */
    fun grouped(names: Collection<String>): Map<Group, List<Channel>> = names.map(::of)
        .sortedWith(compareBy({ it.group }, { order[it.name] ?: 1000 }, { it.label })).groupBy { it.group }

    /** A fact in words: what the number stands for, not the number. */
    fun words(name: String, v: Double): String {
        val n = v.toInt()
        fun miles() = "%,d mi".format(Locale.US, Math.round(v))
        fun minutes(m: Int) = if (m < 60) "$m min" else if (m < 48 * 60) "${m / 60} h %02d min".format(m % 60) else "${m / 1440} days"
        return when (name) {
            "obd_standard" -> STANDARDS[n] ?: "Type $n"
            "fuel_type" -> FUELS[n] ?: "Type $n"
            "fuel_system_status" -> LOOPS[n] ?: if (n == 0) "Engine off" else "State $n"
            "o2_sensors_present" -> sensors(n, 4)
            "o2_sensors_present_alt" -> sensors(n, 2)
            "monitor_dtc_count", "trouble_codes" -> if (n == 0) "None" else "$n"
            "monitors_unfinished_now" -> if (n == 0) "All done" else "$n left"
            "run_time" -> if (v < 60) "$n s" else minutes(n / 60)
            "time_with_mil", "time_since_clear" -> minutes(n)
            "distance_with_mil", "distance_since_clear", "odometer" -> miles()
            "warmups_since_clear" -> if (n >= 255) "255 or more" else "$n"
            "barometric_pressure" -> "%.1f inHg".format(Locale.US, v * 0.2953)
            "reference_torque" -> "%,d lb-ft".format(Locale.US, Math.round(v * 0.737562))
            "aux_input_status" -> if (n == 0) "Off" else "On"
            else -> if (v == Math.rint(v)) "$n" else "%.2f".format(v)
        }
    }

    private fun sensors(bits: Int, perBank: Int): String = (0 until 8 / perBank).mapNotNull { bank ->
        val count = Integer.bitCount(bits shr (bank * perBank) and ((1 shl perBank) - 1))
        if (count == 0) null else "$count on bank ${bank + 1}"
    }.joinToString(", ").ifEmpty { "None" }

    private val STANDARDS = mapOf(1 to "OBD-II, California", 2 to "OBD, federal", 3 to "OBD and OBD-II", 4 to "OBD-I", 5 to "Not OBD",
        6 to "EOBD", 7 to "EOBD and OBD-II", 8 to "EOBD and OBD", 9 to "EOBD, OBD and OBD-II", 10 to "JOBD", 11 to "JOBD and OBD-II",
        12 to "JOBD and EOBD", 13 to "JOBD, EOBD and OBD-II", 17 to "Heavy duty, EMD", 18 to "Heavy duty, EMD+", 19 to "Heavy duty, partial",
        20 to "Heavy duty", 21 to "World-wide harmonized")
    private val FUELS = mapOf(1 to "Gasoline", 2 to "Methanol", 3 to "Ethanol", 4 to "Diesel", 5 to "LPG", 6 to "CNG",
        8 to "Electric", 9 to "Bi-fuel gasoline", 17 to "Hybrid gasoline", 19 to "Hybrid diesel")
    /** Closed loop: the engine trims its fuel by the O2 sensors; open: it goes by its tables. */
    private val LOOPS = mapOf(1 to "Open loop (warming up)", 2 to "Closed loop", 4 to "Open loop (load or decel)",
        8 to "Open loop (fault)", 16 to "Closed loop (O2 sensor fault)")
}
