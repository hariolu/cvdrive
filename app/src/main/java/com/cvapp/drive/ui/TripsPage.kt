package com.cvapp.drive.ui

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.trip.OPEN
import com.cvapp.drive.trip.SEALED
import com.cvapp.drive.trip.SYNCED
import com.cvapp.drive.trip.now
import org.json.JSONObject

/*
 * Every trip on the phone, newest first, by day; with more than one vehicle, chips above
 * the list show one vehicle's trips or all. A trip opens to its route, player and charts.
 */
class TripsPage(host: Host) : Page(host) {
    private lateinit var list: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var chips: LinearLayout
    private var shown = ""

    override fun build(): View {
        subtitle = ui.text(14f, "muted", ui.regular, "")
        val (scroll, column) = ui.page("Trips", subtitle)
        chips = ui.vertical()
        column.addView(chips, ui.gap(14))
        list = ui.vertical()
        column.addView(list)
        fill(force = true)
        return scroll
    }

    override fun tick(n: Long) {
        if (n % 8 == 0L) fill(force = false)
    }

    private fun fill(force: Boolean) {
        val prefs = context.drive.prefs
        val vehicles = prefs.vehicles
        if (filter != null && vehicles.none { it.id == filter }) filter = null
        val all = context.drive.store.trips()
        val trips = if (filter == null) all else all.filter { prefs.vehicleOf(it).id == filter }
        // Rebuilt only when something changed, so a finger on the list is never disturbed.
        val key = trips.joinToString { it.optString("id") + it.optString("state") } + "|$filter|" + vehicles.joinToString { it.id + it.title }
        if (!force && key == shown) return
        shown = key
        chips.removeAllViews()
        if (vehicles.size > 1) {
            val choices = listOf<Pair<String?, String>>(null to "All") + vehicles.map { it.id to it.short }
            val row = ui.horizontal()
            for ((id, label) in choices) row.addView(ui.sub(label, on = id == filter) {
                filter = id
                fill(force = true)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (row.childCount > 0) marginStart = ui.dp(8)
            })
            chips.addView(android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }
        list.removeAllViews()
        val sealed = trips.filter { it.optString("state") != OPEN }
        val miles = sealed.sumOf { it.optDouble("distance_mi", 0.0) }
        val waiting = trips.count { it.optString("state") == SEALED }
        subtitle.text = when {
            trips.isEmpty() -> ""
            else -> (if (trips.size == 1) "1 trip" else "${trips.size} trips") + " · ${Fmt.miles(miles)}" + if (waiting > 0) " · $waiting not uploaded" else ""
        }
        if (trips.isEmpty()) {
            val card = ui.card()
            val (row, _, _) = ui.row(R.drawable.ic_mdi_car_side, "No trips yet",
                "Recording starts when the engine starts with the OBD adapter connected, and ends 10 minutes after it stops.")
            card.addView(row)
            list.addView(card, ui.gap(16))
            Bubble.paint(list, Look.current)
            return
        }
        var day = ""
        for (trip in trips) {
            val started = trip.optDouble("started", trip.optDouble("sealed_at", now()))
            val d = Fmt.day(started)
            if (d != day) {
                day = d
                list.addView(ui.section(d))
            }
            list.addView(card(trip, started), ui.gap(8))
        }
        Bubble.paint(list, Look.current)
    }

    companion object {
        /** The vehicle whose trips are shown, null for all; kept while the app runs. */
        private var filter: String? = null
    }

    private fun card(trip: JSONObject, started: Double): View {
        val id = trip.optString("id")
        val state = trip.optString("state")
        val open = state == OPEN
        val card = ui.horizontal("card").apply {
            setPadding(ui.dp(10), ui.dp(10), ui.dp(14), ui.dp(10))
            isClickable = true
            setOnClickListener { host.push(TripPage(host, id)) }
        }
        card.addView(ui.icon(if (open) R.drawable.ic_mdi_record_circle_outline else R.drawable.ic_mdi_map_marker_path, on = open))
        val words = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
        val ended = trip.optDouble("ended", Double.NaN)
        val title = Fmt.clock(context, started) + if (!ended.isNaN()) " – " + Fmt.clock(context, ended) else ""
        words.addView(ui.oneLine(ui.text(15.5f, "text", ui.semibold, title)))
        val line = buildList {
            // With more than one vehicle and all of them shown, whose trip it was.
            val prefs = context.drive.prefs
            val whose = prefs.vehicles.size > 1 && filter == null
            if (whose) add(prefs.vehicleOf(trip).short)
            if (open) { add("In progress"); return@buildList }
            add(Fmt.miles(trip.optDouble("distance_mi", 0.0)))
            if (!ended.isNaN()) add(Fmt.minutes(ended - started))
            val top = trip.optDouble("top_mph", 0.0)
            if (top > 0 && !whose) add("top %.0f mph".format(top))
        }.joinToString(" · ")
        words.addView(ui.oneLine(ui.text(13.5f, "muted", ui.regular, line)), ui.lp().apply { topMargin = ui.dp(4) })
        card.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val where = when (state) {
            OPEN -> "Recording"
            SEALED -> "Not uploaded"
            SYNCED -> "Uploaded"
            else -> state
        }
        card.addView(ui.text(12.5f, if (state == SYNCED) "faint" else "accent", ui.semibold, where))
        return card
    }
}
