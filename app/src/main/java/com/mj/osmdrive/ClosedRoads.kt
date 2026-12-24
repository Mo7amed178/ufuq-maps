package com.mj.osmdrive

import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Puts TomTom's closed stretches on the OSM roads. TomTom's line runs beside the OSM road (up to
 * ~30 m), so every [STEP_M] along it the nearest OSM road running the same way is looked up.
 * Where none fits, TomTom's own line is kept.
 */
class ClosedRoads {

    /** One checkpoint along a TomTom line; [at] = its place on the OSM road, once found. */
    class Spot(val index: Int, val original: Point, val bearing: Double, val at: Point? = null, val tries: Int = 0)

    private val lines = HashMap<List<Point>, List<Spot>>()       // main thread only

    private fun spots(line: List<Point>) = lines.getOrPut(line) { sample(line) }

    /** Checkpoints on screen that have no place on a road yet. */
    fun waiting(line: List<Point>, visible: (Point) -> Boolean) =
        spots(line).filter { it.at == null && it.tries < MAX_TRIES && visible(it.original) }

    fun keep(line: List<Point>, placed: List<Spot>) {
        val old = lines[line] ?: return
        val new = placed.associateBy { it.index }
        lines[line] = old.map { new[it.index] ?: it }
    }

    fun forgetOthers(current: List<List<Point>>) { lines.keys.retainAll(current.toSet()) }

    /** What to draw: runs on the OSM road, and runs on TomTom's line where no road was found. */
    fun pieces(line: List<Point>): List<List<Point>> {
        val out = ArrayList<List<Point>>()
        var run = ArrayList<Point>(); var onRoad: Boolean? = null
        for (s in spots(line)) {
            if (onRoad != null && onRoad != (s.at != null)) { out += run; run = ArrayList() }
            onRoad = s.at != null
            run.add(s.at ?: s.original)
        }
        out += run
        return out.filter { it.size >= 2 }
    }

    /** Looks up the road for each spot (background thread). */
    fun place(line: List<Point>, spots: List<Spot>, roads: List<Feature>): List<Spot> {
        val lat0 = line.first().latitude()
        val kx = 111_320.0 * cos(Math.toRadians(lat0)); val ky = 110_540.0
        class Seg(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val bearing: Double, val oneway: Int, val name: String?)
        val segs = ArrayList<Seg>()
        for (f in roads) {
            val ow = RoadInfo.oneway(f); val name = RoadInfo.name(f)
            for (l in RoadInfo.lines(f)) for (i in 0 until l.size - 1) {
                val a = l[i]; val b = l[i + 1]
                segs += Seg(a.longitude() * kx, a.latitude() * ky, b.longitude() * kx, b.latitude() * ky,
                    Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude()), ow, name)
            }
        }
        var lastName: String? = null
        return spots.map { s ->
            val x = s.original.longitude() * kx; val y = s.original.latitude() * ky
            var best = Double.MAX_VALUE; var at: Point? = null; var name: String? = null
            for (g in segs) {
                if (x < minOf(g.x1, g.x2) - MAX_M || x > maxOf(g.x1, g.x2) + MAX_M || y < minOf(g.y1, g.y2) - MAX_M || y > maxOf(g.y1, g.y2) + MAX_M) continue
                val raw = Geo.angleDiff(s.bearing, g.bearing)
                if (g.oneway == 1 && raw > 90 || g.oneway == -1 && raw < 90) continue     // the other side of a divided road
                val diff = if (raw > 90) 180 - raw else raw
                if (diff > MAX_ANGLE) continue
                val dx = g.x2 - g.x1; val dy = g.y2 - g.y1; val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else (((x - g.x1) * dx + (y - g.y1) * dy) / l2).coerceIn(0.0, 1.0)
                val px = g.x1 + t * dx; val py = g.y1 + t * dy
                val d = hypot(x - px, y - py)
                if (d > MAX_M) continue
                // Stay on the same road as the spot before, so the line doesn't hop to one beside it.
                val score = d + diff * 0.3 - if (lastName != null && g.name == lastName) SAME_ROAD_M else 0.0
                if (score < best) { best = score; at = Point.fromLngLat(px / kx, py / ky); name = g.name }
            }
            if (at != null) lastName = name
            Spot(s.index, s.original, s.bearing, at, s.tries + 1)
        }
    }

    /** Points every [STEP_M] along [line], its own corners and both ends included. */
    private fun sample(line: List<Point>): List<Spot> {
        val out = ArrayList<Spot>()
        var bearing = 0.0
        for (i in 0 until line.size - 1) {
            val a = line[i]; val b = line[i + 1]
            val len = Geo.distance(a.latitude(), a.longitude(), b.latitude(), b.longitude())
            if (len < 0.5) continue
            bearing = Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude())
            val n = maxOf(1, (len / STEP_M).toInt())
            for (k in 0 until n) {
                val (la, lo) = Geo.lerp(a.latitude(), a.longitude(), b.latitude(), b.longitude(), k.toDouble() / n)
                out += Spot(out.size, Point.fromLngLat(lo, la), bearing)
            }
        }
        out += Spot(out.size, line.last(), bearing)
        return out
    }

    private companion object {
        const val STEP_M = 15.0
        const val MAX_M = 28.0          // same limits as the traffic colours
        const val MAX_ANGLE = 35.0
        const val SAME_ROAD_M = 8.0
        const val MAX_TRIES = 3
    }
}
