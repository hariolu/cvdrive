package com.cvapp.drive.ui

import android.app.Dialog
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.map.MapService
import com.cvapp.drive.map.MapStore
import com.cvapp.drive.map.Region
import com.cvapp.drive.map.UsState
import com.cvapp.drive.trip.OPEN
import org.json.JSONObject
import kotlin.concurrent.thread

/*
 * Settings → Maps: the states on the phone, one row each with what it is doing,
 * and a sheet to add one, the states the trips went through first. A state's
 * map is main roads and towns (zoom 13), downloaded on Wi-Fi only.
 */
class MapsCard(private val page: Page) {
    private val host = page.host
    private val ui get() = page.ui
    private val context get() = page.context
    private lateinit var rows: LinearLayout
    private lateinit var size: TextView
    private var shown = ""
    /** The size of every state's map in the build the table was made from, bytes. */
    private val sizes: Map<String, Long> by lazy {
        val json = JSONObject(context.assets.open("map/sizes.json").bufferedReader().use { it.readText() }).getJSONObject("bytes")
        json.keys().asSequence().associateWith { json.getLong(it) }
    }

    fun build(): View {
        val card = ui.card()
        rows = ui.vertical()
        card.addView(rows)
        card.addView(ui.sub("Add a state", R.drawable.ic_mdi_download, on = true) { add() },
            ui.gap(10).apply { width = LinearLayout.LayoutParams.WRAP_CONTENT })
        size = ui.text(12.5f, "faint", ui.regular, "")
        card.addView(size, ui.gap(10))
        card.addView(ui.text(11.5f, "faint", ui.regular,
            "Map data © OpenStreetMap contributors. Style by Protomaps, drawn by MapLibre."), ui.gap(6))
        tick()
        return card
    }

    /** Once a second from the page: rows are built again only when something changed. */
    fun tick() {
        val store = context.drive.maps
        val regions = store.regions()
        val working = MapService.working
        val asked = MapService.asked.toSet()
        val key = regions.joinToString { "${it.code}${it.state}${it.done}${it.message}" } + "|$working|$asked"
        if (key == shown) return
        shown = key
        rows.removeAllViews()
        val names = context.drive.states.associate { it.code to it.name }
        for (r in regions) {
            val (row, _, _) = ui.row(if (r.state == MapStore.DONE) R.drawable.ic_mdi_map_check_outline else R.drawable.ic_mdi_map_outline,
                r.name, line(r, working, asked), chevron = true) { open(r.code) }
            rows.addView(row)
        }
        // Asked for and not yet counted: no row in the store yet.
        for (code in (listOfNotNull(working) + asked).distinct().filter { c -> regions.none { it.code == c } }) {
            val (row, _, _) = ui.row(R.drawable.ic_mdi_map_outline, names[code] ?: code,
                if (code == working) "Counting the map…" else "Waiting its turn", chevron = true) { open(code) }
            rows.addView(row)
        }
        if (rows.childCount == 0) rows.addView(ui.text(14f, "muted", ui.regular,
            "No maps yet: a trip shows its route on a plain background."))
        size.text = if (regions.isEmpty()) "Main roads and towns of a state, for the trips' routes. Wi-Fi only." else
            "Maps take ${Fmt.megabytes(store.bytesOnDisk())} on the phone."
        Bubble.paint(rows, Look.current)
    }

    private fun line(r: Region, working: String?, asked: Set<String>): String {
        val pct = if (r.total > 0) r.done * 100 / r.total else 0
        return when {
            r.state == MapStore.DONE -> "Ready · ${Fmt.megabytes(r.total)}"
            r.code == working -> "Downloading · $pct % of ${Fmt.megabytes(r.total)}"
            r.code in asked -> "Waiting its turn · $pct % so far"
            r.state == MapStore.FAILED -> "Stopped at $pct %: ${r.message}"
            else -> "Stopped at $pct %" + if (r.message.isNotEmpty()) " · ${r.message}" else ""
        }
    }

    /** One state's sheet: what it is doing, and stop, resume or delete. */
    private fun open(code: String) {
        val r = context.drive.maps.region(code)
        val name = r?.name ?: context.drive.states.firstOrNull { it.code == code }?.name ?: code
        val busy = MapService.working == code || code in MapService.asked
        var sheet: Dialog? = null
        sheet = ui.sheet(host.activity, name) { column ->
            column.addView(ui.text(14f, "muted", ui.regular,
                if (r == null) "Counting the map…" else line(r, MapService.working, MapService.asked)), ui.gap(6))
            val buttons = ArrayList<View>()
            if (busy) {
                buttons += ui.sub("Stop", R.drawable.ic_mdi_pause) {
                    MapService.stop(context)
                    sheet?.dismiss()
                }
            } else if (r != null) {
                if (r.state != MapStore.DONE) buttons += ui.sub("Resume", R.drawable.ic_mdi_download, on = true) {
                    sheet?.dismiss()
                    download(code, r.total - r.done)
                }
                lateinit var delete: TextView
                delete = ui.sub("Delete", R.drawable.ic_mdi_delete_outline) {
                    if (delete.tag == "danger-on") {
                        sheet?.dismiss()
                        thread {
                            context.drive.maps.delete(code)
                            host.activity.runOnUiThread { host.toast("The map of $name is deleted"); tick() }
                        }
                    } else {
                        delete.tag = "danger-on"
                        delete.text = "Tap again to delete"
                        Bubble.paint(delete, Look.current)
                    }
                }.apply { tag = "danger" }
                buttons += delete
            }
            if (buttons.isNotEmpty()) column.addView(ui.grid(buttons, columns = buttons.size, gap = 8), ui.gap(16))
        }
    }

    /** The list of states: those the trips went through first, then all the others. */
    private fun add() {
        thread {
            val visited = visited()
            host.activity.runOnUiThread { list(visited) }
        }
    }

    private fun list(visited: List<UsState>) {
        val have = context.drive.maps.regions().map { it.code }.toSet() + MapService.asked
        var sheet: Dialog? = null
        sheet = ui.sheet(host.activity, "Add a state") { column ->
            column.addView(ui.text(13f, "muted", ui.regular,
                "Main roads and towns from OpenStreetMap, under the trips' routes. Downloads only on Wi-Fi."), ui.gap(6))
            fun group(title: String, states: List<UsState>) {
                if (states.isEmpty()) return
                column.addView(ui.text(13f, "muted", ui.semibold, title), ui.gap(16))
                for (s in states) {
                    val (row, _, _) = ui.row(R.drawable.ic_mdi_map_outline, s.name,
                        sizes[s.code]?.let { "about ${Fmt.megabytes(it)}" } ?: "", chevron = true) {
                        sheet?.dismiss()
                        confirm(s)
                    }
                    column.addView(row)
                }
            }
            val onTrips = visited.filter { it.code !in have }
            group("On your trips", onTrips)
            group(if (onTrips.isEmpty()) "States" else "All states",
                context.drive.states.filter { it.code !in have && it !in onTrips })
            if (have.size >= context.drive.states.size) column.addView(ui.text(14f, "muted", ui.regular, "Every state is on the phone."), ui.gap(12))
        }
    }

    private fun confirm(s: UsState) {
        val bytes = sizes[s.code] ?: 0L
        var sheet: Dialog? = null
        sheet = ui.sheet(host.activity, s.name) { column ->
            column.addView(ui.text(14f, "muted", ui.regular,
                (if (bytes > 0) "About ${Fmt.megabytes(bytes)}. " else "") +
                    "It downloads in the background, on Wi-Fi only; Stop keeps what came, Resume goes on from there."), ui.gap(6))
            column.addView(ui.grid(listOf(
                ui.sub("Not now") { sheet?.dismiss() },
                ui.sub("Download", R.drawable.ic_mdi_download, on = true) {
                    sheet?.dismiss()
                    download(s.code, bytes)
                },
            ), columns = 2, gap = 8), ui.gap(16))
        }
    }

    private fun download(code: String, bytes: Long) {
        when {
            !MapService.unmetered(context) -> host.toast("Maps download only on Wi-Fi: connect to Wi-Fi first")
            context.filesDir.usableSpace < bytes + bytes / 5 + 200L * 1048576 ->
                host.toast("Not enough space on the phone: about ${Fmt.megabytes(bytes)} is needed")
            else -> {
                MapService.get(context, code)
                tick()
            }
        }
    }

    /** States the closed trips went through, the most driven first. */
    private fun visited(): List<UsState> {
        val store = context.drive.store
        val states = context.drive.states
        val count = HashMap<String, Int>()
        for (trip in store.trips()) {
            if (trip.optString("state") == OPEN) continue
            val id = trip.getString("id")
            if (!store.dbFile(id).exists()) continue
            val points = runCatching { store.points(id) }.getOrDefault(emptyList())
            for (p in points) {
                val s = states.firstOrNull { it.contains(p[0], p[1]) } ?: continue
                count[s.code] = (count[s.code] ?: 0) + 1
            }
        }
        return states.filter { it.code in count }.sortedByDescending { count[it.code] }
    }
}
