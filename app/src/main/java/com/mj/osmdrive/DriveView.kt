package com.mj.osmdrive

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.widget.FrameLayout
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import java.io.File
import kotlin.math.roundToInt

/**
 * The driving screen itself - map, traffic, signs, alerts, camera and the overlay (DriveHud).
 * Used twice: on the phone (MainActivity) and on the car screen (CarSurface).
 * Settings come from the phone and are applied live in both.
 */
class DriveView(
    private val context: Context,
    root: FrameLayout,
    val mapView: MapView,
    isCar: Boolean,
    /** true when the camera stopped following (show a re-center button). */
    private val onFollowingChanged: (dismissed: Boolean) -> Unit = {},
    /** Called with a line about the map file (or why it's missing). */
    private val onMapStatus: (String, missing: Boolean) -> Unit = { _, _ -> },
    /** Car: is the car in night mode (its lights)? Used by the Auto map look. */
    private val carIsDark: (() -> Boolean)? = null,
) {
    /** Car: the map is drawn 1.5x bigger (CarSurface), but the overlay stays compact like the design. */
    private val hudContext: Context = if (!isCar) context else context.createConfigurationContext(
        android.content.res.Configuration(context.resources.configuration).apply { densityDpi = (densityDpi / 1.5f).toInt() })
    /** The next speed limit, standing on your road where it starts (first: everything else stays on top of it). */
    private val speedPost = SpeedPost(hudContext, root)
    private val speedChanges = SpeedChangeTracker()
    /** Car: name plates on the next streets joining your road (added before the HUD, which stays on top). */
    private val streetSigns: StreetSigns? = if (isCar) StreetSigns(hudContext, root) else null
    private val fuelSigns: FuelSigns? = if (isCar) FuelSigns(hudContext, root) else null
    /** Car: small tiles for the fuel stations coming up on your road (10 km, 5 km, 1 km). */
    private val fuelTiles: FuelTiles? = if (isCar) FuelTiles(hudContext, root) else null
    val hud = DriveHud(hudContext, root, showZoomButtons = !isCar, car = isCar)
    private val isCar = isCar
    val settings = Settings(context)
    var map: MapLibreMap? = null
        private set
    private var camera: DriveCamera? = null
    private var alerts: HazardAlerts? = null
    private var traffic: TrafficOnRoads? = null
    private var incidents: Incidents? = null
    private var fuel: FuelStations? = null
    private var look: MapLook? = null
    private var heading: Double? = null
    private val locationListener: (Location) -> Unit = { onLocation(it) }
    private var listening = false
    /** The screen is gone: the map must not be touched any more (work posted earlier can still arrive). */
    private var destroyed = false

    /** Settings changed on the phone -> apply here too (also on the car screen). */
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && Settings.isSizeKey(key)) {
            if (Settings.isSizeKey(key, isCar)) sizeChanged(slow = key.endsWith("_${SizeItem.SIGNS.name}") || key.endsWith("_${SizeItem.ARROW.name}"))
        } else mapView.post { if (!destroyed) applySettings() }
    }

    private var sizesWaiting = false
    private val applyNewSizes = Runnable {
        sizesWaiting = false
        if (!destroyed) { applySizes(); look?.applySignSize() }
    }

    /**
     * Settings > Sizes changed: only the sizes, not every setting (that held up the − / + buttons).
     * Quick taps and drags share one update with the latest size; [slow] ones (the map redraws its
     * signs or the marker) come at most every 120 ms.
     */
    private fun sizeChanged(slow: Boolean) {
        if (sizesWaiting) return
        sizesWaiting = true
        mapView.postDelayed(applyNewSizes, if (slow) 120L else 0L)
    }

    init {
        // No other map open: a map that finished downloading goes in use now (the app may have been
        // running in the background since, so this isn't always a fresh start).
        if (openMaps++ == 0) MapDownload.useNew(context)
        if (isCar) carOpen = true
        hud.zoomIn.setOnClickListener { zoom(+1) }
        hud.zoomOut.setOnClickListener { zoom(-1) }
        // Fuel tiles sit under the traffic card and follow it as it moves.
        fuelTiles?.let { t -> hud.onTrafficCardMoved { t.setTrafficCard(hud.trafficCard()) } }
        context.getSharedPreferences("drive", Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isCompassEnabled = false   // map always turns with you
            m.uiSettings.isAttributionEnabled = !isCar
            m.uiSettings.isLogoEnabled = !isCar
            m.cameraPosition = CameraPosition.Builder().target(LatLng(24.7136, 46.6753)).zoom(11.0).build()
            m.setStyle(Style.Builder().fromJson(buildStyleJson())) { style -> onStyleLoaded(style) }
        }
    }

    /** Reads the style from res/raw and points it at the map file on the phone. */
    private fun buildStyleJson(): String {
        val mapFile = MapDownload.mapFile(context)
        val raw = context.resources.openRawResource(R.raw.drive_style).bufferedReader().use { it.readText() }
        return if (mapFile != null) {
            onMapStatus("Map: ${mapFile.name} (${mapFile.length() / 1_000_000} MB)", false)
            raw.replace("{{PMTILES_URL}}", "pmtiles://file://${mapFile.absolutePath}")
        } else {
            onMapStatus("", true)            // the phone shows the Welcome page
            """{"version":8,"sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"#1b1f24"}}]}"""
        }
    }

    private fun onStyleLoaded(style: Style) {
        val iconPx = (64 * context.resources.displayMetrics.density).roundToInt()
        HazardKind.entries.forEach { style.addImage(it.image, HazardIcons.pin(it, iconPx)) }
        val m = map ?: return
        traffic = TrafficOnRoads(m, style, { settings.tomtomKey })
        incidents = Incidents(m, style, { settings.tomtomKey }, isShown = { settings.shows(it) }) { hud.showInfo(it.kind, it.title, it.text) }
        fuel = FuelStations(context, m, style, { settings.tomtomKey }, lang = { settings.names }) { lastShown?.let { updateFuelSigns(it, fuelRoad, null, force = true) } }
        look = MapLook(context, style, settings, car = isCar)
        updatePaused()
        applySettings()
        loadEdits()
        m.addOnCameraIdleListener { look?.findRedLights() }     // also while looking around the map
        if (style.getLayer("hazard-icons-minor") != null) {
            alerts = HazardAlerts(style, incidents = {
                incidents?.current ?: emptyList()
            }, isShown = { settings.alerts(it) },
                roadsAround = { p ->
                    // ~45 m around the point, whatever the zoom: measured on screen, in screen pixels.
                    val c = LatLng(p.latitude(), p.longitude())
                    val e = LatLng(p.latitude(), p.longitude() + 45.0 / (111_320.0 * Math.cos(Math.toRadians(p.latitude()))))
                    val a = m.projection.toScreenLocation(c); val b = m.projection.toScreenLocation(e)
                    val px = Math.hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()).toFloat().coerceIn(20f, 600f)
                    RoadInfo.roadsNear(m, LatLng(p.latitude(), p.longitude()), px).flatMap { RoadInfo.lines(it) }
                },
            ) { hud.showAlert(it) }
        }
        styleReady?.invoke(style)
    }

    /** Set by the owner; called once the style is ready (MainActivity asks for permission there). */
    var styleReady: ((Style) -> Unit)? = null

    private var shownKey = ""

    /** Applies everything from Settings to the map. */
    fun applySettings() {
        RoadInfo.lang = settings.names
        applySizes()
        if (settings.tomtomKey != shownKey) {            // key added, changed or removed: start over with it
            shownKey = settings.tomtomKey
            traffic?.setEnabled(false); incidents?.setEnabled(false)
        }
        traffic?.setFull(settings.trafficFull)
        traffic?.setEnabled(settings.trafficOn)
        incidents?.setEnabled(settings.incidentsOn)
        incidents?.draw()
        fuel?.setEnabled(settings.shows(HazardKind.FUEL))
        if (!settings.speedChanges) { speedChanges.clear(); speedPost.set(null); hud.showLimitDrop(null) }
        if (!settings.fuelTiles) fuelTiles?.hide()   // off: gone right away, not at the next check
        look?.apply()
        applyTheme()
        camera?.settingsChanged()
    }


    // ---------------- map look (Settings > Map > Map look) ----------------

    private var theme: MapTheme? = null
    private var themeCheckedAt = 0L
    /** The map look now shown is a light one (phone: dark status bar icons over it). */
    val mapIsLight get() = theme?.light == true
    var onThemeChanged: () -> Unit = {}
    /** Last known position, for sunrise/sunset (starts at Riyadh until the first GPS fix). */
    private var sunLat = 24.7136
    private var sunLon = 46.6753

    /** The look to show now: the picked one, or with Auto Day in daylight and the night look otherwise. */
    private fun wantedTheme(): MapTheme {
        val pick = settings.mapLook(isCar)
        if (pick != MapTheme.AUTO) return MapTheme.of(pick)
        val day = carIsDark?.let { !it() } ?: SunTimes.isDay(sunLat, sunLon)
        return if (day) settings.autoDay(isCar) else settings.autoNight(isCar)
    }

    /** Colours the map and the arrow for the wanted look; does nothing if it's already shown. */
    fun applyTheme() {
        themeCheckedAt = System.currentTimeMillis()
        val t = wantedTheme()
        look?.applyTheme(t)
        if (t == theme) return
        val lightChanged = theme?.light != t.light
        theme = t
        onThemeChanged()
        val m = map ?: return
        // New arrow colours reset the camera spacing: put the arrow back low on the screen
        // (car: Android Auto goes dark in tunnels and under bridges, then light again).
        if (lightChanged && m.locationComponent.isLocationComponentActivated) {
            restyleMarker(m)
        }
    }

    /** Blue arrow on your position; the driving camera follows it. Needs location permission. */
    @SuppressLint("MissingPermission")
    fun startDriving(style: Style) {
        val m = map ?: return
        if (destroyed) return
        // The map crashes when the arrow is put on a style that is still loading: wait for it.
        if (!style.isFullyLoaded) { m.getStyle { startDriving(it) }; return }
        val location = m.locationComponent
        location.activateLocationComponent(
            LocationComponentActivationOptions.builder(context, style)
                .useDefaultLocationEngine(false)
                .locationComponentOptions(arrowOptions().also { appliedArrowScale = arrowScale; appliedShape = shape })
                .build()
        )
        location.isLocationComponentEnabled = true
        marker?.stop()
        marker = MarkerLayer(style, context.resources.displayMetrics.density)
        path.reset()
        showMarker(m)
        camera?.stop()
        camera = DriveCamera(location, settings, arrowLow = if (isCar) 0.54 else 0.58, car = isCar) { following = !it; reportCamera() }
            .also { cam -> cam.setSides(sideLeft, sideRight); mapView.post { startCamera(cam) } }
        if (!listening) { LocationHub.add(context, locationListener); listening = true }
        // Street signs stand on their corners, so they move with every frame of the map.
        if (streetSigns != null && !signsFollowMap) {
            signsFollowMap = true
            m.addOnCameraMoveListener { placeSpeedPost(m); streetSigns.place(m, busyOnRoad()); placeFuelSigns(m) }
        } else if (streetSigns == null && !signsFollowMap) {
            signsFollowMap = true
            m.addOnCameraMoveListener { placeSpeedPost(m) }
        }
        if (!arrowHudFollowsMap) {
            arrowHudFollowsMap = true
            m.addOnCameraMoveListener { if (!following) { placeArrowHud(m); showMarker(m) } }   // panned: name stays under the arrow
        }
    }
    /** Runs a moment after [startDriving]: only when that camera is still in use and the map has finished loading. */
    private fun startCamera(cam: DriveCamera) {
        if (destroyed) return
        map?.getStyle { if (!destroyed && camera === cam) cam.start(mapView.height) }
    }
    private var signsFollowMap = false
    private var arrowHudFollowsMap = false
    private var following = true
    private var sideLeft = 0
    private var sideRight = 0

    /** Car: the part of the screen Android Auto leaves for the map (split screen makes it narrower). */
    fun setVisibleSides(left: Int, right: Int) {
        sideLeft = left; sideRight = right
        camera?.setSides(left, right)
        map?.let { placeArrowHud(it) }
    }
    private var lastShown: Location? = null

    /**
     * Road name under the arrow. While the map follows you the arrow always sits at the same
     * spot (the camera's focus point), so pin the name there: placing it from each GPS fix made it
     * jump ahead of the arrow every second while the map slid after it.
     */
    private fun placeArrowHud(m: MapLibreMap) {
        // Measured on screen (tilted map): phone ~26 dp, car ~19 dp in the car's text size.
        val sizeK = settings.size(SizeItem.ARROW, isCar) / 100f
        val arrowHalfPx = if (shape != MarkerShape.ARROW) MarkerLayer.bottomDp(shape, sizeK) * context.resources.displayMetrics.density
                          else sizeK * if (isCar) ARROW_HALF_CAR_DP * hudContext.resources.displayMetrics.density
                               else ARROW_HALF_DP * context.resources.displayMetrics.density
        val pad = m.cameraPosition.padding
        val padTop = pad?.getOrNull(1) ?: 0.0
        if (following && padTop > 0) {
            val l = pad?.getOrNull(0) ?: 0.0; val r = pad?.getOrNull(2) ?: 0.0
            hud.setArrowPosition(((mapView.width + l - r) / 2).toFloat(), ((mapView.height + padTop) / 2).toFloat(), arrowHalfPx)
        } else {
            val loc = lastShown ?: return
            val p = m.projection.toScreenLocation(markerAt ?: LatLng(loc.latitude, loc.longitude))
            hud.setArrowPosition(p.x, p.y, arrowHalfPx)
        }
    }

    fun recenter() = camera?.recenter()

    /** Stop following (the map can be moved freely). */
    fun recenterOff() { camera?.let { if (it.following) it.pause() } }

    /** Owner's Re-center button: shown when the map moved. */
    private fun reportCamera() = onFollowingChanged(!following)

    /**
     * + / −: phone: changes the driving zoom (saved). Car: changes the car's own zoom (saved).
     * While you look around: just zooms the map.
     */
    fun zoom(dir: Int) {
        val cam = camera
        if (cam != null && cam.following && isCar) cam.zoomByHand(dir * 0.5, 200L)
        else if (cam != null && cam.following) cam.zoomStep(dir)
        else map?.animateCamera(CameraUpdateFactory.zoomBy(dir * 0.5), 300)
    }

    /** Car pan mode: stop following and move the map. */
    fun pan(dx: Float, dy: Float) {
        camera?.let { if (it.following) it.pause() }
        map?.scrollBy(-dx, -dy, 0)
    }

    /** Pinch on touch car screens: the map follows your fingers right away (car zoom, saved). */
    fun scale(factor: Float) {
        if (factor <= 0f) return
        val delta = Math.log(factor.toDouble()) / Math.log(2.0)
        val cam = camera
        if (cam != null && cam.following) cam.zoomByHand(delta, 0L)
        else map?.moveCamera(CameraUpdateFactory.zoomBy(delta))
    }

    // ---------------- every GPS fix (real or simulated) ----------------

    private val steady = SteadyPosition()
    private var lastRoad: org.maplibre.geojson.Feature? = null

    /** Phone: true while the black car page covers the map. No road work then (smoother car screen). */
    var asleep = false
        set(v) { field = v; updatePaused() }
    /** The app (or the car screen) is in front. */
    private var inFront = true
    private fun updatePaused() { if (asleep) hud.showLimitDrop(null); traffic?.paused = asleep; incidents?.paused = asleep || !inFront }

    private fun onLocation(raw: Location) {
        val m = map ?: return
        sunLat = raw.latitude; sunLon = raw.longitude
        if (asleep) return
        if (System.currentTimeMillis() - themeCheckedAt > 30_000) applyTheme()
        val rawKmh = if (raw.hasSpeed()) (raw.speed * 3.6f).roundToInt() else 0
        if (raw.hasBearing() && rawKmh > 5) heading = raw.bearing.toDouble()
        // Car: stick to the road we're on, never the other side of a divided road. Phone: as before.
        // (If no road runs your way, e.g. wrong way down a one-way, fall back to the nearest road.)
        // A 3D marker on the phone keeps to the road too: a car beside the road looks wrong.
        val onRoad = isCar || shape != MarkerShape.ARROW
        val road = if (onRoad) (RoadInfo.roadForArrow(m, raw.latitude, raw.longitude, heading, lastRoad).also { lastRoad = it }
                               ?: RoadInfo.roadUnder(m, raw.latitude, raw.longitude, heading))
                   else RoadInfo.roadUnder(m, raw.latitude, raw.longitude, heading)
        // Still while stopped (no map spinning at red lights); in the car also pulled onto the road.
        val loc = steady.apply(raw, road, snap = onRoad)
        val kmh = if (loc.hasSpeed()) (loc.speed * 3.6f).roundToInt() else 0
        // All roads on screen, searched once for this fix (street signs, fuel stations and alerts use it).
        val onScreen = RoadInfo.roadsOnScreen(m)
        if (onRoad) moveMarker(m, loc, road, onScreen) else { path.reset(); markerAt = null; shownBearing = loc.bearing.toDouble(); m.locationComponent.forceLocationUpdate(loc) }
        camera?.onLocation(loc)
        showMarker(m)
        val limit = RoadInfo.maxspeed(road)
        updateSpeedChange(m, loc, road, onScreen, limit, kmh)
        streetSigns?.let { signs ->
            signs.set(if (settings.streetSigns) StreetsAhead.find(m, road, loc.latitude, loc.longitude, heading, onScreen = onScreen) else emptyList())
            signs.place(m, busyOnRoad())
        }
        updateFuelSigns(loc, road, onScreen)
        look?.findRedLights()
        alerts?.onLocation(loc, RoadInfo.sameRoadLines(m, road, heading, onScreen))
        lastShown = loc
        placeArrowHud(m)
        hud.setSpeed(kmh, limit)
        // Half the arrow's height on screen: the road name goes a fixed gap below its bottom edge.
        // Measured on screen (tilted map): phone ~26 dp, car ~19 dp in the car's text size.
        hud.setRoadName(RoadInfo.name(road))
        LocationHub.roadName = RoadInfo.name(road)       // for "Add camera" on the black page
        updateTrafficAhead(loc)
    }

    // ---------------- the speed limit changes ahead (Settings > Map) ----------------

    private fun updateSpeedChange(m: MapLibreMap, loc: Location, road: org.maplibre.geojson.Feature?,
                                  onScreen: List<org.maplibre.geojson.Feature>, limit: Int?, kmh: Int) {
        if (!settings.speedChanges) return
        val s = speedChanges.update(SpeedAhead.find(road, onScreen, loc.latitude, loc.longitude, heading),
            limit, loc.latitude, loc.longitude, kmh, System.currentTimeMillis())
        val c = s.change
        hud.showLimitDrop(if (s.card) c?.to else null, c?.distanceM ?: 0.0, c != null && kmh > c.to)
        if (s.arrived) hud.limitChanged()
        speedPost.set(c)
        placeSpeedPost(m)
    }

    /** While the map follows you, the sign goes once the marker reaches it. */
    private fun placeSpeedPost(m: MapLibreMap) = speedPost.place(m, hud.busyRects(), if (following) hud.markerY else null)

    private fun busyOnRoad() = hud.busyRects() + listOfNotNull(speedPost.shown)

    // ---------------- the marker: arrow or 3D shape (Settings > Your marker) ----------------

    private val shape get() = settings.marker(isCar)
    private var appliedShape = MarkerShape.ARROW
    private var marker: MarkerLayer? = null
    private val path = MarkerPath()
    /** Direction the marker points in at the end of its move. */
    private var shownBearing = 0.0
    /** Where that is: a 3D shape is a little ahead of the GPS position. */
    private var markerAt: LatLng? = null

    /** Slides the marker to [loc] along the roads, its rear following its front (see [MarkerPath]). */
    private fun moveMarker(m: MapLibreMap, loc: Location, road: org.maplibre.geojson.Feature?, onScreen: List<org.maplibre.geojson.Feature>) {
        val speed = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
        val near = 0.004                                  // about 400 m: only the roads around you
        val roads = onScreen.flatMap { RoadInfo.lines(it) }.filter { line ->
            line.any { Math.abs(it.latitude() - loc.latitude) < near && Math.abs(it.longitude() - loc.longitude) < near }
        }.map { line -> line.map { MarkerPath.P(it.latitude(), it.longitude()) } }
        val move = path.next(loc.latitude, loc.longitude, if (speed > 0 && loc.hasBearing()) loc.bearing.toDouble() else null, speed,
            road != null, roads, MarkerLayer.tailM(shape, markerSize, m.cameraPosition.zoom, loc.latitude, speed),
            MarkerLayer.leadM(shape, markerSize, m.cameraPosition.zoom, loc.latitude, speed), android.os.SystemClock.elapsedRealtime())
        val end = System.currentTimeMillis() + move.ms    // MapLibre: be at the last spot by then
        shownBearing = move.poses.last().bearing
        markerAt = move.poses.last().let { LatLng(it.lat, it.lon) }
        m.locationComponent.forceLocationUpdate(move.poses.map { p ->
            Location(loc).apply { latitude = p.lat; longitude = p.lon; bearing = p.bearing.toFloat(); time = end }
        }, true)
    }

    private val markerSize get() = settings.size(SizeItem.ARROW, isCar) / 100f

    /** Draws the picked shape for the side it's seen from now. */
    private fun showMarker(m: MapLibreMap) {
        val cam = m.cameraPosition
        val turn = if (following) 0.0 else cam.bearing - shownBearing
        marker?.show(shape, settings.markerColor(isCar), theme?.light == true, markerSize, turn, if (following) DriveCamera.TILT else cam.tilt)
    }

    private fun restyleMarker(m: MapLibreMap) {
        appliedShape = shape
        showMarker(m)               // back to the arrow: its own picture first, the style below brings its size back
        m.locationComponent.applyStyle(arrowOptions())
        camera?.refreshPadding()
        marker?.restyled()
    }

    private var aheadAt = 0L
    /** Only used on [aheadWorker]. */
    private val aheadTracker = TrafficAheadTracker()
    private var odometerM = 0.0
    private var lastOdoLoc: Location? = null
    /** The traffic-ahead maths runs here, so the car map keeps moving smoothly meanwhile. */
    private val aheadWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var aheadBusy = false
    /** TomTom's lines, read from the map at most every [TT_READ_MS] (asking the map is main-thread work). */
    private var ttLines: List<TrafficOnRoads.TtLine>? = null
    private var ttReadAt = 0L

    private fun updateTrafficAhead(loc: Location) {
        val mode = settings.trafficAhead
        val h = heading
        lastOdoLoc?.let {
            val d = Geo.distance(it.latitude, it.longitude, loc.latitude, loc.longitude)
            if (d < 300) odometerM += d
        }
        lastOdoLoc = loc
        if (mode == "off" || !settings.trafficOn || h == null) {
            if (!aheadWorker.isShutdown) aheadWorker.execute { aheadTracker.reset() }
            hud.setTrafficAhead(null, mode); return
        }
        val now = System.currentTimeMillis()
        if (now - aheadAt < 1000 || aheadBusy || aheadWorker.isShutdown) return
        aheadAt = now
        if (now - ttReadAt >= TT_READ_MS) { ttReadAt = now; ttLines = traffic?.trafficLines() }
        val tt = ttLines
        val t = traffic
        val odo = odometerM
        val lat = loc.latitude; val lon = loc.longitude
        aheadBusy = true
        aheadWorker.execute {
            val a = try {
                aheadTracker.update(odo) { minM -> if (t == null || tt == null) null else t.ahead(tt, lat, lon, h, minM) }
            } catch (e: Exception) { null }
            mapView.post {
                aheadBusy = false
                // Settings may have changed meanwhile: only show it if traffic ahead is still on.
                val m2 = settings.trafficAhead
                hud.setTrafficAhead(if (m2 == "off" || !settings.trafficOn) null else a, m2)
            }
        }
    }

    // ---------------- map updates (everyone's OSM changes since the map file) ----------------

    private var editsLoadedAt = -1L

    fun loadEdits() {
        val f = MapUpdates.file(context)
        fuel?.reloadUpdates()
        val style = map?.style ?: return
        if (!f.exists() || f.lastModified() == editsLoadedAt) return
        editsLoadedAt = f.lastModified()
        style.getSourceAs<GeoJsonSource>("my-edits")?.setGeoJson(f.readText())
        // Hide the old version of changed and deleted things in the map file.
        val hidden = MapUpdates.hiddenFile(context).takeIf { it.exists() }?.let {
            try { org.json.JSONObject(it.readText()) } catch (e: Exception) { null }
        }
        look?.setHidden(hidden?.optJSONArray("nodes")?.toString() ?: "[]", hidden?.optJSONArray("ways")?.toString() ?: "[]")
    }

    private val editsCheck = object : Runnable {
        override fun run() { loadEdits(); mapView.postDelayed(this, 60_000) }
    }

    // ---------------- lifecycle ----------------

    fun onResume() { inFront = true; updatePaused(); mapView.post(editsCheck) }
    fun onPause() { inFront = false; updatePaused(); mapView.removeCallbacks(editsCheck) }

    fun destroy() {
        if (!destroyed) openMaps--
        destroyed = true
        if (isCar) carOpen = false
        context.getSharedPreferences("drive", Context.MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        if (listening) { LocationHub.remove(locationListener); listening = false }
        hud.showLimitDrop(null)                          // its pulse would run on
        alerts?.stop(); marker?.stop(); camera?.stop(); traffic?.stop(); incidents?.stop(); fuel?.stop()
        aheadWorker.shutdown()
    }

    /** The car map is already drawn 1.5x bigger (CarSurface), so the arrow needs less extra size there. */
    private val baseArrowScale get() = if (isCar) 2.0f else 1.0f
    /** Times the size picked in Settings > Sizes. */
    private val arrowScale get() = baseArrowScale * settings.size(SizeItem.ARROW, isCar) / 100f
    private var appliedArrowScale = 0f

    /** Settings > Sizes: alert card, road name (size, height), speed circle, street signs, arrow (map signs: MapLook). */
    private fun applySizes() {
        hud.setSizes(settings.size(SizeItem.ALERT, isCar), settings.size(SizeItem.ROAD_NAME, isCar),
            settings.size(SizeItem.ROAD_NAME_HEIGHT, isCar), settings.size(SizeItem.SPEED, isCar))
        streetSigns?.setScale(settings.size(SizeItem.STREET_SIGNS, true))
        speedPost.setScale(settings.size(SizeItem.SIGNS, isCar))
        fuelSigns?.setScale(settings.size(SizeItem.STREET_SIGNS, true))
        fuelTiles?.setScale(settings.size(SizeItem.STREET_SIGNS, true))
        val m = map ?: return
        val s = arrowScale
        if ((s != appliedArrowScale || shape != appliedShape) && m.locationComponent.isLocationComponentActivated) {
            appliedArrowScale = s
            restyleMarker(m)
        }
        showMarker(m)
        placeArrowHud(m)
        placeSpeedPost(m)
        streetSigns?.place(m, busyOnRoad())
        placeFuelSigns(m)
    }

    // ---------------- car: fuel stations ahead ----------------

    private var fuelCheckedAt = 0L
    private var fuelRoad: org.maplibre.geojson.Feature? = null

    /**
     * Car: red pins with names on the fuel stations beside your road ahead.
     * Looked for every 3 s (stations don't move); [force] right away (a name arrived).
     */
    private fun updateFuelSigns(loc: Location, road: org.maplibre.geojson.Feature?, onScreen: List<org.maplibre.geojson.Feature>?, force: Boolean = false) {
        val signs = fuelSigns ?: return
        val m = map ?: return
        fuelRoad = road
        val now = System.currentTimeMillis()
        if (!force && now - fuelCheckedAt < 3000) { fuelTiles?.tick(now); return }
        fuelCheckedAt = now
        val f = fuel
        val on = f != null && settings.shows(HazardKind.FUEL)
        signs.set(if (!on) emptyList()
            else f!!.ahead(StreetsAhead.pathAhead(m, road, loc.latitude, loc.longitude, heading, onScreen)))
        placeFuelSigns(m)
        fuelTiles?.let { t ->
            t.setTrafficCard(hud.trafficCard())
            t.update(if (!on || !settings.fuelTiles) emptyList() else f!!.upcoming(loc.latitude, loc.longitude, heading, road), now)
        }
    }

    private fun placeFuelSigns(m: MapLibreMap) {
        val signs = fuelSigns ?: return
        signs.place(m, busyOnRoad() + (streetSigns?.shown ?: emptyList()))
        fuel?.hidePins(signs.shownIds)
    }

    /** The see-through disc is only under the arrow, not under the 3D shapes. */
    private fun disc() = when {
        shape != MarkerShape.ARROW -> R.drawable.ic_marker_no_disc
        theme?.light == true -> R.drawable.ic_drive_arrow_shadow_day
        else -> R.drawable.ic_drive_arrow_shadow
    }

    private fun arrowOptions() = LocationComponentOptions.builder(context).accuracyAlpha(0f)
        // Waze-style arrow: big teal arrowhead on a soft see-through disc (no white circle).
        // Day look: dark outline and disc so the arrow shows on white roads.
        .gpsDrawable(if (theme?.light == true) R.drawable.ic_drive_arrow_day else R.drawable.ic_drive_arrow)
        .backgroundDrawable(disc()).backgroundDrawableStale(disc())
        .enableStaleState(false)
        .elevation(0f)
        .minZoomIconScale(arrowScale).maxZoomIconScale(arrowScale)
        .build()

    companion object {
        /** Maps open now, on the phone and in the car. */
        private var openMaps = 0
        /** The car screen has a map open now. */
        @Volatile var carOpen = false
            private set
        /** From the arrow's centre to the bottom of its shadow disc, as it looks on the tilted map. */
        private const val ARROW_HALF_DP = 26f
        private const val ARROW_HALF_CAR_DP = 24f
        /** How often TomTom's lines are read from the map for the traffic-ahead bar. */
        private const val TT_READ_MS = 2000L
    }
}
