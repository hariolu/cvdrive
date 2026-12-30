package com.cvapp.drive.ui

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.DriveService
import com.cvapp.drive.Presence
import com.cvapp.drive.R
import com.cvapp.drive.alert.Notify
import com.cvapp.drive.alert.Rule
import com.cvapp.drive.alert.Setting
import com.cvapp.drive.drive
import com.cvapp.drive.vehicle.Defaults
import com.cvapp.drive.vehicle.Garage
import com.cvapp.drive.vehicle.VinDecoder
import kotlin.concurrent.thread

/*
 * One vehicle: what it is (filled in from the VIN, editable), the OBD adapter paired
 * to it, and its alert limits (the make's defaults until changed). Connecting and
 * disconnecting are not here: the connection button in the header does that.
 */
class VehiclePage(host: Host, private val vehicleId: String) : Page(host) {
    private val prefs get() = context.drive.prefs
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var adapterBox: LinearLayout
    private lateinit var alerts: LinearLayout
    private val fields = mutableMapOf<String, EditText>()
    private var shownAdapter = ""
    private var shownFacts = ""

    override fun build(): View {
        subtitle = ui.text(14f, "muted", ui.regular, "")
        val (scroll, column) = ui.page("", subtitle)
        title = column.getChildAt(0) as TextView
        column.addView(ui.sub("Back", R.drawable.ic_mdi_chevron_left) { host.back() }, 0,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(14) })

        column.addView(ui.section("Vehicle", R.drawable.ic_mdi_car_side))
        column.addView(aboutCard(), ui.gap(6))

        column.addView(ui.section("OBD adapter", R.drawable.ic_mdi_bluetooth))
        adapterBox = ui.card()
        column.addView(adapterBox, ui.gap(6))

        column.addView(ui.section("Alerts", R.drawable.ic_mdi_alert_outline))
        alerts = ui.vertical()
        column.addView(alerts, ui.gap(6))
        fillAlerts()

        val remove = ui.sub(if (prefs.vehicles.size > 1) "Delete vehicle" else "Reset vehicle", R.drawable.ic_mdi_delete_outline) {
            val v = prefs.vehicle(vehicleId) ?: return@sub
            val many = prefs.vehicles.size > 1
            ui.confirm(host.activity, if (many) "Delete ${v.title}?" else "Reset ${v.title}?",
                "Its adapter, details and alert settings are removed. Recorded trips stay.", if (many) "Delete" else "Reset") {
                Presence.forget(context, v.adapterAddress, v.associationId)
                prefs.removeVehicle(vehicleId)
                DriveService.send(context, DriveService.ACTION_SWITCH)
                host.back()
            }
        }.apply { tag = "danger" }
        column.addView(remove, ui.gap(24).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT })
        tick(0)
        return scroll
    }

    override fun tick(n: Long) {
        if (n % 4 != 0L) return
        val v = prefs.vehicle(vehicleId) ?: return
        title.text = v.title
        subtitle.text = listOf(v.described.takeIf { it != v.title }, v.engine.ifEmpty { null }, v.fuel.ifEmpty { null })
            .filterNotNull().filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { if (v.vin.isEmpty()) "Details fill in after the first connection" else "" }
        // What the VIN filled in while the page is open, into the fields nobody is typing in.
        val facts = listOf(v.make, v.model, v.year?.toString() ?: "", v.vin).joinToString("|")
        if (facts != shownFacts) {
            shownFacts = facts
            for ((key, field) in fields) {
                if (field.hasFocus()) continue
                val value = when (key) {
                    "make" -> v.make
                    "model" -> v.model
                    "year" -> v.year?.toString() ?: ""
                    else -> continue
                }
                if (field.text.toString() != value) field.setText(value)
            }
            vin?.let { showVin(it, v.vin) }
            lookUp?.visibility = if (VinDecoder.valid(v.vin)) View.VISIBLE else View.GONE
            fillAlerts()
        }
        val adapterKey = listOf(v.adapterKind, v.adapterAddress, v.adapterName, v.tcpAddress).joinToString("|")
        if (adapterKey != shownAdapter) {
            shownAdapter = adapterKey
            fillAdapter()
        }
    }

    private var vin: TextView? = null
    private var lookUp: TextView? = null

    private fun aboutCard(): View {
        val v = prefs.vehicle(vehicleId)!!
        val card = ui.card()
        fun field(key: String, label: String, hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS): EditText {
            card.addView(ui.text(12.5f, "muted", ui.medium, label), ui.gap(if (card.childCount == 0) 0 else 12))
            val f = ui.field(hint, type)
            f.setText(value)
            f.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (!f.hasFocus()) return
                    typed(key, s.toString().trim())
                }
            })
            card.addView(f, ui.gap(6))
            fields[key] = f
            return f
        }
        field("name", "Name", v.described.ifEmpty { "My vehicle" }, v.name)
        val row = ui.horizontal().apply { isBaselineAligned = false; gravity = Gravity.TOP }
        card.addView(row)
        val make = ui.vertical()
        val model = ui.vertical()
        row.addView(make, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(model, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(10) })
        // Make and model side by side: built in the card, then moved into their columns.
        field("make", "Make", "", v.make).also { moveLast(card, make, 2) }
        field("model", "Model", "", v.model).also { moveLast(card, model, 2) }
        field("year", "Year", "", v.year?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        card.addView(ui.text(12.5f, "muted", ui.medium, "VIN"), ui.gap(12))
        vin = ui.text(15f, "text", ui.mono, "").also { showVin(it, v.vin) }
        card.addView(vin, ui.gap(6))
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Make and year come from the VIN. Model and engine are looked up at NHTSA when the phone is online. " +
                "Anything typed here stays."), ui.gap(12))
        lookUp = ui.sub("Look up by VIN", R.drawable.ic_mdi_car_search) {
            host.toast("Looking up…")
            thread {
                val ok = Garage.lookUp(context, vehicleId, again = true)
                host.activity.runOnUiThread {
                    host.toast(if (ok) "Updated from NHTSA" else "No answer from NHTSA. Check the connection.")
                    shownFacts = ""
                    tick(0)
                }
            }
        }
        lookUp?.visibility = if (VinDecoder.valid(v.vin)) View.VISIBLE else View.GONE
        card.addView(lookUp, ui.gap(10).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT })
        return card
    }

    /** The VIN in mono; none yet, a plain line saying where it comes from. */
    private fun showVin(view: TextView, value: String) {
        if (value.isEmpty()) {
            view.text = "Read automatically on first connection"
            view.typeface = ui.regular
            view.textSize = 14f
            view.tag = "muted"
        } else {
            view.text = value
            view.typeface = ui.mono
            view.textSize = 15f
            view.tag = "text"
        }
        Bubble.paint(view, Look.current)
    }

    /** The last [count] views of [from] moved into [to]. */
    private fun moveLast(from: LinearLayout, to: LinearLayout, count: Int) {
        val views = (from.childCount - count until from.childCount).map { from.getChildAt(it) to it }
        for ((view, _) in views) {
            val lp = view.layoutParams
            from.removeView(view)
            to.addView(view, lp)
        }
    }

    /** A field typed in: kept, and the VIN no longer fills it; emptied, the VIN fills it again. */
    private fun typed(key: String, value: String) {
        prefs.edit(vehicleId) { v ->
            if (value.isEmpty()) v.typed -= key else v.typed += key
            when (key) {
                "name" -> v.name = value
                "make" -> v.make = value
                "model" -> v.model = value
                "year" -> v.year = value.toIntOrNull()?.takeIf { it in 1950..2100 }
            }
        }
        if (value.isEmpty() && key != "name") Garage.identify(context, vehicleId)
        if (key == "make") fillAlerts()
    }

    private fun fillAdapter() {
        val v = prefs.vehicle(vehicleId) ?: return
        adapterBox.removeAllViews()
        val paired = v.hasAdapter
        val (row, _, _) = ui.row(Connection.icons(v.adapterKind).setup, v.adapterTitle.ifEmpty { "Not paired" }, when {
            v.adapterKind == "tcp" -> "Wi-Fi test adapter"
            v.adapterAddress != null -> v.adapterAddress!!
            else -> "Turn the ignition on with the adapter plugged in, then pair it"
        })
        adapterBox.addView(row)
        val buttons = mutableListOf<View>()
        buttons += ui.sub(if (paired) "Pair another" else "Pair adapter", R.drawable.ic_mdi_bluetooth_connect, on = !paired) {
            host.pair(vehicleId, false)
        }
        if (paired && v.adapterKind == "ble") buttons += ui.sub("Remove", R.drawable.ic_mdi_delete_outline) {
            ui.confirm(host.activity, "Remove ${v.adapterTitle}?", "CVDrive stops connecting to it. You can pair it again later.", "Remove") {
                if (prefs.current.id == vehicleId) DriveService.send(context, DriveService.ACTION_STOP)
                Presence.forget(context, v.adapterAddress, v.associationId)
                prefs.edit(vehicleId) {
                    it.adapterAddress = null
                    it.adapterName = ""
                    it.associationId = -1
                    it.protocol = null
                }
                shownAdapter = ""
                tick(0)
            }
        }.apply { tag = "danger" }
        adapterBox.addView(ui.grid(buttons, columns = buttons.size, gap = 8), ui.gap(10))
        adapterBox.addView(ui.text(13f, "accent", ui.semibold, "Adapter not listed? Show all Bluetooth devices").apply {
            setPadding(0, ui.dp(12), 0, ui.dp(4))
            setOnClickListener { host.pair(vehicleId, true) }
        })
        Bubble.paint(adapterBox, Look.current)
    }

    private fun fillAlerts() {
        val v = prefs.vehicle(vehicleId) ?: return
        alerts.removeAllViews()
        val card = ui.card()
        val defaults = Defaults.of(v.make, v.fuel)
        for (rule in Rule.values()) {
            val icon = when (rule) {
                Rule.COOLANT -> R.drawable.ic_mdi_thermometer_alert
                Rule.CHARGING -> R.drawable.ic_mdi_car_battery
                Rule.FUEL -> R.drawable.ic_mdi_gas_station
            }
            fun line(set: Setting) = rule.past(set.line).replaceFirstChar { it.uppercase() } + when (rule) {
                Rule.COOLANT -> " for 5 s"
                Rule.CHARGING -> " for 20 s, engine running"
                Rule.FUEL -> ", 1-minute average"
            }
            val set = prefs.rule(v, rule)
            val (row, sub) = switchRow(icon, rule.setting, line(set), set.on) { on ->
                prefs.setRule(rule, prefs.rule(prefs.vehicle(vehicleId)!!, rule).copy(on = on), vehicleId)
                if (!on && prefs.current.id == vehicleId) Notify.clear(context, rule)
                fillAlertsLater()
            }
            card.addView(row)
            val stepper = ui.horizontal().apply { setPadding(ui.dp(48), 0, 0, ui.dp(6)) }
            val value = ui.text(16f, "text", ui.semibold, rule.format(set.line)).apply { gravity = Gravity.CENTER }
            fun move(by: Double) {
                val now = prefs.rule(prefs.vehicle(vehicleId)!!, rule)
                val next = Setting(now.on, rule.clamp(now.line + by))
                prefs.setRule(rule, next, vehicleId)
                value.text = rule.format(next.line)
                sub.text = line(next)
                reset?.visibility = View.VISIBLE
            }
            stepper.addView(ui.sub("−") { move(-rule.step) }, LinearLayout.LayoutParams(ui.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
            stepper.addView(value, LinearLayout.LayoutParams(ui.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT))
            stepper.addView(ui.sub("+") { move(rule.step) }, LinearLayout.LayoutParams(ui.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
            card.addView(stepper)
            card.addView(ui.separator())
        }
        card.addView(switchRow(R.drawable.ic_mdi_car_wrench, "Check engine", "A new trouble code is stored", v.codesOn) { on ->
            prefs.edit(vehicleId) { it.codesOn = on }
        }.first)
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Defaults for ${defaults.source}. Alerts play at alarm volume, even when the phone is on vibrate."), ui.gap(8))
        reset = ui.sub("Reset to defaults", R.drawable.ic_mdi_restore) {
            prefs.edit(vehicleId) { it.limits.clear() }
            fillAlerts()
        }
        reset?.visibility = if (v.limits.isEmpty()) View.GONE else View.VISIBLE
        card.addView(reset, ui.gap(10).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT })
        alerts.addView(card)
        Bubble.paint(alerts, Look.current)
    }

    private var reset: TextView? = null

    private fun fillAlertsLater() = alerts.post {
        reset?.visibility = View.VISIBLE
    }

    private fun switchRow(icon: Int, name: String, line: String, on: Boolean, change: (Boolean) -> Unit): Pair<LinearLayout, TextView> {
        val (row, _, sub) = ui.row(icon, name, line)
        val switch = BubbleSwitch(context).apply {
            setChecked(on)
            setOnCheckedChangeListener(change)
            contentDescription = name
        }
        row.addView(switch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.isClickable = true
        row.foreground = ui.ripple()
        row.setOnClickListener { switch.toggle() }
        return row to sub
    }
}
