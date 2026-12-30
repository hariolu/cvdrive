package com.cvapp.drive.alert

/*
 * The warnings CVDrive gives while the ECU answers, judged once a second by the
 * service whether a screen is open or not.
 *
 * A rule rises only after its reading has stayed past the line for the rule's hold,
 * and falls only after the reading has been back past the line by the margin for
 * FALL_S, so a reading wandering at the line does not ring twice. A rule rings once
 * a trip: back past the line after the engine stopped, in the same trip, it says so
 * quietly. Getting worse by the rule's step rings again. No reading, or the engine not
 * in the state the rule is about, means no warning.
 *
 * Pure: the readings, the engine and the clock come in from outside, so it is tested
 * without a phone. The defaults come from the truck's own readings.
 */

/** A rule's settings: on or off, and its line in the rule's unit. */
data class Setting(val on: Boolean, val line: Double)

enum class Rule(
    val key: String,
    val title: String,
    /** The title once the reading is back on the good side. */
    val fallen: String,
    /** The reading it watches, as the Live store names it. */
    val channel: String,
    /** The reading in words, before its value: "Coolant 232 °F". */
    val reading: String,
    val unit: String,
    /** True: past the line is above it; false: below it. */
    val above: Boolean,
    val default: Double,
    val step: Double,
    val lowest: Double,
    val highest: Double,
    val holdS: Double,
    val margin: Double,
    /** Rings again each time the reading is this much worse than when it last rang; 0: never. */
    val again: Double,
    /** Only after the engine has run this long, in seconds; null: whenever the ECU answers. */
    val runningS: Double?,
    /** Judged on the average of this many seconds of readings; 0: the latest. */
    val averageS: Double,
    val decimals: Int,
) {
    // Normal is 195-220 °F, the fan comes in about 210.
    COOLANT("coolant", "High coolant temperature", "Coolant temperature normal", "coolant_temp", "Coolant", "°F", true, 230.0, 5.0, 200.0, 260.0,
        5.0, 5.0, 10.0, 10.0, 0.0, 0),
    // The truck charges at 13.0 V (measured 2026-11-03); the battery alone is under 12.7.
    CHARGING("charging", "Battery not charging", "Battery charging again", "battery_voltage", "Battery", "V", false, 12.5, 0.1, 11.5, 13.5,
        20.0, 0.3, 0.5, 10.0, 0.0, 1),
    // The level moves with the slosh, so a minute of readings.
    FUEL("fuel", "Low fuel", "Fuel level OK", "fuel_level", "Fuel", "%", false, 15.0, 5.0, 5.0, 40.0,
        30.0, 5.0, 0.0, null, 60.0, 0);

    fun format(v: Double): String = "%.${decimals}f".format(v) + if (unit == "%") "%" else " $unit"

    /** "above 230 °F", "below 12.5 V". */
    fun past(line: Double): String = (if (above) "above " else "below ") + format(line)

    /** What the setting is called on the vehicle's page. */
    val setting: String
        get() = when (this) {
            COOLANT -> "High coolant temperature"
            CHARGING -> "Battery not charging"
            FUEL -> "Low fuel"
        }

    /** [v] on the step's grid and within the rule's bounds: what − and + give. */
    fun clamp(v: Double): Double = (Math.round(v / step) * step).coerceIn(lowest, highest).let { Math.round(it * 100) / 100.0 }
}

enum class Kind {
    /** Past the line for its hold: rings. */
    RISE,
    /** Past the line again in a trip it already rang in: quiet. */
    RETURN,
    /** Worse by the rule's step than when it last rang: rings again. */
    WORSE,
    /** Back on the good side by the margin: over. */
    FALL,
    /** No reading, or the engine not in the rule's state: quiet. */
    PAUSE,
}

/** What happened to a rule on one look. [worst] is the worst reading since it rose. */
data class Change(val rule: Rule, val kind: Kind, val value: Double, val worst: Double, val line: Double) {
    val rings get() = kind == Kind.RISE || kind == Kind.WORSE
}

class Judge {
    companion object {
        const val FALL_S = 3.0
    }

    private class State {
        var active = false
        var armed = true
        var pastSince: Double? = null
        var backSince: Double? = null
        var worst = 0.0
        var rang = 0.0
        var last = 0.0
    }

    private val states = Rule.values().associateWith { State() }
    private var trip: String? = null

    /** The rules past their line now. */
    @Synchronized
    fun active(): Set<Rule> = states.filterValues { it.active }.keys

    /** A standing rule's latest and worst readings. */
    @Synchronized
    fun standing(rule: Rule): Pair<Double, Double>? = states.getValue(rule).takeIf { it.active }?.let { it.last to it.worst }

    /**
     * One look. [reading] is a rule's reading now (already averaged), null if there is none
     * fresh; [runningFor] how long the engine has run, 0 when it does not; [trip] the open
     * trip, whose change rings every rule anew.
     */
    @Synchronized
    fun check(now: Double, trip: String?, runningFor: Double, setting: (Rule) -> Setting, reading: (Rule) -> Double?): List<Change> {
        if (trip != null && trip != this.trip) {
            this.trip = trip
            states.values.forEach { it.armed = true }
        }
        val out = mutableListOf<Change>()
        for ((rule, s) in states) {
            val set = setting(rule)
            val v = reading(rule)
            val running = rule.runningS == null || runningFor >= rule.runningS
            if (!set.on || v == null || !running) {
                s.pastSince = null
                s.backSince = null
                if (s.active) {
                    s.active = false
                    out += Change(rule, Kind.PAUSE, v ?: s.last, s.worst, set.line)
                }
                continue
            }
            val line = set.line
            val past = if (rule.above) v >= line else v <= line
            val clear = if (rule.above) v < line - rule.margin else v > line + rule.margin
            fun worse(a: Double, b: Double) = if (rule.above) a > b else a < b
            s.last = v
            if (!s.active) {
                if (clear) s.armed = true
                if (!past) {
                    s.pastSince = null
                    continue
                }
                val since = s.pastSince ?: now.also { s.pastSince = it }
                if (now - since < rule.holdS) continue
                s.active = true
                s.backSince = null
                if (s.armed) {
                    s.armed = false
                    s.worst = v
                    s.rang = v
                    out += Change(rule, Kind.RISE, v, v, line)
                } else {
                    if (worse(v, s.worst)) s.worst = v
                    out += Change(rule, Kind.RETURN, v, s.worst, line)
                }
            } else {
                if (worse(v, s.worst)) s.worst = v
                if (rule.again > 0 && (if (rule.above) v >= s.rang + rule.again else v <= s.rang - rule.again)) {
                    s.rang = v
                    out += Change(rule, Kind.WORSE, v, s.worst, line)
                }
                if (!clear) {
                    s.backSince = null
                    continue
                }
                val since = s.backSince ?: now.also { s.backSince = it }
                if (now - since < FALL_S) continue
                s.active = false
                s.armed = true
                s.pastSince = null
                s.backSince = null
                out += Change(rule, Kind.FALL, v, s.worst, line)
            }
        }
        return out
    }
}

/** Codes in [now] that were not in [known]: a new trouble code rings. */
fun newCodes(known: Set<String>, now: List<String>): List<String> = now.filter { it !in known }.distinct()

/** The average of [values], or null when there are none. */
fun mean(values: DoubleArray?): Double? = values?.takeIf { it.isNotEmpty() }?.average()
