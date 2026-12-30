package com.cvapp.drive.ui

import android.Manifest
import android.app.Dialog
import android.content.pm.PackageManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.DriveService
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.trip.DriveState

/*
 * The connection to the OBD adapter, in one place: the status the header shows, and
 * the pop-up its button opens with Connect and Disconnect. Pairing an adapter belongs
 * to the vehicle (VehiclePage); connecting and disconnecting only here.
 */
object Connection {
    enum class Kind { RECORDING, CONNECTED, BUSY, OFF, PROBLEM }

    class Status(val kind: Kind, val title: String, val detail: String, val icon: Int, val action: String)

    /** Nearby devices not yet allowed: nothing can reach a Bluetooth adapter until it is. */
    fun blocked(host: Host): Boolean = host.activity.drive.prefs.dongleKind != "tcp" &&
        host.activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED

    /** A Wi-Fi adapter's icons, or a Bluetooth one's. */
    class Icons(val plain: Int, val on: Int, val off: Int, val setup: Int)

    private val BLUETOOTH = Icons(R.drawable.ic_mdi_bluetooth, R.drawable.ic_mdi_bluetooth_connect,
        R.drawable.ic_mdi_bluetooth_off, R.drawable.ic_mdi_bluetooth_settings)
    private val WIFI = Icons(R.drawable.ic_mdi_wifi, R.drawable.ic_mdi_wifi_check, R.drawable.ic_mdi_wifi_off, R.drawable.ic_mdi_wifi_cog)

    fun icons(adapterKind: String) = if (adapterKind == "tcp") WIFI else BLUETOOTH

    fun status(host: Host): Status {
        val app = host.activity.drive
        val s: DriveState = app.recorder.state.value
        val v = app.prefs.current
        val i = icons(v.adapterKind)
        val idle = if (v.adapterKind == "tcp") "Connect when the phone is on the adapter's Wi-Fi"
            else "Connects automatically when the adapter is in range"
        val rate = s.readsPerS?.let { "%.1f readings per second".format(it) } ?: ""
        return when {
            blocked(host) -> Status(Kind.PROBLEM, "Permission needed", "Allow Nearby devices to connect to the OBD adapter",
                R.drawable.ic_mdi_bluetooth_off, "Allow")
            !v.hasAdapter -> Status(Kind.OFF, "No OBD adapter", "Pair the adapter plugged into this vehicle",
                i.setup, "Pair adapter")
            s.tripId != null && s.holding -> Status(Kind.RECORDING, "Engine off", "The trip ends 10 minutes after the engine stops",
                R.drawable.ic_mdi_record_circle_outline, "Disconnect")
            s.tripId != null -> Status(Kind.RECORDING, "Recording", rate, R.drawable.ic_mdi_record_circle_outline, "Disconnect")
            s.dongle == "connected" -> Status(Kind.CONNECTED, "Connected", rate, i.on, "Disconnect")
            s.dongle == "no-ecu" -> Status(Kind.CONNECTED, "Connected · ignition off", "Recording starts with the engine",
                i.on, "Disconnect")
            s.dongle == "connecting" -> Status(Kind.BUSY, "Connecting…", "", i.plain, "Cancel")
            s.dongle == "looking" -> Status(Kind.BUSY, "Searching…", s.detail.ifEmpty { idle },
                i.plain, "Cancel")
            s.dongle == "error" -> Status(Kind.PROBLEM, "Can't connect", s.detail.ifEmpty { "The adapter didn't answer" },
                i.off, "Try again")
            else -> Status(Kind.OFF, "Not connected", idle,
                i.plain, "Connect")
        }
    }

    /** What the pop-up's main button does for [status]. */
    fun act(host: Host, status: Status) {
        val context = host.activity
        when (status.action) {
            "Allow" -> host.askPermissions()
            "Pair adapter" -> host.pair(context.drive.prefs.current.id, false)
            "Connect", "Try again" -> DriveService.send(context, DriveService.ACTION_START)
            else -> DriveService.send(context, DriveService.ACTION_STOP)
        }
    }

    /** The header's connection button: its icon follows the status, filled while connected. */
    fun button(host: Host): ImageView = host.ui.iconButton(R.drawable.ic_mdi_bluetooth, "Connection") { open(host) }

    fun paint(button: ImageView, status: Status) {
        button.setImageResource(status.icon)
        val tag = when (status.kind) {
            Kind.RECORDING, Kind.CONNECTED -> "sub-on"
            Kind.PROBLEM -> "danger"
            else -> "sub"
        }
        if (button.tag != tag) {
            button.tag = tag
            Bubble.paint(button, Look.current)
        }
        button.contentDescription = "Connection: ${status.title}"
    }

    /** The pop-up: the vehicle, its adapter, the status, Connect or Disconnect. */
    fun open(host: Host) {
        val ui = host.ui
        val app = host.activity.drive
        lateinit var dialog: Dialog
        lateinit var icon: ImageView
        lateinit var title: TextView
        lateinit var detail: TextView
        lateinit var adapter: TextView
        lateinit var adapterLine: TextView
        lateinit var gps: TextView
        lateinit var main: TextView
        var shown = ""
        dialog = ui.sheet(host.activity, app.prefs.current.title) { column ->
            val row = ui.horizontal().apply { setPadding(0, ui.dp(8), 0, ui.dp(4)) }
            icon = ui.icon(R.drawable.ic_mdi_bluetooth, size = 44)
            row.addView(icon)
            val words = ui.vertical().apply { setPadding(ui.dp(12), 0, 0, 0) }
            title = ui.text(18f, "text", ui.semibold)
            detail = ui.text(13.5f, "muted", ui.regular)
            words.addView(title)
            words.addView(detail, ui.lp().apply { topMargin = ui.dp(4) })
            row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            column.addView(row, ui.gap(6))
            column.addView(ui.separator())
            val (aRow, aName, aLine) = ui.row(icons(app.prefs.current.adapterKind).setup, "", "x")
            adapter = aName
            adapterLine = aLine
            column.addView(aRow)
            val (gRow, _, gLine) = ui.row(R.drawable.ic_mdi_crosshairs_gps, "GPS", "x")
            gps = gLine
            column.addView(gRow)
            main = ui.sub("Connect", on = true) {
                val s = status(host)
                act(host, s)
                if (s.action == "Pair adapter" || s.action == "Allow") dialog.dismiss()
            }
            column.addView(ui.grid(listOf(
                ui.sub("Vehicle settings", R.drawable.ic_mdi_car_cog) {
                    dialog.dismiss()
                    host.push(VehiclePage(host, app.prefs.current.id))
                },
                main,
            ), columns = 2, gap = 8), ui.gap(16))
        }
        fun fill() {
            val s = status(host)
            val v = app.prefs.current
            val state = app.recorder.state.value
            icon.setImageResource(s.icon)
            val iconTag = if (s.kind == Kind.RECORDING || s.kind == Kind.CONNECTED) "icon-on" else "icon"
            if (icon.tag != iconTag) { icon.tag = iconTag; Bubble.paint(icon, Look.current) }
            title.text = s.title
            detail.text = s.detail
            detail.visibility = if (s.detail.isEmpty()) View.GONE else View.VISIBLE
            adapter.text = v.adapterTitle.ifEmpty { "No OBD adapter" }
            adapterLine.text = when {
                v.adapterKind == "tcp" -> "Wi-Fi"
                v.adapterAddress != null -> "Bluetooth · ${v.adapterAddress}"
                else -> "Pair it in vehicle settings"
            }
            gps.text = when {
                state.tripId == null -> "Used while recording"
                state.gpsFix -> "Location fixed"
                else -> "Waiting for a fix"
            }
            if (s.action != shown) {
                shown = s.action
                main.text = s.action
                main.tag = when (s.action) {
                    "Disconnect", "Cancel" -> "sub"
                    else -> "sub-on"
                }
                Bubble.paint(main, Look.current)
            }
        }
        fill()
        val stop = host.every { fill() }
        dialog.setOnDismissListener { stop() }
    }
}

/*
 * The vehicle switcher: every vehicle with its adapter, a tap makes it current. While a
 * trip is being recorded the app stays with that vehicle.
 */
object VehicleSwitcher {
    fun open(host: Host, changed: () -> Unit) {
        val ui = host.ui
        val app = host.activity.drive
        lateinit var dialog: Dialog
        dialog = ui.sheet(host.activity, "Vehicles") { column ->
            val current = app.prefs.current.id
            for (v in app.prefs.vehicles) {
                val on = v.id == current
                val (row, _, _) = ui.row(if (on) R.drawable.ic_mdi_car_connected else R.drawable.ic_mdi_car_side, v.title,
                    listOf(v.described.takeIf { it != v.title && it.isNotEmpty() }, v.adapterTitle.ifEmpty { "No OBD adapter" })
                        .filterNotNull().joinToString(" · ")) {
                    if (v.id == app.prefs.current.id) {
                        dialog.dismiss()
                    } else if (app.recorder.active) {
                        host.toast("Recording a trip in ${app.prefs.current.title}. Switch when it ends.")
                    } else {
                        app.prefs.select(v.id)
                        DriveService.send(host.activity, DriveService.ACTION_SWITCH)
                        dialog.dismiss()
                        changed()
                    }
                }
                (row.getChildAt(0) as ImageView).tag = if (on) "icon-on" else "icon"
                if (on) row.addView(ImageView(host.activity).apply {
                    setImageResource(R.drawable.ic_mdi_check)
                    tag = "accent"
                }, LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
                column.addView(row)
            }
            column.addView(ui.grid(listOf(
                ui.sub("Add vehicle", R.drawable.ic_mdi_plus) {
                    dialog.dismiss()
                    add(host)
                },
                ui.sub("Vehicle settings", R.drawable.ic_mdi_car_cog) {
                    dialog.dismiss()
                    host.push(VehiclePage(host, app.prefs.current.id))
                },
            ), columns = 2, gap = 8), ui.gap(16))
            Bubble.paint(column, Look.current)
        }
    }

    /** A new vehicle, current at once unless a trip is being recorded, and its page to pair its adapter. */
    fun add(host: Host) {
        val app = host.activity.drive
        val v = app.prefs.addVehicle()
        if (!app.recorder.active) {
            app.prefs.select(v.id)
            DriveService.send(host.activity, DriveService.ACTION_SWITCH)
        }
        host.push(VehiclePage(host, v.id))
    }
}

/** The title of a tab's page with the current vehicle under it, which opens the switcher. */
class VehicleTitle(private val host: Host, private val changed: () -> Unit) {
    val view: LinearLayout
    private val name: TextView
    private val line: TextView

    init {
        val ui = host.ui
        view = ui.vertical().apply {
            isClickable = true
            foreground = ui.ripple()
            contentDescription = "Switch vehicle"
            setOnClickListener { VehicleSwitcher.open(host, changed) }
        }
        val top = ui.horizontal()
        name = ui.oneLine(ui.text(26f, "text", ui.display, ""))
        top.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(ImageView(host.activity).apply {
            setImageResource(R.drawable.ic_mdi_chevron_down)
            tag = "muted"
        }, LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)).apply { marginStart = ui.dp(4); gravity = Gravity.CENTER_VERTICAL })
        view.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        line = ui.oneLine(ui.text(13.5f, "muted", ui.regular, ""))
        view.addView(line, ui.lp().apply { topMargin = ui.dp(4) })
        view.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) view.post { fit(r - l) } }
    }

    fun set(title: String, status: String) {
        if (name.text != title) { name.text = title; fit(view.width) }
        if (line.text != status) line.text = status
    }

    /** A long vehicle name steps down from 26 sp to 18 sp before it is cut short. */
    private fun fit(width: Int) {
        if (width <= 0) return
        val room = width - host.ui.dp(28)
        val paint = android.graphics.Paint(name.paint)
        val density = host.activity.resources.displayMetrics.scaledDensity
        var size = 26f
        while (size > 18f) {
            paint.textSize = size * density
            if (paint.measureText(name.text.toString()) <= room) break
            size -= 1f
        }
        if (name.textSize != size * density) name.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size)
    }
}
