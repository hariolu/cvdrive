package com.cvapp.drive.alert

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import com.cvapp.drive.HomeActivity
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.ui.Look

/*
 * CVDrive's sounding notifications, on two channels besides the quiet one of the
 * recording: Warnings, with the sensor alert, and Notices, with the plain sound.
 * Android keeps the sound a channel was made with, so a new sound needs a new
 * channel id; the sound is named by its file, never by its resource number, which
 * may change from one build to the next.
 *
 * Warnings sound as alarms: an engine running hot is heard on a phone set to vibrate,
 * and through Do Not Disturb unless it is set to let no alarms through.
 */
object Notify {
    const val CHANNEL_WARNINGS = "warnings"
    const val CHANNEL_NOTICES = "notices"
    /** The panel's red, for a warning's colour in the shade. */
    private const val RED = 0xFFF48B8B.toInt()

    private const val ID_LINK = 20
    private const val ID_TRIP = 21
    private const val ID_SENT = 22
    private const val ID_TEST = 23
    private const val ID_CODES = 30
    private fun idOf(rule: Rule) = 31 + rule.ordinal
    /** A link that comes and goes rings at most once in this long each way (and back after a loss that rang); the text follows quietly. */
    private const val LINK_QUIET_MS = 5 * 60_000L
    private var connectedRang: Long? = null
    private var lostRang: Long? = null

    /** What the screen opens on a tap: a reading's chart, or the Engine tab. */
    const val EXTRA_OPEN = "com.cvapp.drive.OPEN"
    const val OPEN_ENGINE = "engine"

    /** The kinds of notice, with their defaults: the house tells of a trip it has taken itself. */
    enum class Notice(val key: String, val title: String, val line: String, val default: Boolean) {
        CONNECTED("connected", "Connected", "The vehicle connects and recording starts", true),
        LOST("lost", "Disconnected while driving", "The OBD adapter drops while the engine runs", true),
        SAVED("saved", "Trip saved", "A trip ends, 10 minutes after the engine stops", true),
        SENT("sent", "Trips uploaded", "Trips are uploaded to Car Trips at home", false),
    }

    fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        fun sound(raw: Int) = Uri.parse("android.resource://${context.packageName}/raw/" + context.resources.getResourceEntryName(raw))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_WARNINGS, "Vehicle alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "High coolant temperature, battery not charging, low fuel, new trouble codes"
            setSound(sound(R.raw.alert), AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 120, 250)
        })
        nm.createNotificationChannel(NotificationChannel(CHANNEL_NOTICES, "Connection and trips", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Connected, disconnected while driving, trip saved, trips uploaded"
            setSound(sound(R.raw.notice), AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
        })
    }

    private enum class Sound { RING, QUIET }

    private fun post(context: Context, id: Int, channel: String, title: String, text: String, sound: Sound,
                     open: String? = null, timeoutMs: Long = 0) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val intent = Intent(context, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (open != null) intent.putExtra(EXTRA_OPEN, open)
        val tap = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_drive)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setColor(if (channel == CHANNEL_WARNINGS) RED else Look.current.accent)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setShowWhen(true)
        // Quiet as NotificationCompat makes it: a member of a group whose summary alone may sound, and it has none.
        if (sound == Sound.QUIET) builder.setGroup("silent").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        if (timeoutMs > 0) builder.setTimeoutAfter(timeoutMs)
        context.getSystemService(NotificationManager::class.java).notify(id, builder.build())
    }

    private fun cancel(context: Context, id: Int) = context.getSystemService(NotificationManager::class.java).cancel(id)

    // Warnings.

    /** A rule rose, got worse, fell or paused: the notification says so, ringing only for the first two. */
    fun warning(context: Context, c: Change) {
        val r = c.rule
        val (title, text) = when (c.kind) {
            Kind.RISE, Kind.RETURN -> r.title to "${r.reading} ${r.format(c.value)} · limit ${r.format(c.line)}"
            Kind.WORSE -> r.title to "${r.reading} ${r.format(c.value)} and ${if (r.above) "rising" else "falling"} · limit ${r.format(c.line)}"
            Kind.FALL -> r.fallen to "${r.reading} ${r.format(c.value)} · ${worst(c)}"
            Kind.PAUSE -> r.title to "${worst(c)} · no data, engine off"
        }
        post(context, idOf(r), CHANNEL_WARNINGS, title, text, if (c.rings) Sound.RING else Sound.QUIET, r.channel)
    }

    private fun worst(c: Change) = (if (c.rule.above) "peak " else "lowest ") + c.rule.format(c.worst)

    /** A standing warning follows its reading, quietly. */
    fun standing(context: Context, rule: Rule, now: Double, worst: Double, line: Double) {
        val worstWord = if (rule.above) "peak" else "lowest"
        post(context, idOf(rule), CHANNEL_WARNINGS, rule.title,
            "${rule.reading} ${rule.format(now)} · limit ${rule.format(line)} · $worstWord ${rule.format(worst)}",
            Sound.QUIET, rule.channel)
    }

    fun clear(context: Context, rule: Rule) = cancel(context, idOf(rule))

    fun codes(context: Context, codes: List<String>) = post(context, ID_CODES, CHANNEL_WARNINGS,
        if (codes.size == 1) "Check engine: ${codes[0]}" else "Check engine: ${codes.size} new codes",
        (if (codes.size == 1) "New trouble code " else "New trouble codes ") + codes.joinToString(", ") + ". Tap for diagnostics.",
        Sound.RING, OPEN_ENGINE)

    // Notices.

    private fun on(context: Context, notice: Notice) = context.drive.prefs.notice(notice)

    @Synchronized
    private fun ring(last: Long?): Boolean = last == null || SystemClock.elapsedRealtime() - last > LINK_QUIET_MS

    /** The ECU answers: recording. One notification with [lost], which it replaces, gone after a minute. */
    @Synchronized
    fun connected(context: Context, newTrip: Boolean) {
        if (!on(context, Notice.CONNECTED)) return cancel(context, ID_LINK)
        // Back after a loss that rang rings too: the driver heard one and listens for the other.
        val lostSince = lostRang?.let { lost -> connectedRang == null || lost > connectedRang!! } == true
        val loud = ring(connectedRang) || lostSince
        if (loud) connectedRang = SystemClock.elapsedRealtime()
        post(context, ID_LINK, CHANNEL_NOTICES, "Connected to ${context.drive.prefs.current.title}",
            if (newTrip) "Recording a new trip." else "Recording resumed.",
            if (loud) Sound.RING else Sound.QUIET, timeoutMs = 60_000)
    }

    @Synchronized
    fun lost(context: Context) {
        if (!on(context, Notice.LOST)) return
        val loud = ring(lostRang)
        if (loud) lostRang = SystemClock.elapsedRealtime()
        post(context, ID_LINK, CHANNEL_NOTICES, "OBD adapter disconnected",
            "Recording paused. Reconnecting…", if (loud) Sound.RING else Sound.QUIET)
    }

    /** The trip is closed: what was said about the link is over with it. */
    fun saved(context: Context, miles: Double, seconds: Double) {
        cancel(context, ID_LINK)
        if (!on(context, Notice.SAVED) || miles < 0.1) return
        val time = maxOf(1L, Math.round(seconds / 60)).let { if (it < 60) "$it min" else "${it / 60} h %02d min".format(it % 60) }
        post(context, ID_TRIP, CHANNEL_NOTICES, "Trip saved",
            (if (miles < 10) "%.1f mi".format(miles) else "%.0f mi".format(miles)) + " · $time", Sound.RING)
    }

    fun sent(context: Context, trips: Int) {
        if (!on(context, Notice.SENT) || trips <= 0) return
        post(context, ID_SENT, CHANNEL_NOTICES, "Trips uploaded",
            if (trips == 1) "1 trip uploaded to Car Trips." else "$trips trips uploaded to Car Trips.", Sound.RING)
    }

    /** Settings' buttons: hear each sound as it will come. */
    fun test(context: Context, warning: Boolean) {
        if (warning) post(context, ID_TEST, CHANNEL_WARNINGS, "High coolant temperature (test)", "Coolant 232 °F · limit 230 °F", Sound.RING, "coolant_temp")
        else post(context, ID_TEST, CHANNEL_NOTICES, "Connected (test)", "Recording a new trip.", Sound.RING)
    }
}
