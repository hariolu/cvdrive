package com.cvapp.drive.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/*
 * Keeps one dongle connected and reads everything the truck says it can answer.
 * It does not listen to the bus: the Veepeak overflows on it and the PIDs stand
 * still meanwhile.
 */

/** Where a session's readings go: the recorder in the app, a list in the tests. */
interface ObdSink {
    fun value(name: String, value: Double?)
    fun raw(command: String, lines: List<String>)
    fun event(kind: String, detail: String = "")
    fun tripMeta(items: Map<String, String>)
    fun ignition(on: Boolean)
    fun engine(running: Boolean)
    fun ecuGone()
    fun dongle(status: String, detail: String = "", readsPerS: Double? = null)
    /** The latest answer of one PID, decoded or not, for the Engine screen's list. */
    fun pid(code: Int, name: String, value: Double?, unit: String, hex: String) {}
    fun codes(stored: List<String>, pending: List<String>, permanent: List<String>) {}
    fun identity(vin: String, protocol: String) {}
    /** The readings a screen shows now, read at least once a second while it does. */
    fun focus(): Set<String> = emptySet()
}

/** What a run learns about the truck and the dongle, kept for the next run. */
interface ObdMemory {
    var protocol: String?
    var vin: String
}

class ObdSession(
    private val sink: ObdSink,
    private val memory: ObdMemory,
    private val clock: () -> Double = { System.nanoTime() / 1e9 },
) {
    companion object {
        const val ENGINE_OFF_AFTER_S = 3.0
        const val VOLTAGE_EVERY_S = 5.0
        const val TROUBLE_CODES_EVERY_S = 300.0
        /** With the key off: how often to ask whether the ECU woke. The link is held meanwhile (M1). */
        const val KEY_OFF_ASK_S = 2.0
        const val SEARCH_EVERY_S = 30.0
        const val INVENTORY_AFTER_S = 10.0
        const val RUNNING_RPM = 400.0
        /** The Veepeak reads about 0.76 V below the ECU's PID 42 (measured 2026-11-03). */
        const val DONGLE_READS_LOW_V = 0.76
    }

    private var inventoried = false

    /** One dongle connection, across any number of key-on and key-off. Returns only by throwing. */
    suspend fun run(elm: Elm327): Nothing {
        while (true) {
            try {
                elm.start(memory.protocol)
                elm.protocolNumber?.let { memory.protocol = it }
                ecuSession(elm)
            } catch (e: NoEcu) {
                // A healthy dongle on a dead bus: normal with the key off. Stay connected.
                sink.ecuGone()
                sink.dongle("no-ecu", e.message ?: "")
                waitForEcu(elm)
            }
        }
    }

    private suspend fun waitForEcu(elm: Elm327) {
        var searched = clock()
        while (true) {
            readVoltage(elm, ecuAwake = false)
            val now = clock()
            if (memory.protocol == null || now - searched >= SEARCH_EVERY_S) {
                // Now and then the slow way too: the remembered protocol may be another vehicle's.
                searched = now
                try {
                    elm.start()
                    elm.protocolNumber?.let { memory.protocol = it }
                    return
                } catch (_: NoEcu) {
                    memory.protocol?.let { elm.ask("ATSP$it") }
                }
            } else if (elm.answers()) {
                return
            }
            delay((KEY_OFF_ASK_S * 1000).toLong())
        }
    }

    private suspend fun readVoltage(elm: Elm327, ecuAwake: Boolean) {
        val volts = elm.voltage() ?: return
        sink.value("dongle_voltage", volts)
        if (!ecuAwake) sink.value("battery_voltage", Math.round((volts + DONGLE_READS_LOW_V) * 100) / 100.0)
    }

    private suspend fun ecuSession(elm: Elm327) {
        val supported = elm.supportedPids()
        val readable = supported - SUPPORT_BASES
        sink.ignition(true)
        val report = JSONObject()
            .put("protocol", elm.protocol)
            .put("protocol_number", memory.protocol)
            .put("supported", JSONArray(readable.sorted().map { "%02X".format(it) }))
            .put("raw_only", JSONArray(readable.filter { Pids.forCode(it).decode == null }.sorted().map { "%02X".format(it) }))
        sink.event("obd-connected", report.toString())
        sink.tripMeta(mapOf("obd_protocol" to elm.protocol, "vin" to memory.vin))
        sink.identity(memory.vin, elm.protocol)
        sink.dongle("connected", elm.protocol)
        troubleCodes(elm)
        poll(elm, supported)
    }

    private suspend fun inventory(elm: Elm327, supported: Set<Int>) {
        val report = elm.inventory(supported)
        sink.event("inventory", "${report.size} answers")
        // Only if the ECU took part. A link lost mid-report, or a key turned off, takes it again.
        inventoried = report.any { (key, lines) -> key.startsWith("01") && lines.firstOrNull()?.startsWith("41") == true }
        if (inventoried) {
            val vin = elm.vin()
            if (vin.isNotEmpty()) {
                memory.vin = vin
                sink.tripMeta(mapOf("vin" to vin))
                sink.identity(vin, elm.protocol)
            }
        }
    }

    private suspend fun troubleCodes(elm: Elm327) {
        val stored = elm.troubleCodes()
        val pending = elm.pendingCodes()
        val permanent = elm.permanentCodes()
        sink.value("trouble_codes", stored.size.toDouble())
        sink.codes(stored, pending, permanent)
        if (stored.isNotEmpty() || pending.isNotEmpty() || permanent.isNotEmpty()) {
            sink.event("trouble-codes", JSONObject()
                .put("stored", JSONArray(stored)).put("pending", JSONArray(pending)).put("permanent", JSONArray(permanent))
                .toString())
        }
    }

    private suspend fun poll(elm: Elm327, supported: Set<Int>) {
        val poller = Poller(supported) { focusedPids(sink.focus()) }
        val started = clock()
        var lastAnswer = started
        val inventoryAt = started + INVENTORY_AFTER_S
        var nextVoltage = 0.0
        var nextCodes = started + TROUBLE_CODES_EVERY_S
        var engineOn: Boolean? = null
        var running = false
        var reads = 0
        var rateFrom = started
        val rpmPid = Pids.byName.getValue("rpm")
        val voltagePid = Pids.byName.getValue("control_module_voltage")
        while (true) {
            var now = clock()
            if (!inventoried && now >= inventoryAt) {
                inventory(elm, supported)
                if (!inventoried) throw NoEcu("ECU went silent")
                lastAnswer = clock()
                continue
            }
            if (now >= nextVoltage) {
                nextVoltage = now + VOLTAGE_EVERY_S
                readVoltage(elm, ecuAwake = true)
            }
            if (now >= nextCodes) {
                nextCodes = now + TROUBLE_CODES_EVERY_S
                troubleCodes(elm)
            }
            var group = poller.take(now, if (elm.multi != false) MULTI_MOST else 1, elm::groupable)
            if (group.isEmpty()) {
                delay(1000)
                continue
            }
            var answers: Map<Int, ByteArray>? = null
            if (group.size > 1) {
                answers = try { elm.mode01Many(group.map { it.code }) } catch (_: NoEcu) { emptyMap() }
            }
            if (answers == null) {
                // One at a time: the first of the group now, the others when they come round.
                for (pid in group.drop(1)) poller.due[pid.code] = 0.0
                group = group.take(1)
                val data = try { elm.mode01(group[0].code) } catch (_: NoEcu) { null }
                answers = if (data != null) mapOf(group[0].code to data) else emptyMap()
            }
            now = clock()
            for (pid in group) {
                val data = answers[pid.code] ?: continue
                lastAnswer = now
                reads++
                var value = pid.value(data)
                if (pid === rpmPid && value != null) {
                    running = value >= RUNNING_RPM
                    val turning = value > 0
                    if (turning != engineOn) {
                        engineOn = turning
                        sink.engine(turning)
                    }
                }
                if (pid.runningOnly && !running) value = null // the bytes are kept in raw
                sink.pid(pid.code, pid.name, value, pid.unit, data.hex())
                sink.value(pid.name, value)
                if (pid === voltagePid && value != null) sink.value("battery_voltage", value)
            }
            if (now - lastAnswer > ENGINE_OFF_AFTER_S) throw NoEcu("ECU went silent")
            if (now - rateFrom >= 5) {
                sink.dongle("connected", elm.protocol, Math.round(reads / (now - rateFrom) * 10) / 10.0)
                reads = 0
                rateFrom = now
            }
            val wait = poller.waitFor(now)
            if (wait > 0) delay((wait * 1000).toLong())
        }
    }
}

/** A screen's readings as the PIDs that give them: the battery is PID 42, the economy comes of speed and air flow. */
private val FROM_PIDS = mapOf("battery_voltage" to listOf("control_module_voltage"), "mpg_instant" to listOf("speed", "maf"))
private var lastFocus: Set<String> = emptySet()
private var lastPids: Set<String> = emptySet()

@Synchronized
private fun focusedPids(names: Set<String>): Set<String> {
    if (names !== lastFocus) {
        lastFocus = names
        lastPids = names.flatMap { FROM_PIDS[it] ?: listOf(it) }.toSet()
    }
    return lastPids
}

/** For callers that want to tell a cancelled session from a broken one. */
fun Throwable.isCancellation() = this is CancellationException
