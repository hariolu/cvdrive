package com.cvapp.drive.trip

/*
 * What a trip says of the car in a few numbers, where a chart would only hide them:
 * how long the engine ran, how it warmed up, the battery at the start and while
 * charging, the fuel and whether the tank was filled. The house works out the same
 * and more (cv-core, analysis.py); keep the rules the same.
 */
class TripFacts(data: TripData) {
    /** Seconds the engine turned, and how many times it was started within the trip. */
    val engineSeconds: Double
    val starts: Int
    /** Coolant at the first start and, after a cold one, the minutes until [WARM_F]. */
    val coolantAtStart: Double?
    val warmSeconds: Double?
    val coolantTop: Double?
    /** The battery before the key, the lowest it went as the starter turned, and what it is charged at. */
    val restVolts: Double?
    val crankVolts: Double?
    val chargeVolts: Double?
    val fuelStart: Double?
    val fuelEnd: Double?
    val outside: Double?

    val filled get() = fuelStart != null && fuelEnd != null && fuelEnd - fuelStart >= FILL_PCT
    val cold get() = coolantAtStart != null && coolantAtStart < COLD_F

    init {
        val rpm = data.channels["rpm"]
        val on = ArrayList<DoubleArray>() // stretches the engine turned: from, to
        if (rpm != null) for (i in 0 until rpm.size) {
            if (rpm.v[i] <= TURNING_RPM) continue
            val last = on.lastOrNull()
            if (last != null && i > 0 && rpm.v[i - 1] > TURNING_RPM && rpm.t[i] - last[1] < 30) last[1] = rpm.t[i]
            else on += doubleArrayOf(rpm.t[i], rpm.t[i])
        }
        engineSeconds = on.sumOf { it[1] - it[0] }
        // The trip's first answers can already find it running: that start was before the trip.
        starts = on.size
        val first = on.firstOrNull()?.get(0)

        val coolant = data.channels["coolant_temp"]
        coolantAtStart = coolant?.v?.firstOrNull()
        coolantTop = coolant?.v?.maxOrNull()
        warmSeconds = if (coolant == null || first == null || coolantAtStart!! >= COLD_F) null else
            coolant.v.indexOfFirst { it >= WARM_F }.takeIf { it >= 0 }?.let { coolant.t[it] - first }

        val battery = data.battery
        // The last seconds before the engine turns are the starter's pull and the pumps', not the rest.
        restVolts = if (battery == null || first == null) null else
            battery.between(first - 600, first - 6.001).v.takeIf { it.size >= 3 }?.let { median(it.toList()) }
        crankVolts = if (battery == null || first == null || restVolts == null) null else
            battery.between(first - 6, first + 1).v.minOrNull()?.takeIf { it < restVolts - 0.3 }
        chargeVolts = battery?.let { b -> median(b.v.filterIndexed { i, _ -> on.any { s -> b.t[i] > s[0] + 60 && b.t[i] <= s[1] } }) }

        // The float swings with the truck: the middle of the first and of the last readings.
        val fuel = data.channels["fuel_level"]
        fuelStart = fuel?.let { median(it.v.take(FUEL_READS)) }
        fuelEnd = fuel?.let { median(it.v.takeLast(FUEL_READS)) }
        outside = data.channels["ambient_temp"]?.let { median(it.v.toList()) }
    }

    companion object {
        const val TURNING_RPM = 300.0
        const val COLD_F = 140.0
        const val WARM_F = 160.0
        const val FILL_PCT = 8.0
        const val FUEL_READS = 9

        fun median(v: List<Double>): Double? = if (v.isEmpty()) null else v.sorted().let { s ->
            if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }
    }
}
