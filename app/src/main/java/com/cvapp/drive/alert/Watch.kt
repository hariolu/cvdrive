package com.cvapp.drive.alert

import android.content.Context
import com.cvapp.drive.drive
import com.cvapp.drive.obd.ObdSession
import com.cvapp.drive.trip.Live
import com.cvapp.drive.trip.now
import org.json.JSONObject

/*
 * Looks at the drive once a second from the service and tells what it finds: the
 * warnings the Judge gives, a new trouble code, the ECU answering, the dongle lost
 * mid-drive, a trip saved. Each warning's change is kept in the trip as a "warning"
 * event, so the record says what was rung and when.
 */
class Watch(private val context: Context) {
    private val judge = Judge()
    private var runningSince: Double? = null
    private var lastDongle = "idle"
    private var tripAtConnect: String? = null
    private var lastStanding = 0.0
    private val shown = mutableMapOf<Rule, String>()

    /** The readings past a warning's line now: the screen colours them as the shade does. */
    fun active(): Set<String> = judge.active().filter { context.drive.prefs.rule(it).on }.map { it.channel }.toSet()

    fun tick() {
        val app = context.drive
        val recorder = app.recorder
        val live = recorder.live
        val prefs = app.prefs
        val state = recorder.state.value
        val t = now()
        // Revs held up by the inventory are not an engine stopped: the count would start again.
        val rpm = live.now("rpm", Live.freshFor("rpm"))
        runningSince = if (rpm != null && rpm >= ObdSession.RUNNING_RPM) runningSince ?: t else null
        val running = runningSince?.let { t - it } ?: 0.0

        val changes = judge.check(t, state.tripId, running, prefs::rule) { rule -> reading(live, rule) }
        for (c in changes) {
            shown.remove(c.rule)
            if (c.kind == Kind.PAUSE && !prefs.rule(c.rule).on) Notify.clear(context, c.rule) else Notify.warning(context, c)
            recorder.event("warning", JSONObject().put("rule", c.rule.key).put("kind", c.kind.name.lowercase())
                .put("value", c.value).put("worst", c.worst).put("line", c.line).toString())
        }
        // A standing warning follows its reading in the shade, quietly.
        if (t - lastStanding >= STANDING_S) {
            lastStanding = t
            for (rule in judge.active()) {
                if (changes.any { it.rule == rule }) continue
                val (value, worst) = judge.standing(rule) ?: continue
                val key = rule.format(value) + rule.format(worst)
                if (shown[rule] == key) continue
                shown[rule] = key
                Notify.standing(context, rule, value, worst, prefs.rule(rule).line)
            }
        }

        if (state.dongle == "connected" && lastDongle != "connected") {
            Notify.connected(context, newTrip = state.tripId != tripAtConnect)
            tripAtConnect = state.tripId
        }
        lastDongle = state.dongle
    }

    private fun reading(live: Live, rule: Rule): Double? {
        val latest = live.now(rule.channel, FRESH_S) ?: return null
        return if (rule.averageS > 0) mean(live.history(rule.channel, rule.averageS)?.second) ?: latest else latest
    }

    /** The ECU's stored codes, each time they are read: one it did not have before rings. */
    fun codes(stored: List<String>) {
        val prefs = context.drive.prefs
        val fresh = newCodes(prefs.knownCodes, stored)
        prefs.knownCodes = stored.toSet()
        if (fresh.isNotEmpty() && prefs.codesOn) Notify.codes(context, fresh)
    }

    /** The link broke while the ECU answered: not a key turned off, the recording stopped. */
    fun lost() = Notify.lost(context)

    fun sealed(state: JSONObject) {
        Notify.saved(context, state.optDouble("distance_mi", 0.0),
            state.optDouble("ended", 0.0) - state.optDouble("started", 0.0))
    }

    companion object {
        /** A reading older than this is no reading: the slowest of the watched (coolant, fuel) come every 8 s. */
        private const val FRESH_S = 30.0
        private const val STANDING_S = 15.0
    }
}
