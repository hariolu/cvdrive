package com.cvapp.drive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cvapp.drive.house.Pairing
import com.cvapp.drive.ui.Bubble
import com.cvapp.drive.ui.EnginePage
import com.cvapp.drive.ui.Host
import com.cvapp.drive.ui.LivePage
import com.cvapp.drive.ui.Look
import com.cvapp.drive.ui.Page
import com.cvapp.drive.ui.SettingsPage
import com.cvapp.drive.ui.TripsPage
import com.cvapp.drive.ui.Ui
import com.cvapp.drive.update.Updates
import java.util.concurrent.Executor
import java.util.regex.Pattern
import kotlin.concurrent.thread

/*
 * The app's one window: the look's plain background, a page, and the bar of four tabs
 * at the bottom, as CVapp's screens sit on the house's look. Nothing here is
 * needed while driving: recording runs in DriveService and the notification
 * says what matters.
 */
class HomeActivity : Activity(), Host {
    override val activity: Activity get() = this
    override lateinit var ui: Ui
    override val updates by lazy { Updates(this) }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private val tabs = listOf(
        Triple("Drive", R.drawable.ic_mdi_speedometer) { h: Host -> LivePage(h) },
        Triple("Trips", R.drawable.ic_mdi_map_marker_path) { h: Host -> TripsPage(h) },
        Triple("Engine", R.drawable.ic_mdi_engine_outline) { h: Host -> EnginePage(h) },
        Triple("Settings", R.drawable.ic_mdi_cog_outline) { h: Host -> SettingsPage(h) },
    )
    private var tab = 0
    private val stack = mutableListOf<Page>()
    private val pageViews = mutableMapOf<Page, View>()
    private val tickers = mutableListOf<() -> Unit>()
    private var ticks = 0L
    private var bottomInset = 0
    private val tick = object : Runnable {
        override fun run() {
            stack.lastOrNull()?.tick(ticks)
            tickers.toList().forEach { it() }
            ticks++
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Look.load(this)
        ui = Ui(this)
        window.setDecorFitsSystemWindows(false)
        window.isNavigationBarContrastEnforced = false
        root = FrameLayout(this).apply { tag = "bg" }
        content = FrameLayout(this)
        root.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            tag = "popup"
            setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6))
            elevation = ui.dp(6).toFloat()
        }
        root.addView(nav, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM).apply { setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(12)) })
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            bottomInset = bars.bottom
            content.setPadding(0, bars.top, 0, maxOf(ime.bottom, bars.bottom + ui.dp(84)))
            (nav.layoutParams as FrameLayout.LayoutParams).bottomMargin = bars.bottom + ui.dp(12)
            nav.visibility = if (ime.bottom > 0) View.GONE else View.VISIBLE
            nav.requestLayout()
            insets
        }
        setContentView(root)
        buildNav()
        open(savedInstanceState?.getInt("tab") ?: 0)
        Bubble.paint(root, Look.current)
        // New in 0.6 and of the same group as the one allowed at pairing: Android grants it without a word.
        if (granted(Manifest.permission.BLUETOOTH_CONNECT) && !Presence.mayScan(this))
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_SCAN), 1)
        if (savedInstanceState == null && !pairFrom(intent)) updates.onLaunch()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pairFrom(intent)
    }

    // A pairing link from CV Panel: cvdrive://pair?house=…&code=…. Any web page could open
    // one, so the app asks first, showing where trips would go, and takes only a house on
    // the home network.
    private fun pairFrom(intent: Intent?): Boolean {
        val link = Pairing.parse(intent?.data) ?: return false
        intent?.data = null
        if (!Pairing.onHomeNetwork(link.house)) {
            toast("Not a house on the home network: ${link.house}")
            return true
        }
        open(tabs.lastIndex)
        var sheet: android.app.Dialog? = null
        sheet = ui.sheet(this, "Connect to the house?") { column ->
            column.addView(ui.text(15f, "text", ui.regular,
                "Trips from this phone will go to the house at\n${link.house}"), ui.gap(8))
            column.addView(ui.text(13f, "muted", ui.regular,
                if (drive.prefs.houseKey.isEmpty()) "Only on the home network, never through the internet."
                else "It replaces ${drive.prefs.houseName.ifEmpty { drive.prefs.houseUrl }}."), ui.gap(8))
            column.addView(ui.grid(listOf(
                ui.sub("Not now") { sheet?.dismiss() },
                ui.sub("Connect", on = true) {
                    sheet?.dismiss()
                    toast("Connecting…")
                    thread {
                        val res = runCatching { Pairing.claim(this, link.house, link.code) }
                        runOnUiThread {
                            toast(res.fold({ "Connected to $it" }, { "Could not connect: ${it.message}" }))
                            if (res.isSuccess) setLook(Look.current)
                        }
                    }
                },
            ), columns = 2, gap = 8), ui.gap(16))
        }
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    override fun onStart() {
        super.onStart()
        LauncherIcon.inView = true
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        LauncherIcon.inView = false
        thread { LauncherIcon.refresh(this) }
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
        updates.onResume()
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        updates.onDestroy()
        stack.forEach { it.gone() }
        super.onDestroy()
    }

    // Pages.

    private fun buildNav() {
        nav.removeAllViews()
        tabs.forEachIndexed { i, (name, icon, _) ->
            val on = i == tab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, ui.dp(4), 0, ui.dp(4))
                isClickable = true
                foreground = ui.ripple()
                setOnClickListener { open(i) }
                contentDescription = name
            }
            item.addView(ImageView(this).apply {
                setImageResource(icon)
                tag = if (on) "icon-on" else "muted"
                setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(4))
            }, LinearLayout.LayoutParams(ui.dp(58), ui.dp(32)))
            item.addView(TextView(this).apply {
                text = name
                textSize = 12f
                typeface = if (on) ui.semibold else ui.medium
                tag = if (on) "text" else "muted"
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ui.dp(4)
            })
            nav.addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        Bubble.paint(nav, Look.current)
    }

    private fun open(i: Int) {
        if (i == tab && stack.size == 1) {
            // A second tap on the tab scrolls its page back to the top.
            (pageViews[stack[0]] as? android.widget.ScrollView)?.smoothScrollTo(0, 0)
            return
        }
        tab = i
        stack.forEach { it.gone() }
        stack.clear()
        pageViews.clear()
        stack += tabs[i].third(this)
        show()
        buildNav()
    }

    private fun show() {
        val page = stack.last()
        val view = pageViews.getOrPut(page) { page.build().also { Bubble.paint(it, Look.current) } }
        content.removeAllViews()
        content.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun push(page: Page) {
        stack += page
        show()
    }

    override fun back() {
        if (stack.size <= 1) return
        val gone = stack.removeAt(stack.lastIndex)
        pageViews.remove(gone)
        gone.gone()
        show()
        stack.last().tick(0)
    }

    @Deprecated("Back is handled here for every Android this app runs on")
    override fun onBackPressed() {
        if (stack.size > 1) back() else if (tab != 0) open(0) else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun every(tick: () -> Unit): () -> Unit {
        tickers += tick
        return { tickers.remove(tick) }
    }

    override fun setLook(look: Look) {
        Look.save(this, look)
        val keep = stack.toList()
        keep.forEach { it.gone() }
        pageViews.clear()
        Bubble.paint(root, look)
        buildNav()
        stack.clear()
        // A page is rebuilt in the new colours; the settings page keeps its place.
        val scroll = (content.getChildAt(0) as? android.widget.ScrollView)?.scrollY ?: 0
        stack += keep.map { if (it is SettingsPage) SettingsPage(this) else it }
        show()
        (content.getChildAt(0) as? android.widget.ScrollView)?.post {
            (content.getChildAt(0) as? android.widget.ScrollView)?.scrollTo(0, scroll)
        }
    }

    override fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    // Permissions. Location "all the time" has its own page from Android 11 on.

    override fun permissions(): List<Pair<String, Boolean>> {
        val out = mutableListOf(
            "Nearby devices, to talk to the dongle" to
                (granted(Manifest.permission.BLUETOOTH_CONNECT) && Presence.mayScan(this)),
            "Location, for the route" to granted(Manifest.permission.ACCESS_FINE_LOCATION),
            "Location all the time, to record with the screen off" to granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
        )
        if (Build.VERSION.SDK_INT >= 33) out += "Notifications, for what is being recorded" to granted(Manifest.permission.POST_NOTIFICATIONS)
        out += "Battery unrestricted, so Android never stops a recording" to getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        return out
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("BatteryLife") // a companion app that records drives is what this exemption is for
    override fun askPermissions() {
        val first = mutableListOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.ACCESS_FINE_LOCATION,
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

    // The dongle: Android's own pairing sheet lists the Bluetooth LE devices in reach,
    // by default only those named as OBD dongles are (the Veepeak calls itself VEEPEAK).

    override fun pair(everything: Boolean) {
        val cdm = getSystemService(CompanionDeviceManager::class.java)
        val filter = BluetoothLeDeviceFilter.Builder()
        if (!everything) filter.setNamePattern(DONGLE_NAMES)
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter.build())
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
        prefs.dongleKind = "ble"
        prefs.protocol = null // another dongle may be on another vehicle
        Presence.watch(this)
        toast("Paired with ${prefs.dongleName.ifEmpty { "the dongle" }}. Connecting.")
        // Connect at once: the dongle is in reach, it was just picked from the list.
        DriveService.send(this, DriveService.ACTION_START)
    }

    companion object {
        private const val PAIR = 11
        private const val TICK_MS = 250L
        /** Names OBD dongles advertise: Veepeak's VEEPEAK, and the usual others. */
        private val DONGLE_NAMES: Pattern =
            Pattern.compile("(?i).*(veepeak|obd|elm|v-?link|vgate|icar|kiwi|lelink|carista|konnwei|scan|ios-vlink).*")
    }
}
