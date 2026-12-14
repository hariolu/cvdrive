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

/* Every trip on the phone, newest first, by day. A trip opens to its charts and route. */
class TripsPage(host: Host) : Page(host) {
    private lateinit var list: LinearLayout
    private lateinit var subtitle: TextView
    private var shown = ""

    override fun build(): View {
        subtitle = ui.text(14f, "muted", ui.regular, "")
        val (scroll, column) = ui.page("Trips", subtitle)
        list = ui.vertical()
        column.addView(list)
        fill(force = true)
        return scroll
    }

    override fun tick(n: Long) {
        if (n % 8 == 0L) fill(force = false)
    }

    private fun fill(force: Boolean) {
        val trips = context.drive.store.trips()
        // Rebuilt only when something changed, so a finger on the list is never disturbed.
        val key = trips.joinToString { it.optString("id") + it.optString("state") }
        if (!force && key == shown) return
        shown = key
        list.removeAllViews()
        val sealed = trips.filter { it.optString("state") != OPEN }
        val miles = sealed.sumOf { it.optDouble("distance_mi", 0.0) }
        val waiting = trips.count { it.optString("state") == SEALED }
        subtitle.text = when {
            trips.isEmpty() -> "None yet"
            else -> "${trips.size} on the phone · ${Fmt.miles(miles)}" + if (waiting > 0) " · $waiting waiting for the house" else ""
        }
        if (trips.isEmpty()) {
            val card = ui.card()
            val (row, _, _) = ui.row(R.drawable.ic_mdi_car_side, "No trips yet",
                "A trip opens when the engine starts with the dongle in reach, and closes 10 minutes after it stops.")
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
        val line = if (open) "Recording now" else buildList {
            add(Fmt.miles(trip.optDouble("distance_mi", 0.0)))
            if (!ended.isNaN()) add(Fmt.minutes(ended - started))
            val top = trip.optDouble("top_mph", 0.0)
            if (top > 0) add("top %.0f mph".format(top))
        }.joinToString(" · ")
        words.addView(ui.oneLine(ui.text(13.5f, "muted", ui.regular, line)), ui.lp().apply { topMargin = ui.dp(4) })
        card.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val where = when (state) {
            OPEN -> "Live"
            SEALED -> "On the phone"
            SYNCED -> "At the house"
            else -> state
        }
        card.addView(ui.text(12.5f, if (state == SYNCED) "faint" else "accent", ui.semibold, where))
        return card
    }
}
