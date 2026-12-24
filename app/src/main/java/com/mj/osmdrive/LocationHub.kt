package com.mj.osmdrive

import android.content.Context
import android.location.Location
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * One source of positions for the phone screen and the car screen together:
 * real GPS, or the test-drive simulator while it runs.
 */
object LocationHub {
    private val listeners = LinkedHashSet<(Location) -> Unit>()
    private var feed: LocationFeed? = null
    private var simulator: DriveSimulator? = null
    /** Name of the road you are on, from whichever screen is working out roads (car or phone). */
    @Volatile var roadName: String? = null
    /** Last direction of travel while moving (kept at red lights, where GPS has none). */
    var heading: Double? = null
        private set
    var last: Location? = null
        private set

    val simulating get() = simulator?.running == true

    fun add(context: Context, l: (Location) -> Unit) {
        listeners.add(l)
        last?.let(l)
        if (feed == null) feed = LocationFeed(context.applicationContext) { if (!simulating) emit(it) }.also { it.start() }
    }

    fun remove(l: (Location) -> Unit) {
        listeners.remove(l)
        if (listeners.isEmpty()) { feed?.stop(); feed = null; simulator?.stop(); simulator = null }
    }

    private fun emit(loc: Location) {
        last = loc
        if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 1.5f) heading = loc.bearing.toDouble()
        listeners.toList().forEach { it(loc) }
    }

    /** Starts a test drive on real roads (uses [map] to find them), or stops the running one. Returns a message. */
    fun toggleSimulation(map: MapLibreMap, kmh: Double, road: String?, startAt: LatLng? = null): String {
        simulator?.let { it.stop(); simulator = null; return "Test drive stopped" }
        val start = startAt ?: last?.let { LatLng(it.latitude, it.longitude) } ?: map.cameraPosition.target ?: return "No position yet"
        val sim = DriveSimulator(map, speedKmh = kmh) { emit(it) }
        return if (sim.start(start, road)) {
            simulator = sim
            "Test drive: ${kmh.toInt()} km/h on real roads"
        } else "No road near you to test-drive on"
    }
}
