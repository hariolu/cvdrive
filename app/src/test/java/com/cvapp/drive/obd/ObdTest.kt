package com.cvapp.drive.obd

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** What the 2018 Frontier's ECU says it answers (measured 2026-11-03): 42 PIDs. */
private val TRUCK_PIDS = ("01 03 04 05 06 07 08 09 0C 0D 0E 0F 10 11 13 15 19 1C 1F 21 24 28 2E 2F 30 31 32 33 " +
    "3C 3D 41 42 43 44 45 46 47 49 4A 4C 4D 51").split(" ").map { it.toInt(16) }.toSet()

class ObdTest {
    private suspend fun started(truck: FakeTruck = FakeTruck()) = Elm327(truck).also { it.start() }

    @Test
    fun refusesEverythingThatWrites() {
        for (command in listOf("04", "0400", "08", "14", "2E", "ATPP 0C SV 23", "ATSD 00", "ATWS", "ATBRD 23", "ATCV 1250")) {
            try {
                Elm327.check(command)
                fail("$command was let through")
            } catch (_: ElmError) {
            }
        }
        for (command in listOf("0100", "010C", "03", "07", "0A", "0902", "0600", "ATRV", "ATZ", "ATDPN")) Elm327.check(command)
    }

    @Test
    fun startsOnTheTrucksProtocolWithOneEcu() = runTest {
        val elm = started()
        assertEquals("6", elm.protocolNumber)
        assertEquals(1, elm.ecus)
        assertTrue("one ECU: the dongle may stop at its first answer", elm.countSuffix)
    }

    @Test
    fun findsTheTrucks42Pids() = runTest {
        val supported = started().supportedPids() - SUPPORT_BASES
        assertEquals(TRUCK_PIDS, supported)
    }

    @Test
    fun readsTheMaskedVin() = runTest {
        assertEquals("1N6AD0ER6JN000000", started().vin())
    }

    /** A car on J1850: every line carries its number and four characters. The VIN is made up. */
    @Test
    fun putsTogetherAVinSentInLines() {
        val lines = listOf("490201324D4546", "4902024D373557", "49020330345830", "49020430303030", "49020530000000")
        assertEquals("2MEFM75W04X000000", vinOf(lines))
        assertEquals("lines out of order", "2MEFM75W04X000000", vinOf(lines.reversed()))
        assertEquals("spaces", "2MEFM75W04X000000", vinOf(lines.map { it.chunked(2).joinToString(" ") }))
        val padded = listOf("49020100000032", "4902024D45464D", "49020337355730", "49020434583030", "49020530303030")
        assertEquals("zeros in front", "2MEFM75W04X000000", vinOf(padded))
        assertEquals("a line lost on the way", "", vinOf(lines - lines[2]))
        assertEquals("", vinOf(listOf("NO DATA")))
    }

    @Test
    fun decodesTheIdle() = runTest {
        val truck = FakeTruck().apply { scene = "idle" }
        val elm = started(truck)
        assertEquals(1200.0, Pids.byName.getValue("rpm").value(elm.mode01(0x0C))!!, 0.001)
        assertEquals(96.8, Pids.byName.getValue("coolant_temp").value(elm.mode01(0x05))!!, 0.001)
        assertEquals(12.96, Pids.byName.getValue("control_module_voltage").value(elm.mode01(0x42))!!, 0.001)
        assertNull("the truck has no PID 0A", elm.mode01(0x0A))
        assertEquals(emptyList<String>(), elm.troubleCodes())
    }

    @Test
    fun timingHasNoReadingWithTheEngineStopped() = runTest {
        val elm = started(FakeTruck().apply { scene = "engine_stopped" })
        assertNull(Pids.byName.getValue("timing_advance").value(elm.mode01(0x0E)))
        assertEquals(0.0, Pids.byName.getValue("rpm").value(elm.mode01(0x0C))!!, 0.0)
    }

    @Test
    fun groupsSeveralPidsInOneQuestion() = runTest {
        val elm = started(FakeTruck().apply { scene = "idle" })
        for (code in listOf(0x0C, 0x0D, 0x11, 0x49, 0x05, 0x0F, 0x42)) elm.mode01(code)
        val found = elm.mode01Many(listOf(0x0C, 0x0D, 0x11, 0x49, 0x05, 0x0F))
        assertNotNull(found)
        assertEquals(setOf(0x0C, 0x0D, 0x11, 0x49, 0x05, 0x0F), found!!.keys)
        assertEquals("12C0", found.getValue(0x0C).hex())
        assertTrue(elm.multi == true)
    }

    @Test
    fun aDongleThatCannotGroupFallsBackToOneAtATime() = runTest {
        val elm = started(FakeTruck().apply { multiOk = false })
        elm.mode01(0x0C); elm.mode01(0x0D)
        assertNull(elm.mode01Many(listOf(0x0C, 0x0D)))
        assertFalse(elm.groupable(0x0C))
    }

    @Test
    fun keyOffIsNoEcu() = runTest {
        try {
            started(FakeTruck().apply { ecuAlive = false })
            fail("the ECU is asleep")
        } catch (_: NoEcu) {
        }
    }

    @Test
    fun splitsTroubleCodes() {
        assertEquals(listOf("P0133"), decodeCodes("0101330000"))
        assertEquals(listOf("P0171", "C0300"), decodeCodes("0201714300"))
    }

    @Test
    fun pollerKeepsTheFastFast() {
        val poller = Poller(TRUCK_PIDS + 0x00)
        val counts = mutableMapOf<String, Int>()
        var t = 0.0
        // About 16 reads a second, as the Veepeak gave on the truck.
        repeat(16 * 60) {
            poller.next(t)?.let { counts.merge(it.name, 1, Int::plus) }
            t += 1 / 16.0
        }
        assertTrue("rpm ${counts["rpm"]}", counts.getValue("rpm") > counts.getValue("coolant_temp") * 10)
        assertTrue("everything is read", TRUCK_PIDS.all { code -> counts.containsKey(Pids.forCode(code).name) })
    }

    @Test
    fun pollerReadsWhatTheScreenShowsEverySecond() {
        var focus = emptySet<String>()
        val poller = Poller(TRUCK_PIDS + 0x00) { focus }
        var t = 0.0
        fun coolantReadsIn(seconds: Int): Int {
            var n = 0
            repeat(16 * seconds) {
                if (poller.next(t)?.name == "coolant_temp") n++
                t += 1 / 16.0
            }
            return n
        }
        // At 16 single reads a second the truck's 42 PIDs cannot all keep their periods: each gets its share.
        coolantReadsIn(30)
        val alone = coolantReadsIn(32)
        assertTrue("coolant alone: $alone in 32 s", alone in 1..5)
        focus = setOf("coolant_temp")
        val shown = coolantReadsIn(32)
        assertTrue("shown, it comes far more often: $shown in 32 s", shown >= 12 && shown >= alone * 5)
        focus = emptySet()
        coolantReadsIn(10)
        assertTrue("and slows again", coolantReadsIn(32) in 1..5)
    }

    /** A session against the truck, in virtual time: key on, the engine idling, then the key off. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aSessionRecordsTheTruck() = runTest {
        val truck = FakeTruck().apply { scene = "idle" }
        val sink = ListSink()
        val memory = object : ObdMemory {
            override var protocol: String? = null
            override var vin: String = ""
        }
        val session = ObdSession(sink, memory, clock = { testScheduler.currentTime / 1000.0 })
        val job = launch {
            try {
                session.run(Elm327(truck, onRaw = sink::raw))
            } catch (_: Exception) {
            }
        }
        advanceTimeBy(30_000)
        assertTrue(sink.ignition == true)
        assertTrue(sink.engine == true)
        assertEquals("6", memory.protocol)
        assertEquals("1N6AD0ER6JN000000", memory.vin)
        assertEquals("1N6AD0ER6JN000000", sink.meta["vin"])
        assertTrue("inventory taken", sink.events.any { it.first == "inventory" })
        assertTrue("rpm read many times: ${sink.count("rpm")}", sink.count("rpm") > 50)
        assertTrue(sink.values.any { it.first == "battery_voltage" })
        assertTrue("every reply kept raw", sink.raw.size > 200)

        truck.ecuAlive = false
        advanceTimeBy(10_000)
        assertTrue(sink.ignition == false)
        assertEquals("no-ecu", sink.status)
        // With the ECU asleep the battery is the dongle's reading plus its measured gap.
        assertEquals(12.06, sink.values.last { it.first == "battery_voltage" }.second, 0.001)

        truck.ecuAlive = true
        advanceTimeBy(10_000)
        assertTrue("the key on again is seen", sink.ignition == true)
        job.cancel()
    }
}

class ListSink : ObdSink {
    val values = mutableListOf<Pair<String, Double>>()
    val raw = mutableListOf<Pair<String, List<String>>>()
    val events = mutableListOf<Pair<String, String>>()
    val meta = mutableMapOf<String, String>()
    var ignition: Boolean? = null
    var engine: Boolean? = null
    var status = ""

    fun count(name: String) = values.count { it.first == name }
    override fun value(name: String, value: Double?) { if (value != null) values += name to value }
    override fun raw(command: String, lines: List<String>) { raw += command to lines }
    override fun event(kind: String, detail: String) { events += kind to detail }
    override fun tripMeta(items: Map<String, String>) { meta.putAll(items) }
    override fun ignition(on: Boolean) { ignition = on }
    override fun engine(running: Boolean) { engine = running }
    override fun ecuGone() { ignition = false; engine = false }
    override fun dongle(status: String, detail: String, readsPerS: Double?) { this.status = status }
}
