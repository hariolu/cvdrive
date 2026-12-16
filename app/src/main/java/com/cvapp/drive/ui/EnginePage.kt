package com.cvapp.drive.ui

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.trip.PidRow
import java.util.Locale

/*
 * Everything the ECU says: who it is, its trouble
 * codes, and every parameter it answers by the parts of the car, with its value (what
 * it means, where the number says nothing) and the bytes it came in.
 * Read-only: CVDrive never clears a code or sends anything that changes the truck.
 */
class EnginePage(host: Host) : Page(host) {
    private val live get() = context.drive.recorder.live
    private lateinit var subtitle: TextView
    private lateinit var identity: LinearLayout
    private lateinit var codes: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var search: EditText
    private val rows = mutableMapOf<Int, Pair<TextView, TextView>>()
    private var listed: String? = null

    override fun build(): View {
        subtitle = ui.text(14f, "muted", ui.regular, "")
        val (scroll, column) = ui.page("Engine", subtitle)

        identity = ui.card()
        column.addView(identity, ui.gap(16))

        column.addView(ui.section("Trouble codes", R.drawable.ic_mdi_car_wrench))
        codes = ui.card()
        column.addView(codes, ui.gap(6))

        column.addView(ui.section("All data", R.drawable.ic_mdi_format_list_bulleted))
        search = EditText(context).apply {
            tag = "field"
            hint = "Find a reading"
            textSize = 15f
            typeface = ui.regular
            inputType = InputType.TYPE_CLASS_TEXT
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_mdi_magnify, 0, 0, 0)
            compoundDrawablePadding = ui.dp(10)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { listed = null; fill() }
            })
        }
        column.addView(search, ui.gap(6))
        list = ui.vertical()
        column.addView(list)
        tick(0)
        return scroll
    }

    override fun tick(n: Long) {
        if (n % 4 != 0L) return
        val s = context.drive.recorder.state.value
        val count = live.pids.size
        subtitle.text = when {
            count > 0 -> "$count readings" + (s.readsPerS?.let { " · %.1f a second".format(it) } ?: "")
            s.dongle == "connected" || s.dongle == "no-ecu" -> "Connected · waiting for the ECU"
            else -> "Not connected: shows what the ECU says while it answers"
        }
        if (n % 8 == 0L) {
            fillIdentity()
            fillCodes()
        }
        fill()
    }

    private fun fillIdentity() {
        val prefs = context.drive.prefs
        identity.removeAllViews()
        val vin = live.vin.ifEmpty { prefs.vin }
        val lines = listOf(
            Triple(R.drawable.ic_mdi_identifier, "VIN", vin.ifEmpty { "Not read yet" }),
            Triple(R.drawable.ic_mdi_swap_vertical, "Protocol", live.protocol.ifEmpty { prefs.protocol ?: "Found on the first connection" }),
            Triple(R.drawable.ic_mdi_bluetooth, "Dongle",
                if (prefs.dongleKind == "tcp") "Test dongle · ${prefs.tcpAddress}"
                else listOfNotNull(prefs.dongleName.ifEmpty { null }, prefs.dongleAddress).joinToString(" · ").ifEmpty { "Not paired" }),
            Triple(R.drawable.ic_mdi_car_battery, "Voltage at the dongle",
                Channels.of("dongle_voltage").withUnit(live.now("dongle_voltage", 60.0))),
        )
        for ((icon, name, value) in lines) identity.addView(ui.row(icon, value, name).first)
        Bubble.paint(identity, Look.current)
    }

    private fun fillCodes() {
        codes.removeAllViews()
        val any = live.pids.isNotEmpty()
        val groups = listOf("Stored" to live.stored, "Pending" to live.pending, "Permanent" to live.permanent)
        for ((name, list) in groups) {
            val value = when {
                list.isNotEmpty() -> list.joinToString("  ")
                any -> "None"
                else -> "—"
            }
            val icon = if (list.isNotEmpty()) R.drawable.ic_mdi_alert_outline else R.drawable.ic_mdi_check_circle_outline
            codes.addView(ui.row(icon, value, name).first)
        }
        codes.addView(ui.text(12.5f, "faint", ui.regular,
            "Read when the engine starts and every few minutes. CVDrive only reads them: clearing a code is a job for a scan tool."),
            ui.gap(6))
        Bubble.paint(codes, Look.current)
    }

    private fun fill() {
        val find = search.text.toString().trim().lowercase(Locale.US)
        val all = live.pids.values
            .filter { find.isEmpty() || Channels.of(it.name).label.lowercase(Locale.US).contains(find) || it.name.contains(find) ||
                "%02x".format(it.code).contains(find) }.associateBy { it.name }
        val key = all.keys.sorted().joinToString()
        if (key != listed) {
            listed = key
            list.removeAllViews()
            rows.clear()
            if (all.isEmpty()) {
                val card = ui.card()
                card.addView(ui.text(13.5f, "muted", ui.regular,
                    if (find.isEmpty()) "Nothing read yet: the list fills when the ECU answers." else "No reading by that name."))
                list.addView(card, ui.gap(8))
            }
            for ((group, channels) in Channels.grouped(all.keys)) {
                list.addView(ui.section(group.label, group.icon))
                val card = ui.card()
                for ((i, c) in channels.withIndex()) {
                    if (i > 0) card.addView(View(context).apply { tag = "sep"; alpha = 0.35f },
                        ui.lp(height = ui.dp(1)).apply { topMargin = ui.dp(2); bottomMargin = ui.dp(2) })
                    card.addView(row(all.getValue(c.name), c))
                }
                list.addView(card, ui.gap(6))
            }
            Bubble.paint(list, Look.current)
        }
        for (pid in all.values) {
            val (value, hex) = rows[pid.code] ?: continue
            value.text = show(pid)
            hex.text = "01 %02X · %s".format(pid.code, pid.hex.chunked(2).joinToString(" ").uppercase(Locale.US).ifEmpty { "no data" })
        }
    }

    private fun row(pid: PidRow, c: Channel): View {
        val r = ui.horizontal().apply {
            setPadding(0, ui.dp(7), 0, ui.dp(7))
            // What only names the car or counts up has no chart to open.
            if (pid.value != null && !c.fact) {
                isClickable = true
                foreground = ui.ripple()
                setOnClickListener { LiveSheet.open(host, pid.name) }
            }
        }
        val words = ui.vertical()
        words.addView(ui.oneLine(ui.text(14.5f, "text", ui.medium, c.label)))
        val hex = ui.oneLine(ui.text(11.5f, "faint", ui.mono, ""))
        words.addView(hex, ui.lp().apply { topMargin = ui.dp(3) })
        r.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val value = ui.text(if (c.fact) 13.5f else 15f, "text", ui.semibold, "").apply {
            gravity = android.view.Gravity.END
            maxWidth = ui.dp(190)
        }
        r.addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = ui.dp(10)
        })
        rows[pid.code] = value to hex
        return r
    }

    private fun show(pid: PidRow): String {
        return Channels.of(pid.name).withUnit(pid.value)
    }
}
