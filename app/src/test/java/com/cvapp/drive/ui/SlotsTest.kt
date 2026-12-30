package com.cvapp.drive.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SlotsTest {
    private val slots = listOf("speed", "rpm", "coolant_temp", "battery_voltage", "fuel_level")

    @Test
    fun swapsAnyTwoIncludingADial() {
        assertEquals(listOf("coolant_temp", "rpm", "speed", "battery_voltage", "fuel_level"), Slots.swap(slots, 0, 2))
        assertEquals(slots, Slots.swap(slots, 3, 3))
        assertEquals(slots, Slots.swap(slots, 1, 9))
    }

    @Test
    fun aReadingIsShownOnce() {
        // Put in place of another: the new one replaces it.
        assertEquals(listOf("speed", "rpm", "maf", "battery_voltage", "fuel_level"), Slots.put(slots, 2, "maf"))
        // Put where it already shows elsewhere: the two change places.
        assertEquals(listOf("fuel_level", "rpm", "coolant_temp", "battery_voltage", "speed"), Slots.put(slots, 0, "fuel_level"))
        // Added at the end, never twice.
        assertEquals(slots + "maf", Slots.put(slots, null, "maf"))
        assertEquals(slots, Slots.put(slots, null, "rpm"))
    }

    @Test
    fun theNightViewKeepsSixAndOne() {
        val night = listOf("speed", "coolant_temp", "battery_voltage", "fuel_level", "rpm", "maf")
        assertEquals(night, Slots.put(night, null, "intake_temp", Slots.NIGHT_MOST))
        assertEquals(listOf("coolant_temp"), Slots.remove(listOf("speed", "coolant_temp"), 0, fixed = 0))
        assertEquals(listOf("speed"), Slots.remove(listOf("speed"), 0, fixed = 0))
    }

    @Test
    fun theDialsStayWhenTilesGo() {
        assertEquals(listOf("speed", "rpm", "battery_voltage", "fuel_level"), Slots.remove(slots, 2))
        assertEquals(slots, Slots.remove(slots, 1))
    }
}
