package com.mj.osmdrive

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The map file and the fuel stations that belong to it: which ones are in use, and getting newer
 * ones from the internet. map.json beside the files says what's there:
 *   {"date": "2026-12-22T21:21:12Z", "file": "…pmtiles", "size": 170272320, "sha256": "…",
 *    "fuel": "…json", "fuelSize": 1414680, "fuelSha256": "…"}
 *
 * A finished download waits until no map is open (the next app start, or right away when it was
 * asked for by hand and the car isn't using the map): an open map must keep the file it started with.
 */
object MapDownload {
    class Info(val date: String, val file: String, val size: Long, val sha: String, val fuel: String, val fuelSize: Long, val fuelSha: String)

    enum class Phase { IDLE, CHECKING, DOWNLOADING, PAUSED, READY, ERROR }

    @Volatile var phase = Phase.IDLE; private set
    @Volatile var done = 0L; private set
    /** Why it's paused, or what went wrong. */
    @Volatile var message = ""; private set
    /** The newest map online, once asked. */
    @Volatile var latest: Info? = null; private set
    /** READY after the user asked for it (not the automatic update). */
    @Volatile var byHand = false; private set

    /** Told on the main thread about every change. */
    val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private fun tell() = main.post { listeners.forEach { it() } }

    private val busy = AtomicBoolean(false)
    @Volatile private var pauseAsked = false
    val isBusy get() = busy.get()

    private fun prefs(c: Context) = c.getSharedPreferences("map_file", Context.MODE_PRIVATE)
    private fun dir(c: Context): File? = c.getExternalFilesDir(null)

    var Context.autoMap: Boolean
        get() = prefs(this).getBoolean("auto", true)
        set(v) = prefs(this).edit().putBoolean("auto", v).apply()

    // ---------------- the files in use ----------------

    private var started = false

    /** The map to show; null = none yet. The first call of each app start puts a finished download in use. */
    fun mapFile(c: Context): File? {
        val first = synchronized(this) { !started.also { started = true } }
        if (first) { useNew(c); cleanUp(c) }
        val d = dir(c) ?: return null
        return prefs(c).getString("map", null)?.let { File(d, it) }?.takeIf { it.exists() }
            ?: File(d, "map.pmtiles").takeIf { it.exists() }           // copied over by hand (build-map.sh --push)
    }

    /** Fuel stations that came with the map; null = use the ones inside the app. */
    fun fuelFile(c: Context): File? =
        prefs(c).getString("fuel", null)?.let { File(dir(c) ?: return null, it) }?.takeIf { it.exists() }

    /** Puts a finished download in use. Only while no map is open, or right before it's opened again. */
    fun useNew(c: Context): Boolean {
        val p = prefs(c); val d = dir(c) ?: return false
        val map = p.getString("new_map", null) ?: return false
        val fuel = p.getString("new_fuel", null)
        val ok = File(d, map).exists()
        p.edit().apply { if (ok) { putString("map", map); putString("fuel", fuel) } }.remove("new_map").remove("new_fuel").remove("new_date").commit()
        phase = Phase.IDLE; byHand = false
        if (!ok) return false
        MapUpdates.forget(c)             // changes since the old map: the new one has them
        EditsWorker.once(c)              // changes since the new map
        tell()
        return true
    }

    /** Deletes map files that aren't used any more (app start only: nothing has them open). */
    private fun cleanUp(c: Context) {
        val d = dir(c) ?: return; val p = prefs(c)
        val map = p.getString("map", null) ?: return
        if (!File(d, map).exists()) return
        val keep = setOf(map, p.getString("fuel", null))
        d.listFiles()?.filter { it.isFile && it.name !in keep && (it.name.endsWith(".pmtiles") || it.name.startsWith("fuel-")) && !it.name.endsWith(".part") }
            ?.forEach { it.delete() }
    }

    // ---------------- downloading ----------------

    /** Asks what the newest map is (no download). */
    fun check(c: Context) {
        val app = c.applicationContext
        if (!busy.compareAndSet(false, true)) return
        if (phase != Phase.READY && phase != Phase.PAUSED) phase = Phase.CHECKING
        tell()
        Thread {
            try { latest = info(); if (phase == Phase.CHECKING) phase = Phase.IDLE; showWaiting(app) }
            catch (e: Exception) { if (phase == Phase.CHECKING) fail(e) }
            finally { busy.set(false); tell() }
        }.start()
    }

    /** A half finished download of the newest map shows as paused, a finished one as ready. */
    private fun showWaiting(c: Context) {
        val i = latest ?: return
        if (prefs(c).getString("new_date", null) == i.date) { phase = Phase.READY; return }
        val part = File(dir(c) ?: return, i.file + ".part").length()
        if (phase == Phase.IDLE && part > 0 && isNewer(c, i)) { done = part; message = ""; phase = Phase.PAUSED }
    }

    fun start(c: Context, allowMobileData: Boolean) {
        val app = c.applicationContext
        Thread { run(app, hand = true, allowMobileData) { false } }.start()
    }

    fun pause() { pauseAsked = true }

    /** Is [i] newer than the map in use? */
    fun isNewer(c: Context, i: Info): Boolean = (MapUpdates.mapDate(c)?.replace("\\:", ":") ?: "") < i.date

    fun onMobileData(c: Context) = c.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /** Downloads the newest map if there is one. Background thread. True = nothing left to do. */
    fun run(c: Context, hand: Boolean, allowMobileData: Boolean, stopped: () -> Boolean): Boolean {
        // "What's the newest map" may be on its way: a tap waits for it instead of doing nothing.
        var waited = 0
        while (!busy.compareAndSet(false, true)) { if (!hand || phase == Phase.DOWNLOADING || waited++ > 150) return true; Thread.sleep(100) }
        pauseAsked = false; message = ""
        try {
            if (hand) { phase = Phase.CHECKING; tell() }
            val i = info(); latest = i
            if (prefs(c).getString("new_date", null) == i.date) { byHand = hand; phase = Phase.READY; return true }
            if (!isNewer(c, i)) { phase = Phase.IDLE; return true }
            val d = dir(c) ?: throw java.io.IOException("no storage")
            val map = File(d, i.file + ".part"); val fuel = File(d, i.fuel + ".part")
            d.listFiles()?.filter { it.name.endsWith(".part") && it != map && it != fuel }?.forEach { it.delete() }   // of an older map
            if (d.usableSpace < i.size + i.fuelSize - map.length() + 50_000_000L) { message = "Not enough space on your phone."; phase = Phase.ERROR; return false }

            done = map.length(); phase = Phase.DOWNLOADING; tell()
            var askedAt = 0L; var mobile = false
            val stop = {
                val now = System.currentTimeMillis()
                if (!allowMobileData && now - askedAt > 3000) { askedAt = now; mobile = onMobileData(c) }
                when { pauseAsked || stopped() -> ""; mobile -> "Waiting for Wi-Fi."; else -> null }
            }
            FileFetcher.fetch("$BASE/${i.fuel}", fuel, i.fuelSize, i.fuelSha, stop) {}
            var toldAt = 0L
            FileFetcher.fetch("$BASE/${i.file}", map, i.size, i.sha, stop) { n ->
                done = n
                val now = System.currentTimeMillis()
                if (now - toldAt > 300) { toldAt = now; tell() }
            }
            if (!fuel.renameTo(File(d, i.fuel)) || !map.renameTo(File(d, i.file))) throw java.io.IOException("rename")
            prefs(c).edit().putString("new_map", i.file).putString("new_fuel", i.fuel).putString("new_date", i.date).commit()
            byHand = hand; phase = Phase.READY
            return true
        } catch (e: FileFetcher.Stopped) { message = e.why; phase = Phase.PAUSED; return false }
        catch (e: Exception) { fail(e); return false }
        finally { busy.set(false); tell() }
    }

    private fun fail(e: Exception) {
        android.util.Log.w("MapDownload", "failed: $e")
        message = when (e) {
            is FileFetcher.NotFound -> "The map isn't online right now. Try again later."
            is FileFetcher.Damaged -> "The map didn't download correctly. Try again."
            else -> "No internet connection. Try again."
        }
        phase = Phase.ERROR
    }

    private fun info(): Info {
        val conn = java.net.URL("$BASE/map.json").openConnection() as java.net.HttpURLConnection
        val text = try {
            conn.connectTimeout = 15_000; conn.readTimeout = 15_000; conn.useCaches = false
            conn.setRequestProperty("User-Agent", FileFetcher.AGENT)
            if (conn.responseCode == 404) throw FileFetcher.NotFound()
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
        val o = JSONObject(text)
        fun name(k: String) = o.getString(k).also { require(Regex("[A-Za-z0-9][A-Za-z0-9._-]*").matches(it)) { "bad name" } }
        return Info(o.getString("date"), name("file").also { require(it.endsWith(".pmtiles")) }, o.getLong("size"), o.getString("sha256"),
            name("fuel").also { require(it.startsWith("fuel-")) }, o.getLong("fuelSize"), o.getString("fuelSha256"))
    }

    private val BASE = BuildConfig.MAP_URL

    // ---------------- words for the screens ----------------

    fun mb(bytes: Long) = (bytes / 1_000_000).toString()

    /** "2026-12-22T21:21:12Z" -> "22 Dec 2026" */
    fun day(iso: String): String = try {
        val utc = TimeZone.getTimeZone("UTC")
        SimpleDateFormat("d MMM yyyy", Locale.US).apply { timeZone = utc }
            .format(SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = utc }.parse(iso.take(10))!!)
    } catch (e: Exception) { iso.take(10) }
}
