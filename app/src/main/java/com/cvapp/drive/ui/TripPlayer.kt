package com.cvapp.drive.ui

import android.content.res.ColorStateList
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.cvapp.drive.R

/*
 * Plays a trip back: the shared cursor moves through the trip at the speed chosen, so
 * the dot runs along the route and the line across every chart. Pause, play, a slider
 * to jump, and the speed (1× is the drive as it happened). A finger on a chart or the
 * route moves the same cursor, and playing goes on from there.
 *
 * One player per trip page; it can show its controls in more than one place (under the
 * route and over the full-screen map), all kept in step.
 */
class TripPlayer(private val ui: Ui, private val start: Double, private val end: Double, private val cursor: CursorBus) {
    private class Controls(val play: ImageView, val seek: SeekBar, val time: TextView, val total: TextView, val speed: TextView)

    private val controls = mutableListOf<Controls>()
    var playing = false
        private set
    private var speedIndex = 0
    private val speed get() = SPEEDS[speedIndex]
    private var lastFrame = 0L
    private var lastMove = 0L
    private var at = start
    private var seeking = false
    /** Told when playing starts or stops: the full-screen map follows the dot only while it plays. */
    var onPlaying: ((Boolean) -> Unit)? = null

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            if (!playing) return
            val dt = if (lastFrame == 0L) 0.0 else (nanos - lastFrame) / 1e9
            lastFrame = nanos
            at = (at + dt * speed).coerceAtMost(end)
            // About 30 moves a second is smooth, and spares the charts a redraw on every frame.
            if (nanos - lastMove >= MOVE_NS || at >= end) {
                lastMove = nanos
                cursor.move(at)
            }
            if (at >= end) pause() else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        cursor.listen { t ->
            if (t != null) at = t.coerceIn(start, end)
            show()
        }
    }

    val duration get() = end - start

    /** A row of controls: play or pause, the slider, the time, the speed. */
    fun view(): View {
        val row = ui.horizontal()
        val play = ui.iconButton(R.drawable.ic_mdi_play, "Play", on = true) { toggle() }
        row.addView(play, LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)))
        val seek = SeekBar(ui.context).apply {
            max = STEPS
            val tint = ColorStateList.valueOf(Look.current.accent)
            progressTintList = tint
            thumbTintList = tint
            progressBackgroundTintList = ColorStateList.valueOf(Look.withAlpha(Look.current.text, 0.25f))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) cursor.move(start + duration * progress / STEPS)
                }

                override fun onStartTrackingTouch(bar: SeekBar) { seeking = true }
                override fun onStopTrackingTouch(bar: SeekBar) { seeking = false }
            })
            contentDescription = "Position in the trip"
        }
        // The bar as wide as it can be, the time under its two ends, as players have it.
        val middle = ui.vertical()
        middle.addView(seek, ui.lp())
        val times = ui.horizontal()
        val time = ui.text(12f, "muted", ui.regular, "").apply { fontFeatureSettings = "tnum" }
        val total = ui.text(12f, "muted", ui.regular, "").apply { fontFeatureSettings = "tnum"; gravity = Gravity.END }
        times.addView(time, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(total, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // SeekBar draws its track inset by its thumb; the times line up with the track's ends.
        times.setPadding(seek.paddingStart, 0, seek.paddingEnd, 0)
        middle.addView(times, ui.lp())
        row.addView(middle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(4) })
        val speedChip = ui.sub("1×") { nextSpeed() }.apply {
            minWidth = ui.dp(52)
            setPadding(ui.dp(10), 0, ui.dp(10), 0)
            contentDescription = "Playback speed"
        }
        row.addView(speedChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = ui.dp(8)
        })
        controls += Controls(play, seek, time, total, speedChip)
        show()
        return row
    }

    fun toggle() = if (playing) pause() else play()

    fun play() {
        if (duration <= 0) return
        if (at >= end - 0.5) {
            at = start
            cursor.move(at)
        } else if (cursor.at == null) {
            cursor.move(at)
        }
        playing = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(frame)
        show()
        onPlaying?.invoke(true)
    }

    fun pause() {
        if (!playing) return
        playing = false
        Choreographer.getInstance().removeFrameCallback(frame)
        show()
        onPlaying?.invoke(false)
    }

    private fun nextSpeed() {
        speedIndex = (speedIndex + 1) % SPEEDS.size
        show()
    }

    private fun show() {
        val fraction = if (duration > 0) ((at - start) / duration).coerceIn(0.0, 1.0) else 0.0
        val label = SPEEDS[speedIndex].let { if (it == Math.rint(it)) "${it.toInt()}×" else "$it×" }
        val clock = clock(at - start)
        val whole = clock(duration)
        for (c in controls) {
            c.play.setImageResource(if (playing) R.drawable.ic_mdi_pause else R.drawable.ic_mdi_play)
            c.play.contentDescription = if (playing) "Pause" else "Play"
            if (!seeking) c.seek.progress = (fraction * STEPS).toInt()
            c.time.text = clock
            c.total.text = whole
            c.speed.text = label
        }
    }

    /** Stopped for good: the page is closing. */
    fun release() {
        pause()
        controls.clear()
    }

    companion object {
        val SPEEDS = doubleArrayOf(1.0, 2.0, 5.0, 10.0, 30.0, 60.0)
        private const val STEPS = 1000
        private const val MOVE_NS = 33_000_000L

        /** "4:05", "1:02:09". */
        fun clock(seconds: Double): String {
            val s = maxOf(0L, Math.round(seconds))
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
