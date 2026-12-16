package com.cvapp.drive.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.cvapp.drive.trip.Track
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/*
 * The route's shape, coloured by speed: faint when slow, the person's colour at
 * the trip's top speed, on a plain background: what a trip shows when the phone
 * has no map of where it went (TripMap draws it on a downloaded one). No tile is
 * ever fetched for a trip. A touch puts the cursor at the nearest point, shared
 * with the charts.
 */
class RouteView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private var track: Track? = null
    var cursor: CursorBus? = null
        set(value) {
            field = value
            value?.listen { invalidate() }
        }
    var look: Look = Look.current
        set(value) { field = value; invalidate() }
    private val seg = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 4f * density; strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private var xs = FloatArray(0)
    private var ys = FloatArray(0)

    fun set(t: Track) {
        track = t
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize((230 * density).toInt(), heightMeasureSpec))
    }

    private fun project() {
        val tr = track ?: return
        if (tr.size == 0) return
        val midLat = (tr.lat.minOrNull()!! + tr.lat.maxOrNull()!!) / 2
        val k = cos(Math.toRadians(midLat))
        val px = DoubleArray(tr.size) { tr.lon[it] * k }
        val py = DoubleArray(tr.size) { -tr.lat[it] }
        val x0 = px.minOrNull()!!; val x1 = px.maxOrNull()!!
        val y0 = py.minOrNull()!!; val y1 = py.maxOrNull()!!
        val pad = 18 * density
        val w = width - 2 * pad
        val h = height - 2 * pad
        val scale = min(w / max(x1 - x0, 1e-9), h / max(y1 - y0, 1e-9))
        val ox = pad + (w - (x1 - x0) * scale) / 2
        val oy = pad + (h - (y1 - y0) * scale) / 2
        xs = FloatArray(tr.size) { (ox + (px[it] - x0) * scale).toFloat() }
        ys = FloatArray(tr.size) { (oy + (py[it] - y0) * scale).toFloat() }
    }

    override fun onDraw(canvas: Canvas) {
        val tr = track
        if (tr == null || tr.size < 2) {
            dot.color = look.text3
            dot.textSize = 13 * density
            dot.textAlign = Paint.Align.CENTER
            canvas.drawText("No route: the GPS had no fix", width / 2f, height / 2f, dot)
            return
        }
        project()
        val top = max(tr.speed.maxOrNull() ?: 1.0, 1.0)
        for (i in 1 until tr.size) {
            val f = (tr.speed[i] / top).toFloat().coerceIn(0f, 1f)
            seg.color = blend(look.text3, look.accent, f)
            canvas.drawLine(xs[i - 1], ys[i - 1], xs[i], ys[i], seg)
        }
        // Start and end.
        dot.color = look.accent2
        canvas.drawCircle(xs[0], ys[0], 6 * density, dot)
        dot.color = look.text
        canvas.drawCircle(xs[tr.size - 1], ys[tr.size - 1], 6 * density, dot)
        val at = cursor?.at ?: return
        val i = tr.indexAt(at)
        if (i < 0) return
        dot.color = look.bg
        canvas.drawCircle(xs[i], ys[i], 9 * density, dot)
        dot.color = look.accent
        canvas.drawCircle(xs[i], ys[i], 6.5f * density, dot)
    }

    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val tr = track ?: return false
        if (cursor == null || xs.size != tr.size) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = kotlin.math.abs(e.x - downX)
                val dy = kotlin.math.abs(e.y - downY)
                if (!dragging && dy > slop && dy > dx) return false // the page scrolls
                if (!dragging && dx > slop) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) pick(e.x, e.y)
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) pick(e.x, e.y)
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    /** The cursor to the point of the route nearest the finger. */
    private fun pick(x: Float, y: Float) {
        val tr = track ?: return
        var best = 0
        var bestD = Float.MAX_VALUE
        for (i in xs.indices) {
            val d = (xs[i] - x) * (xs[i] - x) + (ys[i] - y) * (ys[i] - y)
            if (d < bestD) { bestD = d; best = i }
        }
        cursor?.move(tr.t[best])
    }

    override fun performClick(): Boolean = super.performClick()

    private fun blend(from: Int, to: Int, t: Float): Int {
        fun ch(shift: Int) = ((from shr shift and 0xFF) * (1 - t) + (to shr shift and 0xFF) * t).toInt() shl shift
        return ch(24) or ch(16) or ch(8) or ch(0)
    }
}
