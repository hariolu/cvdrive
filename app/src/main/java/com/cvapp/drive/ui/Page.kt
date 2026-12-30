package com.cvapp.drive.ui

import android.app.Activity
import android.content.Context
import android.text.format.DateFormat
import android.view.View
import com.cvapp.drive.update.Updates
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/** What a page needs from the screen that holds it. */
interface Host {
    val activity: Activity
    val ui: Ui
    /** Opens a page over the current one; back returns. */
    fun push(page: Page)
    fun back()
    fun toast(text: String)
    /** Android's pairing sheet for [vehicleId]'s adapter: OBD-like names only, or every Bluetooth LE device. */
    fun pair(vehicleId: String, everything: Boolean)
    fun askPermissions()
    fun permissions(): List<Pair<String, Boolean>>
    fun setLook(look: Look)
    val updates: Updates
    /** Runs [tick] with the screen's own ticks (4 a second) until the returned function is called. */
    fun every(tick: () -> Unit): () -> Unit
    /** Turns the screen as Settings say (Prefs.orientation). */
    fun applyScreen()
    /** Keeps the screen from going dark while [on]. */
    fun keepScreenOn(on: Boolean)
    /** The screen's brightness for a full-screen page, 0 to 1; any other page has the phone's. */
    fun brightness(level: Float)
}

abstract class Page(val host: Host) {
    val ui: Ui get() = host.ui
    val context: Context get() = host.activity

    abstract fun build(): View

    /** The page has the whole screen: no tabs (the night view, the map). */
    open val fullScreen: Boolean get() = false

    /** And Android's bars hidden too (the night view); the map keeps them. */
    open val hidesBars: Boolean get() = fullScreen

    /** Four times a second while the page is on screen; [n] counts the ticks. */
    open fun tick(n: Long) {}

    /** The page is closed for good, or about to be built again: let go of what it holds. */
    open fun gone() {}
}

object Fmt {
    private val locale = Locale.US

    fun clock(context: Context, t: Double): String =
        SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", locale).format(Date((t * 1000).toLong()))
    fun seconds(context: Context, t: Double): String =
        SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "HH:mm:ss" else "h:mm:ss a", locale).format(Date((t * 1000).toLong()))

    fun day(t: Double): String {
        val then = Calendar.getInstance().apply { timeInMillis = (t * 1000).toLong() }
        val today = Calendar.getInstance()
        fun same(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        if (same(then, today)) return "Today"
        today.add(Calendar.DAY_OF_YEAR, -1)
        if (same(then, today)) return "Yesterday"
        return SimpleDateFormat("EEEE, MMM d", locale).format(then.time)
    }

    fun minutes(seconds: Double): String {
        val m = (seconds / 60).roundToLong()
        return when {
            seconds < 60 -> "${seconds.roundToLong()} s"
            m < 60 -> "$m min"
            else -> "${m / 60} h %02d min".format(m % 60)
        }
    }

    fun miles(mi: Double): String = if (mi < 10) "%.1f mi".format(mi) else "%.0f mi".format(mi)

    fun bytes(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "%.0f KB".format(n / 1024.0)
        else -> "%.1f MB".format(n / 1048576.0)
    }

    /** A map's size: whole megabytes past ten. */
    fun megabytes(n: Long): String = (n / 1048576.0).let { if (it < 10) "%.1f MB".format(it) else "%.0f MB".format(it) }

    fun count(n: Long): String = "%,d".format(locale, n)
}
