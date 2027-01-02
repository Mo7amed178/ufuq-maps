package com.mj.osmdrive

import android.graphics.RectF
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import kotlin.math.cos
import kotlin.math.hypot

/** A named street that joins your own carriageway ahead of you. */
data class StreetAhead(val name: String, val maxspeed: Int?, val corner: Point, val distanceM: Double)

/**
 * Finds the next named streets you can turn into: streets that touch the line you're driving
 * on, ahead of you, in your direction. On a divided road the other carriageway is a separate
 * line 15-30 m away, so streets that only join the other side are never picked.
 */
object StreetsAhead {
    private const val AHEAD_M = 500.0
    /** A street "touches" your road when one of its points is this close to your line. */
    private const val TOUCH_M = 3.0
    /** Streets closer than this are already at your side (or behind): no sign. */
    private const val MIN_AHEAD_M = 15.0
    /** How far ahead fuel stations get a sign. */
    const val FUEL_AHEAD_M = 1000.0
    private val SKIP_TYPES = setOf("service", "track", "footway", "path", "cycleway", "pedestrian", "steps", "bridleway", "corridor")

    fun find(map: MapLibreMap, road: Feature?, lat: Double, lon: Double, heading: Double?, max: Int = 2,
             onScreen: List<Feature>? = null): List<StreetAhead> {
        if (road == null || heading == null) return emptyList()
        val myName = RoadInfo.name(road)
        val all = onScreen ?: RoadInfo.roadsOnScreen(map)
        val mine = if (myName == null) RoadInfo.lines(road) else all.filter { RoadInfo.sameName(it, road) }.flatMap { RoadInfo.lines(it) } + RoadInfo.lines(road)
        val path = walkAhead(mine, lat, lon, heading, AHEAD_M)
        if (path.size < 2) return emptyList()

        val found = HashMap<String, StreetAhead>()
        for (f in all) {
            val name = RoadInfo.name(f) ?: continue
            if (name == myName || RoadInfo.sameName(f, road)) continue
            val hw = f.properties()?.get("highway")?.takeIf { !it.isJsonNull }?.asString
            if (hw == null || hw in SKIP_TYPES || hw.endsWith("_link")) continue
            val ow = RoadInfo.oneway(f)
            for (line in RoadInfo.lines(f)) for ((k, p) in line.withIndex()) {
                val (off, along) = onPath(path, p) ?: continue
                if (off > TOUCH_M || along < MIN_AHEAD_M) continue
                if (!canEnter(path, line, k, ow, off)) continue
                val old = found[name]
                if (old == null || along < old.distanceM) found[name] = StreetAhead(name, RoadInfo.maxspeed(f), p, along)
            }
        }
        return found.values.sortedBy { it.distanceM }.take(max)
    }

    /** Your road line from where you are, [FUEL_AHEAD_M] forward (what's on screen of it). */
    fun pathAhead(map: MapLibreMap, road: Feature?, lat: Double, lon: Double, heading: Double?,
                  onScreen: List<Feature>? = null): List<Point> {
        if (road == null || heading == null) return emptyList()
        val myName = RoadInfo.name(road)
        val mine = if (myName == null) RoadInfo.lines(road) else
            (onScreen ?: RoadInfo.roadsOnScreen(map))
                .filter { RoadInfo.sameName(it, road) }.flatMap { RoadInfo.lines(it) } + RoadInfo.lines(road)
        return walkAhead(mine, lat, lon, heading, FUEL_AHEAD_M)
    }

    /** (distance from [path], metres along it) for [p], or null. */
    fun alongPath(path: List<Point>, p: Point): Pair<Double, Double>? = onPath(path, p)

    /**
     * Can you turn from your road into this street at its point [k]? Two-way streets: yes.
     * One-way streets: only when traffic on it moves away from your road there; the half of a
     * divided side street that comes out onto your road gets no sign.
     */
    private fun canEnter(path: List<Point>, line: List<Point>, k: Int, oneway: Int, offHere: Double): Boolean {
        if (oneway == 0) return true
        val next = line.getOrNull(if (oneway == 1) k + 1 else k - 1) ?: return false   // the street ends here, coming in
        val offNext = onPath(path, next)?.first ?: return true
        return offNext > offHere + 1.0
    }

    /**
     * Your carriageway from where you are, [AHEAD_M] forward, following the direction you drive.
     * Lines are pieces (map tiles, separate OSM ways), so at each end hop onto the next piece
     * that continues in the same direction.
     */
    private fun walkAhead(lines: List<List<Point>>, lat: Double, lon: Double, heading: Double, aheadM: Double): List<Point> {
        val out = ArrayList<Point>()
        var at = Point.fromLngLat(lon, lat)
        var dir = heading
        var walked = 0.0
        val used = HashSet<Int>()
        repeat(12) {
            // The line piece under 'at' that runs along 'dir', and which way to walk it.
            var bestI = -1; var bestSeg = -1; var bestD = 12.0; var forward = true
            for ((li, line) in lines.withIndex()) {
                if (li in used) continue
                for (i in 0 until line.size - 1) {
                    val a = line[i]; val b = line[i + 1]
                    val brg = Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude())
                    val diff = Geo.angleDiff(dir, brg)
                    val fwd = diff < 45; val back = diff > 135
                    if (!fwd && !back) continue
                    val d = segDist(at, a, b).first
                    if (d < bestD) { bestD = d; bestI = li; bestSeg = i; forward = fwd }
                }
            }
            if (bestI < 0) return out
            used.add(bestI)
            val line = if (forward) lines[bestI] else lines[bestI].reversed()
            val seg = if (forward) bestSeg else lines[bestI].size - 2 - bestSeg
            val start = project(at, line[seg], line[seg + 1])
            out.add(start)
            var prev = start
            for (k in seg + 1 until line.size) {
                val p = line[k]
                walked += Geo.distance(prev.latitude(), prev.longitude(), p.latitude(), p.longitude())
                out.add(p)
                if (walked >= aheadM) return out
                dir = Geo.bearing(prev.latitude(), prev.longitude(), p.latitude(), p.longitude())
                prev = p
            }
            at = prev
        }
        return out
    }

    /** (distance from the path, metres along the path) for [p], or null when it's off its ends. */
    private fun onPath(path: List<Point>, p: Point): Pair<Double, Double>? {
        var best: Pair<Double, Double>? = null
        var along = 0.0
        for (i in 0 until path.size - 1) {
            val a = path[i]; val b = path[i + 1]
            val len = Geo.distance(a.latitude(), a.longitude(), b.latitude(), b.longitude())
            val (d, t) = segDist(p, a, b)
            if (best == null || d < best.first) best = d to (along + t * len)
            along += len
        }
        return best
    }

    /** Distance from [p] to segment a-b in metres, and where along it (0..1). */
    internal fun segDist(p: Point, a: Point, b: Point): Pair<Double, Double> {
        val kx = 111_320.0 * cos(Math.toRadians(p.latitude())); val ky = 110_540.0
        val ax = (a.longitude() - p.longitude()) * kx; val ay = (a.latitude() - p.latitude()) * ky
        val bx = (b.longitude() - p.longitude()) * kx; val by = (b.latitude() - p.latitude()) * ky
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
        return hypot(ax + t * dx, ay + t * dy) to t
    }

    internal fun project(p: Point, a: Point, b: Point): Point {
        val t = segDist(p, a, b).second
        return Point.fromLngLat(a.longitude() + (b.longitude() - a.longitude()) * t, a.latitude() + (b.latitude() - a.latitude()) * t)
    }
}
