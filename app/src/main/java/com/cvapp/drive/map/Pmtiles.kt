package com.cvapp.drive.map

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/*
 * Reading a PMTiles v3 archive by ranges (github.com/protomaps/PMTiles, spec v3):
 * the 127-byte header, the root directory, the leaf directories an area needs.
 * Protomaps publishes the whole OpenStreetMap world this way every day; the phone
 * reads only the directories and tiles of the states it was asked for.
 * Plain Kotlin, no Android: tested on the JVM.
 */

const val HEADER_LEN = 127

/** One directory entry: [run] tiles from [tileId] share the bytes at [offset]; run 0 points at a leaf. */
data class Entry(val tileId: Long, val offset: Long, val length: Int, val run: Int)

class Header(
    val rootOffset: Long, val rootLength: Long,
    val metadataOffset: Long, val metadataLength: Long,
    val leafOffset: Long, val leafLength: Long,
    val dataOffset: Long, val dataLength: Long,
    val internalCompression: Int, val tileCompression: Int, val tileType: Int,
    val minZoom: Int, val maxZoom: Int,
) {
    companion object {
        fun parse(raw: ByteArray): Header {
            require(raw.size >= HEADER_LEN && String(raw, 0, 7, Charsets.US_ASCII) == "PMTiles" && raw[7].toInt() == 3) {
                "not a PMTiles v3 archive"
            }
            val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val q = LongArray(11) { b.getLong(8 + it * 8) }
            fun u8(at: Int) = raw[at].toInt() and 0xFF
            return Header(q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7],
                internalCompression = u8(97), tileCompression = u8(98), tileType = u8(99),
                minZoom = u8(100), maxZoom = u8(101))
        }
    }
}

object Hilbert {
    /** The first tile id of [z]: tiles are numbered zoom by zoom. */
    fun first(z: Int): Long = ((1L shl (2 * z)) - 1) / 3

    /** Within a zoom, tiles go along a Hilbert curve. */
    fun id(z: Int, x0: Int, y0: Int): Long {
        var x = x0.toLong()
        var y = y0.toLong()
        var d = 0L
        var s = if (z == 0) 0L else 1L shl (z - 1)
        while (s > 0) {
            val rx = if (x and s != 0L) 1L else 0L
            val ry = if (y and s != 0L) 1L else 0L
            d += s * s * ((3 * rx) xor ry)
            if (ry == 0L) {
                if (rx == 1L) {
                    x = s - 1 - x
                    y = s - 1 - y
                }
                val t = x; x = y; y = t
            }
            s = s shr 1
        }
        return first(z) + d
    }

    fun zoomOf(id: Long): Int {
        var z = 0
        while (first(z + 1) <= id) z++
        return z
    }

    /** z, x, y of a tile id. */
    fun zxy(id: Long): IntArray {
        val z = zoomOf(id)
        val n = 1L shl z
        var d = id - first(z)
        var x = 0L
        var y = 0L
        var s = 1L
        while (s < n) {
            val rx = 1L and (d / 2)
            val ry = 1L and (d xor rx)
            if (ry == 0L) {
                if (rx == 1L) {
                    x = s - 1 - x
                    y = s - 1 - y
                }
                val t = x; x = y; y = t
            }
            x += s * rx
            y += s * ry
            d /= 4
            s *= 2
        }
        return intArrayOf(z, x.toInt(), y.toInt())
    }
}

object Directory {
    private class Reader(val buf: ByteArray) {
        var pos = 0
        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                val byte = buf[pos++].toInt() and 0xFF
                value = value or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return value
                shift += 7
            }
        }
    }

    fun parse(raw: ByteArray): List<Entry> {
        val r = Reader(raw)
        val count = r.varint().toInt()
        val ids = LongArray(count)
        var last = 0L
        for (i in 0 until count) { last += r.varint(); ids[i] = last }
        val runs = IntArray(count) { r.varint().toInt() }
        val lengths = IntArray(count) { r.varint().toInt() }
        val offsets = LongArray(count)
        for (i in 0 until count) {
            val v = r.varint()
            offsets[i] = if (v == 0L && i > 0) offsets[i - 1] + lengths[i - 1] else v - 1
        }
        return List(count) { Entry(ids[it], offsets[it], lengths[it], runs[it]) }
    }

    /** The format's writer, for the tests. */
    fun build(entries: List<Entry>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun varint(v0: Long) {
            var v = v0
            while (true) {
                val byte = (v and 0x7F).toInt()
                v = v ushr 7
                if (v != 0L) out.write(byte or 0x80) else { out.write(byte); return }
            }
        }
        varint(entries.size.toLong())
        var last = 0L
        for (e in entries) { varint(e.tileId - last); last = e.tileId }
        for (e in entries) varint(e.run.toLong())
        for (e in entries) varint(e.length.toLong())
        entries.forEachIndexed { i, e ->
            val p = entries.getOrNull(i - 1)
            varint(if (p != null && e.offset == p.offset + p.length) 0 else e.offset + 1)
        }
        return out.toByteArray()
    }
}

fun gunzip(data: ByteArray, compression: Int): ByteArray = when (compression) {
    0, 1 -> data
    2 -> GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
    else -> throw IllegalArgumentException("compression $compression is not handled")
}

/** [from, to) in tile ids. */
data class IdRange(val from: Long, val to: Long)

/**
 * An archive read through [read] (offset, length) -> bytes: over HTTP for the phone,
 * from memory in the tests.
 */
class Archive(private val read: (Long, Int) -> ByteArray) {
    val header = Header.parse(read(0, HEADER_LEN))
    val root: List<Entry> = Directory.parse(gunzip(read(header.rootOffset, header.rootLength.toInt()), header.internalCompression))

    fun metadata(): ByteArray =
        gunzip(read(header.metadataOffset, header.metadataLength.toInt()), header.internalCompression)

    fun leaf(offset: Long, length: Int): List<Entry> =
        Directory.parse(gunzip(read(header.leafOffset + offset, length), header.internalCompression))

    fun tileBytes(offset: Long, length: Int): ByteArray = read(header.dataOffset + offset, length)

    /**
     * Every entry inside [ranges] (sorted, not overlapping), clipped to them, in tile
     * order. Leaves are fetched through [leaves], which may fetch them in parallel.
     */
    fun entries(ranges: List<IdRange>, leaves: (List<Pair<Long, Int>>) -> List<List<Entry>> = { keys -> keys.map { leaf(it.first, it.second) } }): List<Entry> {
        val found = ArrayList<Entry>()
        val wanted = sortedSetOf<Pair<Long, Int>>(compareBy({ it.first }, { it.second }))
        for (r in ranges) {
            var i = maxOf(0, upperBound(root, r.from) - 1)
            while (i < root.size && root[i].tileId < r.to) {
                val e = root[i]
                if (e.run == 0) wanted += e.offset to e.length else clip(e, ranges, found)
                i++
            }
        }
        for (dir in leaves(wanted.toList())) for (e in dir) {
            require(e.run != 0) { "a directory nested deeper than two levels" }
            clip(e, ranges, found)
        }
        found.sortBy { it.tileId }
        return found
    }

    companion object {
        /** The index of the first entry whose tile id is above [id]. */
        fun upperBound(list: List<Entry>, id: Long): Int {
            var lo = 0
            var hi = list.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (list[mid].tileId <= id) lo = mid + 1 else hi = mid
            }
            return lo
        }

        /** The parts of [e] inside [ranges]. */
        fun clip(e: Entry, ranges: List<IdRange>, out: MutableList<Entry>) {
            val end = e.tileId + e.run
            var lo = 0
            var hi = ranges.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (ranges[mid].to <= e.tileId) lo = mid + 1 else hi = mid
            }
            var i = lo
            while (i < ranges.size && ranges[i].from < end) {
                val a = maxOf(e.tileId, ranges[i].from)
                val b = minOf(end, ranges[i].to)
                if (a < b) out += Entry(a, e.offset, e.length, (b - a).toInt())
                i++
            }
        }
    }
}
