package com.cvapp.drive.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.DriveService
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.trip.DriveState
import com.cvapp.drive.trip.Live
import com.cvapp.drive.trip.now

/*
 * The drive as it happens: the dongle and the trip at the top, speed and engine
 * speed large, a chart of the last two minutes, the trip computer, and a tile for
 * each reading that matters while driving. A tile opens its last ten minutes.
 */
class LivePage(host: Host) : Page(host) {
    private val recorder get() = context.drive.recorder
    private val live: Live get() = recorder.live

    private lateinit var statusIcon: android.widget.ImageView
    private lateinit var statusName: TextView
    private lateinit var statusLine: TextView
    private lateinit var action: TextView
    private lateinit var speed: TextView
    private lateinit var rpm: TextView
    private lateinit var facts: TextView
    private lateinit var chart: ChartView
    private val chartPicks = mutableListOf<Pair<String, TextView>>()
    private var chartChannel = "speed"
    private val tiles = mutableListOf<Pair<String, TextView>>()
    private val tripTiles = mutableMapOf<String, TextView>()
    private var shownAction = ""
    private var tripStarted: Pair<String, Double>? = null

    override fun build(): View {
        val (scroll, column) = ui.page("Drive")

        // The dongle and what it is doing, with the one button that matters.
        val status = ui.horizontal("card").apply { setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10)) }
        statusIcon = ui.icon(R.drawable.ic_mdi_bluetooth, size = 44)
        status.addView(statusIcon)
        val words = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
        statusName = ui.oneLine(ui.text(16f, "text", ui.semibold, "Dongle"))
        statusLine = ui.text(13.5f, "muted", ui.regular, "")
        words.addView(statusName)
        words.addView(statusLine, ui.lp().apply { topMargin = ui.dp(4) })
        status.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        action = ui.sub("Connect", on = true) { press() }
        status.addView(action)
        column.addView(status, ui.gap(16))

        // Speed and engine speed, large.
        val hero = ui.card()
        val numbers = ui.horizontal()
        fun big(unit: String): TextView {
            val box = ui.vertical()
            val value = ui.text(60f, "text", ui.display, "–")
            box.addView(value)
            box.addView(ui.text(13f, "muted", ui.medium, unit), ui.lp().apply { topMargin = ui.dp(2) })
            numbers.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return value
        }
        speed = big("mph")
        rpm = big("rpm")
        hero.addView(numbers)
        hero.addView(ui.separator())
        facts = ui.text(13.5f, "muted", ui.regular, "")
        hero.addView(facts)
        column.addView(hero, ui.gap(10))

        // The last two minutes of one channel.
        val chartCard = ui.card()
        val picks = ui.horizontal()
        for ((name, label) in listOf("speed" to "Speed", "rpm" to "RPM", "engine_load" to "Load", "pedal_d" to "Gas pedal",
            "coolant_temp" to "Coolant", "maf" to "Air flow", "battery_voltage" to "Battery")) {
            val b = ui.sub(label, on = name == chartChannel) { pickChart(name) }
            picks.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = ui.dp(6)
            })
            chartPicks += name to b
        }
        chartCard.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(picks)
        })
        chart = ChartView(context, ui.medium).apply { fromZero = true }
        chartCard.addView(chart, ui.gap(10))
        column.addView(chartCard, ui.gap(10))
        pickChart(chartChannel)

        // The trip computer.
        column.addView(ui.section("Trip", R.drawable.ic_mdi_map_marker_distance))
        val tripViews = listOf(
            Triple("distance", R.drawable.ic_mdi_map_marker_distance, "Distance"),
            Triple("time", R.drawable.ic_mdi_timer_outline, "Time"),
            Triple("fuel", R.drawable.ic_mdi_gas_station, "Fuel used"),
            Triple("mpg", R.drawable.ic_mdi_leaf, "Economy"),
            Triple("top", R.drawable.ic_mdi_speedometer_medium, "Top speed"),
            Triple("gps", R.drawable.ic_mdi_crosshairs_gps, "GPS"),
        ).map { (key, icon, name) ->
            val (card, value) = ui.tile(icon, name)
            tripTiles[key] = value
            card
        }
        column.addView(ui.grid(tripViews), ui.gap(6))

        // A tile for every reading that matters while driving.
        column.addView(ui.section("Engine", R.drawable.ic_mdi_engine_outline))
        val names = listOf("coolant_temp", "intake_temp", "battery_voltage", "fuel_level", "throttle", "engine_load",
            "maf", "timing_advance", "mpg_instant", "ambient_temp", "short_fuel_trim_1", "short_fuel_trim_2")
        val cards = names.map { name ->
            val c = Channels.of(name)
            val (card, value) = ui.tile(c.icon, c.label) { LiveSheet.open(host, name) }
            tiles += name to value
            card
        }
        column.addView(ui.grid(cards), ui.gap(6))
        tick(0)
        return scroll
    }

    private fun pickChart(name: String) {
        chartChannel = name
        val c = Channels.of(name)
        chart.unit = c.unit
        chart.decimals = c.decimals
        chart.fromZero = name in setOf("speed", "rpm", "engine_load", "pedal_d", "maf")
        for ((n, b) in chartPicks) {
            b.tag = if (n == name) "sub-on" else "sub"
            Bubble.paint(b, Look.current)
        }
        drawChart()
    }

    private fun drawChart() {
        val t = now()
        val (times, values) = live.history(chartChannel, 120.0) ?: (DoubleArray(0) to DoubleArray(0))
        chart.window = t - 120 to t
        chart.set(times, values)
    }

    /** Nearby devices not yet allowed: nothing can reach a Bluetooth dongle until it is. */
    private fun blocked(): Boolean = context.drive.prefs.dongleKind != "tcp" &&
        context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun press() {
        val s = recorder.state.value
        if (blocked()) {
            host.askPermissions()
            return
        }
        if (s.dongle == "idle" || s.dongle == "error") {
            if (context.drive.prefs.dongleAddress == null && context.drive.prefs.dongleKind != "tcp") {
                host.pair(false)
                return
            }
            DriveService.send(context, DriveService.ACTION_START)
        } else {
            DriveService.send(context, DriveService.ACTION_STOP)
        }
    }

    override fun tick(n: Long) {
        val s = recorder.state.value
        val prefs = context.drive.prefs
        val tcp = prefs.dongleKind == "tcp"
        statusName.text = if (tcp) "Test dongle" else prefs.dongleName.ifEmpty { if (prefs.dongleAddress == null) "No dongle" else "Dongle" }
        statusLine.text = statusText(s)
        val connected = s.dongle == "connected" || s.dongle == "no-ecu"
        val iconRes = when {
            s.tripId != null -> R.drawable.ic_mdi_record_circle_outline
            connected -> R.drawable.ic_mdi_bluetooth_connect
            s.dongle == "error" -> R.drawable.ic_mdi_bluetooth_off
            else -> R.drawable.ic_mdi_bluetooth
        }
        statusIcon.setImageResource(iconRes)
        val iconTag = if (connected || s.tripId != null) "icon-on" else "icon"
        if (statusIcon.tag != iconTag) { statusIcon.tag = iconTag; Bubble.paint(statusIcon, Look.current) }
        val wanted = when {
            blocked() -> "Allow"
            s.dongle == "idle" || s.dongle == "error" -> if (prefs.dongleAddress == null && !tcp) "Pair" else "Connect"
            else -> "Stop"
        }
        if (wanted != shownAction) {
            shownAction = wanted
            action.text = wanted
            action.tag = if (wanted == "Stop") "sub" else "sub-on"
            Bubble.paint(action, Look.current)
        }

        speed.text = live.now("speed", 5.0)?.let { "%.0f".format(it) } ?: "–"
        rpm.text = live.now("rpm", 5.0)?.let { "%,.0f".format(it) } ?: "–"
        facts.text = buildList {
            add("Battery " + Channels.of("battery_voltage").withUnit(live.now("battery_voltage", 60.0)))
            s.readsPerS?.let { add("%.1f readings a second".format(it)) }
        }.joinToString("  ·  ")

        if (n % 2 == 0L) drawChart()
        for ((name, view) in tiles) {
            val c = Channels.of(name)
            view.text = c.withUnit(live.now(name, 30.0))
        }
        val trip = s.tripId
        if (trip != null && tripStarted?.first != trip) {
            tripStarted = trip to (context.drive.store.readState(trip)?.optDouble("started", now()) ?: now())
        }
        tripTiles["distance"]?.text = if (trip == null) "—" else Fmt.miles(live.distanceMi)
        tripTiles["time"]?.text = tripStarted?.takeIf { trip != null }?.let { Fmt.minutes(now() - it.second) } ?: "—"
        tripTiles["fuel"]?.text = if (trip == null) "—" else "%.2f gal".format(live.gallons)
        tripTiles["mpg"]?.text = live.averageMpg?.takeIf { trip != null }?.let { "%.1f mpg".format(it) } ?: "—"
        tripTiles["top"]?.text = if (trip == null) "—" else "%.0f mph".format(live.topMph)
        tripTiles["gps"]?.text = when {
            trip == null -> "Off"
            s.gpsFix -> "Fix"
            else -> "Searching"
        }
    }

    private fun statusText(s: DriveState): String {
        val prefs = context.drive.prefs
        return when {
            blocked() -> "Allow Nearby devices so CVDrive can reach the dongle"
            s.tripId != null && s.holding -> "Engine off · the trip stays open 10 min"
            s.tripId != null -> "Recording"
            s.dongle == "connected" -> "The ECU answers"
            s.dongle == "no-ecu" -> "Connected · waiting for the ignition"
            s.dongle == "connecting" -> "Connecting…"
            s.dongle == "looking" -> "Not in reach · looking for it"
            s.dongle == "error" -> s.detail.ifEmpty { "Could not connect" }
            prefs.dongleAddress == null && prefs.dongleKind != "tcp" -> "Not paired yet"
            else -> "Wakes by itself when the dongle is in reach"
        }
    }
}

/** A reading's last ten minutes in a pop-up, moving while it is open. */
object LiveSheet {
    fun open(host: Host, name: String) {
        val ui = host.ui
        val live = host.activity.drive.recorder.live
        val c = Channels.of(name)
        lateinit var chart: ChartView
        lateinit var nowV: TextView
        lateinit var low: TextView
        lateinit var high: TextView
        val dialog = ui.sheet(host.activity, c.label) { column ->
            val row = ui.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            fun stat(label: String): TextView {
                val box = ui.vertical()
                box.addView(ui.text(12f, "muted", ui.medium, label))
                val v = ui.text(20f, "text", ui.semibold, "—")
                box.addView(v, ui.lp().apply { topMargin = ui.dp(3) })
                row.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                return v
            }
            nowV = stat("Now")
            low = stat("Low, 10 min")
            high = stat("High, 10 min")
            column.addView(row, ui.gap(14))
            chart = ChartView(host.activity, ui.medium).apply {
                unit = c.unit
                decimals = c.decimals
            }
            column.addView(chart, ui.lp(height = ui.dp(220)).apply { topMargin = ui.dp(14) })
        }
        fun draw() {
            val t = now()
            val (times, values) = live.history(name, Live.KEEP_S) ?: (DoubleArray(0) to DoubleArray(0))
            chart.window = t - Live.KEEP_S to t
            chart.set(times, values)
            nowV.text = c.withUnit(live.now(name, 30.0))
            low.text = c.withUnit(values.minOrNull())
            high.text = c.withUnit(values.maxOrNull())
        }
        draw()
        var n = 0
        val stop = host.every { if (n++ % 2 == 0) draw() }
        dialog.setOnDismissListener { stop() }
    }
}
