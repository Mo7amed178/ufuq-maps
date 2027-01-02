package com.mj.osmdrive

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.maps.Style
import kotlin.math.roundToInt

/** Every on/off option of the app, saved on the phone. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("drive", Context.MODE_PRIVATE)

    init {
        // Before 0.1.20 one switch covered all incidents; off stays off for each kind.
        if (!prefs.getBoolean("incidents", true)) prefs.edit().apply { incidentKinds.forEach { putBoolean("show_${it.name}", false) } }.remove("incidents").apply()
    }

    /** The user's own TomTom key, empty until they add one. Without it everything from TomTom is off. */
    var tomtomKey: String
        get() = prefs.getString("tomtom_key", "") ?: ""
        set(v) = prefs.edit().putString("tomtom_key", v).apply()
    val hasTomTom get() = tomtomKey.isNotBlank()
    /** The switch is on and there is a key. */
    val trafficOn get() = traffic && hasTomTom
    /** At least one incident kind is shown (all off = TomTom isn't asked at all). */
    val incidentsOn get() = hasTomTom && incidentKinds.any { shows(it) }

    var traffic: Boolean
        get() = prefs.getBoolean("traffic", true)
        set(v) = prefs.edit().putBoolean("traffic", v).apply()
    /** Traffic colours fill the whole road; off: a thinner line in its middle, the road's own colour shows beside it. */
    var trafficFull: Boolean
        get() = prefs.getBoolean("traffic_full", false)
        set(v) = prefs.edit().putBoolean("traffic_full", v).apply()
    /** Car: blue name plates on the next streets that join your road. */
    var streetSigns: Boolean
        get() = prefs.getBoolean("street_signs", true)
        set(v) = prefs.edit().putBoolean("street_signs", v).apply()
    /** The speed limit of your road changes ahead: a sign on the road, and a card by the gauge when it drops. */
    var speedChanges: Boolean
        get() = prefs.getBoolean("speed_changes", true)
        set(v) = prefs.edit().putBoolean("speed_changes", v).apply()
    /** Car: small tiles for the fuel stations coming up on your road (10 km, 5 km, 1 km). */
    var fuelTiles: Boolean
        get() = prefs.getBoolean("fuel_tiles", true)
        set(v) = prefs.edit().putBoolean("fuel_tiles", v).apply()
    var buildings3d: Boolean
        get() = prefs.getBoolean("buildings3d", true)
        set(v) = prefs.edit().putBoolean("buildings3d", v).apply()

    /** On: zoom out when driving fast (like now). Off: the zoom stays where you put it. */
    var autoZoom: Boolean
        get() = prefs.getBoolean("auto_zoom", true)
        set(v) = prefs.edit().putBoolean("auto_zoom", v).apply()
    /** + / − with auto zoom on: moves the whole speed-based zoom closer or further. */
    var zoomOffset: Float
        get() = prefs.getFloat("zoom_offset", 0f)
        set(v) = prefs.edit().putFloat("zoom_offset", v).apply()
    /** Car: + / − and pinch, kept for the next drive (on top of the car's own default, one step out). */
    var carZoomOffset: Float
        get() = prefs.getFloat("car_zoom_offset", 0f)
        set(v) = prefs.edit().putFloat("car_zoom_offset", v).apply()
    /** Car: zoom used when auto zoom is off (+ / − and pinch change it, kept). */
    var carFixedZoom: Float
        get() = prefs.getFloat("car_fixed_zoom", 15.6f)
        set(v) = prefs.edit().putFloat("car_fixed_zoom", v).apply()
    /** Zoom used when auto zoom is off. */
    var fixedZoom: Float
        get() = prefs.getFloat("fixed_zoom", 16.6f)
        set(v) = prefs.edit().putFloat("fixed_zoom", v).apply()

    /** Street and place names: "ar" (Arabic first) or "en" (English first). */
    var names: String
        get() = prefs.getString("names_lang", "ar") ?: "ar"
        set(v) = prefs.edit().putString("names_lang", v).apply()

    /** Map look, phone and car apart: a [MapTheme] name or [MapTheme.AUTO]. Night by default. */
    fun mapLook(car: Boolean): String = prefs.getString(if (car) "look_car" else "look_phone", MapTheme.NIGHT.name) ?: MapTheme.NIGHT.name
    fun setMapLook(car: Boolean, v: String) = prefs.edit().putString(if (car) "look_car" else "look_phone", v).apply()
    /** The look used by day and at night with Auto (Day and Night by default); a look of the other kind is ignored. */
    fun autoDay(car: Boolean): MapTheme = MapTheme.of(prefs.getString(if (car) "look_day_car" else "look_day_phone", null), MapTheme.DAY).takeIf { it.light } ?: MapTheme.DAY
    fun setAutoDay(car: Boolean, t: MapTheme) = prefs.edit().putString(if (car) "look_day_car" else "look_day_phone", t.name).apply()
    fun autoNight(car: Boolean): MapTheme = MapTheme.of(prefs.getString(if (car) "look_night_car" else "look_night_phone", null)).takeIf { !it.light } ?: MapTheme.NIGHT
    fun setAutoNight(car: Boolean, t: MapTheme) = prefs.edit().putString(if (car) "look_night_car" else "look_night_phone", t.name).apply()

    /** What shows where you are, phone and car apart, and the colour of the 3D shapes. */
    fun marker(car: Boolean) = MarkerShape.of(prefs.getString(if (car) "marker_car" else "marker_phone", null))
    fun setMarker(car: Boolean, v: MarkerShape) = prefs.edit().putString(if (car) "marker_car" else "marker_phone", v.name).apply()
    fun markerColor(car: Boolean) = MarkerColor.of(prefs.getString(if (car) "marker_color_car" else "marker_color_phone", null))
    fun setMarkerColor(car: Boolean, v: MarkerColor) = prefs.edit().putString(if (car) "marker_color_car" else "marker_color_phone", v.name).apply()

    /** Traffic-ahead display: "side" bar, "top" card or "off". */
    var trafficAhead: String
        get() = prefs.getString("traffic_ahead", "side") ?: "side"
        set(v) = prefs.edit().putString("traffic_ahead", v).apply()

    fun shows(kind: HazardKind) = prefs.getBoolean("show_${kind.name}", true)
    /** Alert switch for this sign kind (only counts while it's on the map). */
    fun alertSwitch(kind: HazardKind) = prefs.getBoolean("alert_${kind.name}", true)
    fun setAlert(kind: HazardKind, v: Boolean) = prefs.edit().putBoolean("alert_${kind.name}", v).apply()
    /** Does this kind give the ring + bubble alert? */
    fun alerts(kind: HazardKind) = shows(kind) && alertSwitch(kind)
    fun setShows(kind: HazardKind, v: Boolean) = prefs.edit().putBoolean("show_${kind.name}", v).apply()

    /** Size of an item in % (or a move in dp for [SizeItem.ROAD_NAME_HEIGHT]), phone and car kept apart. */
    fun size(item: SizeItem, car: Boolean) = prefs.getInt(sizeKey(item, car), item.def)
    fun setSize(item: SizeItem, car: Boolean, v: Int) =
        prefs.edit().putInt(sizeKey(item, car), v.coerceIn(item.min, item.max)).apply()
    /** Car zoom back to its default (one step further out than the phone). */
    fun resetCarZoom() = prefs.edit().remove("car_zoom_offset").remove("car_fixed_zoom").apply()
    fun resetSizes(car: Boolean) = prefs.edit().apply { SizeItem.entries.forEach { remove(sizeKey(it, car)) } }.apply()
    private fun sizeKey(item: SizeItem, car: Boolean) = "size_${if (car) "car" else "phone"}_${item.name}"

    /** Sign kinds from OSM that the user can switch one by one. */
    val signKinds get() = HazardKind.entries.filter { !it.isIncident && !it.isPlace }
    /** Places (fuel stations): map only, no alert. */
    val placeKinds get() = HazardKind.entries.filter { it.isPlace }
    val incidentKinds get() = HazardKind.entries.filter { it.isIncident }

    companion object {
        /** A size saved by [setSize], for any screen. */
        fun isSizeKey(key: String) = key.startsWith("size_")
        /** A size of this screen (phone or car). */
        fun isSizeKey(key: String, car: Boolean) = key.startsWith(if (car) "size_car_" else "size_phone_")
    }
}

/**
 * Things that can be changed in Settings > Sizes. Most are a size in % (50-200, 100 = built-in);
 * [ROAD_NAME_HEIGHT] moves the road name up (+) or down (−) in dp, 0 = built-in.
 */
enum class SizeItem(val label: String, val carOnly: Boolean = false,
                    val min: Int = 50, val max: Int = 200, val def: Int = 100) {
    SIGNS("Signs on the map"),
    STREET_SIGNS("Street signs", carOnly = true),
    ALERT("Alert card"),
    ARROW("Your marker"),
    ROAD_NAME("Road name"),
    ROAD_NAME_HEIGHT("Road name height", min = -60, max = 60, def = 0),
    SPEED("Speed circle");

    val isMove get() = this == ROAD_NAME_HEIGHT
    /** What the row shows: "120%", or "↑ 12" / "↓ 12" / "0" for the height. */
    fun format(v: Int) = when {
        !isMove -> "$v%"
        v > 0 -> "↑ $v"
        v < 0 -> "↓ ${-v}"
        else -> "0"
    }
}

/**
 * Applies [Settings] to the map style: hides switched-off sign kinds and turns 3D buildings on/off.
 * The original layer filters are read once from drive_style.json so they can be combined.
 */
class MapLook(context: Context, private val style: Style, private val settings: Settings, private val car: Boolean = false) {
    private val original = HashMap<String, Pair<String, String>>()  // layer id -> (filter json, icon-image json)
    private val iconSizes = HashMap<String, JSONArray>()  // layer id -> icon-size (zoom interpolate)
    private val updatable = HashMap<String, Pair<String?, Boolean>>()  // layer id -> (filter json or null, is roads)

    init {
        val raw = context.resources.openRawResource(R.raw.drive_style).bufferedReader().use { it.readText() }
        val layers = JSONObject(raw).getJSONArray("layers")
        for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i)
            val id = l.getString("id")
            if (id in ICON_LAYERS) {
                original[id] = l.get("filter").toString() to l.getJSONObject("layout").get("icon-image").toString()
                l.getJSONObject("layout").optJSONArray("icon-size")?.let { iconSizes[id] = it }
            }
            // Map-file layers with points and roads: changed ones are hidden there (Map updates draws them).
            if (l.optString("source") == "osm" && l.optString("source-layer") in listOf("roads", "construction", "hazards"))
                updatable[id] = (l.opt("filter")?.toString()) to (l.optString("source-layer") != "hazards")
        }
    }

    private var hiddenNodes: Expression? = null
    private var hiddenWays: Expression? = null

    /**
     * Map-file feature ids to hide (from MapUpdates' hidden file): JSON arrays of ids as text.
     * The ids are too big to send to the map exactly (they become floats on the way), so each id
     * is split into id / 100000 and id % 100000, two small numbers that stay exact.
     */
    fun setHidden(nodes: String, ways: String) {
        hiddenNodes = notIn(nodes); hiddenWays = notIn(ways)
        redLights.clear()           // a camera may have moved or gone: found again by findRedLights()
        apply()
    }

    /** Red light cameras seen on the loaded map, as "lon,lat". */
    private val redLights = java.util.TreeSet<String>()
    private var redLightsAt = 0L

    /**
     * Looks for red light cameras on the loaded map (at most every 2 s), so the traffic signals
     * beside one aren't drawn: its own icon already shows signals and a camera.
     */
    fun findRedLights() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - redLightsAt < 2000) return
        redLightsAt = now
        val isRed = Expression.Converter.convert(
            """["all",["!=",["get","highway"],"speed_camera"],["in","traffic_signals",["coalesce",["get","enforcement"],""]]]""")
        val inMap = hiddenNodes?.let { Expression.all(isRed, it) } ?: isRed
        val found = style.getSourceAs<org.maplibre.android.style.sources.VectorSource>("osm")
            ?.querySourceFeatures(arrayOf("hazards"), inMap).orEmpty() +
            style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>("my-edits")?.querySourceFeatures(isRed).orEmpty()
        val new = found.filter { HazardKind.of(it) == HazardKind.RED_LIGHT }
            .mapNotNull { it.geometry() as? org.maplibre.geojson.Point }
            .map { String.format(java.util.Locale.US, "%.5f,%.5f", it.longitude(), it.latitude()) }
        if (redLights.addAll(new)) applyFilters(ICON_LAYERS)
    }

    /** true for everything except traffic signals within [HazardAlerts.SAME_SIGNALS_M] of a red light camera; null = nothing to hide. */
    private fun notBesideRedLight(): Expression? {
        if (redLights.isEmpty() || !settings.shows(HazardKind.RED_LIGHT)) return null
        val points = redLights.joinToString(",") { "[$it]" }
        return Expression.Converter.convert("""["any",["!=",["get","highway"],"traffic_signals"],
            ["in","traffic_signals",["coalesce",["get","enforcement"],""]],
            [">",["distance",{"type":"MultiPoint","coordinates":[$points]}],${HazardAlerts.SAME_SIGNALS_M}]]""")
    }

    /** true for every feature whose id is NOT in [idsJson]; null when the list is empty. */
    private fun notIn(idsJson: String): Expression? {
        val a = JSONArray(idsJson)
        if (a.length() == 0) return null
        val groups = java.util.TreeMap<Long, java.util.TreeSet<Long>>()
        for (i in 0 until a.length()) { val id = a.getString(i).toLong(); groups.getOrPut(id / SPLIT) { java.util.TreeSet() } += id % SPLIT }
        val sb = StringBuilder("""["match",["floor",["/",["id"],$SPLIT]]""")
        // One label per branch: a list of labels doesn't survive the trip to the map.
        for ((hi, los) in groups) {
            sb.append(",$hi,[\"match\",[\"%\",[\"id\"],$SPLIT]")
            for (lo in los) sb.append(",$lo,false")
            sb.append(",true]")
        }
        sb.append(",true]")
        return Expression.Converter.convert(sb.toString())
    }

    /** Signs: keep the layer's own filter, and drop every icon the user switched off. */
    private fun applyFilters(ids: Collection<String>) {
        val hidden = settings.signKinds.filter { !settings.shows(it) }.map { it.image }
        val besideRedLight = notBesideRedLight()
        for (id in ids) {
            val layer = style.getLayer(id) ?: continue
            val parts = ArrayList<Expression>()
            original[id]?.let { (filter, image) ->
                parts += Expression.Converter.convert(filter)
                if (hidden.isNotEmpty()) parts += Expression.Converter.convert("""["match",$image,${JSONArray(hidden)},false,true]""")
                besideRedLight?.let { parts += it }
            } ?: updatable[id]?.first?.let { parts += Expression.Converter.convert(it) }
            updatable[id]?.let { (_, roads) -> (if (roads) hiddenWays else hiddenNodes)?.let { parts += it } }
            val filter = when (parts.size) { 0 -> continue; 1 -> parts[0]; else -> Expression.all(*parts.toTypedArray()) }
            setFilter(layer, filter)
        }
    }

    fun apply() {
        applyFilters(ICON_LAYERS + updatable.keys)
        shownSignSize = 0
        applySignSize()
        // Street and place names in the chosen language; the other language when a name is missing.
        val names = Expression.Converter.convert(RoadInfo.nameOrder(settings.names).joinToString(",", """["coalesce",""", "]") { """["get","$it"]""" })
        for (id in NAME_LAYERS) style.getLayerAs<SymbolLayer>(id)?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.textField(names))
        // 3D buildings, or flat outlines at every zoom when switched off.
        style.getLayer("buildings-3d")?.setProperties(
            visibility(if (settings.buildings3d) Property.VISIBLE else Property.NONE))
        style.getLayer("buildings-flat")?.let { it.maxZoom = if (settings.buildings3d) 15f else 24f }
    }

    private var shownSignSize = 0

    /** Sign size (Settings > Sizes): scales every zoom stop of the icon size. Only when it changed. */
    fun applySignSize() {
        val pct = settings.size(SizeItem.SIGNS, car)
        if (pct == shownSignSize) return
        shownSignSize = pct
        for ((id, sizes) in iconSizes + ("incidents" to INCIDENT_SIZES)) {
            val scaled = JSONArray(sizes.toString())
            // ["interpolate", ["linear"], ["zoom"], z1, s1, z2, s2, ...]: the sizes are every second item from 4.
            var i = 4
            while (i < scaled.length()) { scaled.put(i, scaled.getDouble(i) * pct / 100.0); i += 2 }
            style.getLayerAs<SymbolLayer>(id)?.setProperties(
                org.maplibre.android.style.layers.PropertyFactory.iconSize(Expression.Converter.convert(scaled.toString())))
        }
    }

    private var theme: MapTheme? = null

    /** Colours the map in [t] (Settings > Map > Map look). Only when it changed: cheap to call often. */
    fun applyTheme(t: MapTheme) {
        if (t == theme) return
        theme = t
        style.getLayerAs<org.maplibre.android.style.layers.BackgroundLayer>("background")?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.backgroundColor(t.bg))
        style.getLayerAs<org.maplibre.android.style.layers.FillLayer>("landuse-park")?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.fillColor(t.park))
        style.getLayerAs<org.maplibre.android.style.layers.FillLayer>("water")?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.fillColor(t.water))
        style.getLayerAs<org.maplibre.android.style.layers.FillLayer>("buildings-flat")?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.fillColor(t.building),
            org.maplibre.android.style.layers.PropertyFactory.fillOutlineColor(t.buildingEdge))
        style.getLayerAs<org.maplibre.android.style.layers.FillExtrusionLayer>("buildings-3d")?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.fillExtrusionColor(t.building3d))
        // Dirt roads: see-through here (the road stays findable for its name and your position), drawn dashed by their own layers.
        val clear = "rgba(0,0,0,0)"
        val casing = Expression.Converter.convert("""["case",${MapTheme.DIRT},"$clear",["match",["get","highway"],
            ["motorway","motorway_link","trunk","trunk_link","primary","primary_link","secondary","secondary_link"],
            "${t.casingMain}","${t.casingMinor}"]]""")
        val fill = Expression.Converter.convert("""["case",${MapTheme.DIRT},"$clear",["match",["get","highway"],
            ["motorway","motorway_link","trunk","trunk_link"],"${t.roadTop}",
            ["primary","primary_link"],"${t.roadPrimary}",
            ["secondary","secondary_link","tertiary","tertiary_link"],"${t.roadSecondary}",
            "${t.roadOther}"]]""")
        for (id in DIRT_LAYERS) style.getLayerAs<org.maplibre.android.style.layers.LineLayer>(id)?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.lineColor(t.dirt))
        for (id in CASING_LAYERS) style.getLayerAs<org.maplibre.android.style.layers.LineLayer>(id)?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.lineColor(casing))
        for (id in ROAD_LAYERS) style.getLayerAs<org.maplibre.android.style.layers.LineLayer>(id)?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.lineColor(fill))
        for (id in NAME_LAYERS) style.getLayerAs<SymbolLayer>(id)?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.textColor(if (id == "places") t.place else t.roadName),
            org.maplibre.android.style.layers.PropertyFactory.textHaloColor(if (id == "places") t.placeHalo else t.nameHalo))
    }

    private fun setFilter(layer: Layer, f: Expression) = when (layer) {
        is SymbolLayer -> layer.setFilter(f)
        is org.maplibre.android.style.layers.LineLayer -> layer.setFilter(f)
        is org.maplibre.android.style.layers.FillLayer -> layer.setFilter(f)
        is org.maplibre.android.style.layers.CircleLayer -> layer.setFilter(f)
        is org.maplibre.android.style.layers.FillExtrusionLayer -> layer.setFilter(f)
        else -> Unit
    }

    private companion object {
        private val NAME_LAYERS = listOf("road-names", "my-edits-names", "places")
        private val CASING_LAYERS = listOf("roads-casing", "my-edits-casing")
        private val ROAD_LAYERS = listOf("roads", "my-edits-roads")
        private val DIRT_LAYERS = listOf("roads-dirt", "my-edits-dirt")
        const val SPLIT = 100_000L
        val ICON_LAYERS = listOf("hazard-icons-main", "hazard-icons-minor", "my-edits-icons")
        /** Same as the size Incidents sets on its layer. */
        val INCIDENT_SIZES = JSONArray("""["interpolate",["linear"],["zoom"],11,0.35,15,0.55,18,0.8]""")
    }
}

/** Settings panel opened from the ⋮ button on the top right. */
class SettingsPanel(
    private val context: Context,
    root: FrameLayout,
    private val settings: Settings,
    private val onChange: () -> Unit,
    /** Map updates countries changed: redraw from the saved files. */
    private val onUpdatesChanged: () -> Unit,
    /** "Export settings" / "Import settings": the phone's own file picker opens. */
    private val onExport: () -> Unit,
    private val onImport: () -> Unit,
    /** "Refresh now": download map updates; progress(line) while working, done(error or null) at the end. */
    private val onRefreshEdits: (progress: (String) -> Unit, done: (String?) -> Unit) -> Unit,
) {
    private fun dp(v: Float) = (v * context.resources.displayMetrics.density).roundToInt()

    val menuButton = TextView(context).apply {
        text = "⋮"
        textSize = 26f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xF0161B22.toInt())
            setStroke(dp(1.5f), 0x55FFFFFF)
        }
        elevation = dp(24f).toFloat()
    }

    /** The open page's rows. */
    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(4f), dp(16f), dp(28f))
    }
    private val back = TextView(context).apply {
        textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        setOnClickListener { back() }
    }
    private val heading = TextView(context).apply {
        textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
    }
    private val scroll = ScrollView(context).apply { addView(list) }

    /** Full-screen Settings page, above the map and the car page. */
    private val screen = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(BG)
        visibility = View.GONE
        elevation = dp(32f).toFloat()
        isClickable = true
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(44f), dp(16f), dp(10f))
            addView(back, LinearLayout.LayoutParams(dp(44f), dp(44f)))
            addView(heading, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4f) })
        })
        addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private val iconCache = HashMap<HazardKind, android.graphics.Bitmap>()

    init {
        root.addView(menuButton, FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.TOP or Gravity.END)
            .apply { topMargin = dp(44f); rightMargin = dp(12f) })
        root.addView(screen, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        menuButton.setOnClickListener { if (isOpen) hide() else show() }
        // The app draws behind the system bars, so Android doesn't shrink it for the keyboard: end the page above it.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(screen) { _, insets ->
            val keyboard = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            if (screen.paddingBottom != keyboard) {
                screen.setPadding(0, 0, 0, keyboard)
                if (keyboard > 0) showTypingCard()
            }
            insets
        }
    }

    /** Scrolls so that the whole card being typed in is in view, with its button. */
    private fun showTypingCard() = scroll.post {
        val card = screen.findFocus()?.parent as? View ?: return@post
        card.requestRectangleOnScreen(android.graphics.Rect(0, 0, card.width, card.height), false)
    }

    private fun hideKeyboard() {
        val typing = screen.findFocus() ?: return
        context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(typing.windowToken, 0)
        typing.clearFocus()
    }

    val isOpen get() = screen.visibility == View.VISIBLE

    /** Called after Settings closes (the phone's Android Auto page comes back then). */
    var onHidden: () -> Unit = {}
    var onShown: () -> Unit = {}

    fun hide() { hideKeyboard(); screen.visibility = View.GONE; onHidden() }

    /** Back arrow or the phone's Back: a page goes to the Settings list, the list closes Settings. */
    fun back() { if (page != Page.HOME) open(Page.HOME) else hide() }

    private enum class Page(val title: String) {
        HOME("Settings"), MAP("Map"), MARKER("Your marker"), TRAFFIC("Live traffic"), SIGNS("Signs and alerts"), UPDATES("Map updates"), CAMERAS("Saved cameras"), SIZES("Sizes"), BACKUP("Export and import")
    }
    private var page = Page.HOME
    /** Sizes page: showing the car's sizes (else the phone's). */
    private var sizesCar = false
    /** Map page: showing the car's map look (else the phone's). */
    private var lookCar = false
    /** Your marker page: showing the car's marker (else the phone's). */
    private var markerCar = false

    fun show() {
        open(Page.HOME)
        screen.visibility = View.VISIBLE
        screen.bringToFront()
        onShown()
    }

    private fun open(p: Page) {
        hideKeyboard()
        page = p; changingKey = false
        heading.text = p.title
        back.text = if (p == Page.HOME) "✕" else "‹"
        rebuild()
        scroll.scrollTo(0, 0)
    }

    private fun rebuild() {
        list.removeAllViews()
        when (page) {
            Page.HOME -> homePage()
            Page.MAP -> mapPage()
            Page.MARKER -> markerPage()
            Page.TRAFFIC -> trafficPage()
            Page.SIGNS -> signsPage()
            Page.UPDATES -> updatesPage()
            Page.CAMERAS -> camerasPage()
            Page.SIZES -> sizesPage()
            Page.BACKUP -> backupPage()
        }
    }

    /** The Settings list: one row per page, with a short line on what's set there. */
    private fun homePage() {
        fun on(v: Boolean) = if (v) "on" else "off"
        val kinds = settings.signKinds + settings.placeKinds
        val updated = MapUpdates.status(context).lineSequence().firstOrNull()?.removePrefix("Last refresh: ") ?: ""
        val countries = MapUpdates.COUNTRIES.filterKeys { it in MapUpdates.countries(context) }.values
            .joinToString(", ") { if (it == "United Arab Emirates") "UAE" else it }.ifEmpty { "No country" }
        val items = listOf(
            Triple(Page.MAP, "🗺️" to 0xFF1D9E75.toInt(), "Names: ${if (settings.names == "ar") "\u2068عربي\u2069" else "English"} · 3D ${on(settings.buildings3d)} · ${lookLabel(settings.mapLook(false))}"),
            Triple(Page.MARKER, "🚙" to 0xFF0F8FA3.toInt(), "Phone: ${markerLabel(false)} · Car: ${markerLabel(true)}"),
            Triple(Page.TRAFFIC, "🚦" to 0xFFD85A30.toInt(), when {
                !settings.hasTomTom -> ADD_KEY
                TomTomKey.problem == TomTomKey.Answer.BAD -> "Your key doesn't work"
                TomTomKey.problem == TomTomKey.Answer.LIMIT -> "Monthly free limit reached"
                else -> "Colours ${on(settings.traffic)} · ${settings.incidentKinds.count { settings.shows(it) }} of ${settings.incidentKinds.size} incident kinds"
            }),
            Triple(Page.SIGNS, "⚠️" to 0xFF7F77DD.toInt(), "${kinds.count { settings.shows(it) }} of ${kinds.size} on the map"),
            Triple(Page.UPDATES, "🔄" to 0xFF378ADD.toInt(), if (updated.isBlank()) countries else "$countries · $updated"),
            Triple(Page.CAMERAS, "📷" to 0xFFE53935.toInt(), CameraSpots.all(context).size.let { if (it == 0) "None yet" else "$it saved" }),
            Triple(Page.SIZES, "📏" to 0xFF888780.toInt(), "Phone and car"),
            Triple(Page.BACKUP, "💾" to 0xFF5B6EE1.toInt(), "All settings in one file"),
        )
        for ((p, icon, summary) in items) {
            list.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
                background = rounded(CARD, 14f)
                addView(TextView(context).apply {
                    text = icon.first; textSize = 18f; gravity = Gravity.CENTER
                    background = rounded(icon.second, 10f)
                }, LinearLayout.LayoutParams(dp(38f), dp(38f)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12f), 0, dp(8f), 0)
                    addView(TextView(context).apply { text = p.title; textSize = 16f; setTextColor(Color.WHITE) })
                    addView(TextView(context).apply { text = summary; textSize = 13f; setTextColor(if (summary == ADD_KEY) ORANGE else GREY); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(context).apply { text = "›"; textSize = 24f; setTextColor(GREY) })
                setOnClickListener { open(p) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(10f) })
        }
        // Version, set by the build (the GitHub release number).
        list.addView(TextView(context).apply {
            // GitHub builds are debug builds too; only a Mac build has no run number (versionCode 1).
            text = "Ufuq Maps ${BuildConfig.VERSION_NAME}" + if (BuildConfig.VERSION_CODE == 1) " (test build)" else ""
            textSize = 13f; setTextColor(0xFF6F7177.toInt()); gravity = Gravity.CENTER
            setPadding(0, dp(14f), 0, 0)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun mapPage() {
        card(
            row(null, "🏙️", "3D buildings", settings.buildings3d) { settings.buildings3d = it },
            row(null, "🔍", "Auto zoom by speed", settings.autoZoom) { settings.autoZoom = it },
            row(null, "🔟", "Speed limit changes ahead", settings.speedChanges) { settings.speedChanges = it },
            row(null, "🪧", "Street signs ahead (car)", settings.streetSigns) { settings.streetSigns = it },
            row(null, "⛽", "Fuel stations ahead (car)", settings.fuelTiles) { settings.fuelTiles = it },
        )
        list.addView(note("Use + / − on the map to zoom. With auto zoom off, the zoom stays where you put it."))
        list.addView(TextView(context).apply {
            text = "↺  Reset car zoom"
            textSize = 15f; setTextColor(0xFF8FB8FF.toInt())
            setPadding(dp(4f), dp(8f), 0, dp(4f))
            setOnClickListener {
                settings.resetCarZoom()
                android.widget.Toast.makeText(context, "Car zoom back to default", android.widget.Toast.LENGTH_SHORT).show()
            }
        })
        list.addView(note("The car keeps your last + / − zoom for the next drive. Reset goes back to the default."))
        list.addView(title("Street and place names"))
        card(choice(listOf("ar" to "عربي", "en" to "English"), settings.names) { settings.names = it })
        list.addView(note("When a road has no name in your language, the other one shows."))

        list.addView(title("Map look"))
        val car = lookCar
        card(choice(listOf("phone" to "📱  Phone", "car" to "🚗  Car"), if (car) "car" else "phone") {
            lookCar = it == "car"; rebuild()
        })
        val look = settings.mapLook(car)
        // One look all the time is saved by its own name; Auto keeps a day and a night one.
        val auto = look == MapTheme.AUTO
        val now = MapTheme.of(look)
        val day = if (!auto && now.light) now else settings.autoDay(car)
        val night = if (!auto && !now.light) now else settings.autoNight(car)
        card(choice(listOf("auto" to "Auto", "day" to "Day", "night" to "Night"), if (auto) "auto" else if (now.light) "day" else "night") {
            settings.setAutoDay(car, day); settings.setAutoNight(car, night)
            settings.setMapLook(car, when (it) { "auto" -> MapTheme.AUTO; "day" -> day.name; else -> night.name })
            rebuild()
        })
        // The cards show traffic as it's drawn on the map: thin, whole road, or none when it's off.
        val traffic = if (settings.trafficOn) settings.trafficFull else null
        fun looks(all: List<MapTheme>, picked: MapTheme, save: (MapTheme) -> Unit) =
            tiles(all, { it == picked }, { it.label }, { lookView(it, traffic) }) { save(it); if (!auto) settings.setMapLook(car, it.name); rebuild() }
        if (auto || now.light) {
            list.addView(title("Day look"))
            looks(MapTheme.days, day) { settings.setAutoDay(car, it) }
        }
        if (auto || !now.light) {
            list.addView(title("Night look"))
            looks(MapTheme.nights, night) { settings.setAutoNight(car, it) }
        }
        list.addView(note(if (car) "Auto: follows the car's own day and night (its lights)."
            else "Auto: day look from sunrise to sunset, worked out on the phone from your location. Nothing is sent."))
    }

    private fun markerLabel(car: Boolean) = settings.marker(car).let {
        if (it == MarkerShape.ARROW) it.label else "${it.label}, ${settings.markerColor(car).label.lowercase()}"
    }

    /** The shape that moves with you: picked by its picture, and a colour for the 3D ones. */
    private fun markerPage() {
        val car = markerCar
        card(choice(listOf("phone" to "📱  Phone", "car" to "🚗  Car"), if (car) "car" else "phone") { markerCar = it == "car"; rebuild() })
        val picked = settings.marker(car); val color = settings.markerColor(car)
        list.addView(title("Shape"))
        tiles(MarkerShape.entries, { it == picked }, { it.label }, { markerView(it, color) to dp(96f) }) { settings.setMarker(car, it); rebuild() }
        if (picked == MarkerShape.ARROW) list.addView(note("The arrow keeps its own colour. The other shapes come in ${MarkerColor.entries.size} colours."))
        else {
            list.addView(title("Colour"))
            card(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8f), 0, dp(8f))
                for (c in MarkerColor.entries) addView(FrameLayout(context).apply {
                    contentDescription = c.label + if (c == color) ", picked" else ""
                    addView(View(context).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c.rgb or 0xFF000000.toInt())
                            setStroke(dp(if (c == color) 3f else 1f), if (c == color) 0xFF8FB8FF.toInt() else 0xFF6F7177.toInt()) }
                    }, FrameLayout.LayoutParams(dp(36f), dp(36f), Gravity.CENTER))
                    setOnClickListener { settings.setMarkerColor(car, c); rebuild(); onChange() }
                }, LinearLayout.LayoutParams(0, dp(48f), 1f))
            })
        }
        list.addView(note("Its size is in Sizes."))
    }

    /** Pick-one cards, two in a row: a picture (with its height), the name under it, a frame and a tick on the picked one. */
    private fun <T> tiles(all: List<T>, isPicked: (T) -> Boolean, label: (T) -> String, picture: (T) -> Pair<View, Int>, onPick: (T) -> Unit) {
        val cards = all.map { s ->
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(dp(6f), dp(8f), dp(6f), dp(8f))
                background = rounded(CARD, 14f).apply { setStroke(dp(2f), if (isPicked(s)) 0xFF8FB8FF.toInt() else CARD) }
                val (view, height) = picture(s)
                addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height))
                addView(TextView(context).apply {
                    text = if (isPicked(s)) "✓  ${label(s)}" else label(s)
                    textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(0, dp(6f), 0, 0)
                })
                setOnClickListener { onPick(s); onChange() }
            }
        }
        for (pair in cards.chunked(2)) list.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            pair.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(10f) }) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
    }

    /** Picture of a shape as you see it while driving. */
    private fun markerView(s: MarkerShape, color: MarkerColor): View {
        val m = s.model ?: return ImageView(context).apply { setImageResource(R.drawable.ic_drive_arrow); scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(0, dp(18f), 0, dp(18f)) }
        val scale = dp(if (s == MarkerShape.TRIANGLE) 22f else 32f).toFloat()
        val b = m.draw(20.0, DriveCamera.TILT, scale, color.rgb, s.edge(color, lightMap = false)).toBitmap()
        // The picture is made to lie on the tilted map: squeeze it the same way, and centre what's drawn.
        val rows = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        val used = rows.indices.filter { rows[it] != 0 }
        val x0 = used.minOf { it % b.width }; val x1 = used.maxOf { it % b.width }; val y0 = used.first() / b.width; val y1 = used.last() / b.width
        val flat = Math.cos(Math.toRadians(DriveCamera.TILT)).toFloat()
        val cut = android.graphics.Bitmap.createBitmap(b, x0, y0, x1 - x0 + 1, y1 - y0 + 1,
            android.graphics.Matrix().apply { setScale(1f, flat); postRotate(-20f) }, true)
        return ImageView(context).apply { setImageBitmap(cut); scaleType = ImageView.ScaleType.CENTER_INSIDE }
    }

    private fun lookLabel(key: String) = if (key == MapTheme.AUTO) "Auto" else MapTheme.of(key).label

    /** A look's small map, see [LookPicture]; as high as its width asks for. */
    private fun lookView(t: MapTheme, traffic: Boolean?): Pair<View, Int> = object : View(context) {
        private val shapes = LookPicture.shapes(t, traffic)
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = android.graphics.Paint.Join.ROUND }
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec)
            setMeasuredDimension(w, (w * LookPicture.H / LookPicture.W).toInt())
        }
        override fun onDraw(c: android.graphics.Canvas) {
            c.scale(width / LookPicture.W, height / LookPicture.H)
            for (s in shapes) {
                p.color = Color.parseColor(s.color); p.strokeWidth = s.width
                p.style = if (s.fill) android.graphics.Paint.Style.FILL else android.graphics.Paint.Style.STROKE
                p.pathEffect = if (s.dash) android.graphics.DashPathEffect(floatArrayOf(5f, 3.5f), 0f) else null
                c.drawPath(android.graphics.Path().apply {
                    moveTo(s.xy[0], s.xy[1])
                    for (i in 2 until s.xy.size step 2) lineTo(s.xy[i], s.xy[i + 1])
                    if (s.fill) close()
                }, p)
            }
        }
    }.apply {
        clipToOutline = true
        background = rounded(0xFF000000.toInt(), 10f)
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
    } to LinearLayout.LayoutParams.WRAP_CONTENT

    /** "Change" was tapped: show the key steps although a key is saved. */
    private var changingKey = false

    private fun trafficPage() {
        if (!settings.hasTomTom || changingKey) return keyPage()
        val problem = when (TomTomKey.problem) {
            TomTomKey.Answer.BAD -> "This key doesn't work any more. Add a new one."
            TomTomKey.Answer.LIMIT -> "Monthly free limit reached. Traffic is back when TomTom renews it."
            else -> null
        }
        card(
            line(if (problem == null) "✓  Key added" else "⚠  $problem", 15f, if (problem == null) GREEN else ORANGE),
            line("•••••••• ${settings.tomtomKey.takeLast(4)}", 13f, GREY),
            buttons(smallButton("Change", BUTTON) { changingKey = true; rebuild() },
                smallButton("Remove", BUTTON, RED) { confirmRemoveKey() }),
        )
        card(
            row(null, "🚦", "Traffic colours", settings.traffic) { settings.traffic = it },
        )
        // Drawn on the phone's own look (Auto: its day one).
        val look = settings.mapLook(false).let { if (it == MapTheme.AUTO) settings.autoDay(false) else MapTheme.of(it) }
        tiles(listOf(false, true), { it == settings.trafficFull }, { if (it) "Whole road" else "Thin line" }, { lookView(look, it) }) { settings.trafficFull = it; rebuild() }
        list.addView(note("Yellow: slow. Red: heavy. Dark red: almost stopped. No colour: the road is clear."))
        list.addView(title("Incidents"))
        card(*settings.incidentKinds.map { signRow(it) }.toTypedArray())
        list.addView(note("Alerts only when it's on your road, in your direction. Turn Map off for all of them and TomTom isn't asked: no requests are used."))
        list.addView(title("Traffic ahead"))
        card(choice(listOf("side" to "Side bar", "top" to "Top card", "off" to "Off"), settings.trafficAhead) {
            settings.trafficAhead = it
        })
        list.addView(note("Shows when you're in traffic for more than 1 km."))
    }

    private fun line(s: String, size: Float, color: Int, top: Float = 4f) = TextView(context).apply {
        text = s; textSize = size; setTextColor(color); setPadding(0, dp(top), 0, dp(2f))
    }

    private fun buttons(vararg views: View) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, dp(6f))
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(8f) })
        }
    }

    private fun confirmRemoveKey() {
        dialog().setTitle("Remove your TomTom key?")
            .setMessage("Traffic colours, accidents, roadworks and closed roads turn off. You can add it again any time.")
            .setPositiveButton("Remove") { _, _ -> settings.tomtomKey = ""; TomTomKey.problem = null; onChange(); rebuild() }
            .setNegativeButton("Cancel", null).show()
    }

    /** No key yet: what live traffic is, how to get a free key, and where to put it. */
    private fun keyPage() {
        card(
            line("Want live traffic? It's free", 17f, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD },
            line("Traffic colours, the traffic bar, accidents, roadworks and closed roads come from TomTom. To see them, add your own TomTom key.", 14f, GREY),
            line("✓  Free, no credit card needed", 14f, GREEN),
            line("TomTom gives you free requests every month. The rest of the app works without a key.", 13f, GREY),
        )
        card(
            line("1.  Make a free TomTom account", 15f, Color.WHITE),
            line(TomTomKey.SITE.removePrefix("https://"), 14f, 0xFF8FB8FF.toInt()),
            buttons(smallButton("Copy link", BUTTON) {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("TomTom", TomTomKey.SITE))
                android.widget.Toast.makeText(context, "Link copied", android.widget.Toast.LENGTH_SHORT).show()
            }, smallButton("Open", BUTTON) {
                try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(TomTomKey.SITE))) }
                catch (e: android.content.ActivityNotFoundException) {
                    android.widget.Toast.makeText(context, "No browser found. Copy the link instead.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }),
            line("2.  Open \"API & SDK Keys\"", 15f, Color.WHITE, top = 10f),
            line("3.  Copy \"My first API key\"", 15f, Color.WHITE, top = 10f),
            line("TomTom makes this key for you.", 13f, GREY),
        )
        val field = android.widget.EditText(context).apply {
            hint = "Your TomTom key"; textSize = 15f; setTextColor(Color.WHITE); setHintTextColor(0xFF6F7177.toInt())
            // Shown as typed, but no suggestions and nothing learned by the keyboard.
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            textDirection = View.TEXT_DIRECTION_LTR
            setSingleLine(); setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = rounded(BG, 10f).apply { setStroke(dp(1f), 0xFF3A414C.toInt()) }
        }
        val result = line("", 14f, RED).apply { visibility = View.GONE }
        val save = smallButton("Check & save", BLUE) {}
        fun say(text: String) { result.text = text; result.visibility = View.VISIBLE; showTypingCard() }
        fun check() {
            val key = field.text.toString().filterNot { it.isWhitespace() }
            if (key.isEmpty()) return say("Paste your key first.")
            result.visibility = View.GONE
            save.isEnabled = false; save.text = "Checking…"
            Thread {
                val answer = TomTomKey.check(key)
                list.post {
                    save.isEnabled = true; save.text = "Check & save"
                    if (!field.isAttachedToWindow) return@post          // left the page meanwhile: nothing is saved
                    when (answer) {
                        TomTomKey.Answer.BAD -> say("This key doesn't work. Check that you copied all of it.")
                        TomTomKey.Answer.FAILED -> say("Couldn't reach TomTom. Check your internet and try again.")
                        else -> {
                            TomTomKey.problem = answer.takeIf { it == TomTomKey.Answer.LIMIT }
                            settings.tomtomKey = key
                            changingKey = false
                            hideKeyboard()
                            onChange(); rebuild()
                            android.widget.Toast.makeText(context, "Live traffic is on", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.start()
        }
        save.setOnClickListener { check() }
        field.setOnEditorActionListener { _, _, _ -> if (save.isEnabled) check(); true }
        card(line("4.  Paste it here", 15f, Color.WHITE).apply { setPadding(0, dp(4f), 0, dp(8f)) }, field, result, buttons(save))
        list.addView(note("Kept on this phone. Sent only to TomTom."))
        if (settings.hasTomTom) card(buttons(smallButton("Keep the key I have", BUTTON) { changingKey = false; rebuild() }))
    }

    private fun signsPage() {
        list.addView(note("Map: show the sign. Alert: ring and distance bubble as you drive towards it."))
        val cameras = listOf(HazardKind.CAMERA, HazardKind.PHONE_CAMERA, HazardKind.RED_LIGHT)
        list.addView(title("Cameras"))
        card(*cameras.map { signRow(it) }.toTypedArray())
        list.addView(title("On the road"))
        card(*settings.signKinds.filter { it !in cameras }.map { signRow(it) }.toTypedArray())
        list.addView(title("Places"))
        card(*settings.placeKinds.map { signRow(it) }.toTypedArray())
        list.addView(note("On the map only, no alerts. In the car, stations beside your road ahead show their name."))
    }

    // Refresh keeps running when you leave the page: these let a rebuilt page show it.
    private var refreshing = false
    private var refreshLine = ""
    private var refreshPct = 0
    private var refreshViews: Triple<TextView, android.widget.ProgressBar, TextView>? = null

    private fun paintRefresh() {
        val (status, bar, button) = refreshViews ?: return
        status.text = if (refreshing) "Refreshing $refreshLine" else MapUpdates.status(context)
        bar.visibility = if (refreshing) View.VISIBLE else View.GONE
        bar.progress = refreshPct
        button.isEnabled = !refreshing
        button.text = if (refreshing) "Refreshing…" else "⟳  Refresh now"
        button.alpha = if (refreshing) 0.6f else 1f
    }

    private var mapViews: Triple<TextView, android.widget.ProgressBar, TextView>? = null

    /** The map download moved on: repaint its card if it's on screen. */
    fun mapChanged() { if (page == Page.UPDATES) paintMap() }

    private fun paintMap() {
        val (text, bar, button) = mapViews ?: return
        val now = MapUpdates.mapDate(context)?.let { MapDownload.day(it) } ?: "none"
        val new = MapDownload.latest?.takeIf { MapDownload.isNewer(context, it) }
        val phase = MapDownload.phase
        val going = phase == MapDownload.Phase.DOWNLOADING; val paused = phase == MapDownload.Phase.PAUSED
        val size = MapDownload.latest?.let { MapDownload.mb(it.size) }
        text.text = "Your map: $now\n" + when {
            phase == MapDownload.Phase.CHECKING -> "Looking for a newer map…"
            going -> "Downloading: ${MapDownload.mb(MapDownload.done)} of $size MB"
            paused -> "Paused at ${MapDownload.mb(MapDownload.done)} of $size MB. ${MapDownload.message}"
            phase == MapDownload.Phase.READY -> "The new map is ready. It's used the next time you open Ufuq."
            phase == MapDownload.Phase.ERROR -> MapDownload.message
            new != null -> "New map: ${MapDownload.day(new.date)} · $size MB"
            MapDownload.latest != null -> "You have the newest map."
            else -> ""
        }
        text.setTextColor(if (phase == MapDownload.Phase.ERROR) RED else if (new != null) ORANGE else GREY)
        bar.visibility = if (going || paused) View.VISIBLE else View.GONE
        MapDownload.latest?.let { bar.progress = (MapDownload.done * 1000 / it.size).toInt() }
        button.visibility = if (phase == MapDownload.Phase.CHECKING || phase == MapDownload.Phase.READY) View.GONE else View.VISIBLE
        button.text = if (going) "Pause" else if (paused) "Continue" else if (new != null) "Update map" else "Check for a new map"
        button.background = rounded(if (new != null && !going) BLUE else BUTTON, 10f)
        button.setOnClickListener {
            if (going) MapDownload.pause() else if (paused || new != null) startMapDownload(context) else MapDownload.check(context)
        }
    }

    private fun updatesPage() {
        list.addView(title("Map"))
        val text = line("", 14f, GREY); val bar0 = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val button = smallButton("", BLUE) {}
        mapViews = Triple(text, bar0, button)
        card(line("Saudi Arabia and the Gulf", 16f, Color.WHITE), text, bar0, buttons(button),
            Switch(context).apply {
                this.text = "Update by itself on Wi-Fi, every ${MapWorker.DAYS} days"; textSize = 15f; setTextColor(Color.WHITE)
                setPadding(0, dp(8f), 0, dp(8f))
                with(MapDownload) { isChecked = context.autoMap }
                setOnCheckedChangeListener { _, on -> with(MapDownload) { context.autoMap = on }; MapWorker.schedule(context) }
            })
        paintMap(); MapDownload.check(context)
        list.addView(title("Changes since your map"))
        list.addView(note("New and changed streets, bumps, cameras and stations. A small download, by itself every 6 hours on Wi-Fi."))
        list.addView(countriesDropdown())
        val status = note("")
        val bar = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false; max = 100
        }
        val refresh = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            background = rounded(BLUE, 22f)
        }
        refreshViews = Triple(status, bar, refresh)
        refresh.setOnClickListener {
            refreshing = true; refreshLine = ""; refreshPct = 0; paintRefresh()
            onRefreshEdits({ line ->
                refreshLine = line
                // "… 120 of 360": fill the bar
                Regex("(\\d+) of (\\d+)").find(line)?.let { m ->
                    val (a, b) = m.destructured
                    if (b.toInt() > 0) refreshPct = a.toInt() * 100 / b.toInt()
                }
                paintRefresh()
            }) { _ -> refreshing = false; paintRefresh() }
        }
        list.addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8f) })
        list.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(10f)))
        list.addView(refresh, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10f) })
        paintRefresh()
    }

    /** Sizes: Phone or Car picked on top, 1% steps, a reset button on each row. */
    private fun sizesPage() {
        card(choice(listOf("phone" to "📱  Phone", "car" to "🚗  Car"), if (sizesCar) "car" else "phone") {
            sizesCar = it == "car"; rebuild()
        })
        list.addView(note("Drag or tap − / + (1% each). 100% is the normal size. Road name height moves the name up or down. Changes show on the map right away."))
        val car = sizesCar
        val rows = SizeItem.entries.filter { car || !it.carOnly }.map { sizeRow(it, car) }
        card(*rows.map { it.view }.toTypedArray())
        list.addView(TextView(context).apply {
            text = if (car) "↺  Reset car sizes" else "↺  Reset phone sizes"
            textSize = 15f; setTextColor(0xFF8FB8FF.toInt())
            setPadding(dp(4f), dp(12f), 0, dp(4f))
            setOnClickListener { settings.resetSizes(car); rows.forEach { it.refresh() } }
        })
    }

    /** Camera spot whose buttons are open on the Saved cameras page. */
    private var openCamera: Long? = null

    /** Saved cameras: newest first; tap one for its buttons. Kept on this phone only. */
    private fun backupPage() {
        card(
            line("Export", 16f, Color.WHITE),
            line("Saves all your settings in a file on your phone: every switch, size, zoom and map look, your TomTom key and your saved cameras.", 14f, GREY),
            buttons(smallButton("Export settings", BLUE) { onExport() }),
        )
        list.addView(note("⚠  Your TomTom key is in the file. Don't share it with anyone."))
        card(
            line("Import", 16f, Color.WHITE),
            line("Pick a file you exported. All settings become the same as in the file. Cameras saved here stay.", 14f, GREY),
            buttons(smallButton("Import settings", BUTTON) { onImport() }),
        )
        list.addView(note("The map isn't in the file. On a new phone you download it again."))
    }

    private fun camerasPage() {
        val spots = CameraSpots.all(context)
        if (spots.isEmpty()) {
            list.addView(note("No cameras yet. While driving, tap 📷 Add camera on the black page (Android Auto)."))
            return
        }
        list.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(note("On this phone only. Newest first."), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(smallButton("Share all", 0xFF2E3843.toInt()) {
                CameraSpots.share(context, spots.joinToString("\n\n") { it.shareText() })
            })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        for (s in spots) list.addView(cameraCard(s), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(8f) })
    }

    private fun cameraCard(s: CameraSpot): View {
        val open = openCamera == s.id
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = rounded(CARD, 14f)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = s.type.emoji; textSize = 17f; gravity = Gravity.CENTER
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((s.type.color and 0x00FFFFFF) or 0x44000000) }
                }, LinearLayout.LayoutParams(dp(38f), dp(38f)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12f), 0, dp(8f), 0)
                    addView(TextView(context).apply { text = s.type.label; textSize = 16f; setTextColor(Color.WHITE) })
                    addView(TextView(context).apply { text = s.whereText(); textSize = 13f; setTextColor(GREY) })
                    addView(TextView(context).apply { text = s.timeText(); textSize = 13f; setTextColor(GREY) })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(context).apply { text = if (open) "˄" else "˅"; textSize = 20f; setTextColor(GREY) })
            })
            if (open) {
                fun row(vararg b: View) = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    b.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(6f) }) }
                }
                val lp = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) } }
                addView(row(
                    smallButton("Open in Vespucci", BLUE) {
                        if (!CameraSpots.openInVespucci(context, s))
                            android.widget.Toast.makeText(context, "Vespucci is not installed", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    smallButton("Open in OSM", BLUE) { CameraSpots.openInOsm(context, s) },
                ), lp().apply { topMargin = dp(12f) })
                addView(row(
                    smallButton("Share", 0xFF2E3843.toInt()) { CameraSpots.share(context, s.shareText()) },
                    smallButton("Change type", 0xFF2E3843.toInt()) { pickType(s) },
                    smallButton("Delete", 0xFF4A1F1F.toInt(), 0xFFF09595.toInt()) { confirmDelete(s) },
                ), lp())
            }
            setOnClickListener { openCamera = if (open) null else s.id; rebuild() }
        }
    }

    private fun smallButton(label: String, color: Int, textColor: Int = Color.WHITE, onTap: () -> Unit) = TextView(context).apply {
        text = label; textSize = 13f; setTextColor(textColor); gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(8f), dp(10f), dp(8f), dp(10f)); maxLines = 1
        background = rounded(color, 10f)
        setOnClickListener { onTap() }
    }

    private fun dialog() = android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun pickType(s: CameraSpot) {
        val types = listOf(CameraType.SPEED, CameraType.PHONE_BELT, CameraType.RED_LIGHT)
        dialog().setTitle("What camera?")
            .setItems(types.map { "${it.emoji}  ${it.label}" }.toTypedArray()) { _, i -> CameraSpots.setType(context, s.id, types[i]); rebuild() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmDelete(s: CameraSpot) {
        dialog().setTitle("Delete this camera?")
            .setMessage("${s.type.label}\n${s.whereText()}\n${s.timeText()}")
            .setPositiveButton("Delete") { _, _ -> CameraSpots.delete(context, s.id); openCamera = null; rebuild() }
            .setNegativeButton("Cancel", null).show()
    }

    /** Rows grouped on one rounded card. */
    private fun card(vararg rows: View) {
        list.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            background = rounded(CARD, 14f)
            rows.forEach { addView(it) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(4f); bottomMargin = dp(6f) })
    }

    private fun rounded(color: Int, r: Float) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(color) }

    private companion object {
        const val BG = 0xFF101216.toInt()
        const val CARD = 0xFF1C1F25.toInt()
        const val GREY = 0xFF9AA4AD.toInt()
        const val BLUE = 0xFF1E6FD9.toInt()
        const val ORANGE = 0xFFF2A33A.toInt()
        const val GREEN = 0xFF2ECC71.toInt()
        const val RED = 0xFFFF7B7B.toInt()
        const val BUTTON = 0xFF2A2F38.toInt()
        const val ADD_KEY = "Free · add your key"
    }

    private class SizeRow(val view: View, val refresh: () -> Unit)

    private fun sizeRow(item: SizeItem, car: Boolean): SizeRow {
        val pct = TextView(context).apply {
            textSize = 14f; setTextColor(0xFF8FB8FF.toInt()); gravity = Gravity.END
        }
        val reset = TextView(context).apply {
            text = "↺"; textSize = 16f; gravity = Gravity.CENTER
        }
        val bar = SeekBar(context).apply { max = item.max - item.min }
        fun button(label: String) = TextView(context).apply {
            text = label; textSize = 18f; setTextColor(0xFFDDE1E6.toInt()); gravity = Gravity.CENTER
            // A 30 dp circle in a 44 dp touch area, so quick taps don't miss it.
            background = android.graphics.drawable.InsetDrawable(
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF222A33.toInt()) }, dp(7f))
        }
        val minus = button("−"); val plus = button("+")

        fun show(v: Int) {
            pct.text = item.format(v)
            if (bar.progress != v - item.min) bar.progress = v - item.min
            val changed = v != item.def
            reset.setTextColor(if (changed) 0xFF8FB8FF.toInt() else 0xFF5A6370.toInt())
            reset.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setStroke(dp(1f), if (changed) 0xFF1E6FD9.toInt() else 0xFF2E3843.toInt())
            }
        }
        fun set(v: Int) {
            val c = v.coerceIn(item.min, item.max)
            settings.setSize(item, car, c); show(c)   // the maps listen for it (DriveView.sizeChanged)
        }
        show(settings.size(item, car))
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) set(p + item.min) }
            override fun onStartTrackingTouch(sb: SeekBar) = Unit
            override fun onStopTrackingTouch(sb: SeekBar) = Unit
        })
        minus.setOnClickListener { set(settings.size(item, car) - 1) }
        plus.setOnClickListener { set(settings.size(item, car) + 1) }
        reset.setOnClickListener { set(item.def) }

        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8f), 0, dp(6f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply { text = item.label; textSize = 16f; setTextColor(Color.WHITE) },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(pct, LinearLayout.LayoutParams(dp(52f), LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10f) })
                addView(reset, LinearLayout.LayoutParams(dp(32f), dp(32f)))
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(minus, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { leftMargin = -dp(7f) })
                addView(bar, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(plus, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { rightMargin = -dp(7f) })
            })
        }
        return SizeRow(view) { show(settings.size(item, car)) }
    }

    /** Row of buttons where one is picked. */
    private fun choice(options: List<Pair<String, String>>, current: String, set: (String) -> Unit): View {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4f), 0, dp(8f)) }
        val views = ArrayList<TextView>()
        fun paint(sel: String) = options.forEachIndexed { i, (key, _) ->
            val on = key == sel
            views[i].setTextColor(if (on) Color.WHITE else 0xFFB4B2A9.toInt())
            views[i].background = GradientDrawable().apply {
                cornerRadius = dp(16f).toFloat()
                setColor(if (on) 0xFF1E6FD9.toInt() else 0x00000000)
                setStroke(dp(1f), if (on) 0xFF1E6FD9.toInt() else 0x55FFFFFF)
            }
        }
        options.forEachIndexed { i, (key, label) ->
            val v = TextView(context).apply {
                text = label; textSize = 14f; gravity = Gravity.CENTER
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                setOnClickListener { set(key); paint(key); onChange() }
            }
            views.add(v)
            row.addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { if (i > 0) leftMargin = dp(8f) })
        }
        paint(current)
        return row
    }

    private fun note(text: String) = TextView(context).apply {
        this.text = text
        setTextColor(0xFF9AA4AD.toInt()); textSize = 13f
        setPadding(0, dp(2f), 0, dp(4f))
    }

    private fun title(text: String, size: Float = 13f, top: Float = 16f) = TextView(context).apply {
        this.text = if (size < 15) text.uppercase() else text
        textSize = size
        setTextColor(if (size < 15) 0xFF6FA8F5.toInt() else Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = if (size < 15) 0.08f else 0f
        setPadding(0, dp(top), 0, dp(6f))
    }

    /** "Countries" field: tap to open a list with a tick box per country (several can be picked). */
    private fun countriesDropdown(): View {
        val picked = MapUpdates.countries(context).toMutableSet()
        fun summary() = MapUpdates.COUNTRIES.filterKeys { it in picked }.values
            .joinToString(", ") { if (it == "United Arab Emirates") "UAE" else it }.ifEmpty { "None" }
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(context).apply {
            text = "Countries"; textSize = 13f; setTextColor(0xFF9AA4AD.toInt()); setPadding(0, dp(4f), 0, dp(4f))
        })
        val arrow = TextView(context).apply { text = "▾"; textSize = 18f; setTextColor(0xFF9AA4AD.toInt()) }
        val value = TextView(context).apply { text = summary(); textSize = 15f; setTextColor(Color.WHITE) }
        val fieldBg = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(0xFF0F141A.toInt()); setStroke(dp(1f), 0xFF3A4250.toInt()) }
        val field = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f)); background = fieldBg
            addView(value, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(arrow)
        }
        val menu = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            setPadding(0, dp(4f), 0, dp(4f))
            background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(0xFF1F2630.toInt()); setStroke(dp(1f), 0xFF3A4250.toInt()) }
        }
        for ((code, name) in MapUpdates.COUNTRIES) {
            menu.addView(android.widget.CheckBox(context).apply {
                text = name; textSize = 15f; setTextColor(Color.WHITE)
                buttonTintList = android.content.res.ColorStateList.valueOf(0xFF2F6FD6.toInt())
                isChecked = code in picked
                setPadding(dp(8f), dp(6f), 0, dp(6f))
                setOnCheckedChangeListener { _, on ->
                    if (on) picked += code else picked -= code
                    value.text = summary()
                    val list = MapUpdates.COUNTRIES.keys.filter { it in picked }
                    Thread {
                        MapUpdates.setCountries(context, list)
                        menuButton.post { onUpdatesChanged() }
                    }.start()
                }
            })
        }
        fun open(show: Boolean) {
            menu.visibility = if (show) View.VISIBLE else View.GONE
            arrow.text = if (show) "▴" else "▾"
            fieldBg.setStroke(dp(1f), if (show) 0xFF2F6FD6.toInt() else 0xFF3A4250.toInt())
        }
        field.setOnClickListener { open(menu.visibility != View.VISIBLE) }
        list.setOnClickListener { open(false) }          // tap anywhere else on the page closes it
        box.addView(field)
        box.addView(menu, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(6f) })
        return box
    }

    /** Sign icon + name + "Map" and "Alert" chips (lit when on). */
    private fun signRow(kind: HazardKind): View {
        val canAlert = kind.rangeM > 0
        fun chip(label: String) = TextView(context).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        }
        val map = chip("Map"); val alert = chip("Alert")
        fun paint() {
            val m = settings.shows(kind); val a = canAlert && m && settings.alertSwitch(kind)
            map.setTextColor(if (m) Color.WHITE else GREY); map.background = rounded(if (m) BLUE else 0xFF2B2E35.toInt(), 12f)
            alert.setTextColor(if (a) Color.WHITE else GREY); alert.background = rounded(if (a) BLUE else 0xFF2B2E35.toInt(), 12f)
            alert.alpha = if (canAlert && m) 1f else 0.4f
        }
        paint()
        map.setOnClickListener { settings.setShows(kind, !settings.shows(kind)); paint(); onChange() }
        alert.setOnClickListener {
            if (canAlert && settings.shows(kind)) { settings.setAlert(kind, !settings.alertSwitch(kind)); paint(); onChange() }
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7f), 0, dp(7f))
            val bmp = iconCache.getOrPut(kind) { HazardIcons.draw(kind, dp(30f)) }
            addView(ImageView(context).apply { setImageBitmap(bmp) }, LinearLayout.LayoutParams(dp(30f), dp(30f)))
            addView(TextView(context).apply {
                text = kind.label; textSize = 15f; setTextColor(Color.WHITE)
                setPadding(dp(12f), 0, dp(4f), 0)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(map)
            // No alert for this kind: keep the chip's room so "Map" lines up with the rows above.
            if (!canAlert) alert.visibility = View.INVISIBLE
            addView(alert, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6f) })
        }
    }

    private fun row(kind: HazardKind?, emoji: String?, label: String, on: Boolean, set: (Boolean) -> Unit): View {
        val sw = Switch(context).apply { isChecked = on }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6f), 0, dp(6f))
            if (kind != null) {
                val bmp = iconCache.getOrPut(kind) { HazardIcons.draw(kind, dp(30f)) }
                addView(ImageView(context).apply { setImageBitmap(bmp) }, LinearLayout.LayoutParams(dp(30f), dp(30f)))
            } else {
                addView(TextView(context).apply { text = emoji; textSize = 20f; gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(dp(30f), dp(30f)))
            }
            addView(TextView(context).apply {
                text = label; textSize = 16f; setTextColor(Color.WHITE)
                setPadding(dp(14f), 0, dp(8f), 0)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(sw)
            sw.setOnCheckedChangeListener { _, v -> set(v); onChange() }
            setOnClickListener { sw.toggle() }
        }
    }
}
