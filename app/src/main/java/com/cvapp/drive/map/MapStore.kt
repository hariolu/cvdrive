package com.cvapp.drive.map

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import java.io.File

/*
 * The downloaded maps: one MBTiles file for every state. Only this class opens it;
 * MapLibre asks for tiles through MapTiles, which says why. A tile's bytes are kept once however many tiles share them (the
 * sea and the empty land are a few contents repeated), and each tile carries a bit
 * per state that wanted it, so a state goes without taking its neighbours' border.
 *
 *   images   id, src (build:offset, so a resumed download skips what it has), data
 *   map      zoom_level, tile_column, tile_row (TMS), image_id, regions (bits)
 *   tiles    the view that makes the file an MBTiles for any other reader
 *   regions  code, bit, name, build, state (downloading, done, stopped, failed),
 *            bytes done and planned, the state's box
 */

class Region(
    val code: String, val name: String, val bit: Int, val build: String, val state: String,
    val done: Long, val total: Long, val box: DoubleArray, val message: String,
)

class MapStore(val file: File) {
    companion object {
        const val DONE = "done"
        const val DOWNLOADING = "downloading"
        const val STOPPED = "stopped"
        const val FAILED = "failed"
        const val MAX_ZOOM = 13
        private const val TILE_IN = "INSERT INTO map VALUES (?, ?, ?, ?, ?) ON CONFLICT (zoom_level, tile_column, tile_row) " +
            "DO UPDATE SET image_id = excluded.image_id, regions = regions | excluded.regions"
    }

    private val opened = lazy {
        file.parentFile?.mkdirs()
        val fresh = !file.exists()
        SQLiteDatabase.openOrCreateDatabase(file, null).apply {
            // Space comes back when a state goes; set before the first table exists.
            if (fresh) rawQuery("PRAGMA auto_vacuum = INCREMENTAL", null).use { it.moveToFirst() }
            enableWriteAheadLogging()
            execSQL("CREATE TABLE IF NOT EXISTS metadata (name TEXT PRIMARY KEY, value TEXT)")
            execSQL("CREATE TABLE IF NOT EXISTS images (id INTEGER PRIMARY KEY, src TEXT UNIQUE, data BLOB)")
            execSQL("CREATE TABLE IF NOT EXISTS map (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, " +
                "image_id INTEGER, regions INTEGER, PRIMARY KEY (zoom_level, tile_column, tile_row)) WITHOUT ROWID")
            execSQL("CREATE VIEW IF NOT EXISTS tiles AS SELECT zoom_level, tile_column, tile_row, data AS tile_data " +
                "FROM map JOIN images ON images.id = map.image_id")
            execSQL("CREATE TABLE IF NOT EXISTS regions (code TEXT PRIMARY KEY, bit INTEGER UNIQUE, name TEXT, build TEXT, " +
                "state TEXT, done INTEGER, total INTEGER, w REAL, s REAL, e REAL, n REAL, message TEXT)")
        }
    }
    private val db: SQLiteDatabase by opened
    /** Looking does not make the file: it appears with the first download. */
    private fun here() = opened.isInitialized() || file.exists()

    /** Not synchronized: a read goes beside a download's write (write-ahead log). */
    fun regions(): List<Region> = if (!here()) emptyList() else db.rawQuery(
        "SELECT code, name, bit, build, state, done, total, w, s, e, n, message FROM regions ORDER BY name", null).use { c ->
        val out = ArrayList<Region>()
        while (c.moveToNext()) out += Region(c.getString(0), c.getString(1), c.getInt(2), c.getString(3) ?: "",
            c.getString(4), c.getLong(5), c.getLong(6), doubleArrayOf(c.getDouble(7), c.getDouble(8), c.getDouble(9), c.getDouble(10)),
            c.getString(11) ?: "")
        out
    }

    fun region(code: String) = regions().firstOrNull { it.code == code }

    /** A state's download starts, or starts again: its bit stays if it had one. */
    @Synchronized
    fun begin(state: UsState, build: String, total: Long): Region {
        val old = region(state.code)
        val bit = old?.bit ?: (0 until 63).first { b -> regions().none { it.bit == b } }
        db.insertWithOnConflict("regions", null, ContentValues().apply {
            put("code", state.code); put("bit", bit); put("name", state.name); put("build", build)
            put("state", DOWNLOADING); put("done", if (old?.build == build) old.done else 0L); put("total", total)
            put("w", state.bbox[0]); put("s", state.bbox[1]); put("e", state.bbox[2]); put("n", state.bbox[3]); put("message", "")
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return region(state.code)!!
    }

    @Synchronized
    fun mark(code: String, state: String, message: String = "") {
        db.execSQL("UPDATE regions SET state = ?, message = ? WHERE code = ?", arrayOf(state, message, code))
    }

    @Synchronized
    fun progress(code: String, done: Long) {
        db.execSQL("UPDATE regions SET done = ? WHERE code = ?", arrayOf(done, code))
    }

    /** Tile contents and the tiles that show them, for one state, in one transaction. */
    @Synchronized
    fun put(bit: Int, contents: List<Pair<String, ByteArray>>, tilesOf: (String) -> List<IntArray>) {
        db.beginTransaction()
        try {
            val image = db.compileStatement("INSERT OR IGNORE INTO images (src, data) VALUES (?, ?)")
            val idOf = db.compileStatement("SELECT id FROM images WHERE src = ?")
            val tile = db.compileStatement(TILE_IN)
            for ((src, data) in contents) {
                image.bindString(1, src); image.bindBlob(2, data); image.executeInsert()
                idOf.bindString(1, src)
                place(tile, idOf.simpleQueryForLong(), bit, tilesOf(src))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * The state's tiles whose contents are already here, from a neighbour or from before a
     * stop: the tiles get its bit too. Returns the contents found.
     */
    @Synchronized
    fun link(bit: Int, srcs: List<String>, tilesOf: (String) -> List<IntArray>): Set<String> {
        val found = HashSet<String>()
        db.beginTransaction()
        try {
            val tile = db.compileStatement(TILE_IN)
            for (src in srcs) {
                val id = db.rawQuery("SELECT id FROM images WHERE src = ?", arrayOf(src)).use { if (it.moveToFirst()) it.getLong(0) else null }
                    ?: continue
                place(tile, id, bit, tilesOf(src))
                found += src
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return found
    }

    private fun place(tile: SQLiteStatement, image: Long, bit: Int, tiles: List<IntArray>) {
        for ((z, x, y) in tiles) {
            tile.bindLong(1, z.toLong()); tile.bindLong(2, x.toLong()); tile.bindLong(3, tms(z, y))
            tile.bindLong(4, image); tile.bindLong(5, 1L shl bit)
            tile.executeInsert()
        }
    }

    /** MBTiles counts rows from the south. */
    private fun tms(z: Int, y: Int) = (1L shl z) - 1 - y

    /** One tile as it came (gzipped), or null when the phone has not got it. */
    fun tile(z: Int, x: Int, y: Int): ByteArray? = if (!here()) null else
        db.rawQuery("SELECT tile_data FROM tiles WHERE zoom_level = ? AND tile_column = ? AND tile_row = ?",
            arrayOf("$z", "$x", "${tms(z, y)}")).use { if (it.moveToFirst()) it.getBlob(0) else null }

    /** MBTiles' own description of the file: vector tiles to zoom 13, their layers and box. */
    @Synchronized
    fun describe(layersJson: String?) {
        val values = mapOf("name" to "CVDrive maps", "format" to "pbf", "minzoom" to "0", "maxzoom" to "$MAX_ZOOM",
            "attribution" to "© OpenStreetMap", "type" to "baselayer") + (layersJson?.let { mapOf("json" to it) } ?: emptyMap())
        for ((k, v) in values) db.insertWithOnConflict("metadata", null,
            ContentValues().apply { put("name", k); put("value", v) }, SQLiteDatabase.CONFLICT_REPLACE)
        val done = regions().filter { it.state == DONE || it.state == DOWNLOADING }
        if (done.isNotEmpty()) {
            val b = "%.4f,%.4f,%.4f,%.4f".format(java.util.Locale.US, done.minOf { it.box[0] }, done.minOf { it.box[1] },
                done.maxOf { it.box[2] }, done.maxOf { it.box[3] })
            db.insertWithOnConflict("metadata", null, ContentValues().apply { put("name", "bounds"); put("value", b) },
                SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    /** A state goes: its tiles that no other state wants, and the contents nobody shows any more. */
    @Synchronized
    fun delete(code: String) {
        val r = region(code) ?: return
        val flag = 1L shl r.bit
        db.beginTransaction()
        try {
            db.execSQL("UPDATE map SET regions = regions & ? WHERE regions & ? != 0", arrayOf(flag.inv(), flag))
            db.execSQL("DELETE FROM map WHERE regions = 0")
            db.execSQL("DELETE FROM images WHERE id NOT IN (SELECT image_id FROM map)")
            db.execSQL("DELETE FROM regions WHERE code = ?", arrayOf(code))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        db.rawQuery("PRAGMA incremental_vacuum", null).use { while (it.moveToNext()) Unit }
        checkpoint()
    }

    /** The write-ahead log into the file and cut to nothing: a download or a delete leaves it as big as itself. */
    @Synchronized
    fun checkpoint() {
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
    }

    /** Contents a newer download replaced. */
    @Synchronized
    fun sweep() {
        db.execSQL("DELETE FROM images WHERE id NOT IN (SELECT image_id FROM map)")
    }

    /**
     * Is there a finished map under a route: the zoom-13 tile of most of [points] (lon, lat)
     * belongs to a state that is all here.
     */
    fun covers(points: List<DoubleArray>): Boolean {
        val done = regions().filter { it.state == DONE }.fold(0L) { bits, r -> bits or (1L shl r.bit) }
        if (done == 0L || points.isEmpty()) return false
        val n = points.count { (lon, lat) ->
            db.rawQuery("SELECT 1 FROM map WHERE zoom_level = $MAX_ZOOM AND tile_column = ? AND tile_row = ? AND regions & $done != 0",
                arrayOf("${Cover.tileX(lon, MAX_ZOOM)}", "${tms(MAX_ZOOM, Cover.tileY(lat, MAX_ZOOM))}")).use { it.moveToFirst() }
        }
        return n * 2 > points.size
    }

    fun bytesOnDisk(): Long = listOf(file, File(file.path + "-wal")).sumOf { if (it.exists()) it.length() else 0L }
}
