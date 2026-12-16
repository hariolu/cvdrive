package com.cvapp.drive.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.cvapp.drive.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** A published build: the release's tag without its "v", its notes and its APK. */
data class Release(val versionName: String, val notes: String, val apkUrl: String, val apkName: String, val sizeBytes: Long)

/**
 * Updates from GitHub Releases, the same way CVapp updates itself.
 *
 * There is no store here, so the app has to notice its own updates: it asks
 * GitHub for the latest release, compares versions, downloads the APK and hands
 * it to Android's installer. What keeps that safe is Android, not this file: it
 * refuses an update signed with any key but the installed app's. See
 * docs/RELEASING.md.
 */
object Updater {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 15_000

    /** How often the app asks by itself. */
    const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    /** The latest published release, or null when GitHub is out of reach or it has no APK. */
    suspend fun fetchLatest(): Release? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = open("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) null
                else parse(JSONObject(conn.inputStream.bufferedReader().use { it.readText() }))
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        // GitHub rejects requests without a User-Agent.
        setRequestProperty("User-Agent", "CVDrive/${BuildConfig.VERSION_NAME}")
    }

    fun parse(json: JSONObject): Release? {
        val version = json.optString("tag_name").removePrefix("v").trim()
        val assets = json.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            val url = asset.optString("browser_download_url")
            // The name becomes a file on the phone: a plain one only.
            if (!name.endsWith(".apk", ignoreCase = true) || '/' in name || !url.startsWith("https://")) continue
            return Release(version, json.optString("body").trim(), url, name, asset.optLong("size", 0L))
        }
        // Notes and no APK: a half-finished publish, not an update.
        return null
    }

    /** By numbers, so 0.10 is after 0.9; a missing part is 0, and a malformed tag is never an update. */
    fun compareVersions(a: String, b: String): Int {
        val left = a.removePrefix("v").split('.')
        val right = b.removePrefix("v").split('.')
        for (i in 0 until maxOf(left.size, right.size)) {
            val l = left.getOrNull(i)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
            val r = right.getOrNull(i)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    fun isNewer(release: Release): Boolean = compareVersions(release.versionName, BuildConfig.VERSION_NAME) > 0

    /** A tag's message is wrapped for git; paragraphs and list items keep their lines, the rest runs on. */
    fun unwrap(notes: String): String = notes.trim().split(Regex("\\r?\\n\\s*\\n")).joinToString("\n\n") { paragraph ->
        paragraph.lines().map { it.trim() }.filter { it.isNotEmpty() }.fold("") { text, line ->
            when {
                text.isEmpty() -> line
                line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") -> "$text\n$line"
                else -> "$text $line"
            }
        }
    }

    private fun folder(context: Context) = File(context.filesDir, "updates")

    fun clean(context: Context) {
        folder(context).listFiles()?.forEach { it.delete() }
    }

    /** The APK in the app's own storage, or null when it failed. [onProgress] gets 0..100, off the main thread. */
    suspend fun download(context: Context, release: Release, onProgress: (Int) -> Unit): File? = withContext(Dispatchers.IO) {
        clean(context)
        folder(context).mkdirs()
        val target = File(folder(context), release.apkName)
        try {
            val conn = open(release.apkUrl)
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
                var written = 0L
                var last = -1
                conn.inputStream.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive() // read() knows nothing of Cancel
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            written += n
                            val pct = if (total > 0) (written * 100 / total).toInt().coerceIn(0, 100) else 0
                            if (pct != last) {
                                last = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
                if (total > 0 && written != total) throw java.io.IOException("cut short at $written of $total")
                target
            } finally {
                conn.disconnect()
            }
        } catch (e: CancellationException) {
            target.delete()
            throw e
        } catch (_: Exception) {
            target.delete()
            null
        }
    }

    /** Android's "install unknown apps" for this app, asked once per phone. */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun allowInstallIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    fun installIntent(context: Context, apk: File): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk),
            "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}
