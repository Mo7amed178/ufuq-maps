package com.mj.osmdrive

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Map looks (Settings > Map > Map look). Colours only: same map file and layers for every look.
 * Rule: no road colour close to the traffic colours (green, orange, red), so traffic always reads.
 */
enum class MapTheme(
    val label: String,
    /** Light map: traffic lines and the arrow get a dark edge. */
    val light: Boolean,
    val bg: String, val park: String, val water: String,
    val building: String, val buildingEdge: String, val building3d: String,
    /** Edge of motorway/trunk/primary/secondary, and of the smaller roads. */
    val casingMain: String, val casingMinor: String,
    /** Road fill: motorway/trunk, primary, secondary/tertiary, the rest. */
    val roadTop: String, val roadPrimary: String, val roadSecondary: String, val roadOther: String,
    val roadName: String, val nameHalo: String, val place: String, val placeHalo: String,
) {
    NIGHT("Night", false,
        bg = "#1b1f24", park = "#1f2d22", water = "#0f2a3d",
        building = "#262b31", buildingEdge = "#30363d", building3d = "#2f3742",
        casingMain = "#0d0f12", casingMinor = "#0d0f12",
        roadTop = "#cfd4da", roadPrimary = "#a9b1ba", roadSecondary = "#848d97", roadOther = "#5c646d",
        roadName = "#e6e6e6", nameHalo = "#000000", place = "#ffffff", placeHalo = "#000000"),
    DAY("Day", true,
        bg = "#eef0f2", park = "#cfe8c9", water = "#a9d3f0",
        building = "#dcdfe3", buildingEdge = "#c9ced4", building3d = "#d3d7dc",
        casingMain = "#8d949c", casingMinor = "#c9ced4",
        roadTop = "#ffffff", roadPrimary = "#ffffff", roadSecondary = "#ffffff", roadOther = "#ffffff",
        roadName = "#33383e", nameHalo = "#ffffff", place = "#1f2328", placeHalo = "#ffffff"),
    NAVY("Navy night", false,
        bg = "#0f1a2b", park = "#14302a", water = "#0a2f52",
        building = "#1a2740", buildingEdge = "#22324f", building3d = "#22324f",
        casingMain = "#05080f", casingMinor = "#05080f",
        roadTop = "#8fb3e8", roadPrimary = "#6f8fc0", roadSecondary = "#4d6790", roadOther = "#3c5277",
        roadName = "#d6e4ff", nameHalo = "#05080f", place = "#ffffff", placeHalo = "#05080f"),
    CONTRAST("High contrast", false,
        bg = "#000000", park = "#0b2410", water = "#002a4a",
        building = "#161616", buildingEdge = "#2a2a2a", building3d = "#1e1e1e",
        casingMain = "#000000", casingMinor = "#000000",
        roadTop = "#ffffff", roadPrimary = "#e0e0e0", roadSecondary = "#b0b0b0", roadOther = "#8a8a8a",
        roadName = "#ffffff", nameHalo = "#000000", place = "#ffffff", placeHalo = "#000000");

    companion object {
        /** "Map look" value meaning: Day in daylight, the chosen night look otherwise. */
        const val AUTO = "AUTO"
        val nights = listOf(NIGHT, NAVY, CONTRAST)
        fun of(name: String?, fallback: MapTheme = NIGHT) = entries.firstOrNull { it.name == name } ?: fallback
    }
}

/**
 * Sunrise and sunset worked out on the phone (NOAA formula), from the position and date only:
 * nothing is sent anywhere.
 */
object SunTimes {
    /** true between sunrise and sunset at [lat]/[lon] at [timeMs]. */
    fun isDay(lat: Double, lon: Double, timeMs: Long = System.currentTimeMillis()): Boolean {
        val days = timeMs / 86_400_000.0            // days since 1970-01-01 UTC
        val dayStart = floor(days)
        val n = dayStart + 2440587.5 + 0.5 - 2451545.0 + 0.0008   // days since J2000, at UTC noon
        val jStar = n - lon / 360.0
        val m = Math.toRadians((357.5291 + 0.98560028 * jStar) % 360)
        val c = 1.9148 * sin(m) + 0.02 * sin(2 * m) + 0.0003 * sin(3 * m)
        val lambda = Math.toRadians((Math.toDegrees(m) + c + 180 + 102.9372) % 360)
        val jTransit = 2451545.0 + jStar + 0.0053 * sin(m) - 0.0069 * sin(2 * lambda)
        val decl = asin(sin(lambda) * sin(Math.toRadians(23.4397)))
        val phi = Math.toRadians(lat)
        val cosW = (sin(Math.toRadians(-0.833)) - sin(phi) * sin(decl)) / (cos(phi) * cos(decl))
        if (cosW <= -1) return true                  // sun never sets
        if (cosW >= 1) return false                  // sun never rises
        val w = Math.toDegrees(acos(cosW)) / 360.0
        val toMs = { j: Double -> ((j - 2440587.5) * 86_400_000.0).toLong() }
        val rise = toMs(jTransit - w); val set = toMs(jTransit + w)
        return timeMs in rise until set
    }
}
