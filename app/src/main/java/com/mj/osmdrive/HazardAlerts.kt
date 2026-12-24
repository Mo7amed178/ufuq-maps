package com.mj.osmdrive

import android.animation.ValueAnimator
import android.graphics.Color
import android.location.Location
import android.view.animation.LinearInterpolator
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleOpacity
import org.maplibre.android.style.layers.PropertyFactory.circlePitchAlignment
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeOpacity
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** The sign the driver is approaching. */
data class Alert(val kind: HazardKind, val lat: Double, val lon: Double, val distanceM: Double)

/**
 * Finds the nearest sign on the road ahead and draws a pulsing coloured ring around it
 * (Waze style). Ring gets bigger and stronger as you get closer; it goes away once you pass.
 */
class HazardAlerts(
    private val style: Style,
    /** Live incidents (accidents, roadworks...) to alert for too, with the stretch of road each covers. */
    private val incidents: () -> List<Incident> = { emptyList() },
    /** Sign kinds switched off in Settings give no alert. */
    private val isShown: (HazardKind) -> Boolean = { true },
    /** All road lines drawn around a point (yours and others), to tell which road a sign is really on. */
    private val roadsAround: (Point) -> List<List<Point>> = { emptyList() },
    private val onAlert: (Alert?) -> Unit,
) {

    private val ringSource = GeoJsonSource(SOURCE_ID)
    private val haloLayer = CircleLayer(HALO_ID, SOURCE_ID)
    private val ringLayer = CircleLayer(RING_ID, SOURCE_ID)
    private var current: Alert? = null
    private var heading: Double? = null
    private var lastRedLight: Point? = null   // the red light camera last alerted, until it's well behind
    private var closeness = 0f   // 0 = at range edge, 1 = on top of it

    private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { drawRing(it.animatedValue as Float) }
    }

    init {
        style.addSource(ringSource)
        val color = Expression.get("color")
        haloLayer.setProperties(
            circleColor(color),
            circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
        )
        ringLayer.setProperties(
            circleColor(Color.TRANSPARENT),
            circleStrokeColor(color),
            circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
        )
        // Under the sign icons so the icon stays readable inside the ring.
        style.addLayerBelow(haloLayer, "hazard-icons-minor")
        style.addLayerBelow(ringLayer, "hazard-icons-minor")
    }

    /**
     * [roadLines]: the road you're driving on (and its continuation with the same name).
     * When known, only signs on that road count - not the service road next to it.
     */
    fun onLocation(loc: Location, roadLines: List<List<Point>>? = null) {
        val speedKmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        // GPS direction is only reliable while moving; keep the last one when stopped.
        if (loc.hasBearing() && speedKmh > 5) heading = loc.bearing.toDouble()
        val dir = heading ?: return show(null)

        val best = findAhead(loc.latitude, loc.longitude, dir, roadLines?.takeIf { it.isNotEmpty() })
        show(best)
    }

    fun stop() {
        pulse.cancel()
    }

    private fun findAhead(lat: Double, lon: Double, dir: Double, road: List<List<Point>>?): Alert? {
        val src = style.getSourceAs<VectorSource>("osm") ?: return null
        val candidates = src.querySourceFeatures(arrayOf("hazards"), null).mapNotNull { f ->
            (f.geometry() as? Point)?.let { Triple(HazardKind.of(f), it, f) }
        } + editedSigns()
        val incidentLines = HashMap<Point, List<Point>>()
        val all = candidates + incidents().map { inc -> incidentLines[inc.point] = inc.line; Triple(inc.kind, inc.point, null) }
        var best: Alert? = null
        val keep = current
        val skipped = ArrayList<String>()
        // Traffic signals beside a red light camera: one alert only, the camera's. Also just after
        // passing the camera, so the signals behind it don't start an alert of their own.
        lastRedLight?.let { if (Geo.distance(lat, lon, it.latitude(), it.longitude()) > 150 + HazardKind.RED_LIGHT.rangeM) lastRedLight = null }
        val redLights = ArrayList<Alert>()
        for ((kind, p, f) in all) {
            if (kind.rangeM <= 0 || !isShown(kind)) continue
            val d = Geo.distance(lat, lon, p.latitude(), p.longitude())
            // Keep the current alert a little longer so it doesn't flicker near the edge.
            val isCurrent = keep != null && keep.kind == kind &&
                Geo.distance(keep.lat, keep.lon, p.latitude(), p.longitude()) < 1.0
            // Red light cameras a bit past their range are needed too: their signals may be in range already.
            val range = kind.rangeM + (if (isCurrent) 25 else 0) + (if (kind == HazardKind.RED_LIGHT) SAME_SIGNALS_M else 0.0)
            if (d > range || d < 4) continue
            val cone = if (isCurrent) 60.0 else 30.0
            if (Geo.angleDiff(dir, Geo.bearing(lat, lon, p.latitude(), p.longitude())) > cone) continue
            // Incidents: only when we're sure it's on our road and our direction. Signs: as before.
            val onMyRoad = if (kind.isIncident) road != null && incidentOnRoad(incidentLines[p] ?: listOf(p), road, dir)
                           else road == null || onRoad(p, kind, f, road, dir)
            if (!onMyRoad) {
                skipped.add("${kind.name}@${d.toInt()}m/off${lastOff.toInt()}m/${lastWhy}"); continue
            }
            if (kind == HazardKind.RED_LIGHT) { redLights += Alert(kind, p.latitude(), p.longitude(), d); if (d > kind.rangeM && !isCurrent) continue }
            if (kind == HazardKind.SIGNALS && lastRedLight?.let { near(p, it.latitude(), it.longitude()) } == true) continue
            if (best == null || d < best.distanceM) { best = Alert(kind, p.latitude(), p.longitude(), d); bestOff = if (road != null) lastOff else -1.0 }
        }
        best?.takeIf { it.kind == HazardKind.SIGNALS }?.let { s ->
            redLights.filter { near(Point.fromLngLat(s.lon, s.lat), it.lat, it.lon) }.minByOrNull { it.distanceM }?.let { best = it }
        }
        best?.takeIf { it.kind == HazardKind.RED_LIGHT }?.let { lastRedLight = Point.fromLngLat(it.lon, it.lat) }
        val log = "alert=${best?.kind}@${best?.let { "${it.lat},${it.lon}" }} off=${"%.1f".format(bestOff)} roadPieces=${road?.size} skippedOffRoad=$skipped"
        if (log != lastLog) { android.util.Log.i("HazardAlerts", log); lastLog = log }
        return best
    }
    private fun near(p: Point, lat: Double, lon: Double) = Geo.distance(p.latitude(), p.longitude(), lat, lon) <= SAME_SIGNALS_M
    private var lastLog = ""
    private var bestOff = 0.0
    private var lastOff = 0.0
    private var lastWhy = ""

    /**
     * Is this sign on the road you're driving on, and does it apply to your direction?
     * OSM signs sit on the road line (a few metres at most); TomTom incidents can be ~25 m off.
     */
    private fun onRoad(p: Point, kind: HazardKind, f: Feature?, road: List<List<Point>>, heading: Double): Boolean {
        var bestD = Double.MAX_VALUE; var segBearing = 0.0
        for (line in road) for (i in 0 until line.size - 1) {
            val a = line[i]; val b = line[i + 1]
            val d = distToSegment(p, a, b)
            if (d < bestD) { bestD = d; segBearing = Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude()) }
        }
        lastOff = bestD; lastWhy = "far"
        if (bestD > (if (kind.isIncident) 30.0 else if (kind == HazardKind.RED_LIGHT) 25.0 else 10.0)) return false
        // OSM signs sit exactly on their own road. If another road (e.g. an exit ramp or the service
        // road) passes clearly closer to the sign than yours, the sign belongs to that road.
        if (!kind.isIncident && bestD > 3.0) {
            lastWhy = "other road"
            // Red light cameras stand beside the road, often on the corner: the crossing street doesn't
            // count, only a road running beside yours.
            if (kind == HazardKind.RED_LIGHT) {
                if (nearest(p, roadsAround(p), segBearing) < bestD - 3.0) return false
            } else
            for (line in roadsAround(p)) for (i in 0 until line.size - 1)
                if (distToSegment(p, line[i], line[i + 1]) < bestD - 3.0) return false
        }
        lastWhy = "direction"
        // OSM direction=forward/backward: the sign only applies to traffic going that way along the road.
        fun str(k: String) = f?.properties()?.get(k)?.takeIf { !it.isJsonNull }?.asString
        val dirTag = str("direction") ?: str("traffic_signals:direction")
        val along = Geo.angleDiff(heading, segBearing) < 90
        return when (dirTag) {
            "forward" -> along
            "backward" -> !along
            else -> true
        }
    }

    /**
     * Does this TomTom incident cover the road you're driving on, in your direction?
     * TomTom's line runs beside the OSM road (up to ~30 m), so distance alone can't tell two
     * parallel roads apart. Along the first ~300 m of the incident, every 20 m:
     *  - it must run the way you're driving (TomTom lines follow the affected direction)
     *  - your road must be within 30 m, and no other road clearly closer (same way of running)
     * Most checkpoints must pass; when unsure, no alert.
     */
    private fun incidentOnRoad(line: List<Point>, road: List<List<Point>>, heading: Double): Boolean {
        val samples = sampleLine(line, stepM = 20.0, maxM = 300.0)
        if (samples.isEmpty()) return false
        var good = 0
        lastWhy = "incident"
        for ((p, bearing) in samples) {
            // Single point from TomTom: no direction known, judge by position only.
            if (bearing != null && Geo.angleDiff(heading, bearing) > 50) { lastWhy = "incident direction"; continue }
            val runs = bearing ?: heading
            val own = nearest(p, road, runs)
            lastOff = own
            if (own > 30.0) { lastWhy = "incident far"; continue }
            val any = nearest(p, roadsAround(p), runs)
            if (any < own - 3.0) { lastWhy = "incident other road"; continue }
            good++
        }
        return good >= samples.size * 0.6
    }

    /** Distance from [p] to the closest line piece that runs roughly along [bearing] (either way). */
    private fun nearest(p: Point, lines: List<List<Point>>, bearing: Double): Double {
        var best = Double.MAX_VALUE
        for (line in lines) for (i in 0 until line.size - 1) {
            val a = line[i]; val b = line[i + 1]
            val seg = Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude())
            val diff = Geo.angleDiff(bearing, seg).let { if (it > 90) 180 - it else it }
            if (diff > 35) continue
            best = minOf(best, distToSegment(p, a, b))
        }
        return best
    }

    /** Points every [stepM] along [line] (up to [maxM]), each with the line's direction there. */
    private fun sampleLine(line: List<Point>, stepM: Double, maxM: Double): List<Pair<Point, Double?>> {
        if (line.size < 2) return line.take(1).map { it to null }
        val out = ArrayList<Pair<Point, Double?>>()
        var walked = 0.0; var next = 0.0
        for (i in 0 until line.size - 1) {
            val a = line[i]; val b = line[i + 1]
            val len = Geo.distance(a.latitude(), a.longitude(), b.latitude(), b.longitude())
            val brg = Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude())
            while (next <= walked + len && next <= maxM) {
                val t = if (len == 0.0) 0.0 else (next - walked) / len
                val (la, lo) = Geo.lerp(a.latitude(), a.longitude(), b.latitude(), b.longitude(), t)
                out.add(Point.fromLngLat(lo, la) to brg)
                next += stepM
            }
            walked += len
            if (walked > maxM) break
        }
        return out
    }

    private fun distToSegment(p: Point, a: Point, b: Point): Double {
        val kx = 111_320.0 * Math.cos(Math.toRadians(p.latitude())); val ky = 110_540.0
        val ax = (a.longitude() - p.longitude()) * kx; val ay = (a.latitude() - p.latitude()) * ky
        val bx = (b.longitude() - p.longitude()) * kx; val by = (b.latitude() - p.latitude()) * ky
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(ax + t * dx, ay + t * dy)
    }

    /** Signs from your recent OSM edits (not in the map file yet). */
    private fun editedSigns(): List<Triple<HazardKind, Point, Feature?>> {
        val src = style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>("my-edits") ?: return emptyList()
        return src.querySourceFeatures(null).mapNotNull { f ->
            (f.geometry() as? Point)?.let { Triple(HazardKind.of(f), it, f) }
        }
    }

    private fun show(alert: Alert?) {
        current = alert
        onAlert(alert)
        if (alert == null) {
            ringSource.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            pulse.cancel()
            return
        }
        closeness = (1 - alert.distanceM / alert.kind.rangeM).toFloat().coerceIn(0f, 1f)
        val f = Feature.fromGeometry(Point.fromLngLat(alert.lon, alert.lat))
        f.addStringProperty("color", alert.kind.colorHex)
        ringSource.setGeoJson(f)
        if (!pulse.isStarted) pulse.start()
    }

    /** t goes 0..1 every pulse: ring grows outward and fades. */
    private fun drawRing(t: Float) {
        val base = 20f + 16f * closeness
        haloLayer.setProperties(
            circleRadius(base + 4f),
            circleOpacity(0.18f + 0.22f * closeness),
        )
        ringLayer.setProperties(
            circleRadius(base + 26f * t),
            circleStrokeWidth(3f + 3f * closeness),
            circleStrokeOpacity((1f - t) * (0.6f + 0.4f * closeness)),
        )
    }

    companion object {
        /** Traffic signals this close to a red light camera belong to it (one icon, one alert). */
        const val SAME_SIGNALS_M = 60.0
        private const val SOURCE_ID = "alert-src"
        private const val HALO_ID = "alert-halo"
        private const val RING_ID = "alert-ring"
    }
}
