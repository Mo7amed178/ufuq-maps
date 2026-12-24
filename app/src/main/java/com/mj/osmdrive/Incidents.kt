package com.mj.osmdrive

import android.graphics.PointF
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * One live incident from TomTom. [line] is the stretch of road it covers, in the direction of
 * travel it affects ([point] = where it starts); a single point when TomTom gives no line.
 */
data class Incident(val kind: HazardKind, val point: Point, val title: String, val text: String,
                    val line: List<Point> = listOf(point))

/**
 * Accidents, roadworks and closures from TomTom's incidents service, as icons on the map.
 * Refreshed every 2 minutes and when you move far; tap an icon for details.
 * Traffic jams are skipped - the road colours already show them.
 * A closed stretch of road is also drawn red and white from end to end ([ClosedRoads] puts it on the OSM road).
 */
class Incidents(
    private val map: MapLibreMap,
    private val style: Style,
    /** The user's TomTom key (empty: stays off). */
    private val apiKey: () -> String,
    /** Incident kinds switched off ("Map") in Settings are not drawn. */
    private val isShown: (HazardKind) -> Boolean = { true },
    private val onTap: (Incident) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val source = GeoJsonSource(SOURCE_ID)
    private var enabled = false
    /** This map isn't on screen: nothing is fetched (the free TomTom plan has a monthly limit). */
    var paused = false
    private var lastLat = 0.0
    private var lastLon = 0.0
    private var lastFetch = 0L

    private val closedSource = GeoJsonSource(CLOSED_LAYER)
    private val closedRoads = ClosedRoads()
    private var closedBusy = false

    @Volatile var current: List<Incident> = emptyList()
        private set

    init {
        map.addOnMapClickListener { tap(map.projection.toScreenLocation(it)) }
    }

    fun setEnabled(on: Boolean) {
        if (on == enabled || on && apiKey().isBlank()) return
        enabled = on
        if (on) {
            if (style.getSource(SOURCE_ID) == null) style.addSource(source)
            if (style.getLayer(LAYER_ID) == null) {
                val layer = SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
                    iconImage(get("img")),
                    iconSize(interpolate(linear(), zoom(), stop(11, 0.35f), stop(15, 0.55f), stop(18, 0.8f))),
                    iconAllowOverlap(true), iconIgnorePlacement(true),
                    iconAnchor(Property.ICON_ANCHOR_BOTTOM),   // pin tip on the spot
                )
                layer.minZoom = 11f
                if (style.getLayer("hazard-icons-minor") != null) style.addLayerBelow(layer, "hazard-icons-minor") else style.addLayer(layer)
            }
            addClosedLayers()
            lastFetch = 0
            main.post(loop)
            main.post(closedLoop)
        } else {
            main.removeCallbacks(loop); main.removeCallbacks(closedLoop)
            style.getLayer(CLOSED_STRIPES)?.let { style.removeLayer(it) }
            style.getLayer(CLOSED_LAYER)?.let { style.removeLayer(it) }
            closedSource.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            style.getLayer(LAYER_ID)?.let { style.removeLayer(it) }
            source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            current = emptyList()
        }
    }

    fun stop() { main.removeCallbacks(loop); main.removeCallbacks(closedLoop); worker.shutdownNow() }

    /** Check every 10 s: fetch when 2 minutes passed or we moved more than 3 km. */
    private val loop = object : Runnable {
        override fun run() {
            if (!enabled) return
            val c = map.cameraPosition.target
            if (c != null && !paused) {
                val moved = Geo.distance(lastLat, lastLon, c.latitude, c.longitude)
                if (System.currentTimeMillis() - lastFetch > 120_000 || moved > 3000) {
                    lastFetch = System.currentTimeMillis(); lastLat = c.latitude; lastLon = c.longitude
                    fetch(c.latitude, c.longitude)
                }
            }
            main.postDelayed(this, 10_000)
        }
    }

    private fun fetch(lat: Double, lon: Double) {
        worker.execute {
            val got = try { shared(lat, lon) } catch (e: Exception) {
                if (e is TomTomKey.HttpError && e.answer != TomTomKey.Answer.FAILED) TomTomKey.problem = e.answer
                android.util.Log.w("Incidents", "fetch failed: ${e.javaClass.simpleName}"); null
            } ?: return@execute
            val list = got.list
            main.post {
                if (!enabled) return@post
                lastFetch = got.time            // may be the other screen's, a bit older
                current = list
                closedRoads.forgetOthers(closures().map { it.line })
                android.util.Log.i("Incidents", "loaded ${list.size}: " + list.groupingBy { it.kind }.eachCount())
                draw()
            }
        }
    }

    /** Redraw the icons, e.g. after a Map switch changed in Settings. */
    fun draw() {
        if (!enabled) return
        source.setGeoJson(FeatureCollection.fromFeatures(current.filter { isShown(it.kind) }.map { inc ->
                    Feature.fromGeometry(inc.point).apply {
                        addStringProperty("img", inc.kind.image)
                        addStringProperty("title", inc.title)
                        addStringProperty("text", inc.text)
                        addStringProperty("kind", inc.kind.name)
                    }
                }))
        drawClosed()
    }

    // ---------------- closed roads ----------------

    private fun addClosedLayers() {
        if (style.getSource(CLOSED_LAYER) == null) style.addSource(closedSource)
        if (style.getLayer(CLOSED_LAYER) != null) return
        fun line(id: String, color: String) = LineLayer(id, CLOSED_LAYER).withProperties(
            lineColor(color),
            lineWidth(interpolate(linear(), zoom(), stop(10, 2.5f), stop(14, 6f), stop(16, 9f), stop(18, 16f))),
            lineJoin(Property.LINE_JOIN_ROUND),
        )
        val stripes = line(CLOSED_STRIPES, "#FF3B30").withProperties(lineDasharray(arrayOf(1f, 1f)))
        // Over the road and its traffic colour, under street names and icons.
        if (style.getLayer("road-names") != null) style.addLayerBelow(stripes, "road-names") else style.addLayer(stripes)
        style.addLayerBelow(line(CLOSED_LAYER, "#FFFFFF"), CLOSED_STRIPES)
    }

    private fun closures() = if (isShown(HazardKind.CLOSURE)) current.filter { it.kind == HazardKind.CLOSURE && it.line.size >= 2 } else emptyList()

    private fun drawClosed() {
        closedSource.setGeoJson(FeatureCollection.fromFeatures(
            closures().flatMap { closedRoads.pieces(it.line) }.map { Feature.fromGeometry(LineString.fromLngLats(it)) }))
    }

    /** Every 3 s: closed stretches that came into view are moved onto the OSM road they run along. */
    private val closedLoop = object : Runnable {
        override fun run() {
            if (!enabled) return
            try { placeClosed() } catch (e: Exception) { android.util.Log.w("Incidents", "closed roads failed", e) }
            main.postDelayed(this, 3000)
        }
    }

    private fun placeClosed() {
        // Zoomed out, the map holds simplified roads and too many of them.
        if (closedBusy || map.cameraPosition.zoom < 14) return
        val w = map.width; val h = map.height
        fun visible(p: Point) = map.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { it.x in 0f..w && it.y in 0f..h }
        val todo = closures().map { it.line }.associateWith { closedRoads.waiting(it, ::visible) }.filterValues { it.isNotEmpty() }
        if (todo.isEmpty()) return
        val roads = RoadInfo.roadsOnScreen(map)
        if (roads.isEmpty()) return
        closedBusy = true
        worker.execute {
            val placed = try { todo.mapValues { (line, spots) -> closedRoads.place(line, spots, roads) } } catch (e: Exception) { emptyMap() }
            main.post {
                closedBusy = false
                placed.forEach { (line, spots) -> closedRoads.keep(line, spots) }
                if (enabled) drawClosed()
            }
        }
    }

    /**
     * The phone and the car each have a map: one request serves both when they show the same area,
     * so the user's free monthly requests last twice as long.
     */
    private fun shared(lat: Double, lon: Double): Fetched {
        val key = apiKey()
        synchronized(LOCK) {
            last?.let {
                if (it.key == key && System.currentTimeMillis() - it.time < 110_000 && Geo.distance(lat, lon, it.lat, it.lon) < 1500) return it
            }
            val list = download(lat, lon, key)
            TomTomKey.problem = null
            return Fetched(key, lat, lon, System.currentTimeMillis(), list).also { last = it }
        }
    }

    private class Fetched(val key: String, val lat: Double, val lon: Double, val time: Long, val list: List<Incident>)

    /** ~18 x 18 km box around the map centre. */
    private fun download(lat: Double, lon: Double, key: String): List<Incident> {
        val d = 0.08
        val fields = "{incidents{geometry{type,coordinates},properties{iconCategory,events{description},from,to,delay,roadNumbers}}}"
        val url = "https://api.tomtom.com/traffic/services/5/incidentDetails" +
            "?key=${TomTomKey.encode(key)}&bbox=${lon - d},${lat - d},${lon + d},${lat + d}" +
            "&fields=" + URLEncoder.encode(fields, "UTF-8") +
            "&language=en-GB&timeValidityFilter=present"
        val body = TomTomKey.get(url)

        val out = ArrayList<Incident>()
        val arr = JSONObject(body).optJSONArray("incidents") ?: return out
        for (i in 0 until arr.length()) {
            val inc = arr.getJSONObject(i)
            val props = inc.getJSONObject("properties")
            val kind = when (props.optInt("iconCategory")) {
                1 -> HazardKind.ACCIDENT
                7, 9 -> HazardKind.ROADWORKS          // lane closed, road works
                8 -> HazardKind.CLOSURE
                6 -> null                             // jam: shown by the road colours
                else -> HazardKind.INCIDENT           // fog, broken-down vehicle, flooding...
            } ?: continue
            val geom = inc.getJSONObject("geometry")
            val coords = geom.getJSONArray("coordinates")
            val line = if (geom.getString("type") == "Point") listOf(Point.fromLngLat(coords.getDouble(0), coords.getDouble(1)))
            else (0 until coords.length()).map { j -> coords.getJSONArray(j).let { Point.fromLngLat(it.getDouble(0), it.getDouble(1)) } }
            val point = line.first()

            val desc = props.optJSONArray("events")?.optJSONObject(0)?.optString("description").orEmpty()
            val from = props.optString("from").takeIf { it.isNotBlank() && it != "null" }
            val to = props.optString("to").takeIf { it.isNotBlank() && it != "null" }
            val delayMin = props.optInt("delay", 0) / 60
            val text = buildList {
                if (desc.isNotBlank() && desc != kind.label) add(desc)
                if (from != null && to != null) add("$from → $to")
                if (delayMin > 0) add("Delay about $delayMin min")
            }.joinToString("\n")
            out.add(Incident(kind, point, kind.label, text, line))
        }
        return out
    }

    private fun tap(p: PointF): Boolean {
        if (!enabled) return false
        val r = 40f
        val hit = map.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), LAYER_ID).firstOrNull() ?: return false
        val kind = runCatching { HazardKind.valueOf(hit.getStringProperty("kind")) }.getOrNull() ?: return false
        onTap(Incident(kind, hit.geometry() as Point, hit.getStringProperty("title"), hit.getStringProperty("text")))
        return true
    }

    companion object {
        private val LOCK = Any()
        private var last: Fetched? = null
        private const val SOURCE_ID = "incidents"
        private const val LAYER_ID = "incidents"
        /** White line under the red stripes (also its source's name). */
        const val CLOSED_LAYER = "closed-roads"
        private const val CLOSED_STRIPES = "closed-roads-stripes"
    }
}
