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
import com.cvapp.drive.DriveService
import com.cvapp.drive.R
import com.cvapp.drive.alert.Notify
import com.cvapp.drive.alert.Rule
import com.cvapp.drive.drive
import com.cvapp.drive.house.Pairing
import com.cvapp.drive.house.SyncJob
import com.cvapp.drive.trip.OPEN
import kotlin.concurrent.thread

/* The dongle, what Android must allow, the warnings and notices, the screen, the look, the house, the maps. */
class SettingsPage(host: Host) : Page(host) {
    private val maps = MapsCard(this)
    private lateinit var dongle: TextView
    private lateinit var dongleLine: TextView
    private lateinit var permissions: LinearLayout
    private lateinit var house: TextView
    private lateinit var update: TextView
    private var shownPermissions = ""

    override fun build(): View {
        val (scroll, column) = ui.page("Settings")
        val prefs = context.drive.prefs

        // The dongle.
        column.addView(ui.section("Dongle", R.drawable.ic_mdi_bluetooth))
        val card = ui.card()
        val (row, name, line) = ui.row(R.drawable.ic_mdi_bluetooth, "", "x")
        dongle = name
        dongleLine = line
        card.addView(row)
        val buttons = ui.horizontal()
        fun add(view: View) = buttons.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (buttons.childCount > 0) marginStart = ui.dp(8)
        })
        add(ui.sub("Pair", R.drawable.ic_mdi_bluetooth_connect, on = prefs.dongleAddress == null) { host.pair(false) })
        add(ui.sub("Connect", R.drawable.ic_mdi_play) { DriveService.send(context, DriveService.ACTION_START) })
        add(ui.sub("Stop", R.drawable.ic_mdi_stop) { DriveService.send(context, DriveService.ACTION_STOP) })
        card.addView(buttons, ui.gap(10))
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Pair once, at the truck with the key on: Android lists the OBD dongles in reach. After that CVDrive wakes by " +
                "itself when the dongle comes into reach, records while the ECU answers and lets go when it stops."), ui.gap(10))
        val all = ui.text(13f, "accent", ui.semibold, "Not in the list? Show every Bluetooth device").apply {
            setPadding(0, ui.dp(10), 0, ui.dp(4))
            setOnClickListener { host.pair(true) }
        }
        card.addView(all)
        column.addView(card, ui.gap(6))

        // What Android must allow.
        column.addView(ui.section("Permissions", R.drawable.ic_mdi_shield_check_outline))
        permissions = ui.card()
        column.addView(permissions, ui.gap(6))

        // What rings, and what only tells.
        column.addView(ui.section("Warnings", R.drawable.ic_mdi_alert_outline))
        column.addView(warningsCard(), ui.gap(6))
        column.addView(ui.section("Notices", R.drawable.ic_mdi_bell_outline))
        column.addView(noticesCard(), ui.gap(6))

        // The screen.
        column.addView(ui.section("Screen", R.drawable.ic_mdi_cellphone))
        column.addView(screenCard(), ui.gap(6))

        // The look.
        column.addView(ui.section("Look", R.drawable.ic_mdi_palette_outline))
        column.addView(lookCard(), ui.gap(6))

        // The house.
        column.addView(ui.section("House", R.drawable.ic_mdi_home_assistant))
        column.addView(houseCard(), ui.gap(6))

        // The maps under the trips' routes.
        column.addView(ui.section("Maps", R.drawable.ic_mdi_map_outline))
        column.addView(maps.build(), ui.gap(6))

        // The app itself, from GitHub Releases.
        column.addView(ui.section("Updates", R.drawable.ic_mdi_refresh))
        column.addView(updateCard(), ui.gap(6))

        if (BuildConfig.DEBUG) {
            column.addView(ui.section("Test bench", R.drawable.ic_mdi_car_info))
            column.addView(benchCard(), ui.gap(6))
        }

        column.addView(ui.text(12.5f, "faint", ui.regular,
            "CVDrive ${BuildConfig.VERSION_NAME} · trips stay on the phone until the house has them, then 30 days more."),
            ui.gap(22))
        tick(0)
        return scroll
    }

    override fun tick(n: Long) {
        if (n % 4 != 0L) return
        maps.tick()
        val prefs = context.drive.prefs
        if (prefs.dongleKind == "tcp") {
            dongle.text = "Test dongle"
            dongleLine.text = prefs.tcpAddress
        } else {
            dongle.text = prefs.dongleName.ifEmpty { if (prefs.dongleAddress == null) "Not paired" else "Dongle" }
            dongleLine.text = prefs.dongleAddress?.let { address ->
                address + (prefs.vin.takeIf { it.isNotEmpty() }?.let { " · VIN …" + it.takeLast(6) } ?: "")
            } ?: "Pair the Veepeak once; CVDrive finds it by itself after that"
        }
        house.text = if (prefs.houseKey.isEmpty()) "Not connected. Trips wait on the phone." else
            "Connected to ${prefs.houseName.ifEmpty { prefs.houseUrl }}" + (if (prefs.lastSync.isNotEmpty()) "\nLast sent ${prefs.lastSync}" else "")
        update.text = if (host.updates.checking) "Checking…" else
            host.updates.pending()?.let { "${it.versionName} is available" } ?: "Looks for a new version a few times a day"
        val list = host.permissions()
        val key = list.joinToString { it.first + it.second }
        if (key != shownPermissions) {
            shownPermissions = key
            permissions.removeAllViews()
            for ((what, ok) in list) {
                val (name, why) = what.split(", ", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                val line = (if (ok) "Allowed" else "Needed") + if (why.isEmpty()) "" else " · $why"
                val (r, _, _) = ui.row(if (ok) R.drawable.ic_mdi_check_circle_outline else R.drawable.ic_mdi_alert_outline, name, line)
                permissions.addView(r)
            }
            if (list.any { !it.second }) permissions.addView(ui.sub("Allow", on = true) { host.askPermissions() }, ui.gap(8))
            Bubble.paint(permissions, Look.current)
        }
    }

    private fun lookCard(): View {
        val look = Look.current
        val card = ui.card()
        card.addView(ui.text(13f, "muted", ui.medium, "Colour"))
        val swatches = Look.FAMILIES.map { f ->
            val box = ui.vertical().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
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
        card.addView(ui.text(13f, "muted", ui.medium, "Shade"), ui.gap(14))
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

    private fun warningsCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        for (rule in Rule.values()) {
            val icon = when (rule) {
                Rule.COOLANT -> R.drawable.ic_mdi_thermometer_alert
                Rule.CHARGING -> R.drawable.ic_mdi_car_battery
                Rule.FUEL -> R.drawable.ic_mdi_gas_station
            }
            fun line(v: Double) = "${rule.reading} ${rule.past(v)}" + when (rule) {
                Rule.COOLANT -> " for 5 s, engine running"
                Rule.CHARGING -> " for 20 s, engine running"
                Rule.FUEL -> ", a minute's average"
            }
            val (row, sub) = switchRow(icon, rule.title, line(prefs.rule(rule).line), prefs.rule(rule).on) { on ->
                prefs.setRule(rule, prefs.rule(rule).copy(on = on))
                if (!on) Notify.clear(context, rule)
            }
            card.addView(row)
            // The line, with − and +.
            val stepper = ui.horizontal().apply { setPadding(ui.dp(48), 0, 0, ui.dp(6)) }
            val value = ui.text(16f, "text", ui.semibold, rule.format(prefs.rule(rule).line)).apply { gravity = Gravity.CENTER }
            fun move(by: Double) {
                val set = prefs.rule(rule)
                val next = rule.clamp(set.line + by)
                prefs.setRule(rule, set.copy(line = next))
                value.text = rule.format(next)
                sub.text = line(next)
            }
            stepper.addView(ui.sub("−") { move(-rule.step) }, LinearLayout.LayoutParams(ui.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
            stepper.addView(value, LinearLayout.LayoutParams(ui.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT))
            stepper.addView(ui.sub("+") { move(rule.step) }, LinearLayout.LayoutParams(ui.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
            card.addView(stepper)
            card.addView(ui.separator())
        }
        card.addView(switchRow(R.drawable.ic_mdi_car_wrench, "Check engine", "A trouble code the ECU had not stored before",
            prefs.codesOn) { prefs.codesOn = it }.first)
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Warnings sound as alarms with the sensor alert, so they are heard on a phone set to vibrate. Each rings once a " +
                "trip, and again if it gets worse; the notification follows the reading while it lasts."), ui.gap(8))
        return card
    }

    private fun noticesCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        for (notice in Notify.Notice.values()) {
            val icon = when (notice) {
                Notify.Notice.CONNECTED -> R.drawable.ic_mdi_bluetooth_connect
                Notify.Notice.LOST -> R.drawable.ic_mdi_bluetooth_off
                Notify.Notice.SAVED -> R.drawable.ic_mdi_flag_checkered
                Notify.Notice.SENT -> R.drawable.ic_mdi_home_assistant
            }
            card.addView(switchRow(icon, notice.title, notice.line, prefs.notice(notice)) { prefs.setNotice(notice, it) }.first)
        }
        card.addView(ui.grid(listOf(
            ui.sub("Hear a warning", R.drawable.ic_mdi_volume_high) { test(true) },
            ui.sub("Hear a notice", R.drawable.ic_mdi_volume_high) { test(false) },
        ), columns = 2, gap = 8), ui.gap(10))
        card.addView(ui.text(13f, "accent", ui.semibold, "Sounds, banners and Do Not Disturb: Android's settings").apply {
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

    private fun screenCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        card.addView(ui.text(13f, "muted", ui.medium, "Turn the screen"))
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
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Auto follows Android's auto-rotate. The Drive tab's turn button goes between portrait and landscape."), ui.gap(8))
        card.addView(ui.separator())
        card.addView(switchRow(R.drawable.ic_mdi_cellphone, "Keep the screen on", "While Drive or the night view is shown and the ECU answers",
            prefs.keepScreenOn) { prefs.keepScreenOn = it }.first)
        return card
    }

    private fun field(hint: String, type: Int) = EditText(context).apply {
        tag = "field"
        this.hint = hint
        textSize = 15f
        typeface = ui.regular
        inputType = type
        isSingleLine = true
        setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
    }

    private fun houseCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        house = ui.text(14f, "text", ui.regular, "")
        card.addView(house)
        val url = field("House address on the home network, http://…", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        url.setText(prefs.houseUrl)
        card.addView(url, ui.gap(10))
        val code = field("Code from CV Panel → Car Trips", InputType.TYPE_CLASS_NUMBER)
        card.addView(code, ui.gap(8))
        val buttons = ui.horizontal()
        buttons.addView(ui.sub("Connect", on = true) { claim(url.text.toString(), code) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(ui.sub("Send now") { syncNow() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(8) })
        card.addView(buttons, ui.gap(10))
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "Only on the home network: trips go straight to the house, never through the internet."), ui.gap(10))
        card.addView(ui.sub("Copy every trip file to Downloads", R.drawable.ic_mdi_download) { exportAll() }, ui.gap(10))
        return card
    }

    private fun updateCard(): View {
        val card = ui.card()
        val (row, _, line) = ui.row(R.drawable.ic_mdi_information_outline, "CVDrive ${BuildConfig.VERSION_NAME}", "x")
        update = line
        card.addView(row)
        card.addView(ui.sub("Check for updates", R.drawable.ic_mdi_download) {
            host.updates.check(force = true)
            tick(0)
        }, ui.gap(10))
        card.addView(ui.text(12.5f, "faint", ui.regular,
            "From github.com/${BuildConfig.UPDATE_REPO}. Never offered while a trip is being recorded."), ui.gap(10))
        return card
    }

    private fun claim(address: String, codeField: EditText) {
        val code = codeField.text.toString().trim()
        thread {
            try {
                val name = Pairing.claim(context, address, code)
                host.activity.runOnUiThread {
                    codeField.setText("")
                    host.toast("Connected to $name")
                    tick(0)
                }
            } catch (e: IllegalArgumentException) {
                host.activity.runOnUiThread { host.toast(e.message ?: "Type the house address and the code") }
            } catch (e: Exception) {
                host.activity.runOnUiThread { host.toast("Could not connect: ${e.message}") }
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
                host.toast(if (ids.isEmpty()) "No trips on the phone" else "$done of ${ids.size} trips in Downloads/CVDrive")
            }
        }
    }

    private fun syncNow() {
        thread {
            val left = runCatching { SyncJob.syncAll(context) }.getOrDefault(true)
            host.activity.runOnUiThread { host.toast(if (left) "Not everything was sent: is the phone at home?" else "Sent") }
        }
    }

    // Debug builds only: a dongle over TCP (the test truck on the PC is 10.0.2.2:35000
    // from the emulator) and closing a trip without waiting out its 10-minute hold.
    private fun benchCard(): View {
        val prefs = context.drive.prefs
        val card = ui.card()
        val address = field("Test dongle host:port", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.setText(prefs.tcpAddress.ifEmpty { "10.0.2.2:35000" })
        card.addView(address)
        card.addView(ui.grid(listOf(
            ui.sub("Test dongle") {
                prefs.tcpAddress = address.text.toString()
                prefs.dongleKind = "tcp"
                prefs.protocol = null
                host.toast("Test dongle ${prefs.tcpAddress}: press Connect")
            },
            ui.sub("Bluetooth") { prefs.dongleKind = "ble"; host.toast("Back to the paired dongle") },
            ui.sub("Close trip") { thread { context.drive.recorder.seal() } },
        ), columns = 3, gap = 6), ui.gap(10))
        return card
    }
}
