package com.cvapp.drive.house

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPOutputStream

/*
 * The house's side of CVDrive, in Car Trips (cv-core):
 *
 *   POST /api/cvtrips/drive/claim   {"code": "123456", "name": "Pixel 9"}
 *        -> {"key": "...", "house": "..."}       the code comes from CV Panel → Car Trips
 *   GET  /api/cvtrips/drive/hello   X-CVDrive-Key
 *        -> {"ok": true, "house": "..."}         "am I home?"
 *   POST /api/cvtrips/drive/upload?trip=<id>&sha256=<hex>   X-CVDrive-Key, body = the trip's SQLite file,
 *        gzipped with X-CVDrive-Encoding: gzip when hello said "gzip": true (the checksum is the file's own)
 *        -> {"stored": true, "sha256": "..."}  or  {"have": true, "sha256": "..."}
 *
 * The key can only do these; it is not an HA token. Everything stays on the home
 * network: the address is the house's LAN one, never the tunnel.
 */

class HouseError(message: String) : IOException(message)

private const val CHUNK = 64 * 1024

class House(private val baseUrl: String, private val key: String = "") {
    private fun open(path: String, method: String, timeoutMs: Int): HttpURLConnection {
        val c = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        if (key.isNotEmpty()) c.setRequestProperty("X-CVDrive-Key", key)
        return c
    }

    private fun answer(c: HttpURLConnection): JSONObject {
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        val body = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
        if (code !in 200..299) throw HouseError(body.optString("error").ifEmpty { "HTTP $code" })
        return body
    }

    fun claim(code: String, name: String): JSONObject {
        val c = open("/api/cvtrips/drive/claim", "POST", 8000)
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(JSONObject().put("code", code).put("name", name).toString().toByteArray()) }
        return answer(c)
    }

    /** Is this house here, and does it know this key? Quick: away from home it should fail fast. */
    fun hello(): JSONObject = answer(open("/api/cvtrips/drive/hello", "GET", 3000))

    /** True once the house says it holds this exact file. A trip's file shrinks to about a fifth gzipped. */
    fun upload(id: String, file: File, sha256: String, gzip: Boolean = false): Boolean {
        val c = open("/api/cvtrips/drive/upload?trip=$id&sha256=$sha256", "POST", 120_000)
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/vnd.sqlite3")
        if (gzip) {
            c.setRequestProperty("X-CVDrive-Encoding", "gzip")
            c.setChunkedStreamingMode(CHUNK)
            c.outputStream.use { out -> GZIPOutputStream(out, CHUNK).use { gz -> file.inputStream().use { it.copyTo(gz, CHUNK) } } }
        } else {
            c.setFixedLengthStreamingMode(file.length())
            c.outputStream.use { out -> file.inputStream().use { it.copyTo(out, CHUNK) } }
        }
        val reply = answer(c)
        return (reply.optBoolean("stored") || reply.optBoolean("have")) && reply.optString("sha256") == sha256
    }
}
