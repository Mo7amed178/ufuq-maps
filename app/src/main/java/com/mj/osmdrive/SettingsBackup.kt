package com.mj.osmdrive

import android.content.Context
import android.content.SharedPreferences
import com.mj.osmdrive.MapDownload.autoMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * All settings in one file the user keeps: every switch, size, zoom and map look, the TomTom key and
 * the saved cameras (Settings > Export and import). The key is in it as plain text, so the page says
 * not to share the file. The map and the downloaded changes aren't in it.
 *
 *   {"app": "ufuq-settings", "version": 1, "time": 1766…, "autoMap": true,
 *    "settings": {"traffic": true, "zoom_offset": -1.5, …}, "cameras": [ … ]}
 */
object SettingsBackup {
    private const val APP = "ufuq-settings"
    private const val VERSION = 1

    /** A file that was read and is fine to use. */
    class Backup(val time: Long, val autoMap: Boolean?, val settings: Map<String, Any>, val cameras: JSONArray) {
        val hasKey get() = !(settings["tomtom_key"] as? String).isNullOrBlank()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("drive", Context.MODE_PRIVATE)

    fun write(c: Context): String = JSONObject()
        .put("app", APP).put("version", VERSION).put("time", System.currentTimeMillis())
        .put("autoMap", c.autoMap)
        .put("settings", toJson(prefs(c)))
        .put("cameras", CameraSpots.toJson(c))
        .toString(1)

    fun toJson(p: SharedPreferences) = JSONObject().apply {
        for ((k, v) in p.all) if (v != null && clean(k, v) != null) put(k, if (v is Float) v.toDouble() else v)
    }

    /** Null when the text isn't one of our files. */
    fun read(text: String): Backup? = try {
        val o = JSONObject(text)
        val s = o.getJSONObject("settings")
        if (o.optString("app") != APP || o.optInt("version") !in 1..VERSION) null
        else Backup(o.optLong("time"), if (o.has("autoMap")) o.optBoolean("autoMap", true) else null,
            s.keys().asSequence().mapNotNull { k -> clean(k, s.get(k))?.let { k to it } }.toMap(),
            o.optJSONArray("cameras") ?: JSONArray())
    } catch (e: org.json.JSONException) { null }

    /**
     * Makes the settings the same as in the file. A setting that isn't in the file was never changed
     * there, so it goes back to its default. Only two things are kept: a TomTom key when the file has
     * none, and cameras already saved here. Returns how many cameras were added.
     */
    fun use(c: Context, b: Backup): Int {
        apply(prefs(c), b)
        b.autoMap?.let { c.autoMap = it }
        TomTomKey.problem = null
        return CameraSpots.addFrom(c, b.cameras)
    }

    fun apply(p: SharedPreferences, b: Backup) {
        val e = p.edit()
        for ((k, v) in p.all) if (v != null && kind(k) != null && k !in b.settings && !(k == "tomtom_key" && !b.hasKey)) e.remove(k)
        for ((k, v) in b.settings) when (v) {
            is Boolean -> e.putBoolean(k, v)
            is Int -> e.putInt(k, v)
            is Float -> e.putFloat(k, v)
            is String -> if (k != "tomtom_key" || b.hasKey) e.putString(k, v)
        }
        e.commit()
    }

    private enum class Kind { SWITCH, SIZE, ZOOM, TEXT }

    /** What a setting holds; null = not a setting (e.g. when the map changes were last refreshed). */
    private fun kind(key: String): Kind? = when {
        key in setOf("traffic", "traffic_full", "street_signs", "fuel_tiles", "speed_changes", "buildings3d", "auto_zoom", "incidents") ||
            key.startsWith("show_") || key.startsWith("alert_") -> Kind.SWITCH
        key.startsWith("size_") -> Kind.SIZE
        key in setOf("zoom_offset", "car_zoom_offset", "car_fixed_zoom", "fixed_zoom") -> Kind.ZOOM
        key.startsWith("look_") || key.startsWith("marker_") || key in setOf("names_lang", "traffic_ahead", "tomtom_key", "update_countries") -> Kind.TEXT
        else -> null
    }

    /** [value] in the type the app reads it as, or null when it can't be used (a wrong type would crash the app). */
    fun clean(key: String, value: Any): Any? = when (kind(key)) {
        Kind.SWITCH -> value as? Boolean
        Kind.SIZE -> (value as? Number)?.toInt()?.let { v ->
            SizeItem.entries.firstOrNull { key.endsWith("_${it.name}") && key in listOf("size_car_${it.name}", "size_phone_${it.name}") }
                ?.let { v.coerceIn(it.min, it.max) }
        }
        Kind.ZOOM -> (value as? Number)?.toFloat()?.takeIf { it.isFinite() }
            ?.let { if (key.endsWith("offset")) it.coerceIn(-6f, 6f) else it.coerceIn(10f, 20f) }
        Kind.TEXT -> (value as? String)?.takeIf { it.length < 500 }
        null -> null
    }
}
