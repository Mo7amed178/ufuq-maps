package com.mj.osmdrive

import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.match
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Option B: live traffic painted onto the OSM roads themselves.
 *
 * TomTom's traffic lines are loaded but never drawn. Every few seconds the app looks at the
 * OSM roads on screen, finds the TomTom line running alongside each piece of road in the same
 * driving direction, and paints that OSM piece yellow / red / dark red. Clear roads get no colour,
 * and dirt roads never do (a TomTom road close by would colour them).
 * TomTom lines run in the direction of travel (checked on King Fahd Road), so each side of a
 * divided road gets its own colour.
 */
class TrafficOnRoads(
    private val map: MapLibreMap,
    private val style: Style,
    /** The user's TomTom key (empty: stays off). */
    private val apiKey: () -> String,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val outSource = GeoJsonSource(OUT_SOURCE)
    private var enabled = false
    /** Phone map asleep behind the black car page: no work. */
    var paused = false
    private var busy = false
    private var lastPrint = ""
    private var forceUntil = 0L

    // ---------------- on / off ----------------

    private var full = false

    /** Colours over the whole road, or (default) a thinner line in its middle. */
    fun setFull(on: Boolean) {
        if (on == full) return
        full = on
        style.getLayer(OUT_LAYER)?.setProperties(lineWidth(width()))
        style.getLayer(EDGE_LAYER)?.setProperties(lineWidth(width(extra = 3.0)), visibility(if (on) Property.NONE else Property.VISIBLE))
    }

    /** Follows the road widths in drive_style.json: the whole road, or about half of it. */
    private fun width(extra: Double = 0.0): Expression {
        val (far, near) = if (full) listOf(2.0, 1.0, 1.0) to listOf(26.0, 20.0, 13.0) else listOf(1.4, 1.0, 1.0) to listOf(14.0, 11.0, 8.0)
        fun at(w: List<Double>, add: Double) = """["match",["get","road"],"top",${w[0] + add},"main",${w[1] + add},${w[2] + add}]"""
        return Expression.Converter.convert("""["interpolate",["exponential",1.5],["zoom"],8,${at(far, extra / 4)},18,${at(near, extra)}]""")
    }

    fun setEnabled(on: Boolean) {
        if (on == enabled || on && apiKey().isBlank()) return
        enabled = on
        if (on) {
            addTomTomSource()
            if (style.getSource(OUT_SOURCE) == null) style.addSource(outSource)
            if (style.getLayer(OUT_LAYER) == null) {
                val layer = LineLayer(OUT_LAYER, OUT_SOURCE).withProperties(
                    lineColor(match(get("lvl"), literal(MapTheme.SLOW),
                        stop("heavy", MapTheme.HEAVY),
                        stop("jam", MapTheme.JAM))),
                    lineWidth(width()),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND),
                )
                // On top of the road, under street names, 3D buildings and sign icons.
                // Closed roads (Incidents) stay above the traffic colours.
                val above = listOf(Incidents.CLOSED_LAYER, "road-names").firstOrNull { style.getLayer(it) != null }
                if (above != null) style.addLayerBelow(layer, above) else style.addLayer(layer)
            }
            if (style.getLayer(EDGE_LAYER) == null) {
                // Thin dark edge under the traffic colours, so they stand out on every road colour (thin line only).
                style.addLayerBelow(LineLayer(EDGE_LAYER, OUT_SOURCE).withProperties(
                    lineColor("rgba(0,0,0,0.45)"),
                    lineWidth(width(extra = 3.0)),
                    lineCap(Property.LINE_CAP_ROUND),
                    lineJoin(Property.LINE_JOIN_ROUND),
                    visibility(if (full) Property.NONE else Property.VISIBLE),
                ), OUT_LAYER)
            }
            lastPrint = ""
            forceUntil = System.currentTimeMillis() + 15_000
            main.post(loop)
            main.postDelayed(refresh, REFRESH_MS)
        } else {
            main.removeCallbacks(loop)
            main.removeCallbacks(refresh)
            style.getLayer(OUT_LAYER)?.let { style.removeLayer(it) }
            style.getLayer(EDGE_LAYER)?.let { style.removeLayer(it) }
            style.getLayer(LOAD_LAYER)?.let { style.removeLayer(it) }
            style.getSource(TT_SOURCE)?.let { style.removeSource(it) }
            outSource.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        }
    }

    fun stop() {
        main.removeCallbacks(loop); main.removeCallbacks(refresh)
        worker.shutdownNow()
    }

    /** TomTom traffic tiles; [cacheBuster] forces fresh data on refresh. */
    private fun addTomTomSource(cacheBuster: Long = System.currentTimeMillis() / 60_000) {
        val tiles = TileSet("2.1.0",
            "https://api.tomtom.com/traffic/map/4/tile/flow/relative/{z}/{x}/{y}.pbf?key=${TomTomKey.encode(apiKey())}&t=$cacheBuster"
        ).apply { minZoom = 10f; maxZoom = 18f; attribution = "Traffic © TomTom" }
        style.addSource(VectorSource(TT_SOURCE, tiles))
        // Invisible layer: makes MapLibre download the tiles so we can read them.
        val load = LineLayer(LOAD_LAYER, TT_SOURCE).withProperties(lineOpacity(0f))
        load.sourceLayer = TT_LAYER
        style.addLayer(load)
    }

    /** Every 2 minutes: swap in fresh TomTom tiles. The painted roads stay until the new match is ready. */
    private val refresh = object : Runnable {
        override fun run() {
            if (!enabled) return
            style.getLayer(LOAD_LAYER)?.let { style.removeLayer(it) }
            style.getSource(TT_SOURCE)?.let { style.removeSource(it) }
            addTomTomSource(System.currentTimeMillis())
            forceUntil = System.currentTimeMillis() + 10_000
            main.postDelayed(this, REFRESH_MS)
        }
    }

    // ---------------- traffic ahead (for the side bar / top card) ----------------

    /** One stretch of road ahead with the same traffic. */
    data class Run(val lengthM: Double, val cls: String, val hours: Double = 0.0)

    /** Traffic on your road ahead, as TomTom sees it, measured from your position. */
    data class Ahead(
        val runs: List<Run>, val congestedM: Double, val currentCls: String, val minutes: Int,
        /** How far you've driven into this stretch since it appeared (the arrow's place on the bar). */
        val progressM: Double = 0.0,
    ) {
        val remainingM get() = (congestedM - progressM).coerceAtLeast(0.0)
    }

    /**
     * Follows TomTom's traffic lines from your position in your driving direction (they run in
     * the direction of travel, one per side of a divided road) and adds up the stretches.
     * Returns null when you're not in traffic or it's shorter than [minM].
     */
    /** A TomTom traffic line, copied out of the map (plain numbers: safe to use on another thread). */
    class TtLine(val lats: DoubleArray, val lons: DoubleArray, val level: Double, val ffKmh: Double)

    /**
     * The TomTom traffic lines loaded now. Main thread (it asks the map); the result can be
     * used later and elsewhere with [ahead].
     */
    fun trafficLines(): List<TtLine>? {
        if (!enabled) return null
        val src = style.getSourceAs<VectorSource>(TT_SOURCE) ?: return null
        val out = ArrayList<TtLine>()
        for (f in src.querySourceFeatures(arrayOf(TT_LAYER), null)) {
            val level = f.getNumberProperty("traffic_level")?.toDouble() ?: continue
            val ff = when (f.getStringProperty("road_type")) {
                "Motorway" -> 110.0; "Major road" -> 80.0; "Secondary road" -> 65.0
                "Connecting road" -> 55.0; "Local road" -> 45.0; else -> 35.0
            }
            for (l in RoadInfo.lines(f)) if (l.size >= 2)
                out.add(TtLine(DoubleArray(l.size) { l[it].latitude() }, DoubleArray(l.size) { l[it].longitude() }, level, ff))
        }
        return out
    }

    /**
     * Follows TomTom's traffic lines from your position in your driving direction (they run in
     * the direction of travel, one per side of a divided road) and adds up the stretches.
     * Returns null when you're not in traffic or it's shorter than [minM].
     * Plain maths on [tt] from [trafficLines]: runs on a background thread (the car map stays smooth).
     */
    fun ahead(tt: List<TtLine>, lat: Double, lon: Double, heading: Double, minM: Double = 1000.0): Ahead? {
        val kx = 111_320.0 * cos(Math.toRadians(lat)); val ky = 110_540.0
        class Line(val xs: DoubleArray, val ys: DoubleArray, val level: Double, val ffKmh: Double)
        val lines = tt.map { l ->
            Line(DoubleArray(l.lons.size) { (l.lons[it] - lon) * kx }, DoubleArray(l.lats.size) { (l.lats[it] - lat) * ky }, l.level, l.ffKmh)
        }
        if (lines.isEmpty()) return null

        // 1. The TomTom line you're on: close by and pointing your way.
        var line: Line? = null; var seg = 0; var t = 0.0; var best = Double.MAX_VALUE
        for (l in lines) for (i in 0 until l.xs.size - 1) {
            val dx = l.xs[i + 1] - l.xs[i]; val dy = l.ys[i + 1] - l.ys[i]
            val len2 = dx * dx + dy * dy; if (len2 == 0.0) continue
            val tt = ((-l.xs[i] * dx - l.ys[i] * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(l.xs[i] + tt * dx, l.ys[i] + tt * dy)
            val diff = angle(heading, bearing(0.0, 0.0, dx, dy))
            if (d > 30 || diff > 40) continue
            val score = d + diff * 0.3
            if (score < best) { best = score; line = l; seg = i; t = tt }
        }
        var cur = line ?: return null

        // 2. Walk forward, line after connected line, up to 15 km.
        val runs = ArrayList<Run>()
        fun add(len: Double, l: Line) {
            if (len <= 0) return
            val cls = classOf(l.level)
            val h = len / 1000.0 / (l.ffKmh * l.level.coerceAtLeast(0.08))
            if (runs.isNotEmpty() && runs.last().cls == cls) runs[runs.size - 1] = Run(runs.last().lengthM + len, cls, runs.last().hours + h)
            else runs.add(Run(len, cls, h))
        }
        val used = HashSet<Line>()
        var total = 0.0
        while (total < 15_000) {
            used.add(cur)
            var dirOut = 0.0
            for (i in seg until cur.xs.size - 1) {
                val dx = cur.xs[i + 1] - cur.xs[i]; val dy = cur.ys[i + 1] - cur.ys[i]
                val len = hypot(dx, dy) * (if (i == seg) 1 - t else 1.0)
                add(len, cur); total += len
                if (len > 0) dirOut = bearing(0.0, 0.0, dx, dy)
            }
            val ex = cur.xs.last(); val ey = cur.ys.last()
            var next: Line? = null; var nb = Double.MAX_VALUE
            for (l in lines) {
                if (l in used) continue
                val d = hypot(l.xs[0] - ex, l.ys[0] - ey)
                if (d > 20) continue
                val diff = angle(dirOut, bearing(l.xs[0], l.ys[0], l.xs[1], l.ys[1]))
                if (diff > 60) continue
                val score = d + diff
                if (score < nb) { nb = score; next = l }
            }
            cur = next ?: break; seg = 0; t = 0.0
        }
        if (runs.isEmpty() || runs[0].cls == "free") return null

        // 3. The jam lasts until the first free stretch longer than 200 m.
        var congested = 0.0; var jamHours = 0.0; val shown = ArrayList<Run>()
        for (r in runs) {
            if (r.cls == "free" && r.lengthM > 200) { shown.add(Run(min(r.lengthM, congested * 0.08 + 50), "free")); break }
            congested += r.lengthM; jamHours += r.hours; shown.add(r)
        }
        if (congested < minM) return null
        return Ahead(shown, congested, runs[0].cls, max(1, kotlin.math.ceil(jamHours * 60).toInt()))
    }

    // ---------------- matching loop ----------------

    private val loop = object : Runnable {
        override fun run() {
            if (!enabled) return
            try { maybeUpdate() } catch (e: Exception) { android.util.Log.w(TAG, "update failed", e) }
            main.postDelayed(this, 2500)
        }
    }

    private fun maybeUpdate() {
        if (busy || paused) return
        val src = style.getSourceAs<VectorSource>(TT_SOURCE) ?: return
        val ttFeatures = src.querySourceFeatures(arrayOf(TT_LAYER), null)
        val cam = map.cameraPosition
        val target = cam.target ?: return
        // Only redo the work when the view or the traffic data changed.
        val print = "%.4f,%.4f,%.1f,%.0f,%d".format(target.latitude, target.longitude, cam.zoom, cam.bearing / 20, ttFeatures.size)
        if (print == lastPrint && System.currentTimeMillis() > forceUntil) return
        lastPrint = print

        val w = map.width; val h = map.height
        val osmFeatures = map.queryRenderedFeatures(RectF(0f, 0f, w, h), "roads", "my-edits-roads")  // + roads changed since the map file
        if (ttFeatures.isEmpty() || osmFeatures.isEmpty()) return

        // Asking the map is main-thread only; reading what it gave back and the matching run off it.
        val refLat = target.latitude
        busy = true
        worker.execute {
            val result = try { match(plain(ttFeatures, osmFeatures), refLat) } catch (e: Exception) { null }
            main.post {
                busy = false
                if (result != null && enabled) outSource.setGeoJson(result)
            }
        }
    }

    /** One OSM road: its line, oneway (1 = along, -1 = against, 0 = both) and its width group (see [width]). */
    private class Road(val line: List<Point>, val oneway: Int, val group: String)

    /** Plain numbers out of the map's features (background thread). */
    private fun plain(ttFeatures: List<Feature>, osmFeatures: List<Feature>): Pair<List<DoubleArray>, List<Road>> {
        val tt = ArrayList<DoubleArray>()          // lat1, lon1, lat2, lon2, level
        for (f in ttFeatures) {
            val level = f.getNumberProperty("traffic_level")?.toDouble() ?: continue
            for (line in RoadInfo.lines(f)) for (i in 0 until line.size - 1) {
                val a = line[i]; val b = line[i + 1]
                tt.add(doubleArrayOf(a.latitude(), a.longitude(), b.latitude(), b.longitude(), level))
            }
        }
        val osm = ArrayList<Road>()
        for (f in osmFeatures) {
            fun tag(k: String) = f.properties()?.get(k)?.takeIf { !it.isJsonNull }?.asString
            val highway = tag("highway")
            if (highway in NO_TRAFFIC || highway in SMALL && tag("surface") in UNPAVED) continue
            val group = when (highway) { "motorway", "trunk" -> "top"; "primary", "secondary" -> "main"; else -> "other" }
            val ow = when (f.properties()?.get("oneway")?.takeIf { !it.isJsonNull }?.asString) {
                "yes", "true", "1" -> 1
                "-1", "reverse" -> -1
                else -> if (f.properties()?.get("highway")?.asString?.endsWith("_link") == true ||
                    f.properties()?.get("highway")?.asString == "motorway") 1 else 0
            }
            for (line in RoadInfo.lines(f)) osm.add(Road(line, ow, group))
        }
        return tt to osm
    }

    // ---------------- the matching itself (background thread) ----------------

    private fun match(input: Pair<List<DoubleArray>, List<Road>>, refLat: Double): FeatureCollection {
        val (tt, osm) = input
        val kx = 111_320.0 * cos(Math.toRadians(refLat)); val ky = 110_540.0
        // TomTom segments in metres + a grid for fast "what is near here" lookups.
        val segs = tt.map { s ->
            doubleArrayOf(s[1] * kx, s[0] * ky, s[3] * kx, s[2] * ky, s[4])
        }
        val grid = HashMap<Long, MutableList<Int>>()
        fun key(cx: Int, cy: Int) = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)
        segs.forEachIndexed { i, s ->
            val x0 = floor(min(s[0], s[2]) / CELL).toInt(); val x1 = floor(max(s[0], s[2]) / CELL).toInt()
            val y0 = floor(min(s[1], s[3]) / CELL).toInt(); val y1 = floor(max(s[1], s[3]) / CELL).toInt()
            for (cx in x0..x1) for (cy in y0..y1) grid.getOrPut(key(cx, cy)) { ArrayList() }.add(i)
        }

        /** Traffic level for a piece of OSM road at (x, y) heading [dir] degrees, or null. */
        fun levelAt(x: Double, y: Double, dir: Double, oneway: Int): Double? {
            val cx = floor(x / CELL).toInt(); val cy = floor(y / CELL).toInt()
            var bestAlong = Double.MAX_VALUE; var lvlAlong: Double? = null
            var bestAgainst = Double.MAX_VALUE; var lvlAgainst: Double? = null
            for (dx in -1..1) for (dy in -1..1) {
                val list = grid[key(cx + dx, cy + dy)] ?: continue
                for (i in list) {
                    val s = segs[i]
                    val d = distToSeg(x, y, s)
                    if (d > MAX_DIST) continue
                    val sdir = bearing(s[0], s[1], s[2], s[3])
                    val diff = angle(dir, sdir)
                    if (diff < MAX_ANGLE) {
                        val score = d + diff * 0.3
                        if (score < bestAlong) { bestAlong = score; lvlAlong = s[4] }
                    } else if (diff > 180 - MAX_ANGLE) {
                        val score = d + (180 - diff) * 0.3
                        if (score < bestAgainst) { bestAgainst = score; lvlAgainst = s[4] }
                    }
                }
            }
            return when (oneway) {
                1 -> lvlAlong
                -1 -> lvlAgainst
                else -> listOfNotNull(lvlAlong, lvlAgainst).minOrNull()   // two-way: show the worse side
            }
        }

        val out = ArrayList<Feature>()
        for (road in osm) {
            val line = road.line; val oneway = road.oneway
            var run = ArrayList<Point>(); var runLvl: String? = null
            fun flush() {
                if (runLvl != null && run.size >= 2) {
                    out.add(Feature.fromGeometry(LineString.fromLngLats(run)).also { it.addStringProperty("lvl", runLvl); it.addStringProperty("road", road.group) })
                }
                run = ArrayList(); runLvl = null
            }
            for (i in 0 until line.size - 1) {
                val a = line[i]; val b = line[i + 1]
                val ax = a.longitude() * kx; val ay = a.latitude() * ky
                val bx = b.longitude() * kx; val by = b.latitude() * ky
                val len = hypot(bx - ax, by - ay)
                val dir = bearing(ax, ay, bx, by)
                val pieces = max(1, (len / PIECE).toInt())
                for (p in 0 until pieces) {
                    val t0 = p.toDouble() / pieces; val t1 = (p + 1).toDouble() / pieces
                    val mx = ax + (bx - ax) * (t0 + t1) / 2; val my = ay + (by - ay) * (t0 + t1) / 2
                    val lvl = levelAt(mx, my, dir, oneway)?.let { classOf(it) }?.takeIf { it != "free" }   // clear: no colour
                    val p0 = Point.fromLngLat(a.longitude() + (b.longitude() - a.longitude()) * t0, a.latitude() + (b.latitude() - a.latitude()) * t0)
                    val p1 = Point.fromLngLat(a.longitude() + (b.longitude() - a.longitude()) * t1, a.latitude() + (b.latitude() - a.latitude()) * t1)
                    if (lvl != runLvl) { flush(); if (lvl != null) { runLvl = lvl; run.add(p0) } }
                    if (lvl != null) run.add(p1)
                }
            }
            flush()
        }
        return FeatureCollection.fromFeatures(out)
    }

    private fun classOf(level: Double) = when {
        level >= 0.75 -> "free"
        level >= 0.5 -> "slow"
        level >= 0.25 -> "heavy"
        else -> "jam"
    }

    private fun bearing(x1: Double, y1: Double, x2: Double, y2: Double) =
        (Math.toDegrees(atan2(x2 - x1, y2 - y1)) + 360) % 360

    private fun angle(a: Double, b: Double): Double { val d = abs(a - b) % 360; return if (d > 180) 360 - d else d }

    private fun distToSeg(x: Double, y: Double, s: DoubleArray): Double {
        val dx = s[2] - s[0]; val dy = s[3] - s[1]
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((x - s[0]) * dx + (y - s[1]) * dy) / l2).coerceIn(0.0, 1.0)
        return hypot(x - (s[0] + t * dx), y - (s[1] + t * dy))
    }

    companion object {
        private const val TAG = "TrafficOnRoads"
        private const val TT_SOURCE = "tt-flow"
        private const val TT_LAYER = "Traffic flow"
        private const val LOAD_LAYER = "tt-flow-load"
        private const val OUT_SOURCE = "traffic-osm"
        private const val OUT_LAYER = "traffic-osm"
        private const val EDGE_LAYER = "traffic-osm-edge"
        /** TomTom has no traffic for these; a road beside them would colour them. */
        private val NO_TRAFFIC = setOf("track", "service", "footway", "path", "cycleway", "pedestrian", "steps", "bridleway", "corridor")
        /** Small roads with one of these surfaces are dirt roads (same list as [MapTheme.DIRT]). */
        private val SMALL = setOf("residential", "unclassified", "living_street", "road")
        private val UNPAVED = setOf("unpaved", "dirt", "ground", "earth", "sand", "gravel", "fine_gravel", "compacted", "mud", "pebblestone", "grass", "rock")
        private const val REFRESH_MS = 120_000L
        private const val CELL = 40.0        // grid cell, metres
        private const val MAX_DIST = 28.0    // TomTom line may be this far from the OSM road
        private const val MAX_ANGLE = 35.0   // and must run within this many degrees of it
        private const val PIECE = 25.0       // OSM roads are coloured in pieces of about this length
    }
}
