package com.cvapp.drive.trip

import android.database.sqlite.SQLiteDatabase
import java.io.File

/*
 * A recorded trip read back for the screen: every channel as a time series, the
 * route, the events and a summary. Read-only; a trip still being written can be
 * read too (WAL lets a reader see what was committed, a second at most behind).
 */

class Series(val t: DoubleArray, val v: DoubleArray) {
    val size get() = t.size
    val min get() = v.minOrNull() ?: 0.0
    val max get() = v.maxOrNull() ?: 0.0

    /** The value at time [at]: the last sample at or before it. */
    fun at(at: Double): Double? {
        if (t.isEmpty() || at < t[0]) return null
        var lo = 0
        var hi = t.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (t[mid] <= at) lo = mid else hi = mid - 1
        }
        return v[lo]
    }

    /** The samples from [a] to [b], both included. */
    fun between(a: Double, b: Double): Series {
        val i = firstAtOrAfter(t, a)
        val j = firstAtOrAfter(t, Math.nextUp(b))
        return if (i == 0 && j == t.size) this else Series(t.copyOfRange(i, j), v.copyOfRange(i, j))
    }
}

/** The index of the first time at or after [at]; the size when there is none. */
private fun firstAtOrAfter(t: DoubleArray, at: Double): Int {
    var lo = 0
    var hi = t.size
    while (lo < hi) {
        val mid = (lo + hi) / 2
        if (t[mid] < at) lo = mid + 1 else hi = mid
    }
    return lo
}

/** What the dongle reads by itself, with the key off too: it says nothing of the ECU being awake. */
val DONGLE_CHANNELS = setOf("dongle_voltage", "battery_voltage")

class Track(val t: DoubleArray, val lat: DoubleArray, val lon: DoubleArray, val speed: DoubleArray) {
    val size get() = t.size

    fun indexAt(at: Double): Int {
        if (t.isEmpty()) return -1
        var lo = 0
        var hi = t.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (t[mid] <= at) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun between(a: Double, b: Double): Track {
        val i = firstAtOrAfter(t, a)
        val j = firstAtOrAfter(t, Math.nextUp(b))
        return if (i == 0 && j == t.size) this
        else Track(t.copyOfRange(i, j), lat.copyOfRange(i, j), lon.copyOfRange(i, j), speed.copyOfRange(i, j))
    }
}

class TripEvent(val t: Double, val kind: String, val detail: String)

class TripData(
    val id: String,
    val meta: Map<String, String>,
    val channels: Map<String, Series>,
    val track: Track,
    val events: List<TripEvent>,
    val rawCount: Long,
    /** The battery as the whole file has it, from before the key too: the ECU sleeps while the starter turns. */
    val battery: Series? = null,
) {
    val start: Double = (channels.values.mapNotNull { it.t.firstOrNull() } + listOfNotNull(track.t.firstOrNull())).minOrNull()
        ?: meta["opened"]?.toDoubleOrNull() ?: 0.0
    val end: Double = (channels.values.mapNotNull { it.t.lastOrNull() } + listOfNotNull(track.t.lastOrNull())).maxOrNull() ?: start

    val sampleCount get() = channels.values.sumOf { it.size }

    /** Miles: the route's when it has one, else the ECU's speed added up. */
    val distanceMi: Double by lazy {
        if (track.size >= 2) {
            var d = 0.0
            for (i in 1 until track.size) {
                if (maxOf(track.speed[i - 1], track.speed[i]) < STANDING_MPH) continue
                d += haversineMi(track.lat[i - 1], track.lon[i - 1], track.lat[i], track.lon[i])
            }
            d
        } else integrate("speed") / 3600
    }

    /** Gallons, from the air the engine took at 14.7 to 1: an estimate. */
    val gallons: Double by lazy { integrate("maf") / (14.7 * 2801) }
    val mpg: Double? get() = if (gallons > 0.02 && distanceMi > 0.1) distanceMi / gallons else null

    /** Seconds the engine idled: turning, the truck not moving. */
    val idleSeconds: Double by lazy {
        val rpm = channels["rpm"] ?: return@lazy 0.0
        val speed = channels["speed"]
        var s = 0.0
        for (i in 1 until rpm.size) {
            val dt = (rpm.t[i] - rpm.t[i - 1]).coerceAtMost(5.0)
            if (rpm.v[i - 1] > 300 && (speed?.at(rpm.t[i - 1]) ?: 0.0) < 1) s += dt
        }
        s
    }

    val codes: List<String> by lazy {
        events.filter { it.kind == "trouble-codes" }.flatMap { e ->
            Regex("[PCBU][0-9A-F]{4}").findAll(e.detail).map { it.value }.toList()
        }.distinct()
    }

    /** The integral over time of a channel, by trapezoids, gaps over 5 s left out. */
    private fun integrate(name: String): Double {
        val s = channels[name] ?: return 0.0
        var sum = 0.0
        for (i in 1 until s.size) {
            val dt = s.t[i] - s.t[i - 1]
            if (dt in 0.0..5.0) sum += (s.v[i] + s.v[i - 1]) / 2 * dt
        }
        return sum
    }

    companion object {
        /**
         * A trip is the time the ECU answered. The dongle's own voltage read while the key
         * was off (the minute before, the ten-minute hold after) and the phone's GPS around
         * it (the walk from the truck) stay in the file, not in the trip's time, route or miles.
         * A trip with no ECU reading at all is kept whole.
         */
        fun clipped(id: String, meta: Map<String, String>, channels: Map<String, Series>, track: Track,
                    events: List<TripEvent>, rawCount: Long): TripData {
            val ecu = channels.filterKeys { it !in DONGLE_CHANNELS }.values.filter { it.size > 0 }
            val battery = channels["battery_voltage"] ?: channels["control_module_voltage"]
            if (ecu.isEmpty()) return TripData(id, meta, channels, track, events, rawCount, battery)
            val a = ecu.minOf { it.t.first() }
            val b = ecu.maxOf { it.t.last() }
            return TripData(id, meta, channels.mapValues { it.value.between(a, b) }.filterValues { it.size > 0 },
                track.between(a, b), events, rawCount, battery)
        }

        fun read(file: File, id: String): TripData {
            val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                val meta = mutableMapOf<String, String>()
                db.rawQuery("SELECT key, value FROM meta", null).use { c -> while (c.moveToNext()) meta[c.getString(0)] = c.getString(1) }
                val names = mutableMapOf<Long, String>()
                db.rawQuery("SELECT id, name FROM channels", null).use { c -> while (c.moveToNext()) names[c.getLong(0)] = c.getString(1) }
                val ts = mutableMapOf<String, Grow>()
                val vs = mutableMapOf<String, Grow>()
                db.rawQuery("SELECT channel, t, value FROM samples ORDER BY channel, t", null).use { c ->
                    while (c.moveToNext()) {
                        val name = names[c.getLong(0)] ?: continue
                        ts.getOrPut(name) { Grow() }.add(c.getDouble(1))
                        vs.getOrPut(name) { Grow() }.add(c.getDouble(2))
                    }
                }
                val channels = ts.keys.associateWith { Series(ts.getValue(it).array(), vs.getValue(it).array()) }
                val gt = Grow(); val la = Grow(); val lo = Grow(); val sp = Grow()
                db.rawQuery("SELECT t, lat, lon, speed_mph FROM gps ORDER BY t", null).use { c ->
                    while (c.moveToNext()) {
                        gt.add(c.getDouble(0)); la.add(c.getDouble(1)); lo.add(c.getDouble(2))
                        sp.add(if (c.isNull(3)) 0.0 else c.getDouble(3))
                    }
                }
                val events = mutableListOf<TripEvent>()
                db.rawQuery("SELECT t, kind, detail FROM events ORDER BY t", null).use { c ->
                    while (c.moveToNext()) events += TripEvent(c.getDouble(0), c.getString(1), c.getString(2) ?: "")
                }
                val raw = db.rawQuery("SELECT COUNT(*) FROM raw", null).use { c -> c.moveToFirst(); c.getLong(0) }
                return clipped(id, meta, channels, Track(gt.array(), la.array(), lo.array(), sp.array()), events, raw)
            } finally {
                db.close()
            }
        }
    }
}

/** A growable array of doubles: a long trip has a hundred thousand samples. */
private class Grow {
    private var data = DoubleArray(256)
    private var n = 0
    fun add(v: Double) {
        if (n == data.size) data = data.copyOf(n * 2)
        data[n++] = v
    }
    fun array(): DoubleArray = data.copyOf(n)
}
