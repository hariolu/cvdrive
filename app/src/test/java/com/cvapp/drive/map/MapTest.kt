package com.cvapp.drive.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream

class MapTest {
    private val states by lazy { UsState.parseAll(File("src/main/assets/map/states.json").readText()) }
    private fun state(code: String) = states.first { it.code == code }

    @Test
    fun hilbertAsTheSpecNumbersIt() {
        assertEquals(0L, Hilbert.id(0, 0, 0))
        assertEquals(listOf(1L, 2L, 3L, 4L), listOf(Hilbert.id(1, 0, 0), Hilbert.id(1, 0, 1), Hilbert.id(1, 1, 1), Hilbert.id(1, 1, 0)))
        assertEquals(19_078_479L, Hilbert.id(12, 3423, 1763))
        val r = java.util.Random(7)
        repeat(2000) {
            val z = r.nextInt(16)
            val x = r.nextInt(1 shl z)
            val y = r.nextInt(1 shl z)
            assertArrayEquals(intArrayOf(z, x, y), Hilbert.zxy(Hilbert.id(z, x, y)))
        }
    }

    @Test
    fun aCellsDescendantsAreOneRun() {
        val (x, y) = 163 to 366  // a zoom-10 cell
        val cell = Hilbert.id(10, x, y) - Hilbert.first(10)
        for (k in 1..3) {
            val z = 10 + k
            val span = 1L shl (2 * k)
            val start = Hilbert.first(z) + cell * span
            for (dx in 0 until (1 shl k)) for (dy in 0 until (1 shl k)) {
                val id = Hilbert.id(z, (x shl k) + dx, (y shl k) + dy)
                assertTrue("z$z", id >= start && id < start + span)
            }
        }
    }

    @Test
    fun directoriesBothWays() {
        val entries = listOf(Entry(0, 0, 100, 1), Entry(5, 100, 50, 3), Entry(9, 0, 100, 2), Entry(40, 400, 10, 0))
        assertEquals(entries, Directory.parse(Directory.build(entries)))
    }

    private fun gz(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    /** An archive with a root, one leaf and three tile contents, read from memory. */
    @Test
    fun anArchiveReadByRanges() {
        val data = "AAAABBBBCCCC".toByteArray()
        val leaf = gz(Directory.build(listOf(Entry(100, 4, 4, 2), Entry(150, 8, 4, 1))))
        val root = gz(Directory.build(listOf(Entry(0, 0, 4, 10), Entry(100, 0, leaf.size, 0))))
        val meta = gz("{\"vector_layers\":[]}".toByteArray())
        val rootAt = HEADER_LEN.toLong()
        val metaAt = rootAt + root.size
        val leafAt = metaAt + meta.size
        val dataAt = leafAt + leaf.size
        val head = ByteBuffer.allocate(HEADER_LEN).order(ByteOrder.LITTLE_ENDIAN)
        head.put("PMTiles".toByteArray()).put(3)
        for (v in longArrayOf(rootAt, root.size.toLong(), metaAt, meta.size.toLong(), leafAt, leaf.size.toLong(),
            dataAt, data.size.toLong(), 13, 4, 3)) head.putLong(v)
        head.put(1).put(2).put(2).put(1).put(0).put(13)
        val file = head.array() + root + meta + leaf + data
        val archive = Archive { at, n -> file.copyOfRange(at.toInt(), at.toInt() + n) }
        assertEquals(13, archive.header.maxZoom)
        assertEquals("{\"vector_layers\":[]}", String(archive.metadata()))
        val got = archive.entries(listOf(IdRange(5, 8), IdRange(101, 151)))
        assertEquals(listOf(Entry(5, 0, 4, 3), Entry(101, 4, 4, 1), Entry(150, 8, 4, 1)), got)
        assertEquals("BBBB", String(archive.tileBytes(4, 4)))
    }

    @Test
    fun kansasCut() {
        val ks = state("KS")
        assertTrue(ks.contains(-97.34, 37.69))       // Wichita
        assertFalse(ks.contains(-97.52, 35.47))      // Oklahoma City
        assertFalse(ks.contains(-104.99, 39.74))     // Denver
        val ranges = Cover.ranges(ks, 13)
        fun covered(lon: Double, lat: Double, z: Int): Boolean {
            val id = Hilbert.id(z, Cover.tileX(lon, z), Cover.tileY(lat, z))
            return ranges.any { id >= it.from && id < it.to }
        }
        assertTrue(covered(-97.34, 37.69, 13))
        assertTrue(covered(-94.70, 37.05, 13))        // the far south-east corner
        assertFalse(covered(-97.52, 35.47, 13))
        assertFalse(covered(-104.99, 39.74, 13))
        val z13 = ranges.filter { it.from >= Hilbert.first(13) }.sumOf { it.to - it.from }
        assertTrue("$z13 tiles at zoom 13", z13 in 10_000L..40_000L)
    }

    @Test
    fun alaskaAcrossTheDateLine() {
        val ak = state("AK")
        val tiles = Cover.tiles(ak, 6)
        assertTrue(tiles.isNotEmpty())
        // Attu, west of the 180th meridian, is Alaska too.
        assertTrue(Hilbert.id(6, Cover.tileX(173.2, 6), Cover.tileY(52.9, 6)) in tiles)
    }
}
