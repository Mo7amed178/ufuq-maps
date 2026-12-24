package com.mj.osmdrive

import android.location.Location
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Turns raw GPS fixes into the position the arrow is drawn at:
 *  - snapped onto the road you're on (GPS wanders a few metres to the side)
 *  - held still while you're stopped (GPS drifts and its direction is random at 0 km/h,
 *    which turned the whole map at red lights)
 */
class SteadyPosition {
    private var heading: Float? = null
    private var anchor: Location? = null

    /** [road]: the road under you (may be null off-road). Returns a new Location; [raw] is unchanged. */
    fun apply(raw: Location, road: Feature?, snap: Boolean = true): Location {
        val kmh = if (raw.hasSpeed()) raw.speed * 3.6f else 0f
        val moving = kmh >= STOPPED_KMH
        if (moving && raw.hasBearing()) heading = raw.bearing

        var lat = raw.latitude
        var lon = raw.longitude
        if (moving) {
            anchor = null
        } else {
            // Stopped: stay where we stopped unless GPS says we really moved.
            val a = anchor
            if (a == null || Geo.distance(a.latitude, a.longitude, lat, lon) > STOPPED_DRIFT_M) anchor = Location(raw)
            anchor?.let { lat = it.latitude; lon = it.longitude }
        }

        road?.takeIf { snap }?.let { RoadInfo.lines(it) }?.let { lines -> snap(lat, lon, lines) }?.let { (sLat, sLon) ->
            lat = sLat; lon = sLon
        }

        return Location(raw).apply {
            latitude = lat; longitude = lon
            heading?.let { bearing = it }          // stopped: keep the last driving direction
            if (!moving) speed = 0f
        }
    }

    /** Nearest point on the road lines, if the road is within [SNAP_MAX_M]. */
    private fun snap(lat: Double, lon: Double, lines: List<List<Point>>): Pair<Double, Double>? {
        val kx = 111_320.0 * cos(Math.toRadians(lat)); val ky = 110_540.0
        var best: Pair<Double, Double>? = null
        var bestD = SNAP_MAX_M
        for (line in lines) for (i in 0 until line.size - 1) {
            val a = line[i]; val b = line[i + 1]
            val ax = (a.longitude() - lon) * kx; val ay = (a.latitude() - lat) * ky
            val bx = (b.longitude() - lon) * kx; val by = (b.latitude() - lat) * ky
            val dx = bx - ax; val dy = by - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy
            val d = hypot(px, py)
            if (d < bestD) { bestD = d; best = (lat + py / ky) to (lon + px / kx) }
        }
        return best
    }

    private companion object {
        const val STOPPED_KMH = 5f
        /** While stopped, GPS has to say we moved this far before the arrow follows. */
        const val STOPPED_DRIFT_M = 15.0
        /** Further than this from the road: don't snap (you're probably not on it). */
        const val SNAP_MAX_M = 20.0
    }
}
