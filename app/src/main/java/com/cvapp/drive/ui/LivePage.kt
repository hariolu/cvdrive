package com.cvapp.drive.ui

import android.app.Dialog
import android.content.ClipData
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cvapp.drive.DriveService
import com.cvapp.drive.Prefs
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.trip.DriveState
import com.cvapp.drive.trip.Live
import com.cvapp.drive.trip.now
import kotlin.math.abs

/*
 * The drive as it happens: the dongle and the trip at the top, two readings large on
 * dials, a tile for each of the others with its last two minutes, and the trip computer.
 * Which readings and in what order is the driver's: hold one and drop it on another to
 * swap them; tap one for its last ten minutes, to show another reading there or to take
 * it off. Sideways, the dials and the trip sit on the left and the tiles on the right.
 * What the tab shows is read from the truck at least once a second while it is shown.
 * The moon opens the night view (NightPage).
 */
class LivePage(host: Host) : Page(host) {
    private val app get() = context.drive
    private val recorder get() = app.recorder
    private val live: Live get() = recorder.live
    private val prefs: Prefs get() = app.prefs

    private class Tile(val name: String, val value: TextView, val spark: SparkView)

    private lateinit var frame: FrameLayout
    private lateinit var statusIcon: ImageView
    private lateinit var statusName: TextView
    private lateinit var statusLine: TextView
    private lateinit var action: TextView
    private var scroller: ScrollView? = null
    private var slots: List<String> = emptyList()
    private var shown: Set<String> = emptySet()
    private val dials = mutableListOf<Pair<String, GaugeView>>()
    private val tiles = mutableListOf<Tile>()
    private val tripStats = mutableMapOf<String, TextView>()
    private var shownAction = ""
    private var tripStarted: Pair<String, Double>? = null
    private var swapped: Pair<Int, Int>? = null
    private var edge = 0
    /** Where the finger was when the drag began, in the window: the page moves only once it has left there. */
    private var dragFrom: Float? = null
    private var dragFree = false
    private val sideways get() = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    override fun build(): View {
        frame = FrameLayout(context)
        fill()
        return frame
    }

    /** Builds the page into its frame, for the way the screen is turned. */
    private fun fill() {
        slots = prefs.driveSlots
        shown = slots.toSet()
        dials.clear()
        tiles.clear()
        tripStats.clear()
        shownAction = ""
        frame.removeAllViews()
        frame.addView(if (sideways) sidewaysLayout() else uprightLayout(),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tick(0)
    }

    /** After a reading was moved, swapped, added or taken off. */
    private fun relayout() {
        val y = scroller?.scrollY ?: 0
        fill()
        Bubble.paint(frame, Look.current)
        scroller?.post { scroller?.scrollTo(0, y) }
    }

    private fun uprightLayout(): View {
        val column = ui.vertical().apply { setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(28)) }
        val head = ui.horizontal()
        head.addView(ui.text(30f, "text", ui.display, "Drive"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(quickButtons())
        column.addView(head)
        column.addView(statusCard(), ui.gap(16))
        column.addView(dialCard(), ui.gap(10))
        column.addView(ui.section("Readings", R.drawable.ic_mdi_gauge))
        column.addView(tileGrid(2), ui.gap(6))
        column.addView(editRow(), ui.gap(10))
        column.addView(ui.section("Trip", R.drawable.ic_mdi_map_marker_distance))
        column.addView(tripCard(), ui.gap(6))
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(column)
        }
        scroller = scroll
        listenForEdges(scroll, column)
        return scroll
    }

    private fun sidewaysLayout(): View {
        val root = ui.vertical().apply { setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(6)) }
        val top = ui.horizontal()
        top.addView(statusCard(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(quickButtons(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = ui.dp(10)
        })
        root.addView(top)
        val body = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val left = ui.vertical()
        left.addView(dialCard())
        left.addView(tripCard(), ui.gap(10))
        body.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(left)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.40f))
        val right = ui.vertical().apply { setPadding(0, 0, 0, ui.dp(10)) }
        right.addView(tileGrid(3))
        right.addView(editRow(), ui.gap(10))
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(right)
        }
        // The tiles take the larger part: three across, their names must fit.
        body.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.60f).apply { marginStart = ui.dp(10) })
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = ui.dp(10) })
        scroller = scroll
        listenForEdges(scroll, right)
        return root
    }

    // The parts.

    private fun quickButtons(): View {
        val row = ui.horizontal()
        row.addView(ui.iconButton(R.drawable.ic_mdi_screen_rotation, if (sideways) "Turn to portrait" else "Turn to landscape") { turn() })
        row.addView(ui.iconButton(R.drawable.ic_mdi_weather_night, "Night view") { host.push(NightPage(host)) },
            LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)).apply { marginStart = ui.dp(8) })
        return row
    }

    /** Upright to sideways and back; "with the phone" is in Settings. */
    private fun turn() {
        prefs.orientation = if (sideways) "upright" else "sideways"
        host.applyScreen()
    }

    private fun statusCard(): View {
        val status = ui.horizontal("card").apply { setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10)) }
        statusIcon = ui.icon(R.drawable.ic_mdi_bluetooth, size = 42)
        status.addView(statusIcon)
        val words = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
        statusName = ui.oneLine(ui.text(16f, "text", ui.semibold, "Dongle"))
        statusLine = ui.text(13.5f, "muted", ui.regular, "").apply { maxLines = 2 }
        words.addView(statusName)
        words.addView(statusLine, ui.lp().apply { topMargin = ui.dp(4) })
        status.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        action = ui.sub("Connect", on = true) { press() }
        status.addView(action)
        return status
    }

    private fun dialCard(): View {
        val card = ui.horizontal("card").apply {
            setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(2))
            gravity = Gravity.TOP
        }
        for (i in 0 until Slots.DIALS) {
            val name = slots[i]
            val c = Channels.of(name)
            val dial = GaugeView(context, ui.display, ui.medium).apply {
                label = c.label
                unit = if (c.fact) "" else c.unit
                val (from, to) = Dials.range(c, live.history(name)?.second)
                lo = from
                hi = to
                limit = Dials.limit(name, prefs)
                format = when {
                    name == "rpm" -> { v -> "%,.0f".format(v) }
                    c.fact -> { v -> Channels.words(name, v) }
                    else -> { v -> c.format(v) }
                }
                contentDescription = c.label
                foreground = ui.ripple()
                isClickable = true
            }
            slot(i, dial)
            card.addView(dial, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            dials += name to dial
        }
        return card
    }

    private fun tileGrid(columns: Int): View {
        val views = slots.drop(Slots.DIALS).mapIndexed { k, name ->
            val c = Channels.of(name)
            val card = ui.vertical("card").apply {
                setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(8))
                isClickable = true
                contentDescription = c.label
            }
            val head = ui.horizontal()
            head.addView(ImageView(context).apply {
                setImageResource(c.icon)
                tag = "muted"
            }, LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)))
            head.addView(ui.oneLine(ui.text(12.5f, "muted", ui.medium, c.label)),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(6) })
            card.addView(head)
            val value = ui.oneLine(ui.text(24f, "text", ui.semibold, "—"))
            card.addView(value, ui.gap(6))
            val spark = SparkView(context).apply { least = Dials.leastSpan(c) }
            card.addView(spark, ui.lp(height = ui.dp(26)).apply { topMargin = ui.dp(6) })
            slot(k + Slots.DIALS, card)
            tiles += Tile(name, value, spark)
            card
        }
        return ui.grid(views, columns, gap = 8)
    }

    private fun editRow(): View {
        val box = ui.vertical()
        val buttons = ui.horizontal()
        buttons.addView(ui.sub("Add a reading", R.drawable.ic_mdi_plus) { pick(null) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (slots != Prefs.DEFAULT_SLOTS) buttons.addView(ui.sub("Defaults", R.drawable.ic_mdi_restore) {
            prefs.driveSlots = Prefs.DEFAULT_SLOTS
            relayout()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(8) })
        box.addView(buttons)
        box.addView(ui.text(12.5f, "faint", ui.regular,
            "Hold a reading and drop it on another to swap them. Tap one for its last ten minutes, " +
                "to show another reading there or to take it off."), ui.gap(8))
        return box
    }

    private fun tripCard(): View {
        val card = ui.card()
        val views = listOf("distance" to "Distance", "time" to "Time", "fuel" to "Fuel used",
            "mpg" to "Economy", "top" to "Top speed", "gps" to "GPS").map { (key, label) ->
            val box = ui.vertical()
            box.addView(ui.oneLine(ui.text(11.5f, "muted", ui.medium, label)))
            val v = ui.oneLine(ui.text(17f, "text", ui.semibold, "—"))
            box.addView(v, ui.lp().apply { topMargin = ui.dp(3) })
            tripStats[key] = v
            box
        }
        card.addView(ui.grid(views, 3, gap = 10))
        return card
    }

    // Moving, swapping, adding and taking off readings.

    private fun slot(index: Int, view: View) {
        view.setOnClickListener { open(index) }
        view.setOnLongClickListener { v ->
            v.startDragAndDrop(ClipData.newPlainText("CVDrive", Channels.of(slots[index]).label), View.DragShadowBuilder(v), index, 0)
            v.alpha = 0.35f
            true
        }
        view.setOnDragListener { v, e -> drag(index, v, e) }
    }

    private fun drag(index: Int, v: View, e: DragEvent): Boolean {
        val from = e.localState as? Int ?: return false
        when (e.action) {
            DragEvent.ACTION_DRAG_ENTERED -> if (index != from) v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(120).start()
            DragEvent.ACTION_DRAG_EXITED -> v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            DragEvent.ACTION_DRAG_LOCATION -> edgeAt(v, e.y)
            DragEvent.ACTION_DROP -> {
                endDrag()
                if (index != from) swapped = from to index
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                endDrag()
                v.animate().cancel()
                v.alpha = 1f
                v.scaleX = 1f
                v.scaleY = 1f
                swapped?.let { (a, b) ->
                    swapped = null
                    prefs.driveSlots = Slots.swap(prefs.driveSlots, a, b)
                    frame.post { relayout() }
                }
            }
        }
        return true
    }

    private val edgeScroll = object : Runnable {
        override fun run() {
            val s = scroller ?: return
            if (edge == 0) return
            s.scrollBy(0, edge * ui.dp(12))
            s.postOnAnimation(this)
        }
    }

    /** A finger held near the top or bottom of the scrolling part moves it, so a reading can go anywhere. */
    private fun edgeAt(v: View, y: Float) {
        val s = scroller ?: return
        val at = IntArray(2)
        val scrollAt = IntArray(2)
        v.getLocationInWindow(at)
        s.getLocationInWindow(scrollAt)
        // A reading picked up near the top or bottom must not start the page moving by itself.
        val inWindow = at[1] + y
        val start = dragFrom ?: inWindow.also { dragFrom = it }
        if (!dragFree && abs(inWindow - start) < ui.dp(24)) return
        dragFree = true
        val inside = inWindow - scrollAt[1]
        val zone = ui.dp(72)
        val was = edge
        edge = when {
            inside < zone -> -1
            inside > s.height - zone -> 1
            else -> 0
        }
        if (edge != 0 && was == 0) s.postOnAnimation(edgeScroll)
    }

    private fun endDrag() {
        edge = 0
        dragFrom = null
        dragFree = false
    }

    /** The gaps between the tiles hear a drag too: a finger over them still moves the page. */
    private fun listenForEdges(vararg views: View) {
        for (view in views) view.setOnDragListener { v, e ->
            when (e.action) {
                DragEvent.ACTION_DRAG_LOCATION -> edgeAt(v, e.y)
                DragEvent.ACTION_DROP, DragEvent.ACTION_DRAG_ENDED -> endDrag()
            }
            true
        }
    }

    private fun open(index: Int) {
        val name = slots.getOrNull(index) ?: return
        LiveSheet.open(host, name, replace = { pick(index) },
            remove = if (index >= Slots.DIALS) ({ prefs.driveSlots = Slots.remove(prefs.driveSlots, index); relayout() }) else null)
    }

    /** A reading to show at [index], or to add when it is null. */
    private fun pick(index: Int?) {
        Readings.pick(host, live, slots, slots.getOrNull(index ?: -1),
            if (index != null) "A reading shown elsewhere on the tab changes places with this one." else null) { name ->
            prefs.driveSlots = Slots.put(prefs.driveSlots, index, name)
            relayout()
        }
    }

    // The dongle's button.

    /** Nearby devices not yet allowed: nothing can reach a Bluetooth dongle until it is. */
    private fun blocked(): Boolean = prefs.dongleKind != "tcp" &&
        context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun press() {
        val s = recorder.state.value
        if (blocked()) {
            host.askPermissions()
            return
        }
        if (s.dongle == "idle" || s.dongle == "error") {
            if (prefs.dongleAddress == null && prefs.dongleKind != "tcp") {
                host.pair(false)
                return
            }
            DriveService.send(context, DriveService.ACTION_START)
        } else {
            DriveService.send(context, DriveService.ACTION_STOP)
        }
    }

    override fun tick(n: Long) {
        val s = recorder.state.value
        val tcp = prefs.dongleKind == "tcp"
        statusName.text = if (tcp) "Test dongle" else prefs.dongleName.ifEmpty { if (prefs.dongleAddress == null) "No dongle" else "Dongle" }
        statusLine.text = statusText(s)
        val connected = s.dongle == "connected" || s.dongle == "no-ecu"
        statusIcon.setImageResource(when {
            s.tripId != null -> R.drawable.ic_mdi_record_circle_outline
            connected -> R.drawable.ic_mdi_bluetooth_connect
            s.dongle == "error" -> R.drawable.ic_mdi_bluetooth_off
            else -> R.drawable.ic_mdi_bluetooth
        })
        val iconTag = if (connected || s.tripId != null) "icon-on" else "icon"
        if (statusIcon.tag != iconTag) {
            statusIcon.tag = iconTag
            Bubble.paint(statusIcon, Look.current)
        }
        val wanted = when {
            blocked() -> "Allow"
            s.dongle == "idle" || s.dongle == "error" -> if (prefs.dongleAddress == null && !tcp) "Pair" else "Connect"
            else -> "Stop"
        }
        if (wanted != shownAction) {
            shownAction = wanted
            action.text = wanted
            action.tag = if (wanted == "Stop") "sub" else "sub-on"
            Bubble.paint(action, Look.current)
        }

        val look = Look.current
        val active = app.watch.active()
        for ((name, dial) in dials) {
            val v = live.now(name, Live.freshFor(name))
            dial.set(v)
            dial.alarm = name in active || (name == "rpm" && v != null && v >= Dials.REVS_HIGH)
        }
        val t = now()
        for (tile in tiles) {
            val c = Channels.of(tile.name)
            val v = live.now(tile.name, Live.freshFor(tile.name))
            val alarm = tile.name in active
            tile.value.text = valueText(c, v, look)
            tile.value.setTextColor(if (alarm) look.danger else look.text)
            if (n % 2 == 0L) {
                val (times, values) = live.history(tile.name, SPARK_S) ?: (DoubleArray(0) to DoubleArray(0))
                tile.spark.alarm = alarm
                tile.spark.set(times, values, t - SPARK_S, t)
            }
        }

        val trip = s.tripId
        if (trip != null && tripStarted?.first != trip) {
            tripStarted = trip to (app.store.readState(trip)?.optDouble("started", t) ?: t)
        }
        tripStats["distance"]?.text = if (trip == null) "—" else Fmt.miles(live.distanceMi)
        tripStats["time"]?.text = tripStarted?.takeIf { trip != null }?.let { Fmt.minutes(t - it.second) } ?: "—"
        tripStats["fuel"]?.text = if (trip == null) "—" else "%.2f gal".format(live.gallons)
        tripStats["mpg"]?.text = live.averageMpg?.takeIf { trip != null }?.let { "%.1f mpg".format(it) } ?: "—"
        tripStats["top"]?.text = if (trip == null) "—" else "%.0f mph".format(live.topMph)
        tripStats["gps"]?.text = when {
            trip == null -> "Off"
            s.gpsFix -> "Fix"
            else -> "No fix"
        }

        // What is shown is read at least once a second, for as long as the tab keeps ticking.
        live.focus = shown
        live.focusUntil = t + 2.0
        host.keepScreenOn(prefs.keepScreenOn && (s.dongle == "connected" || (trip != null && !s.holding)))
    }

    /** The number large and its unit small after it, on one baseline; a fact in words. */
    private fun valueText(c: Channel, v: Double?, look: Look): CharSequence {
        if (c.fact || v == null || c.unit.isEmpty()) return c.withUnit(v)
        val number = c.format(v)
        return SpannableString(number + c.gap + c.unit).apply {
            val from = number.length + c.gap.length
            // A degree sign keeps its size: made small it sinks to the baseline and reads as a dot.
            if (c.unit != "°") setSpan(RelativeSizeSpan(0.54f), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(look.text2), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    override fun gone() {
        live.focusUntil = 0.0
        endDrag()
        host.keepScreenOn(false)
    }

    private fun statusText(s: DriveState): String {
        val rate = s.readsPerS?.let { " · %.1f readings a second".format(it) } ?: ""
        return when {
            blocked() -> "Allow Nearby devices so CVDrive can reach the dongle"
            s.tripId != null && s.holding -> "Engine off · the trip stays open 10 min"
            s.tripId != null -> "Recording$rate"
            s.dongle == "connected" -> "The ECU answers$rate"
            s.dongle == "no-ecu" -> "Connected · waiting for the ignition"
            s.dongle == "connecting" -> "Connecting…"
            s.dongle == "looking" -> "Not in reach · looking for it"
            s.dongle == "error" -> s.detail.ifEmpty { "Could not connect" }
            prefs.dongleAddress == null && prefs.dongleKind != "tcp" -> "Not paired yet"
            else -> "Wakes by itself when the dongle is in reach"
        }
    }

    companion object {
        /** A tile's line: its last two minutes. */
        private const val SPARK_S = 120.0
    }
}

/** A reading's last ten minutes in a pop-up, moving while it is open; from the Drive tab, with what can be done to its place. */
object LiveSheet {
    fun open(host: Host, name: String, replace: (() -> Unit)? = null, remove: (() -> Unit)? = null) {
        val ui = host.ui
        val live = host.activity.drive.recorder.live
        val c = Channels.of(name)
        lateinit var chart: ChartView
        lateinit var nowV: TextView
        lateinit var low: TextView
        lateinit var high: TextView
        lateinit var dialog: Dialog
        fun then(action: () -> Unit) {
            dialog.dismiss()
            action()
        }
        dialog = ui.sheet(host.activity, c.label) { column ->
            val row = ui.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            fun stat(label: String): TextView {
                val box = ui.vertical()
                box.addView(ui.text(12f, "muted", ui.medium, label))
                val v = ui.text(20f, "text", ui.semibold, "—")
                box.addView(v, ui.lp().apply { topMargin = ui.dp(3) })
                row.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                return v
            }
            nowV = stat("Now")
            low = stat("Low, 10 min")
            high = stat("High, 10 min")
            column.addView(row, ui.gap(14))
            chart = ChartView(host.activity, ui.medium).apply {
                unit = c.unit
                decimals = c.decimals
            }
            column.addView(chart, ui.lp(height = ui.dp(220)).apply { topMargin = ui.dp(14) })
            if (replace != null || remove != null) {
                val buttons = ui.horizontal()
                if (replace != null) buttons.addView(ui.sub("Show another", R.drawable.ic_mdi_swap_horizontal) { then(replace) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (remove != null) buttons.addView(ui.sub("Take off", R.drawable.ic_mdi_delete_outline) { then(remove) }.apply { tag = "danger" },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (replace != null) marginStart = ui.dp(8) })
                column.addView(buttons, ui.gap(16))
            }
        }
        fun draw() {
            val t = now()
            val (times, values) = live.history(name, Live.KEEP_S) ?: (DoubleArray(0) to DoubleArray(0))
            chart.window = t - Live.KEEP_S to t
            chart.set(times, values)
            nowV.text = c.withUnit(live.now(name, 30.0))
            low.text = c.withUnit(values.minOrNull())
            high.text = c.withUnit(values.maxOrNull())
        }
        draw()
        var n = 0
        val stop = host.every { if (n++ % 2 == 0) draw() }
        dialog.setOnDismissListener { stop() }
    }
}
