package com.cvapp.drive.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.cvapp.drive.LauncherIcon
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.house.SyncJob
import com.cvapp.drive.trip.OPEN
import com.cvapp.drive.trip.SEALED
import com.cvapp.drive.trip.SYNCED
import com.cvapp.drive.trip.TripData
import com.cvapp.drive.trip.TripEvent
import com.cvapp.drive.trip.TripFacts
import org.json.JSONObject
import kotlin.concurrent.thread

/*
 * One trip read back from its file: the summary, the route coloured by speed, what
 * the engine did, the charts by the parts of the car on one time axis, the events,
 * the file itself. A finger
 * on any chart or on the route moves one cursor through all of them.
 */
class TripPage(host: Host, private val id: String) : Page(host) {
    private lateinit var column: LinearLayout
    private lateinit var body: LinearLayout
    private val cursor = CursorBus()
    private var map: TripMap? = null
    private var closed = false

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

    override fun gone() {
        map?.destroy()
        map = null
        closed = true
    }

    private fun load() {
        closed = false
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
                if (closed || (!body.isAttachedToWindow && body.parent == null)) return@runOnUiThread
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
        val track = data.track
        val onMap = track.size >= 2 && context.drive.maps.covers(
            (0 until track.size step maxOf(1, track.size / 24)).map { doubleArrayOf(track.lon[it], track.lat[it]) })
        map?.destroy()
        map = null
        if (onMap) {
            val m = TripMap(context, track, cursor)
            map = m
            routeCard.addView(m)
        } else {
            routeCard.addView(RouteView(context).apply { set(track); this.cursor = this@TripPage.cursor })
        }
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
        if (onMap) routeCard.addView(ui.text(11f, "faint", ui.regular, "© OpenStreetMap contributors"), ui.gap(4))
        else if (track.size >= 2) routeCard.addView(ui.text(12.5f, "faint", ui.regular,
            "No map of this state on the phone: Settings → Maps downloads one."), ui.gap(4))
        val readout = ui.text(13.5f, "muted", ui.regular, "Touch the route or a chart to see that moment")
        routeCard.addView(readout, ui.gap(8))
        body.addView(routeCard, ui.gap(6))
        cursor.listen { at -> readout.text = if (at == null) "" else moment(data, at) }

        engineCard(data)

        // The charts by the parts of the car: the ones that tell the drive at once, the rest of
        // each part behind a button. What only names the car or counts up is not drawn.
        val parts = Channels.grouped(data.channels.filterValues { it.size >= 2 }.keys).filterKeys { it != Group.CAR }
        if (parts.isEmpty()) body.addView(ui.text(13.5f, "muted", ui.regular, "No readings in this trip"), ui.gap(16))
        for ((group, channels) in parts) {
            body.addView(ui.section(group.label, group.icon))
            val (main, more) = channels.partition { it.main }
            for (c in main) body.addView(chartCard(data, c), ui.gap(8))
            if (more.isEmpty()) continue
            val rest = ui.vertical()
            lateinit var button: TextView
            val closed = "${more.size} ${if (main.isEmpty()) "charts" else "more"}: " +
                more.take(3).joinToString(", ") { it.label } + (if (more.size > 3) "…" else "")
            button = ui.sub(closed, R.drawable.ic_mdi_chart_line) {
                if (rest.childCount == 0) {
                    for (c in more) rest.addView(chartCard(data, c), ui.gap(8))
                    Bubble.paint(rest, Look.current)
                    button.text = "Show less"
                } else {
                    rest.removeAllViews()
                    button.text = closed
                }
            }.apply { ellipsize = android.text.TextUtils.TruncateAt.END }
            body.addView(button, ui.gap(8))
            body.addView(rest)
        }

        // What happened.
        if (data.events.isNotEmpty()) {
            body.addView(ui.section("Events", R.drawable.ic_mdi_flag_checkered))
            val card = ui.card()
            // The engine said to be off as the key is turned is not news.
            val events = data.events.filterIndexed { i, e ->
                !(e.kind == "engine" && e.detail == "off" && data.events.getOrNull(i - 1)?.let { it.kind == "ignition" && it.detail == "on" } == true) }
            for (e in events.take(200)) {
                val r = ui.horizontal().apply { setPadding(0, ui.dp(5), 0, ui.dp(5)) }
                r.addView(ui.text(12.5f, "faint", ui.mono, Fmt.seconds(context, e.t)),
                    LinearLayout.LayoutParams(ui.dp(94), ViewGroup.LayoutParams.WRAP_CONTENT))
                r.addView(ui.text(13.5f, "text", ui.regular, words(e)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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
                    LauncherIcon.refresh(context)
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

    /** An event as a person would say it; the file keeps it in full. */
    private fun words(e: TripEvent): String = when (e.kind) {
        "ignition" -> "Key ${e.detail}"
        "engine" -> if (e.detail == "on") "Engine started" else "Engine stopped"
        "obd-connected" -> runCatching { JSONObject(e.detail).let { "ECU answered, ${it.getJSONArray("supported").length()} readings" } }.getOrDefault("ECU answered")
        "inventory" -> "Everything read once, ${e.detail}"
        "trouble-codes" -> Regex("[PCBU][0-9A-F]{4}").findAll(e.detail).map { it.value }.distinct().joinToString(", ")
            .let { if (it.isEmpty()) "No trouble codes" else "Trouble codes: $it" }
        else -> e.kind.replace('-', ' ').replaceFirstChar { it.uppercase() } + if (e.detail.isEmpty()) "" else ": ${e.detail}"
    }

    private fun chartCard(data: TripData, c: Channel): View {
        val series = data.channels.getValue(c.name)
        val card = ui.card()
        val head = ui.horizontal()
        head.addView(ui.icon(c.icon, size = 30))
        head.addView(ui.oneLine(ui.text(15f, "text", ui.semibold, c.label)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(10) })
        head.addView(ui.text(12.5f, "muted", ui.regular, "${c.format(series.min)} – ${c.withUnit(series.max)}"))
        card.addView(head)
        card.addView(ChartView(context, ui.medium).apply {
            unit = c.unit
            decimals = c.decimals
            fromZero = c.name in setOf("speed", "rpm", "engine_load", "throttle", "maf", "absolute_load", "pedal_d")
            window = data.start to data.end
            this.cursor = this@TripPage.cursor
            set(series.t, series.v)
        }, ui.gap(8))
        return card
    }

    /** What the trip says of the engine, in words. */
    private fun engineCard(data: TripData) {
        val f = TripFacts(data)
        if (f.starts == 0) return
        val lines = listOfNotNull(
            "Engine ran" to Fmt.minutes(f.engineSeconds) + if (f.starts > 1) ", ${f.starts} starts" else "",
            f.coolantAtStart?.let { at ->
                "Warm-up" to when {
                    !f.cold -> "Started warm, %.0f °F".format(at)
                    f.warmSeconds != null -> "%.0f °F to %.0f °F in %s".format(at, TripFacts.WARM_F, Fmt.minutes(f.warmSeconds))
                    else -> "From %.0f °F, never got to %.0f °F".format(at, TripFacts.WARM_F)
                }
            },
            f.coolantTop?.let { "Hottest coolant" to "%.0f °F".format(it) },
            if (f.fuelStart != null && f.fuelEnd != null)
                "Fuel level" to "%.0f %% to %.0f %%".format(f.fuelStart, f.fuelEnd) + (if (f.filled) ", filled up" else "") else null,
            f.chargeVolts?.let { "Charging" to "%.1f V".format(it) },
            f.restVolts?.let { "Battery before the start" to "%.1f V".format(it) + (f.crankVolts?.let { c -> ", down to %.1f V".format(c) } ?: "") },
            f.outside?.let { "Outside" to "%.0f °F".format(it) },
            data.channels["distance_since_clear"]?.v?.lastOrNull()?.let { "Codes last cleared" to Channels.words("distance_since_clear", it) + " ago" },
        )
        body.addView(ui.section("Engine", R.drawable.ic_mdi_engine_outline))
        val card = ui.card()
        for ((k, v) in lines) {
            val r = ui.horizontal().apply { setPadding(0, ui.dp(5), 0, ui.dp(5)) }
            r.addView(ui.text(13.5f, "muted", ui.regular, k))
            r.addView(ui.text(13.5f, "text", ui.medium, v).apply { gravity = Gravity.END },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(14) })
            card.addView(r)
        }
        body.addView(card, ui.gap(6))
    }

    private fun moment(data: TripData, at: Double): String = buildList {
        add(Fmt.seconds(context, at))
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
