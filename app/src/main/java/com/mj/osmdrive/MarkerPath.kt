package com.mj.osmdrive

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * How the marker moves from one GPS fix to the next.
 *
 * GPS says where you are about once a second. In a straight line between two fixes the marker cuts
 * every corner, and a car held by its middle pushes its nose off the road before it turns. So:
 *  - it moves along the road lines between the two fixes
 *  - its direction is the line from a point `tail` metres back on that same way to where it is
 *    now: the front wheels follow the road and the rear comes after them
 *  - it can be put some way ahead of the GPS position along the road: GPS and the smooth move
 *    are about two seconds late, and a drawn car is much longer than a real one
 * With no road to follow (car park, unmapped street) it moves straight, with the GPS direction.
 *
 * No Android code in here, so it can be tried out on a computer.
 */
class MarkerPath {
    class P(val lat: Double, val lon: Double)
    class Pose(val lat: Double, val lon: Double, val bearing: Double)
    /** [poses]: evenly spaced in time over [ms], the last one is where the marker ends up. */
    class Move(val poses: List<Pose>, val ms: Long)

    private class V(val x: Double, val y: Double)

    /** The way behind the marker, oldest first, up to where the last move started. */
    private var trail: List<P> = emptyList()
    private var last: Move? = null
    private var lastWay: List<P> = emptyList()
    private var startedAt = 0L
    /** The direction the marker has on screen as a new move begins. */
    private var showing = 0.0
    /** How far ahead of the GPS position the marker is now, in metres. */
    private var leading = 0.0

    fun reset() { trail = emptyList(); last = null; lastWay = emptyList(); leading = 0.0 }

    /**
     * [lat], [lon]: the new position (already pulled onto the road when [onRoad]).
     * [gpsBearing]: null when standing still. [roads]: the road lines around, [tail]: metres between
     * the marker's front and rear. [lead]: metres to put it ahead along the road. [now]: a clock in ms.
     */
    fun next(lat: Double, lon: Double, gpsBearing: Double?, speed: Double, onRoad: Boolean, roads: List<List<P>>, tail: Double, lead: Double, now: Long): Move {
        val kx = 111_320.0 * cos(Math.toRadians(lat)); val ky = 110_540.0
        fun v(p: P) = V((p.lon - lon) * kx, (p.lat - lat) * ky)
        fun p(a: V) = P(lat + a.y / ky, lon + a.x / kx)
        val before = last
        if (before == null) return start(lat, lon, gpsBearing ?: 0.0, now)
        // Where the marker is on screen right now, and the way it came.
        val done = ((now - startedAt).toDouble() / before.ms).coerceIn(0.0, 1.0)
        val way = lastWay.map(::v)
        val cur = along(way, length(way) * done)
        val curBearing = bearingAt(before.poses, done)
        val lines = if (onRoad) roads.map { l -> l.map(::v) } else emptyList()
        val went = speed * (now - startedAt).coerceIn(0L, 2000L) / 1000
        // Grows and shrinks a bit at a time: the marker never rushes off, and never rolls back when you brake.
        leading = if (!onRoad || lead <= 0) 0.0 else lead.coerceIn(max(0.0, leading - went * 0.9), leading + went * 0.5)
        fun look() = if (leading > 0.5) ahead(V(0.0, 0.0), gpsBearing ?: curBearing, lines, leading, speed * 0.8) else emptyList()
        var aheadWay = look()
        // Just onto another road (an exit): catch up over a few moves, not in one rush.
        val rush = aheadWay.lastOrNull()?.let { hypot(cur.x - it.x, cur.y - it.y) - (went * 2 + 8) } ?: 0.0
        if (rush > 0) { leading = max(0.0, leading - rush); aheadWay = look() }
        val end = aheadWay.lastOrNull() ?: V(0.0, 0.0)
        showing = curBearing
        val gap = hypot(cur.x - end.x, cur.y - end.y)
        if (gap > JUMP_M) return start(lat, lon, gpsBearing ?: curBearing, now)
        // After a turn off the lines the way behind is drawn straight back from the marker's own direction.
        val behind = if (afresh) listOf(v(back(p(cur), curBearing)), cur)
            else cutBack(trail.map(::v) + upTo(way, length(way) * done), KEEP_M)
        afresh = false
        val ms = ((now - startedAt) * 1.1).toLong().coerceIn(300L, 2000L)

        // Standing still, or GPS slipped back a little: stay, don't drive backwards.
        if (gap < 0.3) return go(listOf(cur, cur), listOf(curBearing, curBearing), behind, ms, now, ::p)

        val turnedBack = gpsBearing != null && diff(gpsBearing, curBearing) > 110
        val route = if (onRoad) route(cur, end, lines, max(gap * 1.6 + 10, speed * ms / 1000 * 1.5 + 15)) else null
        if (route != null) {
            val out = bearing(route.first(), along(route, 3.0))
            if (diff(out, curBearing) < 100) {
                // The normal case: along the road, the rear following the front.
                val all = behind.dropLast(1) + route
                val base = length(behind.dropLast(1) + route.first())
                val len = length(route)
                val n = steps(len)
                val off = turn(chord(all, base, tail), curBearing)       // the small step from the last move, spread out
                val poses = (1..n).map { i -> val s = len * i / n; facing(chord(all, base + s, tail) + off * (1 - i.toDouble() / n), route, s - len / n, s) }
                return go(route, poses, behind, ms, now, ::p)
            }
            if (turnedBack) return blend(route, curBearing, gpsBearing!!, ms, now, ::p)      // U-turn on the same line
        }
        val aim = if (aheadWay.size >= 2) bearing(aheadWay[aheadWay.size - 2], end) else gpsBearing ?: curBearing
        // The spot is behind us on the same road (braking, GPS slipping back): wait for it.
        if (!turnedBack && diff(bearing(cur, end), curBearing) > 120 && (gap < 20 || leading > 0 && gap < leading + 20) && (leading == 0.0 || diff(aim, curBearing) < 45))
            return go(listOf(cur, cur), listOf(curBearing, curBearing), behind, ms, now, ::p)
        // Went a little past the turn: point into it first, then go on. Not backwards.
        if (!turnedBack && leading > 0 && gap < 25 && diff(bearing(cur, end), curBearing) > 100)
            return go(listOf(cur, cur), (1..8).map { curBearing + turn(curBearing, aim) * it / 8 }, listOf(cur), ms, now, ::p).also { afresh = true }
        // No road between the two: a soft curve from the old direction into the new one.
        return blend(curve(cur, curBearing, end, aim), curBearing, aim, ms, now, ::p)
    }

    private fun start(lat: Double, lon: Double, bearing: Double, now: Long): Move {
        val here = P(lat, lon)
        lastWay = listOf(here, here); startedAt = now; afresh = false; leading = 0.0
        trail = listOf(back(here, bearing), here)
        return Move(listOf(Pose(lat, lon, bearing)), 300L).also { last = it }
    }

    private fun back(p: P, bearing: Double): P {
        val r = Math.toRadians(bearing)
        return P(p.lat - KEEP_M * cos(r) / 110_540.0, p.lon - KEEP_M * sin(r) / (111_320.0 * cos(Math.toRadians(p.lat))))
    }

    private fun go(way: List<V>, wanted: List<Double>, behind: List<V>, ms: Long, now: Long, p: (V) -> P): Move {
        val len = length(way); val n = wanted.size
        // Never snaps round: what's left of a sharp turn goes into the next move.
        val most = TURN_PER_S * ms / 1000 / n
        var b0 = showing
        val bearings = wanted.map { w -> b0 += turn(b0, w).coerceIn(-most, most); b0 }
        val poses = bearings.mapIndexed { i, b -> p(along(way, len * (i + 1) / n)).let { Pose(it.lat, it.lon, (b % 360 + 360) % 360) } }
        trail = behind.map(p); lastWay = way.map(p); startedAt = now
        return Move(poses, ms).also { last = it }
    }

    /** Turns evenly from one direction to the other on the way; the way behind starts afresh in the new direction. */
    private fun blend(way: List<V>, from: Double, to: Double, ms: Long, now: Long, p: (V) -> P): Move {
        val n = steps(length(way))
        val len = length(way)
        val bearings = (1..n).map { i ->
            val even = from + turn(from, to) * i / n
            if (i < n) facing(even, way, len * (i - 1) / n, len * i / n) else even
        }
        return go(way, bearings, listOf(way.first()), ms, now, p).also { afresh = true }
    }
    private var afresh = false

    /** [b], but never pointing away from where it goes on [way]: that looks like driving backwards. */
    private fun facing(b: Double, way: List<V>, from: Double, to: Double): Double {
        val going = bearing(along(way, from), along(way, to))
        val off = turn(going, b)
        return if (abs(off) > 75) going + (if (off > 0) 75 else -75) else b
    }

    private fun steps(len: Double) = (len / 1.5).toInt().coerceIn(4, 30)

    // ---------------- the way along the roads ----------------

    /**
     * The way from [from] on along the road in direction [heading], [m] metres or up to a junction where
     * the road doesn't simply go on (nobody knows yet which way you'll turn there). Round a bend only
     * [inBends] metres: in a roundabout you may leave at any exit.
     */
    private fun ahead(from: V, heading: Double, lines: List<List<V>>, m: Double, inBends: Double): List<V> {
        var line: List<V> = emptyList(); var i = 0; var step = 0; var best = Double.MAX_VALUE
        var at = from
        /** The piece passing within [near] metres of [p] that goes on straightest from [dir]. */
        fun find(p: V, dir: Double, near: Double, most: Double): Boolean {
            best = Double.MAX_VALUE
            for (l in lines) for (k in 0 until l.size - 1) {
                val (q, d) = toSegment(p, l[k], l[k + 1])
                if (d > near) continue
                for (s in intArrayOf(1, -1)) {
                    val to = if (s == 1) l[k + 1] else l[k]
                    if (hypot(to.x - q.x, to.y - q.y) < 0.5) continue            // ends right here: gets us nowhere
                    val off = diff(dir, bearing(q, to))
                    if (off < most && off + d * 5 < best) { best = off + d * 5; line = l; i = if (s == 1) k + 1 else k; step = s; at = q }
                }
            }
            return best < Double.MAX_VALUE
        }
        if (!find(from, heading, 5.0, 60.0)) return emptyList()
        val out = arrayListOf(at)
        var left = m; var turned = 0.0; var before = bearing(at, line[i])
        for (hop in 0 until 200) {
            val to = line[i]; val d = hypot(to.x - at.x, to.y - at.y)
            if (d > 0.05) {
                val now = bearing(at, to); turned += turn(before, now); before = now
                if (abs(turned) > 30) { left = min(left, inBends - (m - left)); if (left <= 0.0) return out }
            }
            if (d >= left) { out += V(at.x + (to.x - at.x) * left / d, at.y + (to.y - at.y) * left / d); return out }
            val dir = if (d > 0.05) bearing(at, to) else bearing(out[out.size - 2], out.last())
            if (d > 0.05) out += to
            left -= d; at = to
            val n = i + step
            if (n in line.indices) {
                // A sharp corner: go on only when the road has no other way to go there.
                if (diff(dir, bearing(to, line[n])) > 40 && lines.count { l -> l !== line && l.any { hypot(it.x - to.x, it.y - to.y) < 2 } } > 0) return out
                i = n
            } else if (!find(to, dir, 2.0, 40.0)) return out
        }
        return out
    }

    private class Node(val at: V) { val to = ArrayList<Pair<Node, Double>>(4); var cost = Double.MAX_VALUE; var from: Node? = null }

    /** Shortest way over [roads] from [a] to [b], or null when there is none within [limit] metres. */
    private fun route(a: V, b: V, roads: List<List<V>>, limit: Double): List<V>? {
        val r = limit / 2 + 20
        val cx = (a.x + b.x) / 2; val cy = (a.y + b.y) / 2
        class Seg(val p: Node, val q: Node, val line: Int)
        val segs = ArrayList<Seg>()
        val ends = ArrayList<Pair<Node, Int>>()
        val same = HashMap<Long, Node>()
        roads.forEachIndexed { li, line ->
            var prev: Node? = null
            for (i in line.indices) {
                val v = line[i]
                // The same spot in two lines is a junction (rounded to 0.5 m).
                val key = (Math.round(v.x * 2) shl 32) xor (Math.round(v.y * 2) and 0xffffffffL)
                val n = same.getOrPut(key) { Node(v) }
                val p = prev
                if (p != null && p !== n && toSegment(V(cx, cy), p.at, n.at).second < r) {
                    link(p, n); segs += Seg(p, n, li)
                }
                if (i == 0 || i == line.size - 1) ends += n to li
                prev = n
            }
        }
        if (segs.isEmpty()) return null
        /** Joins a node to the lines passing within [m] metres of it. */
        fun join(n: Node, m: Double, notLine: Int): Boolean {
            var any = false
            for (s in segs) {
                if (s.line == notLine || s.p === n || s.q === n) continue
                val (at, d) = toSegment(n.at, s.p.at, s.q.at)
                if (d > m) continue
                val mid = Node(at); link(mid, s.p); link(mid, s.q); n.to += mid to d * 3; mid.to += n to d * 3
                any = true
            }
            return any
        }
        // Lines cut at a map tile's edge, or a side street whose corner point was left out of the main road.
        for ((n, li) in ends) if (hypot(n.at.x - cx, n.at.y - cy) < r) join(n, 2.0, li)
        val s = Node(a); val e = Node(b)
        if (!join(s, 5.0, -1) || !join(e, 5.0, -1)) return null
        // Two points on one piece of road: straight along it, not via its end.
        for (x in s.to) for (y in e.to) {
            val m = x.first; val o = y.first
            if (m.to[0].first === o.to[0].first && m.to[1].first === o.to[1].first) link(m, o)
        }
        s.cost = 0.0
        val open = java.util.PriorityQueue<Pair<Node, Double>>(compareBy { it.second })
        open += s to 0.0
        while (open.isNotEmpty()) {
            val (n, c) = open.poll()!!
            if (c > n.cost) continue
            if (n === e) break
            if (c > limit) return null
            for ((o, d) in n.to) if (c + d < o.cost) { o.cost = c + d; o.from = n; open += o to o.cost }
        }
        if (e.cost > limit) return null
        val out = ArrayList<V>()
        var n: Node? = e
        while (n != null) { if (out.isEmpty() || hypot(out.last().x - n.at.x, out.last().y - n.at.y) > 0.05) out += n.at; n = n.from }
        if (out.size < 2) return null
        return out.reversed()
    }

    private fun link(a: Node, b: Node) {
        val d = hypot(a.at.x - b.at.x, a.at.y - b.at.y)
        a.to += b to d; b.to += a to d
    }

    // ---------------- geometry, in metres ----------------

    private fun toSegment(p: V, a: V, b: V): Pair<V, Double> {
        val dx = b.x - a.x; val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
        val q = V(a.x + t * dx, a.y + t * dy)
        return q to hypot(p.x - q.x, p.y - q.y)
    }

    private fun length(l: List<V>): Double { var s = 0.0; for (i in 1 until l.size) s += hypot(l[i].x - l[i - 1].x, l[i].y - l[i - 1].y); return s }

    private fun along(l: List<V>, m: Double): V {
        var left = m
        for (i in 1 until l.size) {
            val d = hypot(l[i].x - l[i - 1].x, l[i].y - l[i - 1].y)
            if (d >= left && d > 0) { val t = max(0.0, left / d); return V(l[i - 1].x + (l[i].x - l[i - 1].x) * t, l[i - 1].y + (l[i].y - l[i - 1].y) * t) }
            left -= d
        }
        return l.last()
    }

    private fun upTo(l: List<V>, m: Double): List<V> {
        val out = ArrayList<V>(); var s = 0.0
        for (i in l.indices) {
            if (i > 0) s += hypot(l[i].x - l[i - 1].x, l[i].y - l[i - 1].y)
            if (s >= m) break
            out += l[i]
        }
        return out + along(l, m)
    }

    /** The last [m] metres of [l]; made longer, straight back, when it's shorter. */
    private fun cutBack(l: List<V>, m: Double): List<V> {
        val len = length(l)
        if (len > m) { val cut = along(l, len - m); var s = 0.0; return listOf(cut) + l.filterIndexed { i, v -> if (i > 0) s += hypot(v.x - l[i - 1].x, v.y - l[i - 1].y); s > len - m } }
        return l
    }

    private fun chord(way: List<V>, at: Double, tail: Double): Double {
        val a = along(way, max(0.0, at - tail)); val b = along(way, at)
        return bearing(a, b)
    }

    private fun bearing(a: V, b: V) = (Math.toDegrees(atan2(b.x - a.x, b.y - a.y)) + 360) % 360
    private fun turn(a: Double, b: Double) = ((b - a) % 360 + 540) % 360 - 180
    private fun diff(a: Double, b: Double) = abs(turn(a, b))

    private fun bearingAt(poses: List<Pose>, f: Double): Double {
        val x = f * poses.size - 1
        if (x <= 0) return poses.first().bearing
        val i = min(x.toInt(), poses.size - 1); val j = min(i + 1, poses.size - 1)
        return (poses[i].bearing + turn(poses[i].bearing, poses[j].bearing) * (x - i) + 360) % 360
    }

    /** From [a] in direction [ba] to [b] in direction [bb]: bent at the corner where the two directions meet, if it lies between them. */
    private fun curve(a: V, ba: Double, b: V, bb: Double): List<V> {
        val ax = sin(Math.toRadians(ba)); val ay = cos(Math.toRadians(ba))
        val bx = sin(Math.toRadians(bb)); val by = cos(Math.toRadians(bb))
        val det = ax * by - ay * bx
        if (abs(det) < 0.2) return listOf(a, b)
        val t = ((b.x - a.x) * by - (b.y - a.y) * bx) / det
        val c = V(a.x + ax * t, a.y + ay * t)
        val ahead = (b.x - c.x) * bx + (b.y - c.y) * by
        val gap = hypot(b.x - a.x, b.y - a.y)
        if (t < 0 || ahead < 0 || t > gap * 1.5) return listOf(a, b)
        return (0..10).map { i -> val u = i / 10.0; val w = 1 - u
            V(w * w * a.x + 2 * w * u * c.x + u * u * b.x, w * w * a.y + 2 * w * u * c.y + u * u * b.y) }
    }

    private companion object {
        /** Way kept behind the marker. */
        const val KEEP_M = 80.0
        /** Further than this from the last spot: jump there (GPS was away for a while). */
        const val JUMP_M = 400.0
        /** Fastest the marker (and the map with it) turns, degrees a second. */
        const val TURN_PER_S = 150.0
    }
}
