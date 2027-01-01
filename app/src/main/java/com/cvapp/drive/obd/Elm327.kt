package com.cvapp.drive.obd

import kotlinx.coroutines.TimeoutCancellationException

/*
 * Speak ELM327 to an OBD dongle over any [Link]. Checked against a real truck
 * (2018 Frontier 4.0 V6, CAN 11/500).
 *
 * Read-only by construction: [Elm327.ask] refuses any OBD mode outside
 * READ_ONLY_MODES (04 clears trouble codes, 08 asks an ECU to run a test, 14 clears
 * more) and the AT commands that write into the dongle's own memory.
 */

const val PROMPT: Byte = '>'.code.toByte()
const val MODE01_REPLY = 0x41
val READ_ONLY_MODES = setOf("01", "02", "03", "06", "07", "09", "0A")
val REFUSED_AT = listOf("ATPP", "ATSD", "ATWS", "ATBR", "ATCV")
/** J1979 allows six PIDs in one question on CAN; the answer must stay one ECU's. */
const val MULTI_MOST = 6
/** One CAN frame carries 7 bytes; a reply this long or shorter needs no flow control. */
const val SINGLE_FRAME_BYTES = 7

open class ElmError(message: String) : Exception(message)
/** The dongle is fine but nothing on the bus answers: the ignition is off. */
class NoEcu(message: String) : ElmError(message)

/** Lines that mean no ECU is answering, as opposed to one not knowing this PID. */
private val NO_BUS = listOf("UNABLE TO CONNECT", "CAN ERROR", "BUS INIT", "BUS ERROR", "STOPPED", "LV RESET")
private val RE_FRAME = Regex("^[0-9A-F]:")
private val RE_LENGTH = Regex("[0-9A-F]{3}")
private val RE_VOLTS = Regex("""(\d+(?:\.\d+)?)\s*V""")
private const val MULTI_PID_PROBE = "010C0D1149"

fun hexBytes(hex: String): ByteArray? {
    if (hex.length % 2 != 0) return null
    return try {
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    } catch (_: NumberFormatException) {
        null
    }
}

fun ByteArray.hex(): String = joinToString("") { "%02X".format(it.toInt() and 0xFF) }

/**
 * The hex after [prefix], one string per answering ECU. A long CAN answer comes as a
 * length line, then numbered frames (0:, 1:, ...) which belong together.
 */
fun replies(lines: List<String>, prefix: String): List<String> {
    val groups = mutableListOf<String>()
    val frames = StringBuilder()
    for (line in lines) {
        val compact = line.replace(" ", "").uppercase()
        if (RE_FRAME.containsMatchIn(compact)) frames.append(compact.substring(2)) else groups += compact
    }
    if (frames.isNotEmpty()) groups += frames.toString()
    return groups.filter { it.startsWith(prefix) }.map { it.substring(prefix.length) }
}

/** The bytes of a reply that may span frames, or null if it is not one ECU's alone. */
fun oneAnswer(lines: List<String>): ByteArray? {
    var length: Int? = null
    val frames = mutableListOf<String>()
    val plain = mutableListOf<String>()
    for (line in lines) {
        val compact = line.replace(" ", "").uppercase()
        when {
            RE_LENGTH.matches(compact) -> {
                if (length != null) return null // a second ECU's long answer
                length = compact.toInt(16)
            }
            RE_FRAME.containsMatchIn(compact) -> frames += compact.substring(2)
            else -> plain += compact
        }
    }
    if (frames.isNotEmpty()) {
        if (plain.isNotEmpty()) return null
        val data = hexBytes(frames.joinToString("")) ?: return null
        return if (length != null && length > 0 && length < data.size) data.copyOf(length) else data
    }
    return if (plain.size == 1) hexBytes(plain[0]) else null
}

/**
 * {code: bytes} from a grouped mode 01 answer, or null if it does not add up. An ECU
 * leaves out what it does not have, so fewer than asked is fine; a PID not asked, or
 * a length that does not match, means the reply cannot be trusted.
 */
fun splitPids(data: ByteArray?, sizes: Map<Int, Int>, asked: Set<Int>): Map<Int, ByteArray>? {
    if (data == null || data.isEmpty() || (data[0].toInt() and 0xFF) != MODE01_REPLY) return null
    val found = mutableMapOf<Int, ByteArray>()
    var i = 1
    while (i < data.size) {
        val code = data[i].toInt() and 0xFF
        val size = sizes[code]
        if (code !in asked || size == null || code in found || i + 1 + size > data.size) return null
        found[code] = data.copyOfRange(i + 1, i + 1 + size)
        i += 1 + size
    }
    return found
}

fun decodeCodes(bodyIn: String): List<String> {
    // On CAN a count byte comes first; the older buses pad instead.
    val body = if (bodyIn.length % 4 == 2) bodyIn.substring(2) else bodyIn
    val codes = mutableListOf<String>()
    var i = 0
    while (i + 4 <= body.length) {
        val raw = body.substring(i, i + 4)
        i += 4
        if (raw == "0000") continue
        val value = raw.toIntOrNull(16) ?: continue
        codes += "%c%d%03X".format("PCBU"[value shr 14], (value shr 12) and 3, value and 0xFFF)
    }
    return codes
}

/**
 * The VIN in the answer to 0902, or "". On CAN it is one long reply. On the buses before
 * it (J1850, ISO 9141, KWP) it comes as five numbered lines of four characters, padded
 * with zeros; with a line missing there is no VIN rather than a part of one.
 */
fun vinOf(lines: List<String>): String {
    fun text(bytes: List<Byte>) = bytes.map { it.toInt() and 0xFF }.filter { it in 33..126 }.map { it.toChar() }.joinToString("")
    val found = replies(lines, "4902").mapNotNull { hexBytes(it)?.toList() }
    val numbered = found.filter { it.size == 5 && it[0] in 1..9 }
    if (numbered.isNotEmpty()) {
        val whole = numbered.distinctBy { it[0] }.sortedBy { it[0] }.flatMap { it.drop(1) }
        return text(whole).takeIf { it.length == 17 } ?: ""
    }
    return found.map { text(it) }.firstOrNull { it.isNotEmpty() }?.takeLast(17) ?: ""
}

class Elm327(
    private val link: Link,
    private val timeoutMs: Long = 4000,
    /** Every command and its reply lines, verbatim: the raw record. */
    private val onRaw: ((String, List<String>) -> Unit)? = null,
) {
    var protocol = ""
        private set
    /** As ATSP wants it: "6" for CAN 11-bit 500k. */
    var protocolNumber: String? = null
        private set
    /** How many ECUs answered 0100. With one, the dongle can stop listening at the first answer. */
    var ecus = 0
        private set
    var countSuffix = false
        private set
    /** Several PIDs in one question: null until tried, then whether it works. */
    var multi: Boolean? = null
        private set
    /** The length each PID really gave, the only ones a grouped answer is split by. */
    private val sizes = mutableMapOf<Int, Int>()

    companion object {
        fun check(command: String) {
            val upper = command.uppercase().replace(" ", "")
            if (upper.startsWith("AT")) {
                if (REFUSED_AT.any { upper.startsWith(it) }) throw ElmError("refused: $command writes to the dongle")
                return
            }
            if (upper.startsWith("ST")) return
            if (upper.take(2) !in READ_ONLY_MODES) throw ElmError("refused: mode ${upper.take(2)} is not read-only")
        }
    }

    /** Send one command and return its reply lines, without echo or chatter. */
    suspend fun ask(command: String, timeoutMs: Long? = null): List<String> {
        check(command)
        link.discard()
        link.write((command + "\r").toByteArray(Charsets.US_ASCII))
        val raw = try {
            link.readUntil(PROMPT, timeoutMs ?: this.timeoutMs)
        } catch (e: TimeoutCancellationException) {
            onRaw?.invoke(command, listOf("<no reply in time>"))
            throw ElmTimeout(command)
        }
        val text = String(raw, Charsets.US_ASCII).replace("\u0000", "").replace(">", "")
        val lines = text.split(Regex("[\r\n]+")).map { it.trim() }
            .filter { it.isNotEmpty() && it != command && !it.startsWith("SEARCHING") }
        onRaw?.invoke(command, lines)
        return lines
    }

    /**
     * Put the dongle in a known state. Throws [NoEcu] if the ignition is off. With no
     * protocol the dongle hunts for one (about 4.5 s when nothing answers); a known
     * one makes the same question take a quarter of a second.
     */
    suspend fun start(protocol: String? = null) {
        ask("ATZ", 8000)
        for (command in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP${protocol ?: "0"}")) {
            if ("?" in ask(command)) throw ElmError("dongle refused $command")
        }
        countSuffix = false
        multi = null
        mode01(0x00, 15000, required = true)
        protocol(ask("ATDP"), ask("ATDPN"))
        if (ecus == 1) {
            // ELM327 1.3 and later: a last odd digit is how many answers to wait for.
            countSuffix = ask("01001").any { it.replace(" ", "").uppercase().startsWith("4100") }
        }
    }

    private fun protocol(described: List<String>, number: List<String>) {
        protocol = described.firstOrNull() ?: ""
        val digit = number.firstOrNull()?.uppercase()?.takeLast(1) ?: ""
        protocolNumber = if (digit.isNotEmpty() && digit != "0" && digit in "123456789ABC") digit else null
    }

    /** Is an ECU awake? A quick question on the protocol already set. */
    suspend fun answers(): Boolean = try {
        mode01(0x00, required = true)
        true
    } catch (_: NoEcu) {
        false
    }

    private fun suffix(sizes: List<Int?>): String {
        if (!countSuffix || sizes.any { it == null }) return ""
        return if (1 + sizes.sumOf { 1 + it!! } <= SINGLE_FRAME_BYTES) "1" else ""
    }

    private fun busCheck(lines: List<String>) {
        for (line in lines) if (NO_BUS.any { it in line.uppercase() }) throw NoEcu(line)
    }

    /** Ask one PID. Returns its data bytes, or null if it is not answered. */
    suspend fun mode01(code: Int, timeoutMs: Long? = null, required: Boolean = false): ByteArray? {
        val command = "01%02X".format(code) + suffix(listOf(MODE01_SIZES[code]))
        val lines = ask(command, timeoutMs)
        if (command.length % 2 == 1 && lines.any { it.trim() == "?" }) {
            // A dongle that took the probe but not this: back to plain questions.
            countSuffix = false
            return mode01(code, timeoutMs, required)
        }
        busCheck(lines)
        val found = replies(lines, "%02X%02X".format(MODE01_REPLY, code))
        if (code == 0x00) ecus = found.size
        for (reply in found) {
            val data = hexBytes(reply) ?: continue
            sizes[code] = data.size
            return data
        }
        if (required && lines.any { "NO DATA" in it.uppercase() }) throw NoEcu("NO DATA")
        return null
    }

    /** One ECU only: two answering at once could not be told apart in a grouped answer. */
    fun groupable(code: Int) = ecus == 1 && multi != false && code in sizes && code in MODE01_SIZES

    /**
     * Ask several PIDs in one question. Returns {code: bytes} for those answered, or
     * null if the answer cannot be trusted; after that, one PID at a time.
     */
    suspend fun mode01Many(codes: List<Int>, timeoutMs: Long? = null): Map<Int, ByteArray>? {
        val asked = codes.associateWith { sizes.getValue(it) }
        val command = "01" + codes.joinToString("") { "%02X".format(it) } + suffix(asked.values.toList())
        val lines = ask(command, timeoutMs)
        busCheck(lines)
        val found = splitPids(oneAnswer(lines), asked, codes.toSet())
        if (found.isNullOrEmpty()) {
            multi = false
            return null
        }
        multi = true
        return found
    }

    /** Which sub-functions a mode offers, from its 00, 20, 40... bitmask answers. */
    private suspend fun bitmask(mode: String, replyPrefix: String): Set<Int> {
        val supported = mutableSetOf<Int>()
        var base = 0x00
        while (base <= 0xE0) {
            val lines = ask("$mode%02X".format(base))
            busCheck(lines)
            var found = false
            for (reply in replies(lines, "$replyPrefix%02X".format(base))) {
                val data = hexBytes(reply) ?: continue
                if (data.size < 4) continue
                found = true
                for (byteIndex in 0 until 4) {
                    val byte = data[byteIndex].toInt() and 0xFF
                    for (bit in 0 until 8) if (byte and (0x80 shr bit) != 0) supported += base + byteIndex * 8 + bit + 1
                }
            }
            if (!found || (base + 0x20) !in supported) break
            base += 0x20
        }
        return supported
    }

    /** Every mode 01 PID any ECU says it answers. */
    suspend fun supportedPids(): Set<Int> = bitmask("01", "41")

    /** Battery voltage at the OBD port. The dongle answers this itself, no ECU needed. */
    suspend fun voltage(): Double? {
        for (line in ask("ATRV")) {
            RE_VOLTS.find(line.uppercase())?.let { return it.groupValues[1].toDouble() }
        }
        return null
    }

    private suspend fun codes(command: String, prefix: String): List<String> {
        val out = mutableListOf<String>()
        for (body in replies(ask(command), prefix)) for (code in decodeCodes(body)) if (code !in out) out += code
        return out
    }

    suspend fun troubleCodes() = codes("03", "43")
    suspend fun pendingCodes() = codes("07", "47")
    suspend fun permanentCodes() = codes("0A", "4A")

    suspend fun vin(): String = vinOf(ask("0902", 6000))

    /**
     * Ask everything a truck can be asked without changing anything, once, verbatim:
     * identity, codes, freeze frame, which module answers what, vehicle information,
     * on-board test results. The answers also land in the raw record through [onRaw].
     */
    suspend fun inventory(supported: Set<Int>): Map<String, List<String>> {
        val report = linkedMapOf<String, List<String>>()
        suspend fun take(command: String, timeout: Long? = null, key: String = command): List<String> {
            val lines = try { ask(command, timeout) } catch (_: ElmTimeout) { listOf("<no reply in time>") }
            report[key] = lines
            return lines
        }
        for (command in listOf("ATI", "AT@1", "AT@2", "ATDP", "ATDPN", "ATRV", "ATIGN", "ATCS", "STI", "STDI")) take(command)
        val readable = (supported - SUPPORT_BASES).sorted()
        for (code in readable) take("01%02X".format(code))
        for (command in listOf("03", "07", "0A")) take(command, 6000)
        // Freeze frame: what the engine was doing when a code was stored.
        val frozen = take("0202")
        if (replies(frozen, "4202").any { it.trim('0').isNotEmpty() }) {
            for (code in readable) take("02%02X00".format(code))
        }
        // The same questions with headers on: which module answers what, engine or gearbox.
        ask("ATH1")
        try {
            for (code in (supported + 0x00).sorted()) take("01%02X".format(code), key = "ATH1 01%02X".format(code))
            for (command in listOf("03", "07", "0A", "0902", "0904", "0906", "090A")) take(command, 6000, "ATH1 $command")
            take(MULTI_PID_PROBE, 6000, "ATH1 $MULTI_PID_PROBE")
        } finally {
            ask("ATH0")
        }
        val info: Set<Int>
        val monitors: Set<Int>
        try {
            info = bitmask("09", "49")
            monitors = bitmask("06", "46")
        } catch (_: NoEcu) {
            return report
        }
        for (sub in ((info + setOf(0x02, 0x04, 0x06, 0x0A)) - SUPPORT_BASES).sorted()) take("09%02X".format(sub), 6000)
        for (sub in (monitors - SUPPORT_BASES).sorted()) take("06%02X".format(sub), 6000)
        return report
    }
}

class ElmTimeout(command: String) : ElmError("no reply in time to $command")

/**
 * Picks the next PID to read: whichever is latest, measured in its own periods.
 * The real truck's PIDs ask for more than the pipe gives; going by plain seconds
 * late gave every PID the same lag, so this stretches every period by the same
 * factor instead, and the fast stay fast. Times are in seconds.
 */
class Poller(supported: Set<Int>, private val focus: () -> Set<String> = { emptySet() }) {
    companion object {
        /** A reading a screen shows comes at least this often, in seconds. */
        const val FOCUS_PERIOD = MEDIUM
    }

    val pids: List<Pid> = (supported - SUPPORT_BASES).sorted().map { Pids.forCode(it) }
    val due: MutableMap<Int, Double> = pids.associate { it.code to 0.0 }.toMutableMap()
    private var focused: Set<String> = emptySet()

    private fun period(pid: Pid) = if (pid.name in focused) minOf(pid.period, FOCUS_PERIOD) else pid.period

    private fun lateness(pid: Pid, now: Double) = (now - due.getValue(pid.code)) / period(pid)

    /** What the screen shows now; a reading that has just come into view is due at once. */
    private fun refocus(now: Double) {
        val wanted = focus()
        if (wanted == focused) return
        for (pid in pids) if (pid.name in wanted && pid.name !in focused) due[pid.code] = minOf(due.getValue(pid.code), now)
        focused = wanted
    }

    fun next(now: Double): Pid? {
        refocus(now)
        val pid = pids.maxByOrNull { lateness(it, now) } ?: return null
        due[pid.code] = now + period(pid)
        return pid
    }

    /** The next PID and, if it can be grouped, up to [most] - 1 of the latest others. */
    fun take(now: Double, most: Int, groupable: (Int) -> Boolean): List<Pid> {
        val first = next(now) ?: return emptyList()
        val group = mutableListOf(first)
        if (most > 1 && groupable(first.code)) {
            val others = pids.filter { it !== first && groupable(it.code) }.sortedByDescending { lateness(it, now) }
            for (pid in others.take(most - 1)) {
                // Only those due within half a period: a PID read a moment ago only lengthens the answer.
                if (lateness(pid, now) < -0.5) break
                due[pid.code] = now + period(pid)
                group += pid
            }
        }
        return group
    }

    /** Seconds until something is due, at most 0.2: nothing overdue means the pipe is faster. */
    fun waitFor(now: Double): Double = if (pids.isEmpty()) 1.0 else ((due.values.minOrNull() ?: now) - now).coerceIn(0.0, 0.2)
}
