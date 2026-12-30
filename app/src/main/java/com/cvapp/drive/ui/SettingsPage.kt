package com.cvapp.drive.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.BuildConfig
import com.cvapp.drive.R
import com.cvapp.drive.alert.Notify
import com.cvapp.drive.drive
import com.cvapp.drive.house.Pairing
import com.cvapp.drive.house.SyncJob
import com.cvapp.drive.trip.OPEN
import kotlin.concurrent.thread

/* Vehicles, notifications, display, appearance, Car Trips sync, offline maps, permissions, about. */
class SettingsPage(host: Host) : Page(host) {
    private val maps = MapsCard(this)
    private lateinit var vehicles: LinearLayout
    private lateinit var permissions: LinearLayout
    private lateinit var permissionsSection: View
    private lateinit var house: TextView
    private lateinit var houseForm: LinearLayout
    private lateinit var update: TextView
    private var shownPermissions = ""
    private var shownVehicles = ""

    override fun build(): View {
        val (scroll, column) = ui.page("Settings")

        // Missing permissions come first: nothing records without them.
        permissionsSection = ui.section("Permissions", R.drawable.ic_mdi_shield_check_outline)
        permissions = ui.card()

        column.addView(ui.section("Vehicles", R.drawable.ic_mdi_car_multiple))
        vehicles = ui.card()
        column.addView(vehicles, ui.gap(6))

        column.addView(ui.section("Notifications", R.drawable.ic_mdi_bell_outline))
        column.addView(notificationsCard(), ui.gap(6))

        column.addView(ui.section("Display", R.drawable.ic_mdi_cellphone))
        column.addView(displayCard(), ui.gap(6))

        column.addView(ui.section("Appearance", R.drawable.ic_mdi_palette_outline))
        column.addView(appearanceCard(), ui.gap(6))

        column.addView(ui.section("Car Trips", R.drawable.ic_mdi_home_assistant))
        column.addView(houseCard(), ui.gap(6))

        column.addView(ui.section("Offline maps", R.drawable.ic_mdi_map_outline))
        column.addView(maps.build(), ui.gap(6))

        column.addView(permissionsSection)
        column.addView(permissions, ui.gap(6))

        about = ui.section("About", R.drawable.ic_mdi_information_outline)
        column.addView(about)
        column.addView(aboutCard(), ui.gap(6))

        if (BuildConfig.DEBUG) {
            column.addView(ui.section("Test bench", R.drawable.ic_mdi_car_info))
            column.addView(benchCard(), ui.gap(6))
        }
        tick(0)
        return scroll
    }

    override fun tick(n: Long) {
        if (n % 4 != 0L) return
        maps.tick()
        fillVehicles()
        val prefs = context.drive.prefs
        house.text = if (prefs.houseKey.isEmpty()) "Not connected. Trips are kept on the phone until you connect." else
            "Connected to ${prefs.houseName.ifEmpty { prefs.houseUrl }}" + (if (prefs.lastSync.isNotEmpty()) "\nLast upload ${prefs.lastSync}" else "")
        update.text = if (host.updates.checking) "Checking…" else
            host.updates.pending()?.let { "Version ${it.versionName} is available" } ?: "Up to date"
        fillPermissions()
    }

    private fun fillVehicles() {
        val prefs = context.drive.prefs
        val list = prefs.vehicles
        val current = prefs.current.id
        val key = list.joinToString { it.id + it.title + it.described + it.adapterTitle } + current
        if (key == shownVehicles) return
        shownVehicles = key
        vehicles.removeAllViews()
        for (v in list) {
            val sub = listOf(v.described.takeIf { it.isNotEmpty() && it != v.title }, v.adapterTitle.ifEmpty { "No OBD adapter" })
                .filterNotNull().joinToString(" · ")
            val (row, _, _) = ui.row(if (v.id == current) R.drawable.ic_mdi_car_connected else R.drawable.ic_mdi_car_side, v.title, sub,
                chevron = true) { host.push(VehiclePage(host, v.id)) }
            (row.getChildAt(0) as android.widget.ImageView).tag = if (v.id == current) "icon-on" else "icon"
            vehicles.addView(row)
        }
        vehicles.addView(ui.sub("Add vehicle", R.drawable.ic_mdi_plus) { VehicleSwitcher.add(host) },
            ui.gap(10).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT })
        vehicles.addView(ui.separator())
        vehicles.addView(switchRow(R.drawable.ic_mdi_car_search, "Identify vehicles online",
            "Look up the model by VIN at NHTSA", prefs.lookupOnline) { prefs.lookupOnline = it }.first)
        Bubble.paint(vehicles, Look.current)
    }

    private fun fillPermissions() {
        val list = host.permissions()
        val key = list.joinToString { it.first + it.second }
        if (key == shownPermissions) return
        shownPermissions = key
        permissions.removeAllViews()
        val missing = list.filter { !it.second }
        if (missing.isEmpty()) {
            permissions.addView(ui.row(R.drawable.ic_mdi_check_circle_outline, "All permissions granted",
                list.joinToString(", ") { it.first.substringBefore(" —") }).first)
        } else {
            for ((what, ok) in list) {
                val name = what.substringBefore(" —")
                val why = what.substringAfter(" — ", "")
                val (r, _, _) = ui.row(if (ok) R.drawable.ic_mdi_check_circle_outline else R.drawable.ic_mdi_alert_outline, name,
                    if (ok) "Allowed" else why.ifEmpty { "Not allowed" })
                permissions.addView(r)
            }
            permissions.addView(ui.sub("Allow", on = true) { host.askPermissions() }, ui.gap(8))
        }
        // Up front while something is missing, at the end once all is allowed.
        val column = permissions.parent as? LinearLayout
        if (column != null) {
            column.removeView(permissionsSection)
            column.removeView(permissions)
            val at = if (missing.isEmpty()) column.indexOfChild(aboutSection()) else 1
            column.addView(permissionsSection, at.coerceAtLeast(1))
            column.addView(permissions, at.coerceAtLeast(1) + 1, ui.gap(6))
        }
        Bubble.paint(permissions, Look.current)
    }

    /** The About heading: once everything is allowed, Permissions sits just before it. */
    private var about: View? = null
    private fun aboutSection(): View? = about

    private fun appearanceCard(): View {
        val look = Look.current
        val card = ui.card()
        card.addView(ui.text(13f, "muted", ui.medium, "Accent color"))
        val swatches = Look.FAMILIES.map { f ->
            val box = ui.vertical().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                contentDescription = f.name
                setOnClickListener { host.setLook(Look.of(f.id, look.shade.id)) }
            }
            val colour = Look.of(f.id, look.shade.id).accent
            val dot = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(colour)
                    if (f.id == look.family.id) setStroke(ui.dp(3), look.text)
                }
            }
            box.addView(dot, LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)))
            box.addView(ui.oneLine(ui.text(11f, if (f.id == look.family.id) "text" else "muted", ui.medium, f.name)).apply {
                gravity = Gravity.CENTER
            }, ui.lp().apply { topMargin = ui.dp(4) })
            box
        }
        card.addView(ui.grid(swatches, columns = 5, gap = 6), ui.gap(8))
        card.addView(ui.text(13f, "muted", ui.medium, "Intensity"), ui.gap(14))
        card.addView(ui.grid(Look.SHADES.map { s ->
            ui.sub(s.name, on = s.id == look.shade.id) { host.setLook(Look.of(look.family.id, s.id)) }
        }, columns = 4, gap = 6), ui.gap(8))
        return card
    }

    /** A row that switches something: icon, name, a line under it, the switch; a tap anywhere on it switches. */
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

    private fun notificationsCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        for (notice in Notify.Notice.values()) {
            val icon = when (notice) {
                Notify.Notice.CONNECTED -> R.drawable.ic_mdi_bluetooth_connect
                Notify.Notice.LOST -> R.drawable.ic_mdi_bluetooth_off
                Notify.Notice.SAVED -> R.drawable.ic_mdi_flag_checkered
                Notify.Notice.SENT -> R.drawable.ic_mdi_cloud_upload_outline
            }
            card.addView(switchRow(icon, notice.title, notice.line, prefs.notice(notice)) { prefs.setNotice(notice, it) }.first)
        }
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Vehicle alerts (coolant, charging, fuel, check engine) are set for each vehicle under Vehicles."), ui.gap(8))
        card.addView(ui.grid(listOf(
            ui.sub("Test alert", R.drawable.ic_mdi_volume_high) { test(true) },
            ui.sub("Test notification", R.drawable.ic_mdi_volume_high) { test(false) },
        ), columns = 2, gap = 8), ui.gap(10))
        card.addView(ui.text(13f, "accent", ui.semibold, "System notification settings").apply {
            setPadding(0, ui.dp(12), 0, ui.dp(4))
            setOnClickListener {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
        })
        return card
    }

    private fun test(warning: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            host.toast("Allow notifications first, under Permissions")
            return
        }
        Notify.test(context, warning)
    }

    private fun displayCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        card.addView(ui.text(13f, "muted", ui.medium, "Screen orientation"))
        val choices = listOf("phone" to "Auto", "upright" to "Portrait", "sideways" to "Landscape")
        val subs = mutableListOf<TextView>()
        choices.forEach { (key, label) ->
            subs += ui.sub(label, on = prefs.orientation == key) {
                prefs.orientation = key
                host.applyScreen()
                subs.forEachIndexed { i, b ->
                    b.tag = if (choices[i].first == key) "sub-on" else "sub"
                    Bubble.paint(b, Look.current)
                }
            }
        }
        card.addView(ui.grid(subs, columns = 3, gap = 6), ui.gap(8))
        card.addView(ui.separator())
        card.addView(switchRow(R.drawable.ic_mdi_cellphone, "Keep screen on", "On the dashboard while connected",
            prefs.keepScreenOn) { prefs.keepScreenOn = it }.first)
        return card
    }

    private fun houseCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        house = ui.text(14f, "text", ui.regular, "")
        card.addView(house)
        houseForm = ui.vertical()
        val url = ui.field("Home Assistant address, http://…", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        url.setText(prefs.houseUrl)
        houseForm.addView(url, ui.gap(10))
        val code = ui.field("Pairing code from CV Panel → Car Trips", InputType.TYPE_CLASS_NUMBER)
        houseForm.addView(code, ui.gap(8))
        houseForm.addView(ui.sub("Connect", on = true) { claim(url.text.toString(), code) }, ui.gap(10).apply {
            width = ViewGroup.LayoutParams.WRAP_CONTENT
        })
        card.addView(houseForm)
        houseForm.visibility = if (prefs.houseKey.isEmpty()) View.VISIBLE else View.GONE
        val buttons = mutableListOf<View>(
            ui.sub("Upload now", R.drawable.ic_mdi_cloud_upload_outline) { syncNow() },
            ui.sub("Export all", R.drawable.ic_mdi_export_variant) { exportAll() },
        )
        card.addView(ui.grid(buttons, columns = 2, gap = 8), ui.gap(12))
        if (prefs.houseKey.isNotEmpty()) card.addView(ui.text(13f, "accent", ui.semibold, "Connect to another Home Assistant").apply {
            setPadding(0, ui.dp(12), 0, ui.dp(4))
            setOnClickListener {
                houseForm.visibility = View.VISIBLE
                visibility = View.GONE
            }
        })
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Trips upload over the home Wi-Fi only, never through the internet. They stay on the phone 30 days after upload."),
            ui.gap(10))
        return card
    }

    private fun aboutCard(): View {
        val card = ui.card()
        val (row, _, line) = ui.row(R.drawable.ic_mdi_information_outline, "CVDrive ${BuildConfig.VERSION_NAME}", "x")
        update = line
        card.addView(row)
        card.addView(ui.sub("Check for updates", R.drawable.ic_mdi_download) {
            host.updates.check(force = true)
            tick(0)
        }, ui.gap(10).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT })
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Updates come from github.com/${BuildConfig.UPDATE_REPO}. Never installed during a trip."), ui.gap(10))
        return card
    }

    private fun claim(address: String, codeField: EditText) {
        val code = codeField.text.toString().trim()
        thread {
            try {
                val name = Pairing.claim(context, address, code)
                host.activity.runOnUiThread {
                    codeField.setText("")
                    houseForm.visibility = View.GONE
                    host.toast("Connected to $name")
                    tick(0)
                }
            } catch (e: IllegalArgumentException) {
                host.activity.runOnUiThread { host.toast(e.message ?: "Enter the address and the pairing code") }
            } catch (e: Exception) {
                host.activity.runOnUiThread { host.toast("Can't connect: ${e.message}") }
            }
        }
    }

    private fun exportAll() {
        thread {
            val store = context.drive.store
            val ids = store.trips().filter { it.optString("state") != OPEN }.map { it.getString("id") }
                .filter { store.dbFile(it).exists() }
            var done = 0
            for (id in ids) if (runCatching { store.export(context, id) }.isSuccess) done++
            host.activity.runOnUiThread {
                host.toast(if (ids.isEmpty()) "No trips to export" else "Exported $done of ${ids.size} trips to Downloads/CVDrive")
            }
        }
    }

    private fun syncNow() {
        if (context.drive.prefs.houseKey.isEmpty()) {
            host.toast("Connect to Car Trips first")
            return
        }
        thread {
            val left = runCatching { SyncJob.syncAll(context) }.getOrDefault(true)
            host.activity.runOnUiThread { host.toast(if (left) "Couldn't upload everything. Is the phone on the home Wi-Fi?" else "Uploaded") }
        }
    }

    // Debug builds only: an adapter over TCP (the test truck on the PC is 10.0.2.2:35000
    // from the emulator) and ending a trip without waiting out its 10 minutes.
    private fun benchCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        val address = ui.field("Test adapter host:port", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.setText(prefs.tcpAddress.ifEmpty { "10.0.2.2:35000" })
        card.addView(address)
        card.addView(ui.grid(listOf(
            ui.sub("Use TCP") {
                prefs.tcpAddress = address.text.toString()
                prefs.dongleKind = "tcp"
                prefs.protocol = null
                host.toast("Test adapter ${prefs.tcpAddress} on ${prefs.current.title}")
            },
            ui.sub("Bluetooth") { prefs.dongleKind = "ble"; host.toast("Back to the paired adapter") },
            ui.sub("End trip") { thread { context.drive.recorder.seal() } },
        ), columns = 3, gap = 6), ui.gap(10))
        return card
    }
}
