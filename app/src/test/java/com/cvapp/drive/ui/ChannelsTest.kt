package com.cvapp.drive.ui

import com.cvapp.drive.obd.Pids
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelsTest {
    /** What says what the car is, or only counts up, is words and opens no chart. */
    @Test
    fun factsAreNotDrawn() {
        for (name in listOf("obd_standard", "fuel_type", "run_time", "o2_sensors_present", "time_with_mil", "distance_with_mil",
            "monitor_dtc_count", "fuel_system_status", "warmups_since_clear", "distance_since_clear", "trouble_codes"))
            assertTrue(name, Channels.of(name).fact)
        for (name in listOf("speed", "coolant_temp", "fuel_level", "o2_b1s2_volts", "long_fuel_trim_1", "pedal_e"))
            assertFalse(name, Channels.of(name).fact)
    }

    /** A bare degree sign sits on the number; every other unit after a space. */
    @Test
    fun unitsAfterTheNumber() {
        assertEquals("19.0°", Channels.of("timing_advance").withUnit(19.0))
        assertEquals("72 °F", Channels.of("intake_temp").withUnit(72.0))
        assertEquals("60 %", Channels.of("fuel_level").withUnit(60.0))
    }

    @Test
    fun factsInWords() {
        assertEquals("OBD-II, California", Channels.of("obd_standard").withUnit(1.0))
        assertEquals("Gasoline", Channels.of("fuel_type").withUnit(1.0))
        // 0x33: two sensors on each bank, as the Frontier answers.
        assertEquals("2 on bank 1, 2 on bank 2", Channels.of("o2_sensors_present").withUnit(51.0))
        assertEquals("45 s", Channels.of("run_time").withUnit(45.0))
        assertEquals("12 min", Channels.of("run_time").withUnit(754.0))
        assertEquals("1 h 05 min", Channels.of("run_time").withUnit(3900.0))
        assertEquals("2,540 mi", Channels.of("distance_since_clear").withUnit(2540.2))
        assertEquals("None", Channels.of("monitor_dtc_count").withUnit(0.0))
        assertEquals("Closed loop", Channels.of("fuel_system_status").withUnit(2.0))
        assertEquals("—", Channels.of("fuel_type").withUnit(null))
    }

    @Test
    fun partsInOrderTheMainFirst() {
        val parts = Channels.grouped(listOf("run_time", "throttle_b", "dongle_voltage", "rpm", "throttle", "battery_voltage", "speed", "pedal_d"))
        assertEquals(listOf(Group.DRIVING, Group.ELECTRIC, Group.CAR), parts.keys.toList())
        assertEquals(listOf("speed", "rpm", "pedal_d", "throttle", "throttle_b"), parts.getValue(Group.DRIVING).map { it.name })
        assertEquals(listOf("battery_voltage", "dongle_voltage"), parts.getValue(Group.ELECTRIC).map { it.name })
    }

    /** Every standard parameter has a name a person can read. */
    @Test
    fun everyParameterHasAName() {
        for (name in Pids.byName.keys) {
            val label = Channels.of(name).label
            assertFalse("$name is shown as $label", label.contains('_') || label.isEmpty())
        }
    }
}
