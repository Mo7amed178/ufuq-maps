package com.mj.osmdrive

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** What kind of camera a saved spot is. */
enum class CameraType(val label: String, val emoji: String, val color: Int) {
    SPEED("Fixed speed camera", "📸", 0xFFE53935.toInt()),
    PHONE_BELT("Phone and seatbelt camera", "📱", 0xFFF5A623.toInt()),
    RED_LIGHT("Red light camera", "🚦", 0xFFFF5C9A.toInt()),
    UNSET("Type not set", "❔", 0xFF6F7680.toInt());

    companion object {
        fun of(s: String?) = entries.firstOrNull { it.name == s } ?: UNSET
    }
}

/** One camera spot saved with "Add camera" while driving. */
data class CameraSpot(
    val id: Long, val lat: Double, val lon: Double, val heading: Double?,
    val time: Long, val street: String?, val type: CameraType,
) {
    /** "heading north" etc., when the heading is known. */
    val direction: String? get() = heading?.let {
        val names = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
        "heading " + names[(((it % 360) + 360) % 360 / 45.0 + 0.5).toInt() % 8]
    }

    fun whereText() = listOfNotNull(street ?: "Unnamed road", direction).joinToString(" · ")

    fun timeText(): String {
        val now = Calendar.getInstance()
        val c = Calendar.getInstance().apply { timeInMillis = this@CameraSpot.time }
        val hm = SimpleDateFormat("HH:mm", Locale.US).format(Date(time))
        fun sameDay(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        return when {
            sameDay(c, now) -> "Today $hm"
            sameDay(c, yesterday) -> "Yesterday $hm"
            else -> SimpleDateFormat("d MMM yyyy HH:mm", Locale.US).format(Date(time))
        }
    }

    private val ll get() = String.format(Locale.US, "%.6f,%.6f", lat, lon)
    private fun fmt(v: Double) = String.format(Locale.US, "%.6f", v)

    /** OSM map with a marker on the spot (to look at), and the OSM web editor at the spot. */
    val osmViewUrl get() = "https://www.openstreetmap.org/?mlat=${fmt(lat)}&mlon=${fmt(lon)}#map=19/${fmt(lat)}/${fmt(lon)}"
    val osmEditUrl get() = "https://www.openstreetmap.org/edit?editor=id#map=20/${fmt(lat)}/${fmt(lon)}"

    /** Text for Share: what, where, when, and links that open the spot on any computer. */
    fun shareText() = listOf(
        type.label, whereText(), timeText(), ll,
        "Map: $osmViewUrl", "Edit: $osmEditUrl",
    ).joinToString("\n")
}

/**
 * Camera spots, kept on this phone only (app settings file). Nothing is sent anywhere;
 * Share and the OSM / Vespucci buttons only open what the owner picks.
 */
object CameraSpots {
    private const val KEY = "camera_spots"
    private fun prefs(c: Context) = c.getSharedPreferences("cameras", Context.MODE_PRIVATE)   // own file: not the "drive" settings the map listens to

    /** Newest first. */
    fun all(c: Context): List<CameraSpot> {
        val arr = runCatching { JSONArray(prefs(c).getString(KEY, "[]")) }.getOrElse { JSONArray() }
        return read(arr)
    }

    private fun read(arr: JSONArray): List<CameraSpot> {
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            CameraSpot(
                o.getLong("id"), o.getDouble("lat"), o.getDouble("lon"),
                if (o.has("heading")) o.getDouble("heading") else null,
                o.getLong("time"), o.optString("street").ifEmpty { null }, CameraType.of(o.optString("type")),
            )
        }.sortedByDescending { it.time }
    }

    /** For the settings file. */
    fun toJson(c: Context): JSONArray = write(all(c))

    /** Adds the cameras of a settings file that aren't here yet; returns how many. */
    fun addFrom(c: Context, arr: JSONArray): Int {
        val here = all(c); val ids = here.map { it.id }.toMutableSet()
        val new = (0 until arr.length()).mapNotNull { i -> runCatching { read(JSONArray().put(arr.getJSONObject(i))).first() }.getOrNull() }
            .filter { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 && ids.add(it.id) }
        if (new.isNotEmpty()) save(c, here + new)
        return new.size
    }

    private fun save(c: Context, list: List<CameraSpot>) = prefs(c).edit().putString(KEY, write(list).toString()).apply()

    private fun write(list: List<CameraSpot>): JSONArray {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("lat", s.lat); put("lon", s.lon)
                s.heading?.let { put("heading", it) }
                put("time", s.time); s.street?.let { put("street", it) }; put("type", s.type.name)
            })
        }
        return arr
    }

    fun add(c: Context, spot: CameraSpot) = save(c, all(c) + spot)
    fun setType(c: Context, id: Long, type: CameraType) = save(c, all(c).map { if (it.id == id) it.copy(type = type) else it })
    fun delete(c: Context, id: Long) = save(c, all(c).filter { it.id != id })

    private const val VESPUCCI = "de.blau.android"

    /**
     * Vespucci (OSM editor app) at the spot: loads the OSM data around it and zooms in, then shows
     * a pin on the exact spot (a one-point GPX file; only a layer to look at, nothing goes into OSM).
     * Returns false when Vespucci isn't installed.
     */
    fun openInVespucci(c: Context, s: CameraSpot): Boolean {
        val d = 0.0008      // about 90 m each way
        val url = String.format(Locale.US, "josm:/load_and_zoom?left=%.6f&right=%.6f&bottom=%.6f&top=%.6f",
            s.lon - d, s.lon + d, s.lat - d, s.lat + d)
        val zoom = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(VESPUCCI)
        val pin = Intent(Intent.ACTION_VIEW).setDataAndType(pinFile(c, s), "application/gpx+xml").setPackage(VESPUCCI)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Both at once, while our app is still on screen (Android blocks opening apps from the background):
        // first zoom to the spot and load its data, then the pin.
        try {
            c.startActivities(arrayOf(zoom, pin).onEach { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        } catch (_: android.content.ActivityNotFoundException) { return false }
        return true
    }

    /** One-point GPX named after the camera, in the app's cache (shared only through the file provider). */
    private fun pinFile(c: Context, s: CameraSpot): Uri {
        val dir = java.io.File(c.cacheDir, "cameras").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }          // keep only the one being opened
        val f = java.io.File(dir, "camera-${s.id}.gpx")
        val name = "${s.type.label} · ${s.street ?: "Unnamed road"}"
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        f.writeText("""<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="Ufuq Maps" xmlns="http://www.topografix.com/GPX/1/1">
  <wpt lat="${String.format(Locale.US, "%.7f", s.lat)}" lon="${String.format(Locale.US, "%.7f", s.lon)}"><name>$name</name></wpt>
</gpx>
""")
        return androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".files", f)
    }

    fun openInOsm(c: Context, s: CameraSpot) =
        c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.osmEditUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun share(c: Context, text: String) = c.startActivity(Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share camera spot",
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
