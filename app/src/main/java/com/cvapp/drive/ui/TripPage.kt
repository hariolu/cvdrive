package com.cvapp.drive.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.house.SyncJob
import com.cvapp.drive.trip.OPEN
import com.cvapp.drive.trip.SEALED
import com.cvapp.drive.trip.SYNCED
import com.cvapp.drive.trip.TripData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/*
 * One trip read back from its file: the summary, the route coloured by speed, a
 * chart for every channel on one time axis, the events, the file itself. A finger
 * on any chart or on the route moves one cursor through all of them.
 */
class TripPage(host: Host, private val id: String) : Page(host) {
    private lateinit var column: LinearLayout
    private lateinit var body: LinearLayout
    private val cursor = CursorBus()
    private val seconds = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun build(): View {
        val state = context.drive.store.readState(id)
        val started = state?.optDouble("started", Double.NaN) ?: Double.NaN
        val title = if (started.isNaN()) "Trip" else Fmt.day(started)
        val ended = state?.optDouble("ended", Double.NaN) ?: Double.NaN
        val sub = buildString {
            if (!started.isNaN()) append(Fmt.clock(context, started))
            if (!ended.isNaN()) append(" – ").append(Fmt.clock(context, ended))
            append(" · ").append(when (state?.optString("state")) {
                OPEN -> "recording now"
                SEALED -> "on the phone, waiting for the house"
                SYNCED -> "at the house"
                else -> "unknown"
            })
        }
        val (scroll, col) = ui.page(title, ui.text(14f, "muted", ui.regular, sub))
        column = col
        val back = ui.sub("Trips", R.drawable.ic_mdi_chevron_left) { host.back() }
        column.addView(back, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = ui.dp(14)
        })
        body = ui.vertical()
        column.addView(body)
        load()
        return scroll
    }

    private fun load() {
        body.removeAllViews()
        val wait = ui.card().apply { gravity = Gravity.CENTER_HORIZONTAL }
        wait.addView(ProgressBar(context).apply { tag = "spinner"; isIndeterminate = true })
        wait.addView(ui.text(13.5f, "muted", ui.regular, "Reading the trip"), ui.gap(8).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT })
        body.addView(wait, ui.gap(16))
        Bubble.paint(body, Look.current)
        val store = context.drive.store
        thread(name = "cvdrive-read") {
            val result = runCatching { TripData.read(store.dbFile(id), id) }
            host.activity.runOnUiThread {
                if (!body.isAttachedToWindow && body.parent == null) return@runOnUiThread
                result.onSuccess { show(it) }.onFailure { failed(it) }
            }
        }
    }

    private fun failed(e: Throwable) {
        body.removeAllViews()
        val card = ui.card()
        card.addView(ui.row(R.drawable.ic_mdi_alert_outline, "Could not read the trip", e.message ?: e.javaClass.simpleName).first)
        body.addView(card, ui.gap(16))
        Bubble.paint(body, Look.current)
    }

    private fun show(data: TripData) {
        body.removeAllViews()
        val state = context.drive.store.readState(id)
        val open = state?.optString("state") == OPEN

        // The summary.
        val duration = data.end - data.start
        val speed = data.channels["speed"]
        val moving = speed?.v?.filter { it > 2 }
        val tiles = listOf(
            Triple(R.drawable.ic_mdi_map_marker_distance, "Distance", Fmt.miles(data.distanceMi)),
            Triple(R.drawable.ic_mdi_timer_outline, "Time", Fmt.minutes(duration)),
            Triple(R.drawable.ic_mdi_speedometer_medium, "Moving average",
                if (moving.isNullOrEmpty()) "—" else "%.0f mph".format(moving.average())),
            Triple(R.drawable.ic_mdi_speedometer, "Top speed", speed?.let { "%.0f mph".format(it.max) } ?: "—"),
            Triple(R.drawable.ic_mdi_gas_station, "Fuel, estimated", if (data.gallons > 0) "%.2f gal".format(data.gallons) else "—"),
            Triple(R.drawable.ic_mdi_leaf, "Economy", data.mpg?.let { "%.1f mpg".format(it) } ?: "—"),
            Triple(R.drawable.ic_mdi_engine_outline, "Idling", Fmt.minutes(data.idleSeconds)),
            Triple(R.drawable.ic_mdi_car_wrench, "Trouble codes", if (data.codes.isEmpty()) "None" else data.codes.joinToString(" ")),
        ).map { (icon, name, value) ->
            val (card, v) = ui.tile(icon, name)
            v.text = value
            card
        }
        body.addView(ui.grid(tiles), ui.gap(16))

        // The route.
        body.addView(ui.section("Route", R.drawable.ic_mdi_map_marker_path))
        val routeCard = ui.card()
        val route = RouteView(context).apply { set(data.track); this.cursor = this@TripPage.cursor }
        routeCard.addView(route)
        val look = Look.current
        val legend = android.text.SpannableStringBuilder()
        fun dot(colour: Int, word: String) {
            val at = legend.length
            legend.append("●")
            legend.setSpan(android.text.style.ForegroundColorSpan(colour), at, at + 1, 0)
            legend.append(" $word    ")
        }
        dot(look.accent2, "Start")
        dot(look.text, "End")
        legend.append("Brighter is faster")
        routeCard.addView(ui.text(12.5f, "faint", ui.regular).apply { text = legend }, ui.gap(6))
        val readout = ui.text(13.5f, "muted", ui.regular, "Touch the route or a chart to see that moment")
        routeCard.addView(readout, ui.gap(8))
        body.addView(routeCard, ui.gap(6))
        cursor.listen { at -> readout.text = if (at == null) "" else moment(data, at) }

        // A chart for every channel: the ones that tell the drive first.
        body.addView(ui.section("Charts", R.drawable.ic_mdi_chart_line))
        val names = data.channels.filterValues { it.size >= 2 }.keys
        val ordered = Channels.PRIMARY.filter { it in names } +
            names.filter { it !in Channels.PRIMARY }.sortedBy { Channels.of(it).label }
        if (ordered.isEmpty()) body.addView(ui.text(13.5f, "muted", ui.regular, "No readings in this trip"), ui.gap(6))
        for (name in ordered) {
            val series = data.channels.getValue(name)
            val c = Channels.of(name)
            val card = ui.card()
            val head = ui.horizontal()
            head.addView(ui.icon(c.icon, size = 30))
            head.addView(ui.oneLine(ui.text(15f, "text", ui.semibold, c.label)),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(10) })
            head.addView(ui.text(12.5f, "muted", ui.regular, "${c.format(series.min)} – ${c.withUnit(series.max)}"))
            card.addView(head)
            val chart = ChartView(context, ui.medium).apply {
                unit = c.unit
                decimals = c.decimals
                fromZero = name in setOf("speed", "rpm", "engine_load", "throttle", "maf", "absolute_load")
                window = data.start to data.end
                this.cursor = this@TripPage.cursor
                set(series.t, series.v)
            }
            card.addView(chart, ui.gap(8))
            body.addView(card, ui.gap(8))
        }

        // What happened.
        if (data.events.isNotEmpty()) {
            body.addView(ui.section("Events", R.drawable.ic_mdi_flag_checkered))
            val card = ui.card()
            for (e in data.events.take(200)) {
                val r = ui.horizontal().apply { setPadding(0, ui.dp(5), 0, ui.dp(5)) }
                r.addView(ui.text(12.5f, "faint", ui.mono, seconds.format(Date((e.t * 1000).toLong()))),
                    LinearLayout.LayoutParams(ui.dp(70), ViewGroup.LayoutParams.WRAP_CONTENT))
                val what = e.kind.replace('-', ' ').replaceFirstChar { it.uppercase() } + if (e.detail.isEmpty()) "" else ": ${e.detail}"
                r.addView(ui.text(13.5f, "text", ui.regular, what), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(r)
            }
            body.addView(card, ui.gap(6))
        }

        // The file.
        body.addView(ui.section("Trip file", R.drawable.ic_mdi_information_outline))
        val file = ui.card()
        val f = context.drive.store.dbFile(id)
        val facts = listOf(
            "Readings" to Fmt.count(data.sampleCount.toLong()),
            "Channels" to data.channels.size.toString(),
            "GPS points" to Fmt.count(data.track.size.toLong()),
            "Dongle lines kept" to Fmt.count(data.rawCount),
            "Size" to Fmt.bytes(f.length()),
            "Id" to id,
        ) + listOfNotNull(state?.optString("sha256")?.takeIf { it.isNotEmpty() }?.let { "SHA-256" to it.take(16) + "…" })
        for ((k, v) in facts) {
            val r = ui.horizontal().apply { setPadding(0, ui.dp(4), 0, ui.dp(4)) }
            r.addView(ui.text(13.5f, "muted", ui.regular, k), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(ui.text(13.5f, "text", ui.medium, v))
            file.addView(r)
        }
        val buttons = ui.horizontal()
        if (open) {
            buttons.addView(ui.sub("Read again", R.drawable.ic_mdi_refresh) { load() })
        } else {
            if (state?.optString("state") == SEALED && context.drive.prefs.houseKey.isNotEmpty()) {
                // A row of its own: three buttons do not fit across a phone.
                file.addView(ui.sub("Send to the house", R.drawable.ic_mdi_home_assistant, on = true) { send() },
                    ui.gap(10).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT })
            }
            buttons.addView(ui.sub("Copy to Downloads", R.drawable.ic_mdi_download) {
                thread {
                    val res = runCatching { context.drive.store.export(context, id) }
                    host.activity.runOnUiThread {
                        host.toast(res.fold({ "In Downloads/CVDrive: $it" }, { "Not copied: ${it.message}" }))
                    }
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(8) })
            lateinit var delete: TextView
            delete = ui.sub("Delete", R.drawable.ic_mdi_delete_outline) {
                if (delete.tag == "danger-on") {
                    context.drive.store.delete(id)
                    host.toast("Trip deleted")
                    host.back()
                } else {
                    delete.tag = "danger-on"
                    delete.text = "Tap again to delete"
                    Bubble.paint(delete, Look.current)
                }
            }.apply { tag = "danger" }
            buttons.addView(delete)
        }
        file.addView(buttons, ui.gap(10))
        body.addView(file, ui.gap(6))
        Bubble.paint(body, Look.current)
    }

    private fun moment(data: TripData, at: Double): String = buildList {
        add(seconds.format(Date((at * 1000).toLong())))
        for (name in listOf("speed", "rpm", "engine_load", "coolant_temp")) {
            val v = data.channels[name]?.at(at) ?: continue
            add(Channels.of(name).withUnit(v))
        }
    }.joinToString("  ·  ")

    private fun send() {
        host.toast("Sending…")
        thread {
            val left = runCatching { SyncJob.syncAll(context) }.getOrDefault(true)
            host.activity.runOnUiThread {
                host.toast(if (left) "Not sent: is the phone on the home network?" else "Sent to the house")
                if (!left) host.back()
            }
        }
    }
}
