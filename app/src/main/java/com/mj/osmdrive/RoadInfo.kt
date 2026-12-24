package com.mj.osmdrive

import android.graphics.RectF
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

/** Road lines visible on the map, and which one you're driving on. */
object RoadInfo {

    fun lines(f: Feature): List<List<Point>> = when (val g = f.geometry()) {
        is LineString -> listOf(g.coordinates())
        is MultiLineString -> g.coordinates()
        else -> emptyList()
    }

    /** Map roads + roads from your recent edits (newer, so a fixed name/maxspeed shows right away). */
    private val ROAD_LAYERS = arrayOf("my-edits-roads", "roads")

    /** Roads drawn within [radiusPx] of a position. */
    fun roadsNear(map: MapLibreMap, pos: LatLng, radiusPx: Float): List<Feature> {
        val p = map.projection.toScreenLocation(pos)
        return map.queryRenderedFeatures(RectF(p.x - radiusPx, p.y - radiusPx, p.x + radiusPx, p.y + radiusPx), *ROAD_LAYERS)
    }

    /**
     * The road under the car: closest line whose direction matches the driving direction
     * (so on a junction or flyover the road you're actually on wins).
     */
    fun roadUnder(map: MapLibreMap, lat: Double, lon: Double, heading: Double?): Feature? {
        var best: Feature? = null
        var bestScore = Double.MAX_VALUE
        for (f in roadsNear(map, LatLng(lat, lon), 40f)) {
            for (line in lines(f)) {
                for (i in 0 until line.size - 1) {
                    val a = line[i]; val b = line[i + 1]
                    val d = distanceToSegment(lat, lon, a, b)
                    var score = d
                    if (heading != null) {
                        val segBearing = Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude())
                        // Roads go both ways, so compare the direction modulo 180.
                        val diff = Geo.angleDiff(heading, segBearing).let { if (it > 90) 180 - it else it }
                        score += diff * 0.4   // 10 degrees off counts like 4 m further away
                    }
                    if (score < bestScore) { bestScore = score; best = f }
                }
            }
        }
        return if (bestScore < 40) best else null
    }

    /**
     * Car only: the road to put the arrow on. Like [roadUnder], but
     *  - a one-way road running against your direction is never picked (the other side of a
     *    divided road, which in OSM is a separate line 15-30 m away)
     *  - the road you were already on is kept while you're still within [STICK_M] of it, so the
     *    arrow doesn't hop to a road beside it when GPS wobbles
     */
    fun roadForArrow(map: MapLibreMap, lat: Double, lon: Double, heading: Double?, previous: Feature?): Feature? {
        if (previous != null && heading != null && fits(previous, lat, lon, heading) < STICK_M) return previous
        var best: Feature? = null
        var bestScore = Double.MAX_VALUE
        for (f in roadsNear(map, LatLng(lat, lon), 40f)) {
            val score = if (heading == null) minDistance(f, lat, lon) else fits(f, lat, lon, heading)
            if (score < bestScore) { bestScore = score; best = f }
        }
        return if (bestScore < 40) best else null
    }

    private const val STICK_M = 15.0

    /** Distance to [f] plus a penalty for running at an angle; MAX when it's one-way the other way. */
    private fun fits(f: Feature, lat: Double, lon: Double, heading: Double): Double {
        val ow = oneway(f)
        var best = Double.MAX_VALUE
        for (line in lines(f)) for (i in 0 until line.size - 1) {
            val a = line[i]; val b = line[i + 1]
            val seg = Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude())
            val raw = Geo.angleDiff(heading, seg)
            if (ow == 1 && raw > 100 || ow == -1 && raw < 80) continue   // wrong way on a one-way
            val diff = if (raw > 90) 180 - raw else raw
            best = minOf(best, distanceToSegment(lat, lon, a, b) + diff * 0.4)
        }
        return best
    }

    private fun minDistance(f: Feature, lat: Double, lon: Double): Double {
        var best = Double.MAX_VALUE
        for (line in lines(f)) for (i in 0 until line.size - 1) best = minOf(best, distanceToSegment(lat, lon, line[i], line[i + 1]))
        return best
    }

    /** 1 = one-way along the line, -1 = against it, 0 = both ways. */
    fun oneway(f: Feature): Int {
        val p = f.properties() ?: return 0
        val hw = p.get("highway")?.takeIf { !it.isJsonNull }?.asString
        return when (p.get("oneway")?.takeIf { !it.isJsonNull }?.asString) {
            "yes", "true", "1" -> 1
            "-1", "reverse" -> -1
            "no" -> 0
            else -> if (hw == "motorway" || hw?.endsWith("_link") == true) 1 else 0
        }
    }

    /**
     * Every piece of road on screen. Slow (~50 ms on a full car screen): search once per GPS fix
     * and pass the result around ([sameRoadLines], [StreetsAhead]).
     */
    fun roadsOnScreen(map: MapLibreMap): List<Feature> =
        map.queryRenderedFeatures(RectF(0f, 0f, map.width.toFloat(), map.height.toFloat()), *ROAD_LAYERS)

    /**
     * The road you're on, plus every visible piece of road with the same name (so a sign just
     * past a tile edge or the next block still counts as "on your road").
     */
    fun sameRoadLines(map: MapLibreMap, road: Feature?, heading: Double? = null, onScreen: List<Feature>? = null): List<List<Point>> {
        if (road == null) return emptyList()
        val name = name(road) ?: return yourWay(road, heading)
        val all = onScreen ?: roadsOnScreen(map)
        return all.filter { name(it) == name }.flatMap { yourWay(it, heading) } + yourWay(road, heading)
    }

    /**
     * The lines of [f] you can drive along in your direction. A divided road is two one-way lines
     * with the same name; the one running against you is the other carriageway, so its signs
     * (bumps, signals...) are not on your road. Two-way roads: all of it.
     */
    private fun yourWay(f: Feature, heading: Double?): List<List<Point>> {
        val ow = oneway(f)
        if (ow == 0 || heading == null) return lines(f)
        val out = ArrayList<List<Point>>()
        for (line in lines(f)) {
            var piece = ArrayList<Point>()
            for (i in 0 until line.size - 1) {
                val a = line[i]; val b = line[i + 1]
                val brg = Geo.bearing(a.latitude(), a.longitude(), b.latitude(), b.longitude())
                val diff = Geo.angleDiff(heading, brg)
                val yours = if (ow == 1) diff < 100 else diff > 80
                if (yours) {
                    if (piece.isEmpty()) piece.add(a)
                    piece.add(b)
                } else if (piece.isNotEmpty()) { out.add(piece); piece = ArrayList() }
            }
            if (piece.size >= 2) out.add(piece)
        }
        return out
    }

    /** "80" -> 80, "50 mph" -> 80, anything else (e.g. "SA:urban", "none") -> null. */
    fun parseMaxspeed(raw: String?): Int? {
        if (raw == null) return null
        val n = Regex("""\d+""").find(raw)?.value?.toIntOrNull() ?: return null
        return if (raw.contains("mph")) (n * 1.609).toInt() else n
    }

    /** Names language from Settings ("ar" or "en"), set by DriveView when settings change. */
    @Volatile var lang = "ar"

    /** OSM name keys to try, in order, for a language. "name" is the local name (Arabic or English). */
    fun nameOrder(lang: String) =
        if (lang == "en") listOf("name:en", "name", "name:ar") else listOf("name:ar", "name", "name:en")

    /** Name in the chosen language, otherwise the other one, otherwise the ref (e.g. "40"). */
    fun name(f: Feature?): String? = nameOrder(lang).firstNotNullOfOrNull { str(f, it) } ?: str(f, "ref")

    /** Every name a road has (Arabic, English, local): two pieces of one road may carry different ones. */
    fun names(f: Feature?): Set<String> = listOf("name", "name:ar", "name:en").mapNotNull { str(f, it) }.toSet()

    /** Same road by name: any of their names match. */
    fun sameName(a: Feature?, b: Feature?): Boolean = names(a).any { it in names(b) }

    private fun str(f: Feature?, k: String) =
        f?.properties()?.get(k)?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }

    fun maxspeed(f: Feature?): Int? =
        parseMaxspeed(f?.properties()?.get("maxspeed")?.takeIf { !it.isJsonNull }?.asString)

    private fun distanceToSegment(lat: Double, lon: Double, a: Point, b: Point): Double {
        // Flat projection around the car, in metres.
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat)); val ky = 110_540.0
        val ax = (a.longitude() - lon) * kx; val ay = (a.latitude() - lat) * ky
        val bx = (b.longitude() - lon) * kx; val by = (b.latitude() - lat) * ky
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val px = ax + t * dx; val py = ay + t * dy
        return Math.sqrt(px * px + py * py)
    }
}
