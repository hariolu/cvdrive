package com.cvapp.drive.ui

import com.cvapp.drive.R
import com.cvapp.drive.obd.Pids

/** How a channel is shown: its name, its MDI icon, its unit and how many decimals are worth it. */
class Channel(val name: String, val label: String, val icon: Int, val unit: String, val decimals: Int) {
    fun format(v: Double?): String = if (v == null) "—" else "%.${decimals}f".format(v)
    fun withUnit(v: Double?): String = if (v == null) "—" else format(v) + (if (unit.isEmpty()) "" else " $unit")
}

object Channels {
    private val known = listOf(
        Channel("speed", "Speed", R.drawable.ic_mdi_speedometer, "mph", 0),
        Channel("rpm", "Engine speed", R.drawable.ic_mdi_gauge, "rpm", 0),
        Channel("coolant_temp", "Coolant", R.drawable.ic_mdi_coolant_temperature, "°F", 0),
        Channel("battery_voltage", "Battery", R.drawable.ic_mdi_car_battery, "V", 2),
        Channel("dongle_voltage", "Dongle voltage", R.drawable.ic_mdi_car_battery, "V", 1),
        Channel("control_module_voltage", "ECU voltage", R.drawable.ic_mdi_car_battery, "V", 2),
        Channel("fuel_level", "Fuel", R.drawable.ic_mdi_gas_station, "%", 0),
        Channel("throttle", "Throttle", R.drawable.ic_mdi_car_cruise_control, "%", 0),
        Channel("pedal_d", "Pedal D", R.drawable.ic_mdi_car_cruise_control, "%", 0),
        Channel("engine_load", "Load", R.drawable.ic_mdi_engine_outline, "%", 0),
        Channel("absolute_load", "Absolute load", R.drawable.ic_mdi_engine_outline, "%", 0),
        Channel("intake_temp", "Intake air", R.drawable.ic_mdi_air_filter, "°F", 0),
        Channel("ambient_temp", "Outside", R.drawable.ic_mdi_thermometer, "°F", 0),
        Channel("maf", "Air flow", R.drawable.ic_mdi_weather_windy, "g/s", 1),
        Channel("timing_advance", "Timing", R.drawable.ic_mdi_flash, "°", 1),
        Channel("mpg_instant", "Economy now", R.drawable.ic_mdi_leaf, "mpg", 1),
        Channel("catalyst_temp_b1s1", "Catalyst 1", R.drawable.ic_mdi_thermometer, "°F", 0),
        Channel("catalyst_temp_b2s1", "Catalyst 2", R.drawable.ic_mdi_thermometer, "°F", 0),
        Channel("short_fuel_trim_1", "Short trim 1", R.drawable.ic_mdi_sine_wave, "%", 1),
        Channel("short_fuel_trim_2", "Short trim 2", R.drawable.ic_mdi_sine_wave, "%", 1),
        Channel("long_fuel_trim_1", "Long trim 1", R.drawable.ic_mdi_sine_wave, "%", 1),
        Channel("long_fuel_trim_2", "Long trim 2", R.drawable.ic_mdi_sine_wave, "%", 1),
        Channel("commanded_mixture", "Mixture", R.drawable.ic_mdi_water_outline, "λ", 3),
        Channel("trouble_codes", "Trouble codes", R.drawable.ic_mdi_car_wrench, "", 0),
        Channel("run_time", "Run time", R.drawable.ic_mdi_timer_outline, "s", 0),
    ).associateBy { it.name }

    /** The charts a trip opens with, in this order, when it has them; the rest follow. */
    val PRIMARY = listOf("speed", "rpm", "throttle", "engine_load", "maf", "coolant_temp", "intake_temp",
        "battery_voltage", "fuel_level", "timing_advance", "short_fuel_trim_1", "short_fuel_trim_2")

    /** Names for the rest of the standard parameters, as the All data list shows them. */
    private val labels = mapOf(
        "monitor_dtc_count" to "Monitors and lamp", "freeze_frame_dtc" to "Freeze frame code",
        "fuel_system_status" to "Fuel system", "fuel_pressure" to "Fuel pressure", "manifold_pressure" to "Manifold pressure",
        "secondary_air_status" to "Secondary air", "o2_sensors_present" to "O2 sensors", "obd_standard" to "OBD standard",
        "o2_sensors_present_alt" to "O2 sensors (4 banks)", "aux_input_status" to "PTO", "distance_with_mil" to "Distance with lamp on",
        "fuel_rail_pressure_vacuum" to "Fuel rail pressure (vacuum)", "fuel_rail_pressure" to "Fuel rail pressure",
        "commanded_egr" to "EGR commanded", "egr_error" to "EGR error", "commanded_evap_purge" to "EVAP purge commanded",
        "warmups_since_clear" to "Warm-ups since codes cleared", "distance_since_clear" to "Distance since codes cleared",
        "evap_vapor_pressure" to "EVAP vapour pressure", "barometric_pressure" to "Barometric pressure",
        "catalyst_temp_b1s2" to "Catalyst 1, after", "catalyst_temp_b2s2" to "Catalyst 2, after",
        "monitors_unfinished_now" to "Monitors this drive", "relative_throttle" to "Relative throttle",
        "throttle_b" to "Throttle B", "throttle_c" to "Throttle C", "pedal_e" to "Pedal E", "pedal_f" to "Pedal F",
        "commanded_throttle" to "Throttle commanded", "time_with_mil" to "Time with lamp on",
        "time_since_clear" to "Time since codes cleared", "max_values" to "Maximum values", "max_maf" to "Maximum air flow",
        "fuel_type" to "Fuel type", "ethanol_percent" to "Ethanol", "evap_pressure_absolute" to "EVAP pressure, absolute",
        "evap_pressure_wide" to "EVAP pressure", "short_secondary_o2_trim_1" to "Secondary O2 short trim 1",
        "long_secondary_o2_trim_1" to "Secondary O2 long trim 1", "short_secondary_o2_trim_2" to "Secondary O2 short trim 2",
        "long_secondary_o2_trim_2" to "Secondary O2 long trim 2", "fuel_rail_absolute" to "Fuel rail pressure, absolute",
        "relative_pedal" to "Relative pedal", "hybrid_battery_life" to "Hybrid battery", "oil_temp" to "Oil",
        "injection_timing" to "Injection timing", "fuel_rate" to "Fuel rate", "emission_requirements" to "Emission standard",
        "driver_demand_torque" to "Torque asked", "actual_torque" to "Torque", "reference_torque" to "Reference torque",
        "throttle_g" to "Throttle G", "friction_torque" to "Friction torque", "cylinder_fuel_rate" to "Cylinder fuel rate",
        "odometer" to "Odometer", "manifold_pressure" to "Manifold pressure",
    )

    fun of(name: String): Channel = known[name] ?: run {
        val pid = Pids.byName[name]
        Channel(name, labels[name] ?: name.replace('_', ' ').replaceFirstChar { it.uppercase() }, R.drawable.ic_mdi_pulse,
            pid?.unit ?: "", if (pid?.unit in listOf("V", "")) 2 else 1)
    }
}
