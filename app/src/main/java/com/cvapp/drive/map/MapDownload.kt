package com.cvapp.drive.map

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/*
 * A state's map out of Protomaps' daily build of the whole world (about 140 GB):
 * the header, the root directory, the leaves the state needs, then its tiles, read
 * by HTTP ranges. Their server learns which state, nothing about any trip.
 */

object Protomaps {
    const val BUILDS = "https://build-metadata.protomaps.dev/builds.json"
    const val BUILD_URL = "https://build.protomaps.com/"
    private const val AGENT = "CVDrive-maps"

    fun latestBuild(): String {
        val list = JSONArray(String(get(URL(BUILDS), null, null)))
        return list.getJSONObject(list.length() - 1).getString("key")
    }

    /** [length] bytes at [offset] of the build, with a few tries. */
    fun range(build: String, offset: Long, length: Int): ByteArray {
        var last: IOException? = null
        repeat(4) { attempt ->
            try {
                return get(URL(BUILD_URL + build), offset, length)
            } catch (e: IOException) {
                last = e
                if (e is GoneException) throw e
                Thread.sleep(1500L * (attempt + 1))
            }
        }
        throw last!!
    }

    class GoneException(message: String) : IOException(message)

    private fun get(url: URL, offset: Long?, length: Int?): ByteArray {
        val c = url.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", AGENT)
            if (offset != null && length != null) c.setRequestProperty("Range", "bytes=$offset-${offset + length - 1}")
            val code = c.responseCode
            if (code == 404 || code == 410) throw GoneException("the map build is gone ($code)")
            if (code !in 200..299) throw IOException("the map server answered $code")
            val data = c.inputStream.use { it.readBytes() }
            if (length != null && data.size != length) throw IOException("short read: ${data.size} of $length")
            return data
        } finally {
            c.disconnect()
        }
    }
}

/** What a state's download needs: the build, the tiles by content, the bytes. */
class Plan(
    val state: UsState,
    val build: String,
    /** (offset, length) of every content, ascending. */
    val pieces: List<Pair<Long, Int>>,
    /** Tiles (z, x, y) per content offset. */
    val tiles: Map<Long, List<IntArray>>,
    val bytes: Long,
    val layersJson: String?,
    val archive: Archive,
)

object MapDownload {
    private const val GAP = 256 * 1024
    private const val REQUEST = 2 * 1024 * 1024
    private const val THREADS = 6

    /** The latest plan per state, so the size shown and the download are one reading. */
    private val plans = HashMap<String, Plan>()

    fun cached(code: String): Plan? = synchronized(plans) { plans[code] }

    fun plan(state: UsState, build: String? = null): Plan {
        val key = build ?: Protomaps.latestBuild()
        val archive = Archive { at, n -> Protomaps.range(key, at, n) }
        val ranges = Cover.ranges(state, minOf(MapStore.MAX_ZOOM, archive.header.maxZoom))
        val pool = Executors.newFixedThreadPool(THREADS)
        val entries = try {
            archive.entries(ranges) { keys ->
                keys.map { (o, l) -> pool.submit(Callable { archive.leaf(o, l) }) }.map { it.get() }
            }
        } finally {
            pool.shutdown()
        }
        val tiles = HashMap<Long, MutableList<IntArray>>()
        val lengths = HashMap<Long, Int>()
        for (e in entries) {
            lengths[e.offset] = e.length
            val list = tiles.getOrPut(e.offset) { ArrayList() }
            for (k in 0 until e.run) list += Hilbert.zxy(e.tileId + k)
        }
        val pieces = lengths.entries.map { it.key to it.value }.sortedBy { it.first }
        val layers = runCatching { String(archive.metadata()) }.getOrNull()
        val plan = Plan(state, key, pieces, tiles, pieces.sumOf { it.second.toLong() }, layers, archive)
        synchronized(plans) { plans[state.code] = plan }
        return plan
    }

    /** Neighbouring contents fetched in one request, a request no bigger than 2 MB. */
    fun groups(pieces: List<Pair<Long, Int>>): List<List<Pair<Long, Int>>> {
        val out = ArrayList<List<Pair<Long, Int>>>()
        var current = ArrayList<Pair<Long, Int>>()
        for (p in pieces) {
            if (current.isNotEmpty()) {
                val first = current.first().first
                val end = current.last().first + current.last().second
                if (p.first - end > GAP || p.first + p.second - first > REQUEST) {
                    out += current
                    current = ArrayList()
                }
            }
            current += p
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    /**
     * Downloads [plan] into [store]. [progress] gets the bytes done; [stop] ends it at
     * the next group, keeping what came. Contents the store has from this build are not fetched again.
     */
    fun run(store: MapStore, plan: Plan, stop: AtomicBoolean, progress: (Long, Long) -> Unit) {
        val region = store.begin(plan.state, plan.build, plan.bytes)
        store.describe(plan.layersJson)
        val src = { offset: Long -> "${plan.build}:$offset" }
        val tilesOf = { s: String -> plan.tiles[s.substringAfter(':').toLong()] ?: emptyList() }
        val here = store.link(region.bit, plan.pieces.map { src(it.first) }, tilesOf)
        val missing = plan.pieces.filter { src(it.first) !in here }
        var done = plan.bytes - missing.sumOf { it.second.toLong() }
        progress(done, plan.bytes)
        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            val queue = ArrayDeque<Future<List<Pair<String, ByteArray>>>>()
            val groups = groups(missing).iterator()
            fun more() {
                while (queue.size < THREADS * 2 && groups.hasNext() && !stop.get()) {
                    val g = groups.next()
                    queue.addLast(pool.submit(Callable {
                        val start = g.first().first
                        val end = g.last().first + g.last().second
                        val bytes = plan.archive.tileBytes(start, (end - start).toInt())
                        g.map { (o, l) -> src(o) to bytes.copyOfRange((o - start).toInt(), (o - start).toInt() + l) }
                    }))
                }
            }
            more()
            while (queue.isNotEmpty()) {
                if (stop.get()) break
                val contents = queue.removeFirst().get()
                store.put(region.bit, contents, tilesOf)
                done += contents.sumOf { it.second.size.toLong() }
                store.progress(plan.state.code, done)
                progress(done, plan.bytes)
                more()
            }
        } finally {
            pool.shutdownNow()
        }
        if (stop.get()) {
            store.mark(plan.state.code, MapStore.STOPPED)
        } else {
            store.mark(plan.state.code, MapStore.DONE)
            store.sweep()
            store.describe(plan.layersJson)
            synchronized(plans) { plans.remove(plan.state.code) }
        }
        store.checkpoint()
    }
}
