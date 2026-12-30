package com.cvapp.drive.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.Prefs
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.trip.Live
import com.cvapp.drive.trip.now
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The night view: the readings the driver picks, as large white figures on black over the
 * whole screen, so an AMOLED screen lights the figures and nothing else, at a brightness of
 * its own. A tap shows the controls for a few seconds (close, dimmer, brighter, turn, add)
 * at the top and what a tap does at the foot; while they show, a tap on a figure opens its
 * last ten minutes, to show another reading there or to take it off. A figure past its
 * warning's line is red.
 */
class NightPage(host: Host) : Page(host) {
    override val fullScreen: Boolean get() = true
    private val app get() = context.drive
    private val live: Live get() = app.recorder.live
    private val prefs: Prefs get() = app.prefs
    private lateinit var frame: FrameLayout
    private lateinit var bar: LinearLayout
    private lateinit var hint: TextView
    private lateinit var level: TextView
    private val figures = mutableListOf<Figure>()
    private var slots: List<String> = emptyList()
    /** Until when the controls show. */
    private var barUntil = 0.0
    private val sideways get() = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    override fun build(): View {
        frame = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        fill()
        host.brightness(prefs.nightBrightness)
        return frame
    }

    /** The figures in a grid that fills the screen, the controls over its top. */
    private fun fill() {
        slots = prefs.nightSlots
        figures.clear()
        frame.removeAllViews()
        slots.forEachIndexed { index, name ->
            figures += Figure(context, Channels.of(name), ui).apply {
                isClickable = true
                foreground = ui.ripple()
                contentDescription = Channels.of(name).label
                setOnClickListener { tapped(index) }
                sized = { sizeAlike() }
            }
        }
        val columns = bestColumns()
        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(GRID_PAD), ui.dp(GRID_PAD), ui.dp(GRID_PAD), ui.dp(GRID_PAD))
        }
        figures.chunked(columns).forEach { inRow ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            inRow.forEach { row.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)) }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        frame.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(controls(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        frame.addView(hint(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        showBar(now() < barUntil)
        tick(0)
    }

    private fun controls(): View {
        bar = ui.vertical().apply {
            // Black under the controls, hiding the names there, then fading out over the figures.
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.BLACK, Color.BLACK, Color.BLACK, Color.TRANSPARENT))
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(36))
            // A tap on the controls' ground does not reach the figure under it.
            isClickable = true
        }
        val row = ui.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(ui.iconButton(R.drawable.ic_mdi_close, "Close the night view") { host.back() })
        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(ui.iconButton(R.drawable.ic_mdi_brightness_5, "Dimmer") { step(-1) })
        level = ui.text(14f, "muted", ui.semibold).apply {
            gravity = Gravity.CENTER
            minWidth = ui.dp(60)
        }
        row.addView(level)
        row.addView(ui.iconButton(R.drawable.ic_mdi_brightness_7, "Brighter") { step(1) })
        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(ui.iconButton(R.drawable.ic_mdi_screen_rotation, if (sideways) "Turn to portrait" else "Turn to landscape") { turn() })
        if (slots.size < Slots.NIGHT_MOST) {
            row.addView(ui.iconButton(R.drawable.ic_mdi_plus, "Add a reading") { pick(null) },
                LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)).apply { marginStart = ui.dp(8) })
        }
        bar.addView(row)
        Bubble.paint(bar, Look.current)
        showLevel()
        return bar
    }

    /** What a tap on a figure does, at the foot of the screen, where the figures leave room. */
    private fun hint(): View {
        hint = ui.text(13f, "muted", ui.regular,
            "Tap a reading for its last ten minutes, to show another there or to take it off.").apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.BLACK, Color.BLACK, Color.argb(0xD9, 0, 0, 0), Color.TRANSPARENT))
            setPadding(ui.dp(16), ui.dp(28), ui.dp(16), ui.dp(14))
        }
        Bubble.paint(hint, Look.current)
        return hint
    }

    private fun showBar(on: Boolean) {
        val v = if (on) View.VISIBLE else View.GONE
        if (bar.visibility != v) bar.visibility = v
        if (hint.visibility != v) hint.visibility = v
    }

    /** As many columns as give the figures the largest size on this screen, turned as it is. */
    private fun bestColumns(): Int {
        val screen = host.activity.windowManager.currentWindowMetrics.bounds
        val w = (screen.width() - 2 * ui.dp(GRID_PAD)).toFloat()
        val h = (screen.height() - 2 * ui.dp(GRID_PAD)).toFloat()
        val n = figures.size
        return (1..n).maxByOrNull { columns ->
            val rows = (n + columns - 1) / columns
            figures.minOf { it.fitIn(w / columns, h / rows) }
        } ?: 1
    }

    /** All the figures at one size, the largest at which each fits its place: a screen of even figures. */
    private fun sizeAlike() {
        val size = figures.map { it.fit() }.filter { it > 0 }.minOrNull() ?: return
        figures.forEach { it.shared = size }
    }

    /** The first tap shows the controls; with them shown, a tap on a figure opens it. */
    private fun tapped(index: Int) {
        val shown = bar.visibility == View.VISIBLE
        keepBar()
        if (!shown) return
        val name = slots.getOrNull(index) ?: return
        LiveSheet.open(host, name, replace = { pick(index) },
            remove = if (slots.size > 1) ({ prefs.nightSlots = Slots.remove(prefs.nightSlots, index, fixed = 0); fill() }) else null)
    }

    private fun pick(index: Int?) {
        keepBar()
        Readings.pick(host, live, slots, slots.getOrNull(index ?: -1),
            if (index != null) "A reading shown elsewhere in the night view changes places with this one." else null) { name ->
            prefs.nightSlots = Slots.put(prefs.nightSlots, index, name, Slots.NIGHT_MOST)
            fill()
        }
    }

    private fun step(by: Int) {
        keepBar()
        val at = LEVELS.indexOfFirst { it >= prefs.nightBrightness - 0.001f }.let { if (it < 0) LEVELS.lastIndex else it }
        val next = LEVELS[(at + by).coerceIn(0, LEVELS.lastIndex)]
        prefs.nightBrightness = next
        host.brightness(next)
        showLevel()
    }

    private fun showLevel() {
        level.text = "${(prefs.nightBrightness * 100).roundToInt()}%"
    }

    private fun turn() {
        keepBar()
        prefs.orientation = if (sideways) "upright" else "sideways"
        host.applyScreen()
    }

    private fun keepBar() {
        barUntil = now() + BAR_S
        showBar(true)
    }

    override fun tick(n: Long) {
        val active = app.watch.active()
        for (f in figures) {
            val name = f.channel.name
            val v = live.now(name, Live.freshFor(name))
            f.set(v, name in active || (name == "rpm" && v != null && v >= Dials.REVS_HIGH))
        }
        val t = now()
        if (bar.visibility == View.VISIBLE && t >= barUntil) showBar(false)
        // What is shown is read at least once a second, as on the Drive tab.
        live.focus = slots.toSet()
        live.focusUntil = t + 2.0
        val s = app.recorder.state.value
        host.keepScreenOn(prefs.keepScreenOn && (s.dongle == "connected" || (s.tripId != null && !s.holding)))
    }

    override fun gone() {
        live.focusUntil = 0.0
        host.keepScreenOn(false)
    }

    companion object {
        private const val BAR_S = 5.0
        private const val GRID_PAD = 12
        /** The screen's brightness, in steps: the lowest ones are for a dark road. */
        private val LEVELS = floatArrayOf(0.02f, 0.05f, 0.1f, 0.15f, 0.25f, 0.4f, 0.6f, 1f)
    }
}

/**
 * A reading as a large figure: its name small at the top, the figure large, the unit after
 * it. The size is set by the widest the figure gets (its digits all eights, digits all one
 * width), so it does not jump as the reading changes; the page gives all its figures one size.
 */
class Figure(context: Context, val channel: Channel, ui: Ui) : View(context) {
    private var value: Double? = null
    private var alarm = false
    private var drawn: String? = null
    private val density = resources.displayMetrics.density
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ui.medium
        color = NAME
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15f, resources.displayMetrics)
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ui.display
        fontFeatureSettings = "tnum"
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ui.medium
        color = UNIT
    }
    private val widest = widest(channel)
    private var label: CharSequence = channel.label
    /** Told when the figure has its place, so the page can size them all alike. */
    var sized: (() -> Unit)? = null
    /** The size the page gives all its figures; 0 until it has. */
    var shared = 0f
        set(v) {
            if (v == field) return
            field = v
            invalidate()
        }

    fun set(v: Double?, alarm: Boolean) {
        val key = (if (v == null) "—" else figure(v)) + alarm
        if (key == drawn) return
        drawn = key
        value = v
        this.alarm = alarm
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        label = TextUtils.ellipsize(channel.label, name, w - 2 * PAD * density, TextUtils.TruncateAt.END)
        sized?.invoke()
    }

    // The place for the figure: under the name, inside the padding.
    private val pad get() = PAD * density
    private val top get() = pad - name.ascent() + name.descent()
    private val roomW get() = width - 2 * pad
    private val roomH get() = height - top - pad

    /** The largest size at which this figure, at its widest, fits its place; a fact in words sets no limit. */
    fun fit(): Float = fitIn(width.toFloat(), height.toFloat())

    /** The same for a place of [w] by [h], before the figure has one. */
    fun fitIn(w: Float, h: Float): Float {
        val roomW = w - 2 * pad
        val roomH = h - top - pad
        if (roomW <= 0 || roomH <= 0) return 0f
        if (channel.fact) return Float.MAX_VALUE
        return min(REF * roomW / widthAt(REF, widest, unit()), roomH * 0.9f / DIGIT)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawText(label, 0, label.length, pad, pad - name.ascent(), name)
        val w = roomW
        val h = roomH
        if (w <= 0 || h <= 0) return
        val v = value
        if (v == null) {
            // No reading: a dash, not a figure's size.
            big.textSize = min(if (shared > 0) shared else fit(), h * 0.9f / DIGIT) * 0.45f
            big.color = NONE
            canvas.drawText("—", pad + (w - big.measureText("—")) / 2, top + h / 2 + big.textSize * 0.27f, big)
            return
        }
        val figure = figure(v)
        val unit = unit()
        // Words, or a reading past its dial, may need less than the shared size.
        val own = min(REF * w / max(widthAt(REF, widest, unit), widthAt(REF, figure, unit)), h * 0.9f / DIGIT)
        val size = if (shared > 0) min(shared, own) else own
        val x = pad + (w - widthAt(size, figure, unit)) / 2
        val base = top + h / 2 + size * DIGIT / 2
        big.textSize = size
        big.color = if (alarm) Look.current.danger else Color.WHITE
        canvas.drawText(figure, x, base, big)
        if (unit.isNotEmpty()) {
            small.textSize = size * UNIT_SIZE
            canvas.drawText(unit, x + big.measureText(figure) + size * GAP, base, small)
        }
    }

    private fun widthAt(size: Float, figure: String, unit: String): Float {
        big.textSize = size
        var w = big.measureText(figure)
        if (unit.isNotEmpty()) {
            small.textSize = size * UNIT_SIZE
            w += size * GAP + small.measureText(unit)
        }
        return w
    }

    /** The number, with a bare degree sign on it; a fact in words. */
    private fun figure(v: Double): String = when {
        channel.fact -> channel.withUnit(v)
        channel.unit == "°" -> channel.format(v) + "°"
        else -> channel.format(v)
    }

    private fun unit(): String = if (channel.fact || channel.unit == "°") "" else channel.unit

    companion object {
        private const val PAD = 14f
        private const val REF = 100f
        /** A digit's height in Inter Display, as a part of the type's size. */
        private const val DIGIT = 0.74f
        private const val UNIT_SIZE = 0.3f
        private const val GAP = 0.08f
        private const val NAME = 0xFF8A8A8A.toInt()
        private const val UNIT = 0xFF9E9E9E.toInt()
        private const val NONE = 0xFF5C5C5C.toInt()

        /** The widest the reading's figure gets on its dial's range, digits as eights. */
        fun widest(c: Channel): String {
            if (c.fact) return ""
            val (lo, hi) = Dials.range(c, null)
            val eights = Regex("[0-9]")
            val a = c.format(hi).replace(eights, "8")
            val b = c.format(lo).replace(eights, "8")
            return (if (b.length > a.length) b else a) + (if (c.unit == "°") "°" else "")
        }
    }
}
