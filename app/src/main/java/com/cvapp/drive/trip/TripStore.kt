package com.cvapp.drive.trip

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * One SQLite file per trip, and a small JSON beside it saying how far it has got:
 * Blackbox's format, so the house reads both alike.
 *
 * One difference: times are seconds on the phone's wall clock (UTC epoch). Blackbox
 * used the Pi's monotonic clock because the Pi had no real-time clock; a phone does.
 * meta.clock says which.
 *
 * The phone can die mid-drive, so WAL with synchronous=FULL and a commit a second;
 * a trip found open at start is sealed from what it holds. Nothing here deletes a
 * trip the house has not acknowledged.
 */

const val OPEN = "open"
const val SEALED = "sealed"
const val SYNCED = "synced"

private const val SCHEMA_VERSION = "1"
private val SCHEMA = listOf(
    "CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT)",
    "CREATE TABLE IF NOT EXISTS channels (id INTEGER PRIMARY KEY, name TEXT UNIQUE)",
    "CREATE TABLE IF NOT EXISTS samples (t REAL, channel INTEGER, value REAL)",
    "CREATE TABLE IF NOT EXISTS gps (t REAL, utc REAL, lat REAL, lon REAL, alt REAL, " +
        "speed_mph REAL, heading REAL, sats INTEGER, hdop REAL)",
    "CREATE TABLE IF NOT EXISTS imu (t REAL, ax REAL, ay REAL, az REAL)",
    "CREATE TABLE IF NOT EXISTS events (t REAL, kind TEXT, detail TEXT)",
    // Every command sent to the dongle and its reply, verbatim: anything can be decoded later.
    "CREATE TABLE IF NOT EXISTS raw (t REAL, cmd TEXT, reply TEXT)",
)

private const val EARTH_MI = 3958.7613
private const val MOVING_MPH = 0.5
/** A phone's GPS standing still wanders a few metres; below this on both ends a step is not travel. */
private const val STANDING_MPH = 1.0
private const val DAY_S = 86_400.0

fun now(): Double = System.currentTimeMillis() / 1000.0

fun haversineMi(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dp = p2 - p1
    val dl = Math.toRadians(lon2 - lon1)
    val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
    return 2 * EARTH_MI * asin(sqrt(a))
}

class Fix(
    val utc: Double, val lat: Double, val lon: Double, val alt: Double?,
    val speedMph: Double?, val heading: Double?, val sats: Int?, val accuracyM: Double?,
)

/** The trip being recorded. Writes pile up in one transaction until [flush]. */
class Trip internal constructor(private val store: TripStore, val id: String, source: String) {
    private val db: SQLiteDatabase = store.openDb(id)
    private val channels = mutableMapOf<String, Long>()
    private var inTx = false

    init {
        SCHEMA.forEach(db::execSQL)
        begin()
        meta(
            "schema" to SCHEMA_VERSION, "source" to source, "app" to "cvdrive", "clock" to "phone",
            "opened" to now().toString(),
        )
        flush()
        store.writeState(id, JSONObject().put("id", id).put("state", OPEN).put("source", source))
    }

    private fun begin() {
        if (!inTx) {
            db.beginTransactionNonExclusive()
            inTx = true
        }
    }

    private fun meta(vararg items: Pair<String, String>) {
        for ((key, value) in items) {
            db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) },
                SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun channelId(name: String): Long = channels.getOrPut(name) {
        begin()
        db.rawQuery("SELECT id FROM channels WHERE name = ?", arrayOf(name)).use { c ->
            if (c.moveToFirst()) return@getOrPut c.getLong(0)
        }
        db.insert("channels", null, ContentValues().apply { put("name", name) })
    }

    fun addValue(name: String, value: Double, t: Double = now()) {
        val cid = channelId(name)
        begin()
        db.execSQL("INSERT INTO samples VALUES (?, ?, ?)", arrayOf<Any>(t, cid, value))
    }

    fun addFix(fix: Fix, t: Double = now()) {
        begin()
        db.execSQL(
            "INSERT INTO gps VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(t, fix.utc, fix.lat, fix.lon, fix.alt, fix.speedMph, fix.heading, fix.sats, fix.accuracyM),
        )
    }

    fun addRaw(command: String, lines: List<String>, t: Double = now()) {
        begin()
        db.execSQL("INSERT INTO raw VALUES (?, ?, ?)", arrayOf<Any>(t, command, lines.joinToString(" | ")))
    }

    fun addEvent(kind: String, detail: String = "", t: Double = now()) {
        begin()
        db.execSQL("INSERT INTO events VALUES (?, ?, ?)", arrayOf<Any>(t, kind, detail))
    }

    fun setMeta(items: Map<String, String>) {
        begin()
        meta(*items.toList().toTypedArray())
    }

    fun flush() {
        if (inTx) {
            db.setTransactionSuccessful()
            db.endTransaction()
            inTx = false
        }
    }

    fun seal(): JSONObject {
        flush()
        db.close()
        return store.seal(id)
    }
}

class TripStore(val folder: File) {
    init {
        folder.mkdirs()
    }

    fun dbFile(id: String) = File(folder, "$id.sqlite")
    private fun stateFile(id: String) = File(folder, "$id.json")

    internal fun openDb(id: String): SQLiteDatabase {
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile(id), null)
        db.enableWriteAheadLogging()
        db.rawQuery("PRAGMA synchronous=FULL", null).use { it.moveToFirst() }
        return db
    }

    @Synchronized
    fun writeState(id: String, state: JSONObject) {
        val tmp = File(folder, "$id.json.tmp")
        tmp.writeText(state.toString(1))
        if (!tmp.renameTo(stateFile(id))) throw java.io.IOException("could not write the state of $id")
    }

    fun readState(id: String): JSONObject? = try {
        JSONObject(stateFile(id).readText())
    } catch (_: Exception) {
        null
    }

    /** Random, so two phones or a reinstall can never make the same id. */
    fun openTrip(source: String): Trip {
        val bytes = ByteArray(5).also { SecureRandom().nextBytes(it) }
        return Trip(this, "cd-" + bytes.joinToString("") { "%02x".format(it) }, source)
    }

    /** Every trip's state, newest first. */
    fun trips(state: String? = null): List<JSONObject> =
        (folder.listFiles { f -> f.name.startsWith("cd-") && f.name.endsWith(".sqlite") } ?: emptyArray())
            .map { f -> val id = f.name.removeSuffix(".sqlite"); readState(id) ?: JSONObject().put("id", id).put("state", OPEN) }
            .filter { state == null || it.optString("state") == state }
            .sortedByDescending { it.optDouble("started", it.optDouble("sealed_at", 0.0)) }

    /** Seal whatever a crash or a killed process left open. Returns the ids sealed. */
    fun recover(openNow: String? = null): List<String> =
        trips(OPEN).map { it.getString("id") }.filter { it != openNow }.onEach { seal(it) }

    @Synchronized
    fun seal(id: String): JSONObject {
        val db = SQLiteDatabase.openDatabase(dbFile(id).path, null, SQLiteDatabase.OPEN_READWRITE)
        val meta = mutableMapOf<String, String>()
        val fixes = mutableListOf<DoubleArray>() // t, lat, lon, speed (NaN when absent)
        val obdSpeed = mutableListOf<Pair<Double, Double>>()
        var first = Double.NaN
        var last = Double.NaN
        var samples = 0L
        var raw = 0L
        var events = 0L
        try {
            // Back to one plain file: what is uploaded and hashed is then the whole trip.
            db.disableWriteAheadLogging()
            db.rawQuery("SELECT key, value FROM meta", null).use { c -> while (c.moveToNext()) meta[c.getString(0)] = c.getString(1) }
            db.rawQuery("SELECT t, lat, lon, speed_mph FROM gps ORDER BY t", null).use { c ->
                while (c.moveToNext()) fixes += doubleArrayOf(c.getDouble(0), c.getDouble(1), c.getDouble(2),
                    if (c.isNull(3)) Double.NaN else c.getDouble(3))
            }
            db.rawQuery("SELECT MIN(t), MAX(t), COUNT(*) FROM samples", null).use { c ->
                c.moveToFirst()
                if (!c.isNull(0)) { first = c.getDouble(0); last = c.getDouble(1) }
                samples = c.getLong(2)
            }
            db.rawQuery("SELECT COUNT(*) FROM raw", null).use { c -> c.moveToFirst(); raw = c.getLong(0) }
            db.rawQuery("SELECT COUNT(*) FROM events", null).use { c -> c.moveToFirst(); events = c.getLong(0) }
            db.rawQuery(
                "SELECT s.t, s.value FROM samples s JOIN channels c ON c.id = s.channel WHERE c.name = 'speed' ORDER BY s.t",
                null,
            ).use { c -> while (c.moveToNext()) obdSpeed += c.getDouble(0) to c.getDouble(1) }
        } finally {
            db.close()
        }
        if (fixes.isNotEmpty()) {
            first = if (first.isNaN()) fixes.first()[0] else minOf(first, fixes.first()[0])
            last = if (last.isNaN()) fixes.last()[0] else maxOf(last, fixes.last()[0])
        }
        // The speed is the ECU's, never the GPS's (its wander parked made "drives"); the GPS gives the distance when it has a route.
        var distance = 0.0
        var distanceFrom = "none"
        if (fixes.size >= 2) {
            distanceFrom = "gps"
            for (i in 1 until fixes.size) {
                val a = fixes[i - 1]
                val b = fixes[i]
                if (!a[3].isNaN() && !b[3].isNaN() && maxOf(a[3], b[3]) < STANDING_MPH) continue
                distance += haversineMi(a[1], a[2], b[1], b[2])
            }
        } else if (obdSpeed.size >= 2) {
            distanceFrom = "obd"
            for (i in 1 until obdSpeed.size) {
                val (ta, va) = obdSpeed[i - 1]
                val (tb, vb) = obdSpeed[i]
                distance += (va + vb) / 2 * (tb - ta) / 3600
            }
        }
        val speeds = obdSpeed.map { it.second }
        val moving = speeds.filter { it > MOVING_MPH }
        val prior = readState(id) ?: JSONObject()
        val state = JSONObject()
            .put("id", id)
            .put("state", SEALED)
            .put("source", prior.optString("source", meta["source"] ?: "truck"))
            .put("vin", meta["vin"] ?: "")
            .put("started", if (first.isNaN()) meta["opened"]?.toDoubleOrNull() ?: now() else first)
            .put("ended", if (last.isNaN()) now() else last)
            .put("distance_mi", Math.round(distance * 1000) / 1000.0)
            .put("distance_from", distanceFrom)
            .put("top_mph", speeds.maxOrNull() ?: 0.0)
            .put("avg_moving_mph", if (moving.isEmpty()) 0.0 else Math.round(moving.average() * 10) / 10.0)
            .put("samples", samples)
            .put("fixes", fixes.size)
            .put("raw", raw)
            .put("events", events)
            .put("bytes", dbFile(id).length())
            .put("sha256", sha256(dbFile(id)))
            .put("sealed_at", now())
        writeState(id, state)
        return state
    }

    fun markSynced(id: String, house: String) {
        val state = readState(id) ?: return
        writeState(id, state.put("state", SYNCED).put("synced_at", now()).put("house", house))
    }

    /** Trips the house has had for [days] days. A trip never acknowledged is never deleted. */
    fun prune(days: Double = 30.0): List<String> {
        val cutoff = now() - days * DAY_S
        return trips(SYNCED).filter { it.optDouble("synced_at", now()) < cutoff }.map { it.getString("id") }.onEach { id ->
            listOf(dbFile(id), File(folder, "$id.sqlite-wal"), File(folder, "$id.sqlite-shm"), File(folder, "$id.sqlite-journal"),
                stateFile(id)).forEach { it.delete() }
        }
    }

    companion object {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
