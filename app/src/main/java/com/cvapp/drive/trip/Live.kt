package com.cvapp.drive.trip

import java.util.concurrent.ConcurrentHashMap

/*
 * What the screen shows while the dongle talks: the latest of every channel, the
 * last ten minutes of each for the live charts, every PID's latest bytes for the
 * Engine screen, and the trip computer. Kept in memory only; the trip file is the
 * record. Written by the recorder from the OBD coroutine, read by the screen.
 */

class PidRow(val code: Int, val name: String, val value: Double?, val unit: String, val hex: String, val t: Double)

/** A channel's recent past, oldest first, at most [capacity] points. */
class Ring(private val capacity: Int = 6000) {
    private val t = DoubleArray(capacity)
    private val v = DoubleArray(capacity)
    private var start = 0
    private var size = 0

    @Synchronized
    fun add(time: Double, value: Double) {
        val i = (start + size) % capacity
        t[i] = time
        v[i] = value
        if (size < capacity) size++ else start = (start + 1) % capacity
    }

    /** The points since [from], as two arrays. */
    @Synchronized
    fun since(from: Double): Pair<DoubleArray, DoubleArray> {
        var first = 0
        while (first < size && t[(start + first) % capacity] < from) first++
        val n = size - first
        return DoubleArray(n) { t[(start + first + it) % capacity] } to DoubleArray(n) { v[(start + first + it) % capacity] }
    }
}

class Live {
    companion object {
        const val KEEP_S = 600.0
        /** Gallons of gasoline per gram of air at the stoichiometric 14.7. */
        private const val AIR_G_PER_GAL = 14.7 * 2801
        private const val MPG_FROM_MPH_PER_MAF = 11.44

        /**
         * How old a reading may be and still stand for now. Speed and revs come several times a
         * second, but the inventory of every reading, once a connection, holds them up for some
         * seconds: 12 covers it. The slow ones come up to 8 s apart.
         */
        fun freshFor(name: String) = if (name == "speed" || name == "rpm") 12.0 else 30.0
    }

    private val latest = ConcurrentHashMap<String, Pair<Double, Double>>() // name → (t, value)
    private val rings = ConcurrentHashMap<String, Ring>()
    val pids = ConcurrentHashMap<Int, PidRow>()
    @Volatile var stored: List<String> = emptyList()
    @Volatile var pending: List<String> = emptyList()
    @Volatile var permanent: List<String> = emptyList()
    @Volatile var vin = ""
    @Volatile var protocol = ""
    /** The readings on screen (Drive, the night view) and until when: the poller reads them at least once a second meanwhile. */
    @Volatile var focus: Set<String> = emptySet()
    @Volatile var focusUntil = 0.0

    // The trip computer, for the trip that is open.
    @Volatile var distanceMi = 0.0
    @Volatile var seconds = 0.0
    @Volatile var gallons = 0.0
    @Volatile var topMph = 0.0
    private var lastSpeedAt = Double.NaN

    fun put(name: String, value: Double, t: Double) {
        latest[name] = t to value
        rings.getOrPut(name) { Ring() }.add(t, value)
        if (name == "speed" || name == "maf") derive(t)
    }

    /** The value if it is fresh: a reading older than [maxAge] seconds is not "now". */
    fun now(name: String, maxAge: Double = 15.0): Double? {
        val (t, v) = latest[name] ?: return null
        return if (now() - t <= maxAge) v else null
    }

    fun history(name: String, seconds: Double = KEEP_S) = rings[name]?.since(now() - seconds)

    /** Every reading that has a value this run, for the Drive tab's list of what can be shown. */
    fun names(): Set<String> = rings.keys.toSet()

    fun focused(): Set<String> = if (now() < focusUntil) focus else emptySet()

    fun forgetEcu() {
        for (name in latest.keys.toList()) if (name != "dongle_voltage" && name != "battery_voltage") latest.remove(name)
        pids.clear()
    }

    fun resetTrip() {
        distanceMi = 0.0
        seconds = 0.0
        gallons = 0.0
        topMph = 0.0
        lastSpeedAt = Double.NaN
    }

    /** Distance and fuel from the ECU's speed and air flow, while a trip is open; instant economy. */
    @Synchronized
    private fun derive(t: Double) {
        val speed = now("speed", 5.0) ?: return
        val maf = now("maf", 5.0)
        if (maf != null && maf > 0 && speed > 1) put("mpg_instant", speed * MPG_FROM_MPH_PER_MAF / maf, t)
        if (!lastSpeedAt.isNaN()) {
            val dt = (t - lastSpeedAt).coerceIn(0.0, 5.0)
            seconds += dt
            distanceMi += speed * dt / 3600
            if (maf != null) gallons += maf * dt / AIR_G_PER_GAL
        }
        if (speed > topMph) topMph = speed
        lastSpeedAt = t
    }

    val averageMpg: Double? get() = if (gallons > 0.01) distanceMi / gallons else null
}
