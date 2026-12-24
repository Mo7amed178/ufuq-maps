package com.mj.osmdrive

import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.geojson.Point

/**
 * Test drive without a car: starts on the road nearest to [start] and drives along the
 * map's real roads at [speedKmh], picking the straightest road at each junction.
 * Feeds fake GPS fixes to [onLocation] twice a second.
 */
class DriveSimulator(
    private val map: MapLibreMap,
    private val speedKmh: Double = 50.0,
    private val onLocation: (Location) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var path: List<Point> = emptyList()
    private var idx = 0                 // we're between path[idx] and path[idx+1]
    private var lat = 0.0
    private var lon = 0.0
    private var heading = 0.0
    private var ticks = 0
    var running = false
        private set

    /** [roadName]: only start on a road with this English name (e.g. "King Fahd Road"). */
    fun start(start: LatLng, roadName: String? = null): Boolean {
        // First road can be a block away from where you're standing.
        val road = (if (roadName != null)
            nearestLine(start.latitude, start.longitude, null, radiusPx = 1400f, maxDistM = 1500.0, nameFilter = roadName)
        else nearestLine(start.latitude, start.longitude, null, radiusPx = 400f, maxDistM = 250.0))
            ?: return false.also { android.util.Log.w("DriveSimulator", "no road near $start") }
        path = road; idx = 0
        lat = path[0].latitude(); lon = path[0].longitude(); idx = 0   // jump onto the road
        android.util.Log.i("DriveSimulator", "start on road at $lat,$lon, ${path.size} points")
        running = true
        handler.post(tick)
        return true
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            advance(speedKmh / 3.6 * TICK_MS / 1000.0)
            if (++ticks % 5 == 0) emit()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private fun advance(metres: Double) {
        var left = metres
        var hops = 0
        while (left > 0) {
            if (idx >= path.size - 1) {
                // Safety: a junction that gives no way forward must never spin forever (it froze the app).
                if (++hops > 4 || !continueAtJunction()) return
            }
            val next = path[idx + 1]
            heading = Geo.bearing(lat, lon, next.latitude(), next.longitude())
            val d = Geo.distance(lat, lon, next.latitude(), next.longitude())
            if (d <= left) {
                lat = next.latitude(); lon = next.longitude(); idx++; left -= d
            } else {
                val (la, lo) = Geo.lerp(lat, lon, next.latitude(), next.longitude(), left / d)
                lat = la; lon = lo; left = 0.0
            }
        }
    }

    private fun emit() {
        onLocation(Location("sim").apply {
            latitude = lat; longitude = lon
            bearing = heading.toFloat(); speed = (speedKmh / 3.6).toFloat()
            accuracy = 4f
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
    }

    /** End of this road piece: continue on the connected road going the straightest way. */
    private fun continueAtJunction(): Boolean {
        val came = path.getOrNull(path.size - 2)
        val next = nearestLine(lat, lon, heading, exclude = came)
        path = next ?: path.reversed()      // dead end: U-turn
        idx = 0
        return path.size >= 2
    }

    /**
     * Finds a road line passing within ~15 m of (lat, lon) and returns it starting at the
     * nearest vertex, oriented in the direction closest to [heading] (any if null).
     */
    private fun nearestLine(
        lat: Double, lon: Double, heading: Double?, exclude: Point? = null,
        radiusPx: Float = 60f, maxDistM: Double = 15.0, nameFilter: String? = null,
    ): List<Point>? {
        var best: List<Point>? = null
        var bestScore = Double.MAX_VALUE
        for (f in RoadInfo.roadsNear(map, LatLng(lat, lon), radiusPx)) {
            if (nameFilter != null && RoadInfo.names(f).none { it.equals(nameFilter, ignoreCase = true) }) continue
            for (line in RoadInfo.lines(f)) {
                for (j in line.indices) {
                    val d = Geo.distance(lat, lon, line[j].latitude(), line[j].longitude())
                    if (d > maxDistM) continue
                    for (forward in listOf(true, false)) {
                        val k = if (forward) j + 1 else j - 1
                        if (k !in line.indices) continue
                        val n = line[k]
                        if (exclude != null && Geo.distance(n.latitude(), n.longitude(), exclude.latitude(), exclude.longitude()) < 3) continue
                        // A piece that ends where we already stand gets us nowhere.
                        if (heading != null && Geo.distance(n.latitude(), n.longitude(), lat, lon) < 1.0) continue
                        val dir = Geo.bearing(line[j].latitude(), line[j].longitude(), n.latitude(), n.longitude())
                        val score = d + (heading?.let { Geo.angleDiff(it, dir) } ?: 0.0)
                        if (heading != null && Geo.angleDiff(heading, dir) > 100) continue
                        if (score < bestScore) {
                            bestScore = score
                            best = if (forward) line.subList(j, line.size) else line.subList(0, j + 1).reversed()
                        }
                    }
                }
            }
        }
        return best?.takeIf { it.size >= 2 }
    }

    companion object { private const val TICK_MS = 100L }
}
