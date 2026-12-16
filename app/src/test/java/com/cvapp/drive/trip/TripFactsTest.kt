package com.cvapp.drive.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripFactsTest {
    private fun series(from: Int, to: Int, value: (Int) -> Double) =
        (from..to).let { r -> Series(r.map { it.toDouble() }.toDoubleArray(), r.map(value).toDoubleArray()) }

    private fun trip(channels: Map<String, Series>) =
        TripFacts(TripData("cd-test", emptyMap(), channels, Track(DoubleArray(0), DoubleArray(0), DoubleArray(0), DoubleArray(0)), emptyList(), 0, channels["battery_voltage"]))

    /** Key on at 0, started at 20, stopped for fuel from 1000 to 1200, off at 2000. */
    private fun withAStop(): TripFacts = trip(mapOf(
        "rpm" to series(0, 2000) { if (it < 20 || it in 1000..1200) 0.0 else 1500.0 },
        "coolant_temp" to series(0, 2000) { minOf(195.0, 50.0 + it * 0.25) },
        "battery_voltage" to series(0, 2000) { if (it == 19) 9.8 else if (it < 20 || it in 1000..1200) 12.4 else 14.3 },
        // A float that swings by three percent either way.
        "fuel_level" to series(0, 2000) { (if (it < 1100) 38.0 else 84.0) + (it % 3 - 1) * 3 },
        "ambient_temp" to series(0, 2000) { if (it == 0) 17.6 else 48.0 },
    ))

    @Test
    fun aDriveWithAStopForFuel() {
        val f = withAStop()
        assertEquals(2, f.starts)
        assertEquals(979.0 + 799.0, f.engineSeconds, 1.0)
        assertTrue(f.cold)
        assertEquals(440.0 - 20.0, f.warmSeconds!!, 1.0)
        assertEquals(195.0, f.coolantTop!!, 0.0)
        assertEquals(12.4, f.restVolts!!, 0.0)
        assertEquals(9.8, f.crankVolts!!, 0.0)
        assertEquals(14.3, f.chargeVolts!!, 0.0)
        assertEquals(38.0, f.fuelStart!!, 0.0)
        assertEquals(84.0, f.fuelEnd!!, 0.0)
        assertTrue(f.filled)
        // The reading at the key is a glitch of the sensor's: the middle one counts.
        assertEquals(48.0, f.outside!!, 0.0)
    }

    @Test
    fun aWarmEngineHasNoWarmUp() {
        val f = trip(mapOf("rpm" to series(0, 100) { 800.0 }, "coolant_temp" to series(0, 100) { 188.0 },
            "battery_voltage" to series(0, 100) { 14.0 }))
        assertEquals(1, f.starts)
        assertFalse(f.cold)
        assertNull(f.warmSeconds)
        // Recorded from a running engine: no start was seen, so nothing is said of it.
        assertNull(f.crankVolts)
        assertNull(f.fuelStart)
        assertFalse(f.filled)
    }

    @Test
    fun aKeyWithNoStart() {
        val f = trip(mapOf("rpm" to series(0, 60) { 0.0 }, "coolant_temp" to series(0, 60) { 60.0 }))
        assertEquals(0, f.starts)
        assertEquals(0.0, f.engineSeconds, 0.0)
        assertNull(f.warmSeconds)
    }
}
