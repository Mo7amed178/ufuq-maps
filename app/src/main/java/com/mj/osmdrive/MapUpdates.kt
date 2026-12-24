package com.mj.osmdrive

import android.content.Context
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * "Map updates": everyone's OSM changes made after the map file was built, for the countries
 * picked in Settings, so they show up before the next map rebuild.
 *
 * Source: OpenStreetMap France's per-country minute change files. No user name, and no position is
 * sent: the app only asks for the change files of the countries you picked. Road shapes that need
 * the position of unchanged points get them from the OSM API by point id.
 *
 * Output (app files):
 *  - map-updates.geojson: the new version of every changed sign/point and road (drawn by the
 *    "my-edits" source of the style)
 *  - map-updates-hidden.json: ids of every changed or deleted point and road, hidden in the map
 *    file so their old version doesn't show too
 */
object MapUpdates {
    /** OpenStreetMap France folder name -> name shown in Settings. */
    val COUNTRIES = linkedMapOf(
        "saudi_arabia" to "Saudi Arabia",
        "united_arab_emirates" to "United Arab Emirates",
        "kuwait" to "Kuwait",
        "qatar" to "Qatar",
        "bahrain" to "Bahrain",
        "oman" to "Oman",
    )
    const val DEFAULT_COUNTRIES = "saudi_arabia"

    private const val REPL = "https://download.openstreetmap.fr/replication/asia"
    private const val API = "https://api.openstreetmap.org/api/0.6"
    private const val AGENT = "UfuqMaps/1.0 (Android free-drive map)"
    /** Never go further back than this (change files are one per minute). */
    private const val MAX_DAYS = 7
    private const val CHUNK = 240
    private const val THREADS = 4

    fun file(context: Context) = File(context.filesDir, "map-updates.geojson")
    fun hiddenFile(context: Context) = File(context.filesDir, "map-updates-hidden.json")
    private fun storeFile(context: Context, country: String) = File(context.filesDir, "updates-$country.json")
    private fun prefs(context: Context) = context.getSharedPreferences("drive", Context.MODE_PRIVATE)

    fun countries(context: Context): List<String> =
        (prefs(context).getString("update_countries", DEFAULT_COUNTRIES) ?: DEFAULT_COUNTRIES)
            .split(",").filter { it in COUNTRIES }

    /** Saves the picked countries and redraws from what's already downloaded (no download). */
    fun setCountries(context: Context, list: List<String>) {
        prefs(context).edit().putString("update_countries", list.joinToString(",")).apply()
        synchronized(lock) { writeOutput(context, list) }
    }

    /**
     * A new map file is in use: drop the changes saved for the old one. No lock (may run on the main
     * thread): a refresh still running for the old map is noticed and redone by the next one.
     */
    fun forget(context: Context) {
        COUNTRIES.keys.forEach { storeFile(context, it).delete() }
        file(context).delete(); hiddenFile(context).delete()
        prefs(context).edit().remove("updates_at").remove("updates_count").remove("updates_note").remove("updates_error").apply()
    }

    /** Status lines for Settings. */
    fun status(context: Context): String {
        val p = prefs(context)
        val at = p.getLong("updates_at", 0)
        val err = p.getString("updates_error", null)
        if (at == 0L && err == null) return "Not refreshed yet"
        val time = if (at > 0) SimpleDateFormat("d MMM, HH:mm", Locale.US).format(Date(at)) else "never"
        val map = mapDate(context)?.let { " since the map of ${it.take(10)}" } ?: ""
        val good = "Last refresh: $time\n${p.getInt("updates_count", 0)} changes$map"
        val note = p.getString("updates_note", null)?.let { "\n$it" } ?: ""
        return if (err != null) "Last try failed: $err\n$good" else good + note
    }

    private val lock = Any()

    /**
     * Downloads the new changes of the picked countries and rebuilds the map files.
     * Blocking: call from a background thread. [progress] gets lines like "Saudi Arabia… 120 of 360".
     * Returns null on success, or a short error message.
     */
    fun refresh(context: Context, progress: (String) -> Unit = {}): String? = synchronized(lock) {
        val p = prefs(context)
        try {
            val map = mapDate(context)?.let { parseTime(it) } ?: (System.currentTimeMillis() - 30 * 86_400_000L)
            val picked = countries(context)
            var note: String? = null
            for (country in picked) {
                val name = COUNTRIES[country] ?: country
                progress("$name…")
                if (update(context, country, name, map, progress)) note = "Map file is older than $MAX_DAYS days: only the last $MAX_DAYS days are shown."
            }
            progress("Drawing…")
            val count = writeOutput(context, picked)
            p.edit().putLong("updates_at", System.currentTimeMillis()).putInt("updates_count", count)
                .putString("updates_note", note).remove("updates_error").apply()
            null
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            p.edit().putString("updates_error", msg).apply()
            msg
        }
    }

    // ---------------- one country ----------------

    /** Brings one country's saved changes up to now. Returns true if the map is older than [MAX_DAYS]. */
    private fun update(context: Context, country: String, name: String, mapTime: Long, progress: (String) -> Unit): Boolean {
        val (nowSeq, nowTime) = state("$REPL/$country/minute/state.txt")
        val f = storeFile(context, country)
        // A new map file: start again from its date.
        val store = f.takeIf { it.exists() }?.let { Store.read(it) }?.takeIf { it.mapTime == mapTime } ?: Store(mapTime)

        val minutesBack = ((nowTime - mapTime) / 60_000L) + 10       // a few minutes before the map, to be safe
        val tooOld = minutesBack > MAX_DAYS * 1440L
        val first = maxOf(store.seq + 1, nowSeq - minOf(minutesBack, MAX_DAYS * 1440L))
        val total = (nowSeq - first + 1).coerceAtLeast(0)

        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            var seq = first
            while (seq <= nowSeq) {
                val end = minOf(seq + CHUNK - 1, nowSeq)
                val jobs = (seq..end).map { n -> pool.submit(Callable { download("$REPL/$country/minute/${path(n)}.osc.gz") }) }
                for (j in jobs) j.get()?.let { parse(GZIPInputStream(it.inputStream())) { e, action -> store.add(e, action == "delete") } }
                store.seq = end
                store.write(f)                                      // keep what's done if the refresh stops
                progress("$name… ${end - first + 1} of $total")
                seq = end + 1
            }
        } finally { pool.shutdownNow() }

        // A road point that moved: every road using it changed shape, also roads that weren't
        // edited themselves (e.g. short junction pieces). Ask OSM which roads use it (once per point).
        val moved = store.nodes.filter { (id, n) -> !n.deleted && n.version > 1 && n.tags.isEmpty() && id !in store.checked }.keys.toList()
        if (moved.isNotEmpty()) {
            val pool2 = Executors.newFixedThreadPool(THREADS)
            try {
                var done = 0
                for (batch in moved.chunked(40)) {
                    val jobs = batch.map { id -> pool2.submit(Callable {
                        try { id to (download("$API/node/$id/ways") ?: ByteArray(0)) } catch (e: Exception) { null }   // failed: try again next refresh
                    }) }
                    for (j in jobs) j.get()?.let { (id, bytes) ->
                        if (bytes.isNotEmpty()) parse(bytes.inputStream()) { e, _ -> if (e.type == "way" && "highway" in e.tags) store.add(e, false) }
                        store.checked += id
                    }
                    done += batch.size
                    progress("$name… moved points $done of ${moved.size}")
                }
            } finally { pool2.shutdownNow() }
            store.write(f)
        }

        // Roads need the position of every point, also the ones that didn't change.
        val missing = store.ways.values.filter { !it.deleted && "highway" in it.tags }
            .flatMap { it.nodes }.filter { it !in store.nodes && it !in store.coords }.distinct()
        if (missing.isNotEmpty()) {
            var done = 0
            for (batch in missing.chunked(200)) {
                parse(get("$API/nodes?nodes=${batch.joinToString(",")}")) { e, _ -> if (e.type == "node" && e.visible) store.coords[e.id] = doubleArrayOf(e.lat, e.lon) }
                done += batch.size
                progress("$name… road shapes $done of ${missing.size}")
            }
            store.write(f)
        }
        return tooOld
    }

    /** Joins the picked countries into the files the map reads. Returns the number of changes. */
    private fun writeOutput(context: Context, picked: List<String>): Int {
        val nodes = HashMap<Long, Item>(); val ways = HashMap<Long, Item>(); val coords = HashMap<Long, DoubleArray>()
        for (c in picked) {
            val f = storeFile(context, c); if (!f.exists()) continue
            val s = Store.read(f) ?: continue
            for ((id, n) in s.nodes) if ((nodes[id]?.version ?: -1) < n.version) nodes[id] = n
            for ((id, w) in s.ways) if ((ways[id]?.version ?: -1) < w.version) ways[id] = w
            coords.putAll(s.coords)
        }
        fun pos(id: Long): DoubleArray? = nodes[id]?.takeIf { !it.deleted }?.let { doubleArrayOf(it.lat, it.lon) } ?: coords[id]

        val features = JSONArray()
        for ((id, n) in nodes) {
            if (n.deleted) continue
            val tags = n.tags.filterKeys { it != "created_by" && it != "source" }
            if (tags.isEmpty()) continue                           // plain road point
            features.put(JSONObject().put("type", "Feature")
                .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(n.lon).put(n.lat)))
                // osm_id: fuel stations use it to replace the station of the same id that came with the app
                .put("properties", JSONObject(tags as Map<*, *>).put("edit", "node").put("osm_id", id.toString())))
        }
        for (w in ways.values) {
            if (w.deleted || "highway" !in w.tags) continue
            val line = JSONArray()
            for (nid in w.nodes) pos(nid)?.let { line.put(JSONArray().put(it[1]).put(it[0])) }
            if (line.length() < 2) continue
            features.put(JSONObject().put("type", "Feature")
                .put("geometry", JSONObject().put("type", "LineString").put("coordinates", line))
                .put("properties", JSONObject(w.tags as Map<*, *>).put("edit", "way")))
        }
        // In the map file a feature id is OSM id * 10 + 1 for points and + 2 for roads.
        val hidden = JSONObject()
            .put("nodes", JSONArray(nodes.keys.map { (it * 10 + 1).toString() }))    // as text: big numbers don't
            .put("ways", JSONArray(ways.keys.map { (it * 10 + 2).toString() }))      // survive the style filter

        val tmp = File(context.filesDir, "map-updates.tmp")
        tmp.writeText(hidden.toString()); tmp.renameTo(hiddenFile(context))
        tmp.writeText(JSONObject().put("type", "FeatureCollection").put("features", features).toString()); tmp.renameTo(file(context))
        return nodes.size + ways.size
    }

    // ---------------- saved changes of one country ----------------

    private class Item(val version: Int, val deleted: Boolean, val lat: Double = 0.0, val lon: Double = 0.0,
                       val tags: Map<String, String> = emptyMap(), val nodes: List<Long> = emptyList())

    private class Store(val mapTime: Long) {
        var seq = 0L
        val nodes = HashMap<Long, Item>()
        val ways = HashMap<Long, Item>()
        val coords = HashMap<Long, DoubleArray>()          // unchanged road points (from the OSM API)
        val checked = HashSet<Long>()                       // moved points whose roads were looked up

        @Synchronized fun add(e: Element, deleted: Boolean) {
            val item = Item(e.version, deleted, e.lat, e.lon, HashMap(e.tags), ArrayList(e.nodes))
            val into = when (e.type) { "node" -> nodes; "way" -> ways; else -> return }
            if ((into[e.id]?.version ?: -1) < e.version) into[e.id] = item
        }

        fun write(f: File) {
            fun items(m: Map<Long, Item>) = JSONObject().apply {
                for ((id, i) in m) put(id.toString(), JSONArray().put(i.version).put(if (i.deleted) 1 else 0)
                    .put(i.lat).put(i.lon).put(JSONObject(i.tags as Map<*, *>)).put(JSONArray(i.nodes)))
            }
            val c = JSONObject().apply { for ((id, p) in coords) put(id.toString(), JSONArray().put(p[0]).put(p[1])) }
            val tmp = File(f.path + ".tmp")
            tmp.writeText(JSONObject().put("mapTime", mapTime).put("seq", seq)
                .put("nodes", items(nodes)).put("ways", items(ways)).put("coords", c)
                .put("checked", JSONArray(checked)).toString())
            tmp.renameTo(f)
        }

        companion object {
            fun read(f: File): Store? = try {
                val j = JSONObject(f.readText())
                Store(j.getLong("mapTime")).apply {
                    seq = j.getLong("seq")
                    fun load(o: JSONObject, into: HashMap<Long, Item>) {
                        for (k in o.keys()) {
                            val a = o.getJSONArray(k); val t = a.getJSONObject(4); val ns = a.getJSONArray(5)
                            into[k.toLong()] = Item(a.getInt(0), a.getInt(1) == 1, a.getDouble(2), a.getDouble(3),
                                t.keys().asSequence().associateWith { t.getString(it) },
                                (0 until ns.length()).map { ns.getLong(it) })
                        }
                    }
                    load(j.getJSONObject("nodes"), nodes); load(j.getJSONObject("ways"), ways)
                    j.optJSONArray("checked")?.let { a -> for (i in 0 until a.length()) checked += a.getLong(i) }
                    val c = j.getJSONObject("coords")
                    for (k in c.keys()) { val a = c.getJSONArray(k); coords[k.toLong()] = doubleArrayOf(a.getDouble(0), a.getDouble(1)) }
                }
            } catch (e: Exception) { null }
        }
    }

    // ---------------- map date ----------------

    /** Last answer of [mapDate], with the file it was read from (Settings asks often). */
    @Volatile private var dateRead: Pair<String, String?>? = null

    /** When the OSM data inside the map file was taken (Planetiler writes it into the metadata). */
    fun mapDate(context: Context): String? {
        val f = MapDownload.mapFile(context) ?: return null
        val stamp = f.path + f.lastModified()
        dateRead?.let { if (it.first == stamp) return it.second }
        return try {
            RandomAccessFile(f, "r").use { raf ->
                val header = ByteArray(127); raf.readFully(header)
                val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val metaOffset = b.getLong(24); val metaLength = b.getLong(32)
                val compression = header[97].toInt()
                val raw = ByteArray(metaLength.toInt()); raf.seek(metaOffset); raf.readFully(raw)
                val json = if (compression == 2) GZIPInputStream(raw.inputStream()).readBytes().decodeToString() else raw.decodeToString()
                JSONObject(json).optString("planetiler:osm:osmosisreplicationtime").takeIf { it.isNotBlank() }.also { dateRead = stamp to it }
            }
        } catch (e: Exception) { null }
    }

    private fun parseTime(iso: String): Long? = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse(iso.replace("\\:", ":"))?.time
    } catch (e: Exception) { null }

    // ---------------- network ----------------

    /** Change file n lives at AAA/BBB/CCC. */
    private fun path(n: Long) = String.format(Locale.US, "%03d/%03d/%03d", n / 1_000_000, n / 1000 % 1000, n % 1000)

    /** sequenceNumber and timestamp of a replication state.txt. */
    private fun state(url: String): Pair<Long, Long> {
        val text = get(url).bufferedReader().use { it.readText() }
        val seq = Regex("sequenceNumber=(\\d+)").find(text)?.groupValues?.get(1)?.toLong() ?: throw Exception("Bad change list")
        val time = Regex("timestamp=(\\S+)").find(text)?.groupValues?.get(1)?.let { parseTime(it) } ?: throw Exception("Bad change list")
        return seq to time
    }

    /** One change file, or null when the server has none for that minute. */
    private fun download(url: String): ByteArray? {
        val c = open(url)
        if (c.responseCode == 404) return null
        if (c.responseCode !in 200..299) throw Exception("Change files: error ${c.responseCode}")
        return c.inputStream.use { it.readBytes() }
    }

    private fun get(url: String): InputStream {
        val c = open(url)
        if (c.responseCode !in 200..299) throw Exception("Download error ${c.responseCode}")
        return c.inputStream
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        setRequestProperty("User-Agent", AGENT)
        connectTimeout = 15_000; readTimeout = 30_000
    }

    // ---------------- OSM XML ----------------

    private class Element(val type: String, val id: Long) {
        var version = 0
        var visible = true
        var lat = 0.0; var lon = 0.0
        val tags = HashMap<String, String>()
        val nodes = ArrayList<Long>()
    }

    /** Parses OSM XML (osmChange or map data) and calls [onElement] for each element. */
    private fun parse(input: InputStream, onElement: (Element, action: String?) -> Unit) {
        val xp = Xml.newPullParser(); xp.setInput(input, "UTF-8")
        var action: String? = null
        var cur: Element? = null
        try {
            while (true) {
                when (xp.next()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.START_TAG -> when (xp.name) {
                        "create", "modify", "delete" -> action = xp.name
                        "node", "way", "relation" -> {
                            cur = Element(xp.name, xp.getAttributeValue(null, "id")?.toLongOrNull() ?: 0).apply {
                                version = xp.getAttributeValue(null, "version")?.toIntOrNull() ?: 0
                                visible = xp.getAttributeValue(null, "visible") != "false"
                                xp.getAttributeValue(null, "lat")?.toDoubleOrNull()?.let { lat = it }
                                xp.getAttributeValue(null, "lon")?.toDoubleOrNull()?.let { lon = it }
                            }
                        }
                        "tag" -> cur?.tags?.put(xp.getAttributeValue(null, "k"), xp.getAttributeValue(null, "v"))
                        "nd" -> xp.getAttributeValue(null, "ref")?.toLongOrNull()?.let { cur?.nodes?.add(it) }
                    }
                    XmlPullParser.END_TAG -> when (xp.name) {
                        "node", "way", "relation" -> { cur?.let { onElement(it, action) }; cur = null }
                        "create", "modify", "delete" -> action = null
                    }
                }
            }
        } finally { input.close() }
    }
}
