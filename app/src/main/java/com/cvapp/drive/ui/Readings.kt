package com.cvapp.drive.ui

import android.app.Dialog
import com.cvapp.drive.trip.Live

/** Choosing a reading to show: for the Drive tab's dials and tiles and the night view's figures. */
object Readings {
    /**
     * The readings there are, by their parts, in a sheet. [shown] are marked so; [instead] is the one
     * to be replaced, or null when one is added; [note] says what becomes of one shown elsewhere.
     */
    fun pick(host: Host, live: Live, shown: List<String>, instead: String?, note: String?, chosen: (String) -> Unit) {
        val ui = host.ui
        val offered = (Channels.names + live.names()).toSet() - (if (instead == null) shown.toSet() else setOf(instead))
        lateinit var dialog: Dialog
        dialog = ui.sheet(host.activity, if (instead == null) "Add a reading" else "Instead of ${Channels.of(instead).label}") { column ->
            if (note != null) column.addView(ui.text(13f, "muted", ui.regular, note), ui.gap(6))
            for ((group, channels) in Channels.grouped(offered)) {
                column.addView(ui.section(group.label, group.icon))
                val card = ui.card()
                for (c in channels) {
                    val value = c.withUnit(live.now(c.name, Live.freshFor(c.name)))
                    card.addView(ui.row(c.icon, c.label, if (c.name in shown) "$value · shown" else value) {
                        dialog.dismiss()
                        chosen(c.name)
                    }.first)
                }
                column.addView(card, ui.gap(6))
            }
        }
    }
}
