package com.cvapp.drive.obd

import org.json.JSONObject

/**
 * A dongle on a real truck: it answers with the bytes the truck sent on
 * 2026-11-03 (tests/truck_2018.json, VIN serial masked), as Blackbox's RealTruck does.
 * One ECU, no answer to anything it did not send.
 */
class FakeTruck : BufferedLink() {
    private val snapshot: JSONObject = JSONObject(
        FakeTruck::class.java.classLoader!!.getResource("truck_2018.json")!!.readText()
    )
    var scene = "first_seconds"
    var ecuAlive = true
    var multiOk = true
    val commands = mutableListOf<String>()
    private var echo = true
    private var forcedProtocol = false
    private val pending = StringBuilder()

    override suspend fun open() {}
    override suspend fun close() { closed = true }

    override suspend fun write(data: ByteArray) {
        if (closed) throw LinkClosed()
        pending.append(String(data, Charsets.US_ASCII))
        while ('\r' in pending) {
            val i = pending.indexOf("\r")
            val command = pending.substring(0, i).trim()
            pending.delete(0, i + 1)
            commands += command
            val lines = (if (echo) listOf(command) else emptyList()) + reply(command)
            feed((lines.joinToString("\r") + "\r\r>").toByteArray(Charsets.US_ASCII))
        }
    }

    private fun reply(command: String): List<String> {
        var cmd = command.uppercase().replace(" ", "")
        when {
            cmd == "ATZ" -> { echo = true; forcedProtocol = false; return listOf("ELM327 v1.5") }
            cmd == "ATE0" -> { echo = false; return listOf("OK") }
            cmd.startsWith("ATSP") -> { forcedProtocol = cmd != "ATSP0"; return listOf("OK") }
            cmd in setOf("ATL0", "ATS0", "ATH0", "ATH1", "ATAT1") -> return listOf("OK")
            cmd == "ATI" -> return listOf("ELM327 v1.5")
            cmd == "ATDP" -> return listOf("AUTO, ISO 15765-4 (CAN 11/500)")
            cmd == "ATDPN" -> return listOf("A6")
            // What the dongle really read at the same time as the ECU's PID 42.
            cmd == "ATRV" -> return listOf(if (!ecuAlive) "11.3V" else when (scene) {
                "idle" -> "12.2V"; "engine_stopped" -> "11.9V"; else -> "13.6V" })
            cmd.startsWith("AT") || cmd.startsWith("ST") -> return listOf("?")
        }
        if (!ecuAlive) return listOf(if (forcedProtocol) "NO DATA" else "UNABLE TO CONNECT")
        if (cmd.startsWith("01") && cmd.length % 2 == 1) cmd = cmd.dropLast(1) // the answer count
        if (cmd.startsWith("01") && cmd.length > 4) return many(cmd)
        return answer(cmd)
    }

    private fun answer(cmd: String): List<String> {
        for (s in listOf(scene, "first_seconds")) {
            val lines = snapshot.getJSONObject(s).optJSONArray(cmd) ?: continue
            return (0 until lines.length()).map { lines.getString(it) }
        }
        return listOf("NO DATA")
    }

    /** A grouped question: the ECU's answers run together as one message, framed by ISO 15765. */
    private fun many(cmd: String): List<String> {
        if (!multiOk) return listOf("NO DATA")
        val body = StringBuilder("41")
        for (i in 2 until cmd.length step 2) {
            val code = cmd.substring(i, i + 2)
            answer("01$code").map { it.replace(" ", "") }.firstOrNull { it.startsWith("41$code") }?.let { body.append(it.substring(2)) }
        }
        if (body.length == 2) return listOf("NO DATA")
        val size = body.length / 2
        if (size <= 7) return listOf(body.toString())
        val lines = mutableListOf("%03X".format(size), "0:" + body.substring(0, 12))
        var rest = body.substring(12)
        var n = 1
        while (rest.isNotEmpty()) {
            lines += "%X:".format(n % 16) + rest.take(14).padEnd(14, '0')
            rest = rest.drop(14)
            n++
        }
        return lines
    }
}
