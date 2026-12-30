package com.cvapp.drive.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DialsTest {
    /** A tile's line never spans less than a twentyfifth of the dial or four steps of the last digit. */
    @Test
    fun linesDoNotMakeCliffsOfTheLastDigit() {
        assertEquals(6.4, Dials.leastSpan(Channels.of("intake_temp")), 1e-9)
        assertEquals(4.0, Dials.leastSpan(Channels.of("fuel_level")), 1e-9)
        assertEquals(260.0, Dials.leastSpan(Channels.of("rpm")), 1e-9)
        assertEquals(2.4, Dials.leastSpan(Channels.of("timing_advance")), 1e-9)
        // Nothing known about its range: four steps of its last digit.
        val unknown = Channels.of("run_time")
        assertEquals(4 * Math.pow(10.0, -unknown.decimals.toDouble()), Dials.leastSpan(unknown), 1e-9)
    }
}
