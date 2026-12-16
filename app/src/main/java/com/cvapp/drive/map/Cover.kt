package com.cvapp.drive.map

import org.json.JSONArray
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan
import kotlin.math.cos

/*
 * Which tiles a US state touches. The outlines are the Census Bureau's 1:20M ones
 * (assets/map/states.json, design/map/build_states.py): coarse, a few km, and a map
 * cell is tens of km wide, so the cut reaches a cell past the border at most.
 */

class UsState(val name: String, val code: String, val bbox: DoubleArray, val rings: List<DoubleArray>) {
    /** Is the point inside the state: inside one of its rings. */
    fun contains(lon: Double, lat: Double): Boolean {
        if (lon < bbox[0] || lon > bbox[2] || lat < bbox[1] || lat > bbox[3]) return false
        return rings.any { inside(it, lon, lat) }
    }

    companion object {
        fun parseAll(json: String): List<UsState> {
            val arr = JSONArray(json)
            return List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val bb = o.getJSONArray("bbox")
                val rings = o.getJSONArray("rings")
                UsState(o.getString("name"), o.getString("code"), DoubleArray(4) { bb.getDouble(it) },
                    List(rings.length()) { r -> rings.getJSONArray(r).let { a -> DoubleArray(a.length()) { a.getDouble(it) } } })
            }
        }

        /** Even-odd: a ray to the east crosses the ring an odd number of times. */
        fun inside(ring: DoubleArray, x: Double, y: Double): Boolean {
            var inside = false
            val n = ring.size / 2
            var j = n - 1
            for (i in 0 until n) {
                val xi = ring[2 * i]; val yi = ring[2 * i + 1]
                val xj = ring[2 * j]; val yj = ring[2 * j + 1]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
            return inside
        }
    }
}

object Cover {
    /** Up to this zoom tiles are picked one by one; above it a cell of this zoom is one run of ids. */
    const val COARSE = 10

    fun tileX(lon: Double, z: Int) = floor((lon + 180) / 360 * (1 shl z)).toInt().coerceIn(0, (1 shl z) - 1)
    fun tileY(lat: Double, z: Int): Int {
        val r = Math.toRadians(lat.coerceIn(-85.05, 85.05))
        return floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * (1 shl z)).toInt().coerceIn(0, (1 shl z) - 1)
    }
    fun lon(x: Int, z: Int) = x.toDouble() / (1 shl z) * 360 - 180
    fun lat(y: Int, z: Int) = Math.toDegrees(atan(sinh(PI * (1 - 2.0 * y / (1 shl z)))))

    /** The tiles of zoom [z] the state touches, as Hilbert ids, ascending. */
    fun tiles(state: UsState, z: Int): LongArray {
        val ids = HashSet<Long>()
        for (ring in state.rings) {
            var w = 180.0; var s = 90.0; var e = -180.0; var n = -90.0
            for (i in ring.indices step 2) {
                w = minOf(w, ring[i]); e = maxOf(e, ring[i]); s = minOf(s, ring[i + 1]); n = maxOf(n, ring[i + 1])
            }
            for (x in tileX(w, z)..tileX(e, z)) for (y in tileY(n, z)..tileY(s, z)) {
                if (touches(ring, lon(x, z), lat(y + 1, z), lon(x + 1, z), lat(y, z))) ids += Hilbert.id(z, x, y)
            }
        }
        return ids.toLongArray().apply { sort() }
    }

    /** Tile-id ranges covering the state from zoom 0 to [maxZoom], sorted and merged. */
    fun ranges(state: UsState, maxZoom: Int): List<IdRange> {
        val out = ArrayList<IdRange>()
        for (z in 0..minOf(maxZoom, COARSE)) for (id in tiles(state, z)) out += IdRange(id, id + 1)
        if (maxZoom > COARSE) {
            val cells = tiles(state, COARSE)
            for (z in COARSE + 1..maxZoom) {
                val span = 1L shl (2 * (z - COARSE))
                for (cell in cells) {
                    val start = Hilbert.first(z) + (cell - Hilbert.first(COARSE)) * span
                    out += IdRange(start, start + span)
                }
            }
        }
        return merge(out)
    }

    fun merge(ranges: List<IdRange>): List<IdRange> {
        val sorted = ranges.sortedBy { it.from }
        val out = ArrayList<IdRange>()
        for (r in sorted) {
            val last = out.lastOrNull()
            if (last != null && r.from <= last.to) out[out.size - 1] = IdRange(last.from, maxOf(last.to, r.to))
            else out += r
        }
        return out
    }

    /** Does the ring touch the box (west, south, east, north): a corner in it, it in the ring, or an edge across. */
    fun touches(ring: DoubleArray, w: Double, s: Double, e: Double, n: Double): Boolean {
        val count = ring.size / 2
        for (i in 0 until count) {
            val x = ring[2 * i]; val y = ring[2 * i + 1]
            if (x in w..e && y in s..n) return true
        }
        if (UsState.inside(ring, (w + e) / 2, (s + n) / 2)) return true
        var j = count - 1
        for (i in 0 until count) {
            val ax = ring[2 * j]; val ay = ring[2 * j + 1]; val bx = ring[2 * i]; val by = ring[2 * i + 1]
            if (crosses(ax, ay, bx, by, w, s, w, n) || crosses(ax, ay, bx, by, e, s, e, n) ||
                crosses(ax, ay, bx, by, w, s, e, s) || crosses(ax, ay, bx, by, w, n, e, n)) return true
            j = i
        }
        return false
    }

    private fun crosses(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Boolean {
        fun side(px: Double, py: Double, qx: Double, qy: Double, rx: Double, ry: Double) =
            Math.signum((qx - px) * (ry - py) - (qy - py) * (rx - px))
        return side(ax, ay, bx, by, cx, cy) != side(ax, ay, bx, by, dx, dy) &&
            side(cx, cy, dx, dy, ax, ay) != side(cx, cy, dx, dy, bx, by)
    }
}
