package com.cvapp.drive.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A trip is the time the ECU answered (the first real day: 2026-12-13). */
class TripWindowTest {
    private fun series(from: Int, to: Int, value: (Int) -> Double) =
        (from..to).let { r -> Series(r.map { it.toDouble() }.toDoubleArray(), r.map(value).toDoubleArray()) }

    /** As the morning drive went: the dongle's voltage a minute before the key, the ECU for
     *  a drive at 36 mph, then the ten-minute hold with the voltage and the walk from the truck. */
    private fun morning(): TripData {
        val ecuFrom = 60
        val ecuTo = 1860
        val channels = mapOf(
            "dongle_voltage" to series(0, 2460) { 12.3 },
            "battery_voltage" to series(0, 2460) { if (it in ecuFrom..ecuTo) 14.2 else 12.4 },
            "speed" to series(ecuFrom, ecuTo) { if (it < 120 || it > 1800) 0.0 else 36.0 },
            "rpm" to series(ecuFrom, ecuTo) { 1500.0 },
        )
        // GPS from a little after the key, at 36 mph north, then 3 mph on foot for ten minutes.
        val t = mutableListOf<Double>()
        val lat = mutableListOf<Double>()
        val lon = mutableListOf<Double>()
        val sp = mutableListOf<Double>()
        var y = 38.5
        for (s in 65..2460) {
            val mph = if (s in 120..1800) 36.0 else if (s > ecuTo) 3.0 else 0.0
            y += mph / 3600 / 69.0
            t += s.toDouble(); lat += y; lon += -98.0; sp += mph
        }
        val track = Track(t.toDoubleArray(), lat.toDoubleArray(), lon.toDoubleArray(), sp.toDoubleArray())
        return TripData.clipped("cd-test", emptyMap(), channels, track, emptyList(), 0)
    }

    @Test
    fun theTripIsTheEcusTime() {
        val trip = morning()
        assertEquals(60.0, trip.start, 0.0)
        assertEquals(1860.0, trip.end, 0.0)
    }

    @Test
    fun theWalkAndTheHoldAreNotInIt() {
        val trip = morning()
        // 1680 s at 36 mph = 16.8 mi; the walk (10 min at 3 mph = 0.5 mi) left out.
        assertEquals(16.8, trip.distanceMi, 0.05)
        assertTrue(trip.track.t.last() <= 1860.0)
        val battery = trip.channels.getValue("battery_voltage")
        assertEquals(60.0, battery.t.first(), 0.0)
        assertEquals(1860.0, battery.t.last(), 0.0)
        assertEquals(14.2, battery.max, 0.0)
    }

    @Test
    fun aTripWithNoEcuReadingStaysWhole() {
        val volts = series(0, 100) { 12.3 }
        val track = Track(doubleArrayOf(5.0, 200.0), doubleArrayOf(38.5, 38.5), doubleArrayOf(-98.0, -98.0), doubleArrayOf(0.0, 0.0))
        val trip = TripData.clipped("cd-x", emptyMap(), mapOf("dongle_voltage" to volts), track, emptyList(), 0)
        assertEquals(0.0, trip.start, 0.0)
        assertEquals(200.0, trip.end, 0.0)
    }

    @Test
    fun betweenKeepsBothEnds() {
        val s = series(0, 10) { it.toDouble() }
        assertEquals(listOf(3.0, 4.0, 5.0, 6.0, 7.0), s.between(3.0, 7.0).t.toList())
        assertEquals(0, s.between(20.0, 30.0).size)
    }
}
