package com.cvapp.drive.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.cvapp.drive.Prefs
import com.cvapp.drive.alert.Rule
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/*
 * The Drive tab's two large readings as dials, and the small line each tile draws of
 * its last two minutes. A dial moves to each new reading over a fraction of a second,
 * so speed and engine speed read as they change rather than in jumps four times a
 * second. Past a warning's line the arc and the number turn red, as the shade does.
 */

object Dials {
    /** Each reading's dial, in its own unit. What is not named here takes its range from its unit or its readings. */
    private val ranges = mapOf(
        "speed" to (0.0 to 100.0), "rpm" to (0.0 to 6500.0),
        "coolant_temp" to (100.0 to 260.0), "oil_temp" to (100.0 to 300.0), "intake_temp" to (0.0 to 160.0),
        "ambient_temp" to (-20.0 to 120.0),
        "battery_voltage" to (10.0 to 16.0), "control_module_voltage" to (10.0 to 16.0), "dongle_voltage" to (10.0 to 16.0),
        "maf" to (0.0 to 200.0), "timing_advance" to (-10.0 to 50.0), "mpg_instant" to (0.0 to 50.0),
        "commanded_mixture" to (0.7 to 1.3), "fuel_rate" to (0.0 to 40.0), "manifold_pressure" to (0.0 to 105.0),
        "barometric_pressure" to (60.0 to 110.0),
    )

    fun range(c: Channel, readings: DoubleArray?): Pair<Double, Double> = known(c) ?: when {
        readings != null && readings.isNotEmpty() -> {
            val s = Scale.of(readings.min(), readings.max(), false, Math.pow(10.0, -c.decimals.toDouble()))
            s.lo to s.hi
        }
        else -> 0.0 to 100.0
    }

    /** A reading's range by its name or unit, when it has one that does not depend on the readings. */
    private fun known(c: Channel): Pair<Double, Double>? = ranges[c.name] ?: when {
        c.unit == "%" && ("trim" in c.name || c.name == "egr_error") -> -25.0 to 25.0
        c.unit == "%" -> 0.0 to 100.0
        c.name.startsWith("catalyst_temp") -> 0.0 to 1800.0
        c.unit == "°F" -> 0.0 to 260.0
        else -> null
    }

    /**
     * The least a tile's line spans from top to bottom: a twentyfifth of the dial, and never
     * under four steps of the last digit, so the last digit flickering is not drawn as a cliff.
     */
    fun leastSpan(c: Channel): Double {
        val digit = Math.pow(10.0, -c.decimals.toDouble())
        val dial = known(c)?.let { (it.second - it.first) / 25 } ?: 0.0
        return maxOf(4 * digit, dial)
    }

    /** Where a dial turns red and which way: the warning's line while the warning is on, or the engine's own. */
    fun limit(name: String, prefs: Prefs): Pair<Double, Boolean>? {
        val rule = Rule.values().firstOrNull { it.channel == name }
        if (rule != null) return prefs.rule(rule).takeIf { it.on }?.let { it.line to rule.above }
        return if (name == "rpm") REVS_HIGH to true else null
    }

    /** The VQ40 makes its power at 5600 and cuts in about 6500: the dial turns red a little short of that. */
    const val REVS_HIGH = 5500.0
}

class GaugeView(context: Context, private val face: Typeface, private val small: Typeface) : View(context) {
    companion object {
        /** The same above the scale and under the name. */
        const val PAD_DP = 4f
    }

    var look: Look = Look.current
        set(value) { field = value; invalidate() }
    var label = ""
    var unit = ""
    var lo = 0.0
    var hi = 100.0
    /** Where the scale turns red, and whether above or below it. */
    var limit: Pair<Double, Boolean>? = null
    /** Past a warning's line now: the arc and the number are red. */
    var alarm = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** How a value is written in the middle. */
    var format: (Double) -> String = { "%.0f".format(it) }

    private val density = resources.displayMetrics.density
    private var target: Double? = null
    private var shown = Double.NaN
    private var lastFrame = 0L
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textAlign = Paint.Align.CENTER }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = small; textAlign = Paint.Align.CENTER }
    private val box = RectF()
    private val outer = RectF()

    fun set(value: Double?) {
        if (value == target) return
        target = value
        if (value != null && shown.isNaN()) shown = value
        if (value == null) shown = Double.NaN
        lastFrame = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    /**
     * The dial's measures for a width: the arc's centre is placed so the space above the
     * scale's red edge equals the space under the name, [PAD_DP] each, and the view is
     * exactly as tall as that.
     */
    private class Shape(val d: Float, val stroke: Float, val r: Float, val cy: Float, val height: Float)

    private fun shape(w: Float): Shape {
        val d = w
        val stroke = d * 0.075f
        // Room outside the arc for the red part of the scale, which runs along its outer edge.
        val r = d / 2 - stroke * 0.62f - stroke * 0.16f - stroke / 2 - 2 * density
        val pad = PAD_DP * density
        val cy = pad + r + stroke * 0.78f
        words.textSize = max(11 * density, d * 0.075f)
        val bottom = cy + d * 0.30f + words.descent()
        return Shape(d, stroke, r, cy, bottom + pad)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, resolveSize(shape(w.toFloat()).height.toInt(), heightMeasureSpec))
    }

    private fun fraction(v: Double) = ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat()

    override fun onDraw(canvas: Canvas) {
        // Move toward the reading: most of the way in about a tenth of a second.
        val t = target
        if (t != null && !shown.isNaN()) {
            val frame = SystemClock.uptimeMillis()
            val dt = (frame - lastFrame).coerceIn(0, 100) / 1000.0
            lastFrame = frame
            shown = t + (shown - t) * exp(-dt / 0.09)
            if (kotlin.math.abs(shown - t) > (hi - lo) / 2000) postInvalidateOnAnimation() else shown = t
        }

        val g = shape(width.toFloat())
        val d = g.d
        val stroke = g.stroke
        val r = g.r
        val cx = width / 2f
        val cy = g.cy
        box.set(cx - r, cy - r, cx + r, cy + r)
        val start = 150f
        val sweep = 240f

        arc.strokeWidth = stroke
        arc.shader = null
        arc.color = Look.withAlpha(look.text, 0.09f)
        canvas.drawArc(box, start, sweep, false, arc)

        // The red part of the scale: thin, along the outer edge.
        limit?.let { (line, above) ->
            val f = fraction(line)
            arc.strokeWidth = stroke * 0.32f
            arc.color = Look.withAlpha(look.danger, 0.7f)
            outer.set(box)
            outer.inset(-stroke * 0.62f, -stroke * 0.62f)
            if (above) canvas.drawArc(outer, start + sweep * f, sweep * (1 - f), false, arc)
            else canvas.drawArc(outer, start, sweep * f, false, arc)
        }

        // The reading: from zero when the scale holds it (trims), from the bottom otherwise.
        if (!shown.isNaN()) {
            val base = if (lo < 0 && hi > 0) fraction(0.0) else 0f
            val f = fraction(shown)
            arc.strokeWidth = stroke
            arc.color = if (alarm) look.danger else look.accent
            val from = min(base, f)
            val span = max(kotlin.math.abs(f - base) * sweep, 0.5f)
            canvas.drawArc(box, start + from * sweep, span, false, arc)
        }

        number.color = if (alarm) look.danger else look.text
        val text = if (shown.isNaN()) "–" else format(shown)
        // As large as fits inside the arc: "1,822" and "14.12" take the room "30" leaves.
        number.textSize = d * 0.24f
        val room = r * 1.45f
        val wide = number.measureText(text)
        if (wide > room) number.textSize *= room / wide
        canvas.drawText(text, cx, cy + d * 0.08f, number)
        words.textSize = max(11 * density, d * 0.075f)
        words.color = look.text2
        canvas.drawText(unit, cx, cy + d * 0.18f, words)
        words.color = look.text3
        canvas.drawText(label, cx, cy + d * 0.30f, words)
    }
}

/** A reading's last minutes as a line: no axes, the shape is what is read. */
class SparkView(context: Context) : View(context) {
    var look: Look = Look.current
        set(value) { field = value; invalidate() }
    var alarm = false
    /** The least the line spans from top to bottom, in the reading's unit. */
    var least = 0.0
    private var t = DoubleArray(0)
    private var v = DoubleArray(0)
    private var window = 0.0 to 1.0
    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * density; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val area = Path()
    /** The fill's fade, made again only when the height or the colour changes. */
    private var fade: Triple<Int, Int, LinearGradient>? = null

    fun set(times: DoubleArray, values: DoubleArray, from: Double, to: Double) {
        t = times
        v = values
        window = from to to
        invalidate()
    }

    private fun fadeFor(colour: Int): LinearGradient =
        fade?.takeIf { it.first == height && it.second == colour }?.third
            ?: LinearGradient(0f, 0f, 0f, height.toFloat(), Look.withAlpha(colour, 0.22f), Look.withAlpha(colour, 0f),
                Shader.TileMode.CLAMP).also { fade = Triple(height, colour, it) }

    override fun onDraw(canvas: Canvas) {
        if (t.size < 2) return
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (x in v) { lo = min(lo, x); hi = max(hi, x) }
        if (hi - lo < least) {
            val mid = (hi + lo) / 2
            lo = mid - least / 2
            hi = mid + least / 2
        }
        if (hi - lo < 1e-6) { lo -= 1; hi += 1 }
        val pad = 2 * density
        val (t0, t1) = window
        fun x(time: Double) = ((time - t0) / (t1 - t0) * width).toFloat().coerceIn(0f, width.toFloat())
        fun y(value: Double) = (height - pad - (value - lo) / (hi - lo) * (height - 2 * pad)).toFloat()
        path.reset()
        area.reset()
        for (i in t.indices) {
            val px = x(t[i])
            val py = y(v[i])
            if (i == 0) { path.moveTo(px, py); area.moveTo(px, height.toFloat()); area.lineTo(px, py) }
            else { path.lineTo(px, py); area.lineTo(px, py) }
        }
        area.lineTo(x(t.last()), height.toFloat())
        area.close()
        val colour = if (alarm) look.danger else look.accent
        fill.shader = fadeFor(colour)
        canvas.drawPath(area, fill)
        line.color = colour
        canvas.drawPath(path, line)
    }
}
