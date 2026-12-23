package com.cvapp.drive

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the app did between trips: the dongle in and out of reach, links made and lost,
 * why the process ended. A drive that was not recorded leaves nothing else behind.
 * Each trip carries the latest of it to the house (meta.journal). No places, no names.
 */
class Journal(private val file: File) {
    private val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Synchronized
    fun note(text: String, at: Long = System.currentTimeMillis()) {
        runCatching {
            if (file.length() > MOST_BYTES) file.writeText(tail(KEEP_BYTES))
            file.appendText("${format.format(Date(at))} $text\n")
        }
    }

    /** The latest lines, whole ones, up to [bytes]. */
    @Synchronized
    fun tail(bytes: Int = TRIP_BYTES): String = runCatching {
        val text = file.readText()
        if (text.length <= bytes) text else text.takeLast(bytes).substringAfter('\n')
    }.getOrDefault("")

    /** Why this app's process ended before now, from Android's own record. */
    fun started(context: Context, version: String) {
        val prefs = context.getSharedPreferences("journal", Context.MODE_PRIVATE)
        val seen = prefs.getLong("exit", 0)
        runCatching {
            val exits = context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 5).filter { it.timestamp > seen }
            exits.sortedBy(ApplicationExitInfo::getTimestamp).forEach {
                note("process ended: reason ${it.reason} ${it.description ?: ""}".trim(), it.timestamp)
            }
            exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong("exit", it).apply() }
        }.onFailure { Log.w("CVDrive", "exit reasons: ${it.message}") }
        note("process started, $version")
    }

    companion object {
        private const val MOST_BYTES = 96 * 1024
        private const val KEEP_BYTES = 48 * 1024
        private const val TRIP_BYTES = 24 * 1024
    }
}
