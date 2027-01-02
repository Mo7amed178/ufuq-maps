package com.mj.osmdrive

import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

/** The speed limit of your own road changes [from] -> [to] at [at], [distanceM] ahead of you. */
data class SpeedChange(val from: Int, val to: Int, val at: Point, val distanceM: Double)

/**
 * Finds the next place where the speed limit of the road you're on changes, in your direction.
 * Walks along the road from piece to piece (OSM splits a road where its limit changes, the map
 * also splits it at tile edges). Only what's on screen is known.
 */
object SpeedAhead {
    private const val SHOW_M = 1000.0
    private const val WALK_M = SHOW_M + 250.0
    /** A limit that holds for less than this is skipped (a few metres at a junction, a mapping slip). */
    private const val SHORT_M = 200.0
    /** How long the new limit holds isn't known yet (edge of the screen): only trusted this close. */
    private const val TRUST_M = 400.0
    /** About 15 m, for a quick check before the exact one. */
    private const val NEAR_DEG = 0.00015

    /** One line of road with the tags that matter here. */
    private class Piece(val feature: Feature, val line: List<Point>) {
        val west = line.minOf { it.longitude() } - NEAR_DEG; val east = line.maxOf { it.longitude() } + NEAR_DEG
        val south = line.minOf { it.latitude() } - NEAR_DEG; val north = line.maxOf { it.latitude() } + NEAR_DEG
        val limit by lazy { RoadInfo.maxspeed(feature) }
        val oneway by lazy { RoadInfo.oneway(feature) }
        val names by lazy { RoadInfo.names(feature) }
        val kind by lazy { text("highway") ?: "" }
        val ref by lazy { text("ref") }
        val isLink get() = kind.endsWith("_link")
        private fun text(k: String) = feature.properties()?.get(k)?.takeIf { !it.isJsonNull }?.asString
    }

    private class Step(val piece: Piece, val seg: Int, val forward: Boolean, val score: Double)
    private class Run(val limit: Int, val at: Point, val from: Double, var to: Double)

    fun find(road: Feature?, onScreen: List<Feature>, lat: Double, lon: Double, heading: Double?): SpeedChange? {
        if (road == null || heading == null) return null
        val now = RoadInfo.maxspeed(road) ?: return null
        var at = Point.fromLngLat(lon, lat)
        var dir: Double = heading
        var walked = 0.0
        var ended = true                          // the walk stopped because nothing more is known
        val runs = arrayListOf(Run(now, at, 0.0, 0.0))
        val used = HashSet<Piece>()
        val pieces = onScreen.flatMap { f -> RoadInfo.lines(f).filter { it.size > 1 }.map { Piece(f, it) } }
        var step = best(RoadInfo.lines(road).filter { it.size > 1 }.map { Piece(road, it) }, used, at, dir, 45.0, 45.0) ?: return null
        for (hop in 0 until 60) {
            val p = step.piece
            used.add(p)
            p.limit?.let { limit ->
                // The same limit again (next tile, or after a piece without one): one stretch.
                if (runs.last().limit != limit) runs.add(Run(limit, if (walked == 0.0) at else project(at, step), walked, walked))
            }
            val line = if (step.forward) p.line else p.line.reversed()
            val seg = if (step.forward) step.seg else p.line.size - 2 - step.seg
            var prev = StreetsAhead.project(at, line[seg], line[seg + 1])
            for (k in seg + 1 until line.size) {
                val q = line[k]
                val d = Geo.distance(prev.latitude(), prev.longitude(), q.latitude(), q.longitude())
                walked += d
                if (d > 0.5) dir = Geo.bearing(prev.latitude(), prev.longitude(), q.latitude(), q.longitude())
                prev = q
                if (walked > WALK_M) break
            }
            at = prev
            if (p.limit != null) runs.last().to = walked
            if (walked > WALK_M) { ended = false; break }
            step = next(p, pieces, used, at, dir) ?: break
        }
        // Drop what holds only for a moment, then the first stretch with another limit is the change.
        val kept = ArrayList<Run>()
        for ((i, r) in runs.withIndex()) {
            val last = i == runs.lastIndex
            if (i > 0 && r.to - r.from < SHORT_M && !(last && (r.from <= TRUST_M || !ended))) continue
            kept.add(r)
        }
        val change = kept.drop(1).firstOrNull { it.limit != now } ?: return null
        return if (change.from > SHOW_M) null else SpeedChange(now, change.limit, change.at, change.from)
    }

    private fun project(at: Point, s: Step) = StreetsAhead.project(at, s.piece.line[s.seg], s.piece.line[s.seg + 1])

    /** The piece your road goes on with at [at]: the same road by name, else the one straight ahead of the same kind. */
    private fun next(from: Piece, pieces: List<Piece>, used: Set<Piece>, at: Point, dir: Double): Step? {
        val near = pieces.filter {
            it !in used && at.longitude() in it.west..it.east && at.latitude() in it.south..it.north && (from.isLink || !it.isLink)
        }
        val same = near.filter { p ->
            if (from.names.isNotEmpty()) p.names.any { it in from.names }
            else p.names.isEmpty() && p.kind == from.kind && from.ref != null && p.ref == from.ref
        }
        return best(same, used, at, dir, 12.0, 45.0) ?: best(near.filter { it.kind == from.kind }, used, at, dir, 5.0, 25.0)
    }

    /** The closest piece to [at] that can be driven along in direction [dir], or null. */
    private fun best(pieces: List<Piece>, used: Set<Piece>, at: Point, dir: Double, maxM: Double, maxAngle: Double): Step? {
        var best: Step? = null
        for (p in pieces) {
            if (p in used) continue
            for (i in 0 until p.line.size - 1) {
                val a = p.line[i]; val b = p.line[i + 1]
                val turn = Geo.angleDiff(dir, Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude()))
                val forward = turn < 90
                if (p.oneway == 1 && !forward || p.oneway == -1 && forward) continue      // the other side of a divided road
                val off = if (forward) turn else 180 - turn
                if (off > maxAngle) continue
                val d = StreetsAhead.segDist(at, a, b).first
                if (d > maxM) continue
                val score = d + off * 0.2
                if (score < (best?.score ?: Double.MAX_VALUE)) best = Step(p, i, forward, score)
            }
        }
        return best
    }
}

/**
 * Keeps a [SpeedChange] steady from one GPS fix to the next and decides when its card shows:
 * only when the limit drops, about 15 s before it, and then until you're there.
 */
class SpeedChangeTracker {
    /** [arrived]: you just passed the change that was shown. */
    class State(val change: SpeedChange?, val card: Boolean, val arrived: Boolean)

    private var cur: SpeedChange? = null
    private var card = false
    private var seenAt = 0L

    fun update(found: SpeedChange?, limit: Int?, lat: Double, lon: Double, kmh: Int, now: Long): State {
        val old = cur
        if (old != null && limit == old.to && toIt(old, lat, lon) < 120) { clear(); return State(found, false, true) }
        when {
            found != null -> {
                if (old == null || old.to != found.to || old.from != found.from || apart(old, found) > 40) card = false
                cur = found; seenAt = now
            }
            // Lost for a moment (a tile still loading): keep it, unless you drove off or turned away.
            old != null && now - seenAt < LOST_MS && (limit == null || limit == old.from) ->
                cur = old.copy(distanceM = toIt(old, lat, lon))
            else -> clear()
        }
        val c = cur ?: return State(null, false, false)
        if (c.to < c.from && c.distanceM <= maxOf(MIN_CARD_M, kmh / 3.6 * CARD_S)) card = true
        return State(c, card, false)
    }

    fun clear() { cur = null; card = false }

    private fun toIt(c: SpeedChange, lat: Double, lon: Double) = Geo.distance(lat, lon, c.at.latitude(), c.at.longitude())
    private fun apart(a: SpeedChange, b: SpeedChange) = toIt(a, b.at.latitude(), b.at.longitude())

    private companion object {
        const val CARD_S = 15.0
        const val MIN_CARD_M = 100.0
        const val LOST_MS = 3000L
    }
}
