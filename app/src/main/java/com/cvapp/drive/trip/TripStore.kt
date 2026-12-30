package com.cvapp.drive.trip

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * One SQLite file per trip, and a small JSON beside it saying how far it has got.
 *
 * Times are seconds on the phone's wall clock (UTC epoch); meta.clock says so.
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
internal const val STANDING_MPH = 1.0
/** How a trip's summary was made: "ecu" = from the time the ECU answered (0.3.1). */
private const val WINDOW = "ecu"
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

/**
 * The trip being recorded. Writes pile up in one transaction until [flush].
 *
 * Android ties a transaction to the thread that began it, and the OBD session is a
 * coroutine that wakes on any thread: a write from a second thread then waits for
 * the connection the first one holds, for ever. So every write goes to this trip's
 * own thread, in order, and the caller never waits on the disk.
 */
class Trip internal constructor(private val store: TripStore, val id: String, source: String) {
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "cvdrive-trip") }
    private lateinit var db: SQLiteDatabase
    private val channels = mutableMapOf<String, Long>()
    private var inTx = false

    init {
        writer.submit {
            db = store.openDb(id)
            SCHEMA.forEach(db::execSQL)
            begin()
            meta(
                "schema" to SCHEMA_VERSION, "source" to source, "app" to "cvdrive", "clock" to "phone",
                "opened" to now().toString(),
            )
            commit()
        }.get()
        store.writeState(id, JSONObject().put("id", id).put("state", OPEN).put("source", source).put("started", now()))
    }

    private fun write(block: () -> Unit) {
        writer.execute {
            try {
                block()
            } catch (e: Exception) {
                android.util.Log.w("CVDrive", "trip $id: ${e.message}")
            }
        }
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

    fun addValue(name: String, value: Double, t: Double = now()) = write {
        val cid = channelId(name)
        begin()
        db.execSQL("INSERT INTO samples VALUES (?, ?, ?)", arrayOf<Any>(t, cid, value))
    }

    fun addFix(fix: Fix, t: Double = now()) = write {
        begin()
        db.execSQL(
            "INSERT INTO gps VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(t, fix.utc, fix.lat, fix.lon, fix.alt, fix.speedMph, fix.heading, fix.sats, fix.accuracyM),
        )
    }

    fun addRaw(command: String, lines: List<String>, t: Double = now()) = write {
        begin()
        db.execSQL("INSERT INTO raw VALUES (?, ?, ?)", arrayOf<Any>(t, command, lines.joinToString(" | ")))
    }

    fun addEvent(kind: String, detail: String = "", t: Double = now()) = write {
        begin()
        db.execSQL("INSERT INTO events VALUES (?, ?, ?)", arrayOf<Any>(t, kind, detail))
    }

    fun setMeta(items: Map<String, String>) {
        val copy = items.toList().toTypedArray()
        write {
            begin()
            meta(*copy)
        }
    }

    private fun commit() {
        if (inTx) {
            db.setTransactionSuccessful()
            db.endTransaction()
            inTx = false
        }
    }

    fun flush() = write { commit() }

    fun seal(): JSONObject {
        writer.submit {
            commit()
            db.close()
        }.get()
        writer.shutdown()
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

    /** One more fact on a trip's state, such as the vehicle it was recorded in; the trip's file is not touched. */
    @Synchronized
    fun tag(id: String, key: String, value: String) {
        readState(id)?.let { writeState(id, it.put(key, value)) }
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
        try {
            // Back to one plain file: what is uploaded and hashed is then the whole trip.
            db.disableWriteAheadLogging()
        } finally {
            db.close()
        }
        val state = summary(id, readState(id) ?: JSONObject())
            .put("state", SEALED)
            .put("bytes", dbFile(id).length())
            .put("sha256", sha256(dbFile(id)))
            .put("sealed_at", now())
        writeState(id, state)
        return state
    }

    /**
     * What the list shows of a trip, read from its file as the trip page reads it: the
     * time the ECU answered, the route and miles inside it, the ECU's speed. The counts
     * are the whole file's. Read-only: a sealed file and its SHA-256 stay as they are.
     */
    private fun summary(id: String, base: JSONObject): JSONObject {
        val data = TripData.read(dbFile(id), id)
        val db = SQLiteDatabase.openDatabase(dbFile(id).path, null, SQLiteDatabase.OPEN_READONLY)
        val counts = try {
            listOf("samples", "gps", "raw", "events").associateWith { table ->
                db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c -> c.moveToFirst(); c.getLong(0) }
            }
        } finally {
            db.close()
        }
        val speeds = data.channels["speed"]?.v ?: DoubleArray(0)
        val moving = speeds.filter { it > MOVING_MPH }
        return base
            .put("id", id)
            .put("source", base.optString("source", data.meta["source"] ?: "truck"))
            .put("vin", data.meta["vin"] ?: "")
            .put("started", data.start)
            .put("ended", data.end)
            .put("distance_mi", Math.round(data.distanceMi * 1000) / 1000.0)
            .put("distance_from", when {
                data.track.size >= 2 -> "gps"
                (data.channels["speed"]?.size ?: 0) >= 2 -> "obd"
                else -> "none"
            })
            .put("top_mph", speeds.maxOrNull() ?: 0.0)
            .put("avg_moving_mph", if (moving.isEmpty()) 0.0 else Math.round(moving.average() * 10) / 10.0)
            .put("samples", counts.getValue("samples"))
            .put("fixes", counts.getValue("gps"))
            .put("raw", counts.getValue("raw"))
            .put("events", counts.getValue("events"))
            .put("window", WINDOW)
    }

    /** Trips summed up before the trip was the ECU's time (0.3 and older) are summed up again. */
    fun upgrade(): List<String> =
        trips().filter { it.optString("state") != OPEN && it.optString("window") != WINDOW }.mapNotNull { old ->
            val id = old.getString("id")
            runCatching { writeState(id, summary(id, old)) }.map { id }.getOrNull()
        }

    /** Every [every]th GPS point of a closed trip (lon, lat): where it went, roughly. */
    fun points(id: String, every: Int = 30): List<DoubleArray> {
        val db = SQLiteDatabase.openDatabase(dbFile(id).path, null, SQLiteDatabase.OPEN_READONLY)
        return try {
            db.rawQuery("SELECT lon, lat FROM gps WHERE rowid % $every = 0", null).use { c ->
                val out = ArrayList<DoubleArray>()
                while (c.moveToNext()) out += doubleArrayOf(c.getDouble(0), c.getDouble(1))
                out
            }
        } finally {
            db.close()
        }
    }

    fun markSynced(id: String, house: String) {
        val state = readState(id) ?: return
        writeState(id, state.put("state", SYNCED).put("synced_at", now()).put("house", house))
    }

    /** Trips the house has had for [days] days. A trip never acknowledged is never deleted. */
    fun prune(days: Double = 30.0): List<String> {
        val cutoff = now() - days * DAY_S
        return trips(SYNCED).filter { it.optDouble("synced_at", now()) < cutoff }.map { it.getString("id") }.onEach(::delete)
    }

    /** A closed trip's file, copied to Downloads/CVDrive for looking at elsewhere. An open
     *  trip is still writing to its journal, so it waits until it is closed. */
    fun export(context: Context, id: String): String {
        val state = readState(id) ?: error("no such trip")
        check(state.optString("state") != OPEN) { "still recording" }
        val name = "cvdrive-$id.sqlite"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/vnd.sqlite3")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CVDrive")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Downloads refused the file")
        try {
            resolver.openOutputStream(uri)!!.use { out -> dbFile(id).inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return name
    }

    /** A trip's files, gone. The trip being recorded is the recorder's to close first. */
    @Synchronized
    fun delete(id: String) {
        listOf(dbFile(id), File(folder, "$id.sqlite-wal"), File(folder, "$id.sqlite-shm"), File(folder, "$id.sqlite-journal"),
            stateFile(id)).forEach { it.delete() }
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
