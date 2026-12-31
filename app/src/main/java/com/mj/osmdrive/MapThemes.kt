package com.mj.osmdrive

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Map looks (Settings > Map > Map look). Colours only: same map file and layers for every look.
 * Rule: no road colour close to the traffic colours (yellow, red, dark red), so traffic always reads.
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
    /** Dirt roads: a dashed line. */
    val dirt: String,
    val roadName: String, val nameHalo: String, val place: String, val placeHalo: String,
) {
    NIGHT("Night", false,
        bg = "#1b1f24", park = "#1f2d22", water = "#0f2a3d",
        building = "#262b31", buildingEdge = "#30363d", building3d = "#2f3742",
        casingMain = "#0d0f12", casingMinor = "#0d0f12",
        roadTop = "#cfd4da", roadPrimary = "#a9b1ba", roadSecondary = "#848d97", roadOther = "#5c646d", dirt = "#8a7855",
        roadName = "#e6e6e6", nameHalo = "#000000", place = "#ffffff", placeHalo = "#000000"),
    DAY("Day", true,
        bg = "#eef0f2", park = "#cfe8c9", water = "#a9d3f0",
        building = "#dcdfe3", buildingEdge = "#c9ced4", building3d = "#d3d7dc",
        casingMain = "#8d949c", casingMinor = "#c9ced4",
        roadTop = "#ffffff", roadPrimary = "#ffffff", roadSecondary = "#ffffff", roadOther = "#ffffff", dirt = "#bfa67c",
        roadName = "#33383e", nameHalo = "#ffffff", place = "#1f2328", placeHalo = "#ffffff"),
    NAVY("Navy night", false,
        bg = "#0f1a2b", park = "#14302a", water = "#0a2f52",
        building = "#1a2740", buildingEdge = "#22324f", building3d = "#22324f",
        casingMain = "#05080f", casingMinor = "#05080f",
        roadTop = "#8fb3e8", roadPrimary = "#6f8fc0", roadSecondary = "#4d6790", roadOther = "#3c5277", dirt = "#8a7a5c",
        roadName = "#d6e4ff", nameHalo = "#05080f", place = "#ffffff", placeHalo = "#05080f"),
    CONTRAST("High contrast", false,
        bg = "#000000", park = "#0b2410", water = "#002a4a",
        building = "#161616", buildingEdge = "#2a2a2a", building3d = "#1e1e1e",
        casingMain = "#000000", casingMinor = "#000000",
        roadTop = "#ffffff", roadPrimary = "#e0e0e0", roadSecondary = "#b0b0b0", roadOther = "#8a8a8a", dirt = "#c0a470",
        roadName = "#ffffff", nameHalo = "#000000", place = "#ffffff", placeHalo = "#000000"),
    SOFT_DAY("Soft blue", true,
        bg = "#faf6ec", park = "#d5e8c2", water = "#b5dcf2",
        building = "#efe9da", buildingEdge = "#ddd6c4", building3d = "#e6dfce",
        casingMain = "#c9c6ba", casingMinor = "#c9c6ba",
        roadTop = "#86a3c6", roadPrimary = "#b9cce2", roadSecondary = "#dce3e8", roadOther = "#ffffff", dirt = "#c2ac86",
        roadName = "#33404f", nameHalo = "#fffdf6", place = "#1f2935", placeHalo = "#fffdf6"),
    STRONG_DAY("Strong blue", true,
        bg = "#edf1f6", park = "#cbe6c6", water = "#a5d4f3",
        building = "#dde3eb", buildingEdge = "#c8d1dc", building3d = "#d3dae4",
        casingMain = "#aeb9c7", casingMinor = "#aeb9c7",
        roadTop = "#3f78db", roadPrimary = "#8fb4f0", roadSecondary = "#cbdaf2", roadOther = "#ffffff", dirt = "#bca580",
        roadName = "#1f2c3f", nameHalo = "#ffffff", place = "#16202e", placeHalo = "#ffffff"),
    GREY_DAY("Grey", true,
        bg = "#f3f3f1", park = "#d9e8d3", water = "#bbdcef",
        building = "#e4e4e1", buildingEdge = "#d0d0cc", building3d = "#dadad6",
        casingMain = "#bdbfc2", casingMinor = "#bdbfc2",
        roadTop = "#7c858f", roadPrimary = "#adb4bc", roadSecondary = "#d5d8dc", roadOther = "#ffffff", dirt = "#bfae90",
        roadName = "#2b3036", nameHalo = "#ffffff", place = "#1f2328", placeHalo = "#ffffff"),
    SOFT_NIGHT("Soft blue", false,
        bg = "#1d2530", park = "#22352d", water = "#12354c",
        building = "#27313e", buildingEdge = "#313d4c", building3d = "#2e3a49",
        casingMain = "#10151c", casingMinor = "#10151c",
        roadTop = "#6f92bf", roadPrimary = "#51698a", roadSecondary = "#42526a", roadOther = "#343f4e", dirt = "#7a6a4e",
        roadName = "#e9eef5", nameHalo = "#10151c", place = "#ffffff", placeHalo = "#10151c"),
    STRONG_NIGHT("Strong blue", false,
        bg = "#0f1a2b", park = "#14302a", water = "#0a2f52",
        building = "#1a2740", buildingEdge = "#22324f", building3d = "#22324f",
        casingMain = "#070d17", casingMinor = "#070d17",
        roadTop = "#4c86ea", roadPrimary = "#3a5e9e", roadSecondary = "#334b73", roadOther = "#26364f", dirt = "#75664c",
        roadName = "#dce8ff", nameHalo = "#070d17", place = "#ffffff", placeHalo = "#070d17"),
    GREY_NIGHT("Grey", false,
        bg = "#181a1d", park = "#1e2a21", water = "#102b3c",
        building = "#222528", buildingEdge = "#2d3135", building3d = "#2a2e32",
        casingMain = "#0a0b0d", casingMinor = "#0a0b0d",
        roadTop = "#9aa3ad", roadPrimary = "#6a727b", roadSecondary = "#4c535b", roadOther = "#363b41", dirt = "#6e624d",
        roadName = "#eef0f2", nameHalo = "#0a0b0d", place = "#ffffff", placeHalo = "#0a0b0d");

    companion object {
        /** "Map look" value meaning: the chosen day look in daylight, the chosen night look otherwise. */
        const val AUTO = "AUTO"
        /** Traffic colours; a clear road gets none. */
        const val SLOW = "#FFC21A"
        const val HEAVY = "#F0382B"
        const val JAM = "#8A0F1C"
        val days = entries.filter { it.light }
        val nights = entries.filter { !it.light }
        /** Dirt roads (a style filter; the same as on the dirt layers in drive_style.json). */
        const val DIRT = """["any",["==",["get","highway"],"track"],["all",["in",["get","highway"],["literal",["residential","unclassified","living_street","service","road"]]],["in",["coalesce",["get","surface"],""],["literal",["unpaved","dirt","ground","earth","sand","gravel","fine_gravel","compacted","mud","pebblestone","grass","rock"]]]]]"""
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
