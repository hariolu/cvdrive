package com.cvapp.drive.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * One channel over time, as a line in the person's colour over a soft fill.
 * Long series are drawn as each pixel column's low and high, so a trip of a
 * hundred thousand samples draws as fast as a minute's. A finger dragged across
 * moves a cursor; charts sharing a [CursorBus] move together, with the route.
 */

class CursorBus {
    private val listeners = mutableListOf<(Double?) -> Unit>()
    var at: Double? = null
        private set

    fun listen(listener: (Double?) -> Unit) { listeners += listener }

    fun move(t: Double?) {
        at = t
        listeners.forEach { it(t) }
    }
}

class ChartView(context: Context, private val face: Typeface) : View(context) {
    private val density = resources.displayMetrics.density
    private var t = DoubleArray(0)
    private var v = DoubleArray(0)
    /** The time span drawn; null: the data's own. */
    var window: Pair<Double, Double>? = null
    var decimals = 0
    var unit = ""
    /** Start the scale at zero when nothing is below it: speed, rpm, load. */
    var fromZero = false
    var cursor: CursorBus? = null
        set(value) {
            field = value
            value?.listen { invalidate() }
        }
    var look: Look = Look.current
        set(value) { field = value; invalidate() }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val grid = Paint().apply { strokeWidth = density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textSize = 10.5f * density }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val area = Path()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var dragging = false
    private var shaded: Triple<Float, Float, Int>? = null

    fun set(times: DoubleArray, values: DoubleArray) {
        t = times
        v = values
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize((150 * density).toInt(), heightMeasureSpec))
    }

    private val left get() = 40 * density
    private val right get() = width - 6 * density
    private val top get() = 14 * density
    private val bottom get() = height - 18 * density

    private fun span(): Pair<Double, Double> = window ?: ((t.firstOrNull() ?: 0.0) to (t.lastOrNull() ?: 1.0))

    override fun onDraw(canvas: Canvas) {
        val (t0, t1raw) = span()
        val t1 = if (t1raw - t0 < 1) t0 + 1 else t1raw
        grid.color = look.line
        label.color = look.text3
        // The scale: what is visible, with a little room.
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (i in t.indices) if (t[i] in t0..t1) { lo = min(lo, v[i]); hi = max(hi, v[i]) }
        if (lo == Double.MAX_VALUE) {
            canvas.drawLine(left, bottom, right, bottom, grid)
            label.textAlign = Paint.Align.CENTER
            canvas.drawText("No readings", (left + right) / 2, (top + bottom) / 2, label)
            return
        }
        if (fromZero && lo >= 0) lo = 0.0
        if (hi - lo < 1e-6) { hi += 1; lo -= if (fromZero && lo >= 0) 0.0 else 1.0 }
        val pad = (hi - lo) * 0.08
        hi += pad
        if (!(fromZero && lo == 0.0)) lo -= pad
        fun x(time: Double) = (left + (time - t0) / (t1 - t0) * (right - left)).toFloat()
        fun y(value: Double) = (bottom - (value - lo) / (hi - lo) * (bottom - top)).toFloat()

        label.textAlign = Paint.Align.RIGHT
        for (k in 0..2) {
            val value = lo + (hi - lo) * k / 2
            val yy = y(value)
            canvas.drawLine(left, yy, right, yy, grid)
            canvas.drawText("%.${if (hi - lo < 10) max(decimals, 1) else 0}f".format(value), left - 6 * density, yy + 4 * density, label)
        }
        label.textAlign = Paint.Align.LEFT
        canvas.drawText(clock.format(Date((t0 * 1000).toLong())), left, height - 4 * density, label)
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText(clock.format(Date((t1 * 1000).toLong())), right, height - 4 * density, label)

        // The line: each pixel column's low and high, in time order.
        path.reset()
        var started = false
        var col = -1
        var cLo = 0.0
        var cHi = 0.0
        var cLast = 0.0
        var firstX = 0f
        var lastX = 0f
        var prevT = Double.NaN
        fun flush() {
            if (col < 0) return
            val xx = left + col
            if (!started) { path.moveTo(xx, y(cLo)); firstX = xx; started = true } else path.lineTo(xx, y(cLo))
            if (cHi != cLo) path.lineTo(xx, y(cHi))
            path.lineTo(xx, y(cLast))
            lastX = xx
        }
        for (i in t.indices) {
            if (t[i] < t0 || t[i] > t1) continue
            val c = (x(t[i]) - left).toInt()
            if (c != col) {
                flush()
                // A gap of over half a minute is a gap: the line breaks.
                if (!prevT.isNaN() && t[i] - prevT > 30 && started) {
                    path.moveTo(left + c, y(v[i]))
                }
                col = c; cLo = v[i]; cHi = v[i]
            } else {
                cLo = min(cLo, v[i]); cHi = max(cHi, v[i])
            }
            cLast = v[i]
            prevT = t[i]
        }
        flush()
        area.reset()
        area.addPath(path)
        area.lineTo(lastX, bottom)
        area.lineTo(firstX, bottom)
        area.close()
        val shade = Triple(top, bottom, look.accent)
        if (shade != shaded) {
            shaded = shade
            fill.shader = LinearGradient(0f, top, 0f, bottom, Look.withAlpha(look.accent, 0.28f), Look.withAlpha(look.accent, 0f),
                Shader.TileMode.CLAMP)
        }
        canvas.drawPath(area, fill)
        line.color = look.accent
        canvas.drawPath(path, line)

        // The cursor: a line, the value where it crosses, the time over it.
        val at = cursor?.at ?: return
        if (at < t0 || at > t1) return
        val value = valueAt(at) ?: return
        val cx = x(at)
        mark.color = look.text2
        mark.strokeWidth = density
        canvas.drawLine(cx, top, cx, bottom, mark)
        mark.color = look.bg
        canvas.drawCircle(cx, y(value), 5.5f * density, mark)
        mark.color = look.accent
        canvas.drawCircle(cx, y(value), 4f * density, mark)
        label.color = look.text
        label.textAlign = if (cx > (left + right) / 2) Paint.Align.RIGHT else Paint.Align.LEFT
        val words = "%.${decimals}f".format(value) + (if (unit.isEmpty()) "" else " $unit") + "  " + clock.format(Date((at * 1000).toLong()))
        canvas.drawText(words, cx + (if (label.textAlign == Paint.Align.RIGHT) -8 else 8) * density, top - 2 * density, label)
    }

    fun valueAt(at: Double): Double? {
        if (t.isEmpty() || at < t[0]) return null
        var lo = 0
        var hi = t.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (t[mid] <= at) lo = mid else hi = mid - 1
        }
        return v[lo]
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val bus = cursor ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; dragging = false; return true }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > slop) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) bus.move(timeAt(e.x))
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) bus.move(timeAt(e.x))
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun timeAt(px: Float): Double {
        val (t0, t1) = span()
        return t0 + ((px - left) / (right - left)).coerceIn(0f, 1f) * (t1 - t0)
    }
}
