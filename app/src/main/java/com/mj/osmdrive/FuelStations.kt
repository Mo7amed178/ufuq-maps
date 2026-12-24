package com.mj.osmdrive

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.util.concurrent.Executors

/** One fuel station from OSM, at the middle of the station. */
class FuelStation(val id: String, val point: Point, private val ar: String, private val en: String, private val any: String,
                  /** The named main roads beside it (from map/build-fuel.py). */
                  val roads: List<StationRoad> = emptyList()) {
    /** Its OSM name in [lang] ("ar" / "en"), else the other one; null when OSM has no name. */
    fun osmName(lang: String): String? =
        (if (lang == "ar") listOf(ar, any, en) else listOf(en, any, ar)).firstOrNull { it.isNotBlank() }
}

/** A road beside a station (nearest first): its names and ref, and the way you drive on it there. */
class StationRoad(val names: Set<String>, val refs: Set<String>, val bearing: Double, val oneway: Boolean)

/** A station on your own road ahead, [km] away (straight line), for the car's tiles. */
data class FuelUpcoming(val station: FuelStation, val name: String?, val km: Double)

/** A station beside your road ahead, [distanceM] along the road. */
data class FuelAhead(val station: FuelStation, val name: String?, val distanceM: Double)

/**
 * Fuel stations from OpenStreetMap, as pins on the map (no alerts).
 * They come with the map (made by map/build-fuel.py from the map's OSM file; a copy is inside the app),
 * plus the stations added or changed since then (Map updates).
 * A station without a name in OSM gets TomTom's name for it, asked only when it is ahead of you;
 * those names are kept in memory only.
 */
class FuelStations(
    private val context: Context,
    private val map: MapLibreMap,
    private val style: Style,
    /** The user's TomTom key (empty: names from OSM only). */
    private val apiKey: () -> String,
    /** "ar" or "en": the language of the station names. */
    private val lang: () -> String,
    /** A TomTom name arrived: show it. */
    private val onNames: () -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val source = GeoJsonSource(SOURCE_ID)
    private var enabled = false
    private var stations: List<FuelStation> = emptyList()
    /** TomTom names by station id ("" = asked, TomTom has none), in the language they were asked in. */
    private val tomtom = HashMap<String, String>()
    private var tomtomLang = ""
    private val asking = HashSet<String>()
    private var hidden: Set<String> = emptySet()
    /** Stations that came with the app (from the map's OSM file). */
    private var base: List<FuelStation> = emptyList()
    /** Map updates file last read (its time), so it's read again only when it changed. */
    private var updatesAt = -1L

    init {
        worker.execute {
            val list = try { load() } catch (e: Exception) { android.util.Log.w(TAG, "load failed: ${e.message}"); emptyList() }
            val merged = withUpdates(list)
            main.post { base = list; stations = merged; android.util.Log.i(TAG, "${list.size} stations, ${merged.size} with map updates"); draw() }
        }
    }

    /**
     * Map updates (Settings > Map updates) changed: add the new stations, use the new version of
     * changed ones and drop deleted ones. Stations drawn as an area in OSM aren't in the updates.
     */
    fun reloadUpdates() {
        val f = MapUpdates.file(context)
        if ((if (f.exists()) f.lastModified() else 0L) == updatesAt) return
        worker.execute {
            val list = base.ifEmpty { return@execute }
            val merged = withUpdates(list)
            main.post { stations = merged; android.util.Log.i(TAG, "${merged.size} stations with map updates"); draw(); onNames() }
        }
    }

    /** [list] with the map updates applied (runs on the worker). */
    private fun withUpdates(list: List<FuelStation>): List<FuelStation> {
        val f = MapUpdates.file(context)
        updatesAt = if (f.exists()) f.lastModified() else 0L
        if (!f.exists()) return list
        return try {
            // Every changed or deleted point (map file id = OSM id * 10 + 1).
            val changed = HashSet<String>()
            MapUpdates.hiddenFile(context).takeIf { it.exists() }?.let { h ->
                val arr = JSONObject(h.readText()).optJSONArray("nodes") ?: JSONArray()
                for (i in 0 until arr.length()) arr.optString(i).toLongOrNull()?.let { changed.add("n" + (it - 1) / 10) }
            }
            val roadOf = list.associate { it.id to it.roads }
            val fresh = ArrayList<FuelStation>()
            val feats = JSONObject(f.readText()).optJSONArray("features") ?: JSONArray()
            for (i in 0 until feats.length()) {
                val ft = feats.getJSONObject(i)
                val p = ft.optJSONObject("properties") ?: continue
                if (p.optString("amenity") != "fuel" || p.optString("edit") != "node") continue
                val id = p.optString("osm_id").ifBlank { continue }
                val c = ft.getJSONObject("geometry").getJSONArray("coordinates")
                // A changed station keeps the road it had (new stations have none until the next map build).
                fresh.add(FuelStation("n$id", Point.fromLngLat(c.getDouble(0), c.getDouble(1)),
                    p.optString("name:ar"), p.optString("name:en"), p.optString("name").ifBlank { p.optString("brand") }, roadOf["n$id"].orEmpty()))
                changed.add("n$id")
            }
            list.filter { it.id !in changed } + fresh
        } catch (e: Exception) { android.util.Log.w(TAG, "map updates: ${e.message}"); list }
    }

    private fun load(): List<FuelStation> {
        // The list that came with the downloaded map, else the one inside the app.
        val text = MapDownload.fuelFile(context)?.readText()
            ?: context.assets.open("fuel_stations.json").bufferedReader().use { it.readText() }
        val arr = JSONArray(text)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val rd = o.optJSONArray("rd")
            val road = if (rd == null) emptyList() else List(rd.length()) { k ->
                val e = rd.getJSONArray(k)
                StationRoad(e.getString(0).split('|').filter { it.isNotBlank() }.toSet(), refs(e.getString(1)), e.getDouble(2), e.getInt(3) == 1)
            }
            FuelStation(o.getString("id"), Point.fromLngLat(o.getDouble("lon"), o.getDouble("lat")),
                o.optString("ar"), o.optString("en"), o.optString("name").ifBlank { o.optString("brand") }, road)
        }
    }

    fun setEnabled(on: Boolean) {
        if (on == enabled) return
        enabled = on
        if (on) {
            if (style.getSource(SOURCE_ID) == null) style.addSource(source)
            if (style.getLayer(LAYER_ID) == null) {
                val layer = SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
                    iconImage(HazardKind.FUEL.image),
                    iconSize(interpolate(linear(), zoom(), stop(13, 0.4f), stop(15, 0.55f), stop(18, 0.8f))),
                    iconAllowOverlap(true), iconIgnorePlacement(true),
                    iconAnchor(Property.ICON_ANCHOR_BOTTOM),   // pin tip on the station
                )
                layer.minZoom = 13f
                // Under the road signs and live incidents: those matter more while driving.
                val below = listOf("incidents", "hazard-icons-minor").firstOrNull { style.getLayer(it) != null }
                if (below != null) style.addLayerBelow(layer, below) else style.addLayer(layer)
            }
            hidden = emptySet()
            draw()
        } else {
            style.getLayer(LAYER_ID)?.let { style.removeLayer(it) }
            source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        }
    }

    fun stop() { worker.shutdownNow() }

    private fun draw() {
        if (!enabled) return
        source.setGeoJson(FeatureCollection.fromFeatures(stations.map { s ->
            Feature.fromGeometry(s.point).apply { addStringProperty("id", s.id) }
        }))
    }

    /** Car: no small pin under the stations that have a big one ([FuelSigns]). */
    fun hidePins(ids: Set<String>) {
        if (ids == hidden) return
        hidden = ids
        val layer = style.getLayer(LAYER_ID) as? SymbolLayer ?: return
        layer.setFilter(if (ids.isEmpty()) Expression.literal(true)
            else Expression.all(*ids.map { Expression.neq(Expression.get("id"), it) }.toTypedArray()))
    }

    /**
     * Stations beside your road ahead ([path] from [StreetsAhead.pathAhead]), nearest first.
     * Their name: OSM's, else TomTom's (asked here once per station).
     */
    fun ahead(path: List<Point>, max: Int = 2): List<FuelAhead> {
        if (!enabled || path.size < 2) return emptyList()
        val l = lang()
        if (l != tomtomLang) { tomtom.clear(); tomtomLang = l }
        val first = path.first()
        val found = ArrayList<FuelAhead>()
        for (s in stations) {
            // quick skip: far from where you are
            if (Geo.distance(first.latitude(), first.longitude(), s.point.latitude(), s.point.longitude()) > StreetsAhead.FUEL_AHEAD_M + 200) continue
            val (off, along) = StreetsAhead.alongPath(path, s.point) ?: continue
            if (off > SIDE_M || along < MIN_AHEAD_M) continue
            found.add(FuelAhead(s, null, along))
        }
        return found.sortedBy { it.distanceM }.take(max).map { f ->
            val name = f.station.osmName(l) ?: tomtom[f.station.id]?.ifBlank { null } ?: run { askTomTom(f.station, l); null }
            f.copy(name = name)
        }
    }

    /**
     * Car tiles: stations on your own road and your side, up to [UPCOMING_KM] ahead, nearest first.
     * [road] is the road you're on (from the map). Same road = same name or ref as the station's
     * road; your side = that road there runs your way (a divided road's other carriageway doesn't).
     */
    fun upcoming(lat: Double, lon: Double, heading: Double?, road: Feature?): List<FuelUpcoming> {
        if (!enabled || heading == null || road == null) return emptyList()
        val p = road.properties() ?: return emptyList()
        fun str(k: String) = p.get(k)?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        val myNames = listOf("name", "name:ar", "name:en").map { str(it) }.filter { it.isNotBlank() }.toSet()
        val myRefs = refs(str("ref"))
        if (myNames.isEmpty() && myRefs.isEmpty()) return emptyList()
        val l = lang()
        val dLat = UPCOMING_KM / 111.0
        val out = ArrayList<FuelUpcoming>()
        for (s in stations) {
            if (s.roads.isEmpty()) continue
            val sl = s.point.latitude(); val so = s.point.longitude()
            if (kotlin.math.abs(sl - lat) > dLat || kotlin.math.abs(so - lon) > dLat * 1.2) continue   // quick skip
            val mine = s.roads.filter { r -> r.names.any { it in myNames } || r.refs.any { it in myRefs } }
            if (mine.isEmpty()) continue
            val m = Geo.distance(lat, lon, sl, so)
            if (m > UPCOMING_KM * 1000 || m < 150) continue
            if (turn(Geo.bearing(lat, lon, sl, so), heading) > AHEAD_DEG) continue            // not in front of you
            // Your side: the road nearest the station (the first) runs your way there.
            val r = s.roads[0]
            if ((if (r.oneway) turn(r.bearing, heading)
                    else minOf(turn(r.bearing, heading), turn(r.bearing + 180, heading))) > SAME_WAY_DEG) continue                                               // other side / other road
            out.add(FuelUpcoming(s, s.osmName(l) ?: tomtom[s.id]?.ifBlank { null }, m / 1000.0))
        }
        return out.sortedBy { it.km }
    }

    /** TomTom's name for a station OSM has no name for: its nearest fuel station within 100 m. */
    private fun askTomTom(s: FuelStation, l: String) {
        if (apiKey().isBlank() || s.id in tomtom || !asking.add(s.id)) return
        worker.execute {
            val name = try { tomtomName(s, l) } catch (e: Exception) { android.util.Log.w(TAG, "name failed: ${e.message}"); null }
            main.post {
                asking.remove(s.id)
                if (name == null || l != tomtomLang) return@post   // failed: asked again next time it's ahead
                tomtom[s.id] = name
                if (name.isNotBlank()) onNames()
            }
        }
    }

    private fun tomtomName(s: FuelStation, l: String): String {
        val lat = s.point.latitude(); val lon = s.point.longitude()
        val url = "https://api.tomtom.com/search/2/categorySearch/petrol%20station.json" +
            "?key=${TomTomKey.encode(apiKey())}&lat=$lat&lon=$lon&radius=150&limit=5&categorySet=7311" +
            "&language=${if (l == "ar") "ar" else "en-GB"}"
        val body = TomTomKey.get(url)
        val arr = JSONObject(body).optJSONArray("results") ?: return ""
        var best = ""; var bestD = NAME_MATCH_M
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val pos = r.optJSONObject("position") ?: continue
            val d = Geo.distance(lat, lon, pos.getDouble("lat"), pos.getDouble("lon"))
            val name = r.optJSONObject("poi")?.optString("name").orEmpty()
            if (d < bestD && name.isNotBlank()) { best = name; bestD = d }
        }
        return best
    }

    companion object {
        /** Car tiles: how far ahead stations on your road are looked for. */
        const val UPCOMING_KM = 10.5
        /** In front of you: the station is within this angle of your heading. */
        private const val AHEAD_DEG = 40.0
        /** The station's road runs your way there (else it's the other carriageway or a crossing road). */
        private const val SAME_WAY_DEG = 60.0
        private fun turn(a: Double, b: Double): Double { val d = ((a - b) % 360 + 360) % 360; return if (d > 180) 360 - d else d }
        /** "65;40" -> {"65", "40"} */
        fun refs(s: String) = s.split(';').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        private const val TAG = "FuelStations"
        private const val SOURCE_ID = "fuel-stations"
        private const val LAYER_ID = "fuel-stations"
        /** A station counts as beside your road when its middle is this close to the road line. */
        private const val SIDE_M = 150.0
        private const val MIN_AHEAD_M = 20.0
        private const val NAME_MATCH_M = 100.0
    }
}
