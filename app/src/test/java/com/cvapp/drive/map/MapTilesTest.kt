package com.cvapp.drive.map

import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

class MapTilesTest {
    private val body = "a vector tile".toByteArray()
    private val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(body) } }.toByteArray()
    private fun ask(url: String) = MapTiles.answer(Request.Builder().url(url).build()) { z, x, y ->
        when (listOf(z, x, y)) {
            listOf(13, 1300, 2900) -> gz
            listOf(0, 0, 0) -> body
            else -> null
        }
    }

    @Test
    fun aTileOpenedAndAnEmptyPlace() {
        ask("https://${MapTiles.HOST}/13/1300/2900").let { assertEquals(200, it.code); assertArrayEquals(body, it.body!!.bytes()) }
        ask("https://${MapTiles.HOST}/0/0/0").let { assertEquals(200, it.code); assertArrayEquals(body, it.body!!.bytes()) }
        ask("https://${MapTiles.HOST}/13/1/1").let { assertEquals(204, it.code); assertEquals(0, it.body!!.bytes().size) }
    }

    @Test
    fun nothingElseIsAnswered() {
        for (url in listOf("https://example.com/13/1300/2900", "https://${MapTiles.HOST}/13/1300", "https://${MapTiles.HOST}/a/13/1300/2900"))
            assertEquals(url, 403, ask(url).code)
    }

    /** The style names only the app's own tiles and files: no address on the internet. */
    @Test
    fun theStyleStaysOnThePhone() {
        val style = File("src/main/assets/map/style-dark.json").readText()
        val urls = Regex("[a-z]+://[^\"{]*").findAll(style).map { it.value }.toSet()
        assertTrue(urls.toString(), urls.all { it.startsWith("asset://map/") || it.startsWith("https://${MapTiles.HOST}/") })
        assertTrue("https://${MapTiles.HOST}/" in urls)
    }
}
