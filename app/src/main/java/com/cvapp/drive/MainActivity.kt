package com.cvapp.drive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.bluetooth.le.ScanResult
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.cvapp.drive.house.House
import com.cvapp.drive.house.SyncJob
import com.cvapp.drive.trip.OPEN
import com.cvapp.drive.trip.SEALED
import com.cvapp.drive.trip.SYNCED
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.concurrent.thread

/*
 * The one screen: what CVDrive is doing, the dongle, the house, the trips.
 * Nothing here is needed while driving; the notification says what matters.
 */
class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var dongle: TextView
    private lateinit var permissions: TextView
    private lateinit var house: TextView
    private lateinit var trips: LinearLayout
    private lateinit var houseUrl: EditText
    private lateinit var houseCode: EditText
    private val refresh = object : Runnable {
        override fun run() {
            render()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        page.addView(title("CVDrive", 26f))
        status = text(page)

        page.addView(title("Permissions"))
        permissions = text(page)
        page.addView(button("Allow") { askPermissions() })

        page.addView(title("Dongle"))
        dongle = text(page)
        page.addView(row(
            button("Pair the dongle") { pairDongle() },
            button("Start now") { DriveService.send(this, DriveService.ACTION_START) },
            button("Stop") { DriveService.send(this, DriveService.ACTION_STOP) },
        ))

        page.addView(title("House"))
        house = text(page)
        houseUrl = field("House address on the home network (http://…)", InputType.TYPE_TEXT_VARIATION_URI)
        houseUrl.setText(drive.prefs.houseUrl)
        page.addView(houseUrl)
        houseCode = field("Code from CV Panel → Car Trips", InputType.TYPE_CLASS_NUMBER)
        page.addView(houseCode)
        page.addView(row(button("Connect") { claim() }, button("Send now") { syncNow() }))

        page.addView(title("Trips"))
        trips = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(trips)

        setContentView(ScrollView(this).apply { addView(page); setBackgroundColor(Color.rgb(18, 20, 24)) })
    }

    override fun onResume() {
        super.onResume()
        ui.post(refresh)
    }

    override fun onPause() {
        ui.removeCallbacks(refresh)
        super.onPause()
    }

    private fun render() {
        val s = drive.recorder.state.value
        status.text = buildString {
            append(when {
                s.tripId != null && s.holding -> "Engine off — the trip stays open for 10 minutes"
                s.tripId != null -> "Recording ${s.tripId}"
                s.dongle == "no-ecu" -> "Dongle connected, waiting for the ignition"
                s.dongle == "connecting" -> "Connecting to the dongle"
                s.dongle == "connected" -> "The ECU answers"
                s.dongle == "error" -> "Dongle: ${s.detail}"
                else -> "Waiting for the dongle"
            })
            s.speedMph?.let { append("\nSpeed %.0f mph".format(it)) }
            s.rpm?.let { append(" · %.0f rpm".format(it)) }
            s.batteryV?.let { append("\nBattery %.2f V".format(it)) }
            s.readsPerS?.let { append(" · %.1f reads/s".format(it)) }
            if (s.tripId != null) append(if (s.gpsFix) "\nGPS: fix" else "\nGPS: searching")
        }
        val p = drive.prefs
        dongle.text = p.dongleAddress?.let { "${p.dongleName.ifEmpty { "Dongle" }} · $it" + (p.vin.takeIf { v -> v.isNotEmpty() }
            ?.let { v -> "\nVIN …${v.takeLast(6)}" } ?: "") } ?: "Not paired"
        permissions.text = missing().ifEmpty { listOf("All granted") }.joinToString("\n")
        house.text = if (p.houseKey.isEmpty()) "Not connected" else
            "Connected to ${p.houseName.ifEmpty { p.houseUrl }}" + (if (p.lastSync.isNotEmpty()) "\nLast sent ${p.lastSync}" else "")
        renderTrips()
    }

    private fun renderTrips() {
        trips.removeAllViews()
        val all = drive.store.trips()
        if (all.isEmpty()) {
            text(trips).text = "None yet"
            return
        }
        val day = SimpleDateFormat("MMM d, HH:mm", Locale.US)
        for (t in all.take(50)) {
            val state = t.optString("state")
            val started = t.optDouble("started", Double.NaN)
            val line = buildString {
                append(if (started.isNaN()) t.optString("id") else day.format(Date((started * 1000).toLong())))
                if (state != OPEN) {
                    val minutes = (t.optDouble("ended") - started) / 60
                    append(" · %.1f mi · %.0f min".format(t.optDouble("distance_mi"), minutes))
                }
                append(" · ").append(when (state) {
                    OPEN -> "recording"
                    SEALED -> "waiting for the house"
                    SYNCED -> "at the house"
                    else -> state
                })
            }
            text(trips).text = line
        }
    }

    // Permissions. Location "all the time" has its own page from Android 11 on.

    private fun missing(): List<String> {
        val out = mutableListOf<String>()
        if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) out += "Nearby devices (to talk to the dongle)"
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) out += "Location (the route)"
        else if (!granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) out += "Location all the time (to record with the screen off)"
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) out += "Notifications"
        val power = getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(packageName)) out += "Battery: unrestricted"
        return out
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("BatteryLife") // a companion app that records drives is what this exemption is for
    private fun askPermissions() {
        val first = mutableListOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) first += Manifest.permission.POST_NOTIFICATIONS
        val ask = first.filterNot(::granted)
        when {
            ask.isNotEmpty() -> requestPermissions(ask.toTypedArray(), 1)
            !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) ->
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
            !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) ->
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    // The dongle: Android's own pairing sheet lists the Bluetooth LE devices in reach.

    private fun pairDongle() {
        val cdm = getSystemService(CompanionDeviceManager::class.java)
        val request = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothLeDeviceFilter.Builder().build())
            .setSingleDevice(false)
            .build()
        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) {
                startIntentSenderForResult(intentSender, PAIR, null, 0, 0, 0)
            }

            @Deprecated("Android 12")
            override fun onDeviceFound(intentSender: IntentSender) {
                startIntentSenderForResult(intentSender, PAIR, null, 0, 0, 0)
            }

            override fun onFailure(error: CharSequence?) {
                toast("Pairing failed: $error")
            }
        }
        if (Build.VERSION.SDK_INT >= 33) cdm.associate(request, Executor { it.run() }, callback)
        else cdm.associate(request, callback, null)
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PAIR || resultCode != RESULT_OK || data == null) return
        val cdm = getSystemService(CompanionDeviceManager::class.java)
        val prefs = drive.prefs
        if (Build.VERSION.SDK_INT >= 33) {
            val info = data.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java) ?: return
            prefs.dongleAddress = info.deviceMacAddress?.toString()?.uppercase()
            prefs.dongleName = info.displayName?.toString() ?: ""
            prefs.associationId = info.id
        } else {
            @Suppress("DEPRECATION")
            val scan = data.getParcelableExtra<ScanResult>(CompanionDeviceManager.EXTRA_DEVICE) ?: return
            prefs.dongleAddress = scan.device.address.uppercase()
            prefs.dongleName = scan.scanRecord?.deviceName ?: ""
        }
        prefs.protocol = null // another dongle may be on another vehicle
        prefs.dongleAddress?.let {
            @Suppress("DEPRECATION")
            cdm.startObservingDevicePresence(it)
        }
        toast("Paired. CVDrive wakes when the dongle is in reach.")
        render()
    }

    // The house.

    private fun claim() {
        val url = houseUrl.text.toString().trim().trimEnd('/')
        val code = houseCode.text.toString().trim()
        if (!url.startsWith("http") || code.isEmpty()) {
            toast("Type the house address and the code")
            return
        }
        thread {
            try {
                val reply = House(url).claim(code, "${Build.MANUFACTURER} ${Build.MODEL}")
                val prefs = drive.prefs
                prefs.houseUrl = url
                prefs.houseKey = reply.getString("key")
                prefs.houseName = reply.optString("house")
                runOnUiThread {
                    houseCode.setText("")
                    toast("Connected to ${prefs.houseName.ifEmpty { url }}")
                    render()
                }
                SyncJob.schedule(this)
            } catch (e: Exception) {
                runOnUiThread { toast("Could not connect: ${e.message}") }
            }
        }
    }

    private fun syncNow() {
        thread {
            val left = try { SyncJob.syncAll(this) } catch (e: Exception) { true }
            runOnUiThread { toast(if (left) "Not everything was sent: is the phone at home?" else "Sent"); render() }
        }
    }

    // Plain views, built in code: one screen does not need a layout system.

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun title(t: String, size: Float = 18f) = TextView(this).apply {
        text = t
        textSize = size
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun text(parent: LinearLayout) = TextView(this).apply {
        textSize = 15f
        setTextColor(Color.rgb(200, 204, 212))
        setPadding(0, dp(2), 0, dp(2))
        parent.addView(this)
    }

    private fun field(hint: String, type: Int) = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_TEXT or type
        if (type == InputType.TYPE_CLASS_NUMBER) inputType = type
        setTextColor(Color.WHITE)
        setHintTextColor(Color.rgb(120, 124, 132))
    }

    private fun button(label: String, onTap: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onTap() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.START
        views.forEach { addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    companion object {
        private const val PAIR = 11
    }
}
