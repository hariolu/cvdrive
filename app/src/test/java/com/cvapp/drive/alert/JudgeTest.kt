package com.cvapp.drive.alert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JudgeTest {
    private val defaults: (Rule) -> Setting = { Setting(true, it.default) }

    /** Feeds [readings] once a second, the engine running since long before; returns every change with its second. */
    private fun run(judge: Judge, readings: List<Double?>, rule: Rule = Rule.COOLANT, start: Int = 0, trip: String = "t1",
                    running: Double = 600.0, setting: (Rule) -> Setting = defaults): List<Pair<Int, Change>> {
        val out = mutableListOf<Pair<Int, Change>>()
        readings.forEachIndexed { i, v ->
            val at = start + i
            judge.check(at.toDouble(), trip, running, setting) { r -> if (r == rule) v else null }
                .forEach { out += at to it }
        }
        return out
    }

    private fun kinds(changes: List<Pair<Int, Change>>) = changes.map { it.second.kind }

    @Test
    fun coolantRingsOnlyAfterItsHold() {
        val judge = Judge()
        // Over the line for 4 s, then back: nothing. Then over for good: rings at the 5th second.
        val changes = run(judge, List(4) { 232.0 } + List(3) { 220.0 } + List(8) { 233.0 })
        assertEquals(listOf(Kind.RISE), kinds(changes))
        assertEquals(12, changes[0].first)
        assertEquals(233.0, changes[0].second.value, 0.0)
        assertTrue(changes[0].second.rings)
    }

    @Test
    fun fallsOnlyPastTheMarginForThreeSeconds() {
        val judge = Judge()
        // Rises, wanders just under the line (inside the margin), then cools well under it.
        val changes = run(judge, List(6) { 235.0 } + List(10) { 228.0 } + List(5) { 220.0 })
        assertEquals(listOf(Kind.RISE, Kind.FALL), kinds(changes))
        assertEquals(16 + 3, changes[1].first)
        assertEquals(235.0, changes[1].second.worst, 0.0)
        assertTrue(judge.active().isEmpty())
    }

    @Test
    fun ringsAgainWhenTenDegreesWorse() {
        val judge = Judge()
        val changes = run(judge, List(6) { 231.0 } + listOf(236.0, 240.0, 241.0, 252.0))
        assertEquals(listOf(Kind.RISE, Kind.WORSE, Kind.WORSE), kinds(changes))
        assertEquals(241.0, changes[1].second.value, 0.0)
        assertEquals(252.0, changes[2].second.worst, 0.0)
    }

    @Test
    fun anEngineStopPausesAndTheSameTripStaysQuiet() {
        val judge = Judge()
        var changes = run(judge, List(6) { 235.0 })
        assertEquals(listOf(Kind.RISE), kinds(changes))
        // The key off: no readings.
        changes = run(judge, List(5) { null }, start = 6)
        assertEquals(listOf(Kind.PAUSE), kinds(changes))
        // On again in the same trip, still hot: said quietly.
        changes = run(judge, List(6) { 237.0 }, start = 11)
        assertEquals(listOf(Kind.RETURN), kinds(changes))
        assertTrue(!changes[0].second.rings)
        assertEquals(237.0, changes[0].second.worst, 0.0)
        // The next trip rings anew.
        run(judge, List(5) { null }, start = 17)
        changes = run(judge, List(6) { 236.0 }, start = 22, trip = "t2")
        assertEquals(listOf(Kind.RISE), kinds(changes))
    }

    @Test
    fun cooledDownBetweenRingsAgainInTheSameTrip() {
        val judge = Judge()
        val changes = run(judge, List(6) { 235.0 } + List(4) { 210.0 } + List(6) { 234.0 })
        assertEquals(listOf(Kind.RISE, Kind.FALL, Kind.RISE), kinds(changes))
    }

    @Test
    fun waitsForTheEngineToRun() {
        val judge = Judge()
        // Hot at once after a restart: judged only after 10 s of running.
        val out = mutableListOf<Change>()
        for (i in 0 until 20) out += judge.check(i.toDouble(), "t1", i.toDouble(), defaults) { r -> if (r == Rule.COOLANT) 240.0 else null }
        assertEquals(1, out.size)
        assertEquals(Kind.RISE, out[0].kind)
    }

    @Test
    fun belowRulesAndTheirLines() {
        val judge = Judge()
        // Not charging: 12.3 V for 20 s.
        val charging = run(judge, List(25) { 12.3 }, rule = Rule.CHARGING)
        assertEquals(listOf(Kind.RISE), kinds(charging))
        assertEquals(20, charging[0].first)
        assertEquals("below 12.5 V", Rule.CHARGING.past(12.5))
        assertEquals("above 230 °F", Rule.COOLANT.past(230.0))
        assertEquals("15%", Rule.FUEL.format(15.0))
        // Fuel low needs no running engine.
        val fuel = run(Judge(), List(35) { 12.0 }, rule = Rule.FUEL, running = 0.0)
        assertEquals(listOf(Kind.RISE), kinds(fuel))
    }

    @Test
    fun aRuleSwitchedOffIsQuietAndALineMoved() {
        val off = run(Judge(), List(10) { 250.0 }, setting = { Setting(false, it.default) })
        assertTrue(off.isEmpty())
        val higher = run(Judge(), List(10) { 235.0 }, setting = { Setting(true, 240.0) })
        assertTrue(higher.isEmpty())
        assertEquals(245.0, Rule.COOLANT.clamp(243.0), 0.0)
        assertEquals(12.4, Rule.CHARGING.clamp(12.38), 0.0)
        assertEquals(260.0, Rule.COOLANT.clamp(400.0), 0.0)
    }

    @Test
    fun onlyNewCodesRing() {
        assertEquals(listOf("P0174"), newCodes(setOf("P0171"), listOf("P0171", "P0174")))
        assertTrue(newCodes(setOf("P0171"), listOf("P0171")).isEmpty())
        assertEquals(12.0, mean(doubleArrayOf(10.0, 14.0))!!, 0.0)
        assertEquals(null, mean(DoubleArray(0)))
    }
}
