package com.cvapp.drive.trip

import android.util.Log
import com.cvapp.drive.obd.ObdSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * A trip's life:
 * - a trip opens only while the dongle is connected and the ECU answers (ignition
 *   or engine): the dongle being in reach says nothing, it is awake with the key off;
 * - it stays open through stops shorter than the hold, so a stop for fuel is one trip;
 * - then it is sealed for the house to take.
 * The speed is the ECU's, never the GPS's; the GPS runs only while the ECU answers,
 * not through the hold (it would draw the walk from the truck into the route).
 */

/** What the notification and the screen show. */
data class DriveState(
    val dongle: String = "idle",       // idle, connecting, looking, no-ecu, connected, error
    val detail: String = "",
    val tripId: String? = null,
    val holding: Boolean = false,
    val ignition: Boolean = false,
    val engine: Boolean = false,
    val speedMph: Double? = null,
    val rpm: Double? = null,
    val batteryV: Double? = null,
    val readsPerS: Double? = null,
    val gpsFix: Boolean = false,
)

class Recorder(private val store: TripStore, private val holdSeconds: Double = HOLD_S) : ObdSink {
    companion object {
        /** Engine off for under 10 minutes is the same trip: a stop for fuel is one drive. */
        const val HOLD_S = 600.0
        private const val EARLY_KEPT = 60
        private const val TAG = "CVDrive"
    }

    /** What the screen shows: latest values, the last ten minutes, every PID, the trip computer. */
    val live = Live()

    private val _state = MutableStateFlow(DriveState())
    val state: StateFlow<DriveState> = _state

    var trip: Trip? = null
        private set
    private var ignitionOn = false
    private var engineOn = false
    private var idleSince: Double? = null
    private val pendingMeta = mutableMapOf<String, String>()
    // What came just before the trip existed: the handshake, the voltage dip while cranking.
    private val earlyRaw = ArrayDeque<Triple<Double, String, List<String>>>()
    private val earlyValues = ArrayDeque<Triple<Double, String, Double>>()

    /** Called with a new trip's id. */
    var onOpened: ((String) -> Unit)? = null
    /** What the app did lately, for the trip to carry along. */
    var journal: (() -> String)? = null
    /** Called whenever a trip is sealed, with its state. */
    var onSealed: ((org.json.JSONObject) -> Unit)? = null
    /** Called with the stored codes each time the ECU's codes are read. */
    var onCodes: ((List<String>) -> Unit)? = null

    @Synchronized
    override fun value(name: String, value: Double?) {
        if (value == null) return
        val t = now()
        live.put(name, value, t)
        trip?.addValue(name, value, t) ?: run {
            earlyValues.addLast(Triple(t, name, value))
            while (earlyValues.size > EARLY_KEPT) earlyValues.removeFirst()
        }
        when (name) {
            "speed" -> _state.value = _state.value.copy(speedMph = value)
            "rpm" -> _state.value = _state.value.copy(rpm = value)
            "battery_voltage" -> _state.value = _state.value.copy(batteryV = value)
        }
    }

    @Synchronized
    override fun raw(command: String, lines: List<String>) {
        val t = now()
        trip?.addRaw(command, lines, t) ?: run {
            earlyRaw.addLast(Triple(t, command, lines))
            while (earlyRaw.size > EARLY_KEPT) earlyRaw.removeFirst()
        }
    }

    @Synchronized
    fun fix(fix: Fix) {
        trip?.addFix(fix)
        _state.value = _state.value.copy(gpsFix = true)
    }

    @Synchronized
    override fun event(kind: String, detail: String) {
        trip?.addEvent(kind, detail)
    }

    @Synchronized
    override fun tripMeta(items: Map<String, String>) {
        pendingMeta.putAll(items)
        trip?.setMeta(pendingMeta)
    }

    @Synchronized
    override fun ignition(on: Boolean) {
        if (on == ignitionOn) return
        ignitionOn = on
        event("ignition", if (on) "on" else "off")
        _state.value = _state.value.copy(ignition = on)
        step()
    }

    @Synchronized
    override fun engine(running: Boolean) {
        if (running == engineOn) return
        engineOn = running
        event("engine", if (running) "on" else "off")
        _state.value = _state.value.copy(engine = running)
        step()
    }

    /** The ECU stopped answering, or the link is gone: nothing it said is current. */
    @Synchronized
    override fun ecuGone() {
        ignition(false)
        engine(false)
        _state.value = _state.value.copy(speedMph = null, rpm = null, readsPerS = null)
        live.forgetEcu()
    }

    override fun pid(code: Int, name: String, value: Double?, unit: String, hex: String) {
        live.pids[code] = PidRow(code, name, value, unit, hex, now())
    }

    override fun codes(stored: List<String>, pending: List<String>, permanent: List<String>) {
        live.stored = stored
        live.pending = pending
        live.permanent = permanent
        onCodes?.invoke(stored)
    }

    override fun focus(): Set<String> = live.focused()

    override fun identity(vin: String, protocol: String) {
        if (vin.isNotEmpty()) live.vin = vin
        live.protocol = protocol
    }

    override fun dongle(status: String, detail: String, readsPerS: Double?) {
        _state.value = _state.value.copy(dongle = status, detail = detail, readsPerS = readsPerS)
    }

    fun gpsLost() {
        _state.value = _state.value.copy(gpsFix = false)
    }

    /** The trip's life; call on every change and about once a second. */
    @Synchronized
    fun step() {
        val t = now()
        if (ignitionOn || engineOn) {
            idleSince = null
            if (trip == null) open(t)
        } else if (trip != null) {
            val since = idleSince ?: t.also { idleSince = it }
            if (t - since >= holdSeconds) seal()
        }
        _state.value = _state.value.copy(tripId = trip?.id, holding = trip != null && idleSince != null)
    }

    private fun open(t: Double) {
        val opened = store.openTrip("truck")
        trip = opened
        live.resetTrip()
        if (pendingMeta.isNotEmpty()) opened.setMeta(pendingMeta)
        // What set it off happened a moment before it existed: a trip starts with its state.
        opened.addEvent("ignition", if (ignitionOn) "on" else "off", t)
        opened.addEvent("engine", if (engineOn) "on" else "off", t)
        while (earlyRaw.isNotEmpty()) earlyRaw.removeFirst().let { (rt, cmd, lines) -> opened.addRaw(cmd, lines, rt) }
        while (earlyValues.isNotEmpty()) earlyValues.removeFirst().let { (vt, name, v) -> opened.addValue(name, v, vt) }
        opened.flush()
        Log.i(TAG, "trip ${opened.id} opened")
        onOpened?.invoke(opened.id)
        note(opened)
    }

    private fun note(trip: Trip) {
        journal?.invoke()?.takeIf { it.isNotEmpty() }?.let { trip.setMeta(mapOf("journal" to it)) }
    }

    @Synchronized
    fun flush() {
        trip?.flush()
    }

    @Synchronized
    fun seal() {
        val sealing = trip ?: return
        trip = null
        idleSince = null
        note(sealing)
        val state = sealing.seal()
        Log.i(TAG, "trip ${sealing.id} sealed: ${state.optDouble("distance_mi")} mi, ${state.optLong("samples")} samples")
        _state.value = _state.value.copy(tripId = null, holding = false)
        onSealed?.invoke(state)
    }

    val active: Boolean @Synchronized get() = trip != null

    /** A trip is open and the ECU answers: not the hold after the key went off. */
    val recording: Boolean @Synchronized get() = trip != null && idleSince == null
}
