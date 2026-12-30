package com.cvapp.drive.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.R
import com.cvapp.drive.trip.TripData

/*
 * A trip's route on the whole screen: the map (or the plain route where no map is on
 * the phone), what the car did at the cursor, and the trip's player. While it plays the
 * map keeps the dot in view. The page shares the trip page's cursor and player, so
 * closing it leaves the trip where it was.
 */
class MapPage(host: Host, private val data: TripData, private val cursor: CursorBus, private val player: TripPlayer,
              private val onMap: Boolean, private val moment: (Double) -> String) : Page(host) {
    private var map: TripMap? = null
    private lateinit var readout: TextView

    override val fullScreen: Boolean get() = true
    override val hidesBars: Boolean get() = false

    override fun build(): View {
        val root = FrameLayout(context).apply { tag = "bg" }
        if (onMap) {
            val m = TripMap(context, data.track, cursor, heightDp = null, round = false)
            m.fitInsets = intArrayOf(28, 76, 28, 170)
            map = m
            root.addView(m, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            root.addView(RouteView(context).apply { set(data.track); this.cursor = this@MapPage.cursor },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    setMargins(0, ui.dp(64), 0, ui.dp(150))
                })
        }
        root.addView(ui.iconButton(R.drawable.ic_mdi_fullscreen_exit, "Exit full screen") { host.back() },
            FrameLayout.LayoutParams(ui.dp(46), ui.dp(46), Gravity.TOP or Gravity.END).apply {
                setMargins(0, ui.dp(16), ui.dp(16), 0)
            })
        val panel = ui.vertical("popup").apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12)) }
        readout = ui.oneLine(ui.text(14f, "text", ui.medium, ""))
        panel.addView(readout)
        panel.addView(player.view(), ui.gap(8))
        root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM).apply { setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(16)) })
        if (!onMap) root.addView(ui.text(12.5f, "faint", ui.regular, "No offline map for this area. Download one in Settings → Offline maps.").apply {
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            setMargins(ui.dp(16), ui.dp(28), ui.dp(72), 0)
        })
        cursor.listen { at -> if (map != null || !onMap) readout.text = at?.let(moment) ?: "Press play, or tap the route" }
        readout.text = cursor.at?.let(moment) ?: "Press play, or tap the route"
        player.onPlaying = { playing -> map?.follow = playing }
        map?.follow = player.playing
        return root
    }

    override fun gone() {
        player.onPlaying = null
        map?.destroy()
        map = null
    }
}
