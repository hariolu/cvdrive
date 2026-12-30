package com.cvapp.drive.ui

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.cvapp.drive.map.MapTiles
import com.cvapp.drive.trip.Track
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.cos

/*
 * The route on the downloaded map: the same colours as RouteView (faint when slow,
 * the person's colour at the top speed), start and end, the shared cursor. Drawn
 * from the phone's own map only (MapTiles): nothing is fetched while a trip is shown.
 * Its MapView lives as long as the page; destroy() when the page goes.
 */
class TripMap(context: Context, private val track: Track, private val cursor: CursorBus,
              private val heightDp: Int? = 300, round: Boolean = true) : FrameLayout(context) {
    /** While true the camera keeps the cursor's dot in view: the full-screen map while the trip plays. */
    var follow = false
    /** Room kept around the route when it is fitted, dp: left, top, right, bottom (the full-screen map's panels cover some). */
    var fitInsets = intArrayOf(28, 28, 28, 28)
    private val look = Look.current
    private val density = resources.displayMetrics.density
    private val map: MapView
    private var ready: MapLibreMap? = null
    private var dead = false

    init {
        MapTiles.install(context)
        val options = MapLibreMapOptions.createFromAttributes(context)
            .textureMode(true)
            .rotateGesturesEnabled(false)
            .tiltGesturesEnabled(false)
            .compassEnabled(false)
            .attributionEnabled(false) // the card says © OpenStreetMap under the map
            .logoEnabled(false)
        // Rounded as the charts' cards are (the map is a TextureView: it clips).
        if (round) {
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, 12 * density)
            }
            clipToOutline = true
        }
        map = MapView(context, options)
        map.onCreate(null)
        addView(map, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (dead) return
                map.onStart()
                map.onResume()
            }

            override fun onViewDetachedFromWindow(v: View) {
                if (dead) return
                map.onPause()
                map.onStop()
            }
        })
        val style = context.assets.open("map/style-dark.json").bufferedReader().use { it.readText() }
        map.getMapAsync { m ->
            if (dead) return@getMapAsync
            m.setMinZoomPreference(3.0)
            m.setMaxZoomPreference(17.0)
            m.setStyle(Style.Builder().fromJson(style)) { s ->
                if (dead) return@setStyle
                ready = m
                draw(s)
                fit(m)
                m.addOnMapClickListener { at -> pick(m, at) }
            }
        }
        cursor.listen { at -> if (!dead) moveCursor(at) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (heightDp == null) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        else super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((heightDp * density).toInt(), MeasureSpec.EXACTLY))
    }

    // A finger on the map moves the map, not the page around it.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(e)
    }

    fun destroy() {
        if (dead) return
        if (isAttachedToWindow) {
            map.onPause()
            map.onStop()
        }
        dead = true
        ready = null
        map.onDestroy()
    }

    private fun draw(style: Style) {
        // The route in pieces of one colour: consecutive points whose speed falls in the same
        // twentieth of the top speed share a piece.
        val top = maxOf(track.speed.maxOrNull() ?: 1.0, 1.0)
        val pieces = ArrayList<Feature>()
        var from = 0
        fun step(i: Int) = ((track.speed[i] / top).coerceIn(0.0, 1.0) * 20).toInt()
        for (i in 1..track.size) {
            if (i < track.size && step(i) == step(from)) continue
            val end = minOf(i, track.size - 1)
            if (end > from) {
                val line = LineString.fromLngLats((from..end).map { Point.fromLngLat(track.lon[it], track.lat[it]) })
                pieces += Feature.fromGeometry(line).apply { addNumberProperty("f", step(from) / 20.0) }
            }
            from = end
        }
        style.addSource(GeoJsonSource("route", FeatureCollection.fromFeatures(pieces)))
        style.addLayer(LineLayer("route-case", "route").withProperties(
            PropertyFactory.lineColor(look.bg),
            PropertyFactory.lineWidth(7f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ))
        style.addLayer(LineLayer("route", "route").withProperties(
            PropertyFactory.lineColor(Expression.interpolate(Expression.linear(), Expression.get("f"),
                Expression.stop(0, Expression.color(look.text3)), Expression.stop(1, Expression.color(look.accent)))),
            PropertyFactory.lineWidth(4f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ))
        val last = track.size - 1
        style.addSource(GeoJsonSource("ends", FeatureCollection.fromFeatures(listOf(
            Feature.fromGeometry(Point.fromLngLat(track.lon[last], track.lat[last])).apply { addStringProperty("k", "end") },
            Feature.fromGeometry(Point.fromLngLat(track.lon[0], track.lat[0])).apply { addStringProperty("k", "start") },
        ))))
        style.addLayer(CircleLayer("ends", "ends").withProperties(
            PropertyFactory.circleRadius(6f),
            PropertyFactory.circleColor(Expression.match(Expression.get("k"), Expression.color(look.text),
                Expression.stop("start", Expression.color(look.accent2)))),
            PropertyFactory.circleStrokeColor(look.bg),
            PropertyFactory.circleStrokeWidth(1.5f),
        ))
        style.addSource(GeoJsonSource("cursor", FeatureCollection.fromFeatures(emptyList())))
        style.addLayer(CircleLayer("cursor", "cursor").withProperties(
            PropertyFactory.circleRadius(6.5f),
            PropertyFactory.circleColor(look.accent),
            PropertyFactory.circleStrokeColor(look.bg),
            PropertyFactory.circleStrokeWidth(2.5f),
        ))
        moveCursor(cursor.at)
    }

    private fun fit(m: MapLibreMap) {
        val lats = track.lat
        val lons = track.lon
        val n = lats.maxOrNull()!!
        val s = lats.minOrNull()!!
        val e = lons.maxOrNull()!!
        val w = lons.minOrNull()!!
        if (n - s < 1e-4 && e - w < 1e-4) {
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng((n + s) / 2, (e + w) / 2), 14.0))
            return
        }
        val bounds = LatLngBounds.from(n, e, s, w)
        val px = fitInsets.map { (it * density).toInt() }
        m.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, px[0], px[1], px[2], px[3]))
    }

    private fun moveCursor(at: Double?) {
        val m = ready ?: return
        val style = m.style ?: return
        val source = style.getSourceAs<GeoJsonSource>("cursor") ?: return
        val i = if (at == null) -1 else track.indexAt(at)
        if (i < 0) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return
        }
        source.setGeoJson(Point.fromLngLat(track.lon[i], track.lat[i]))
        if (follow) keepInView(m, LatLng(track.lat[i], track.lon[i]))
    }

    /** The dot leaving the middle of the map: the map slides to bring it back to the centre. */
    private fun keepInView(m: MapLibreMap, at: LatLng) {
        val p = m.projection.toScreenLocation(at)
        val marginX = width * 0.2f
        val marginY = height * 0.2f
        if (p.x in marginX..(width - marginX) && p.y in marginY..(height - marginY)) return
        m.easeCamera(CameraUpdateFactory.newLatLng(at), 400)
    }

    /** The cursor to the point of the route nearest the tap, if the tap was near the route. */
    private fun pick(m: MapLibreMap, at: LatLng): Boolean {
        val k = cos(Math.toRadians(at.latitude))
        var best = 0
        var bestD = Double.MAX_VALUE
        for (i in 0 until track.size) {
            val dx = (track.lon[i] - at.longitude) * k
            val dy = track.lat[i] - at.latitude
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        val a = m.projection.toScreenLocation(at)
        val b = m.projection.toScreenLocation(LatLng(track.lat[best], track.lon[best]))
        if (kotlin.math.hypot(a.x - b.x, a.y - b.y) > 48 * density) return false
        cursor.move(track.t[best])
        return true
    }
}
