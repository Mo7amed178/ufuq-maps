package com.mj.osmdrive

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock

/**
 * Real position, once per second: GPS while it has a fresh fix, otherwise the phone's
 * network position (Wi-Fi / cell, works indoors).
 *
 * Not the "fused" provider: indoors it kept repeating a GPS fix that was many minutes old,
 * so the map showed a place you had already left.
 */
class LocationFeed(context: Context, private val onLocation: (Location) -> Unit) : LocationListener {

    private val lm = context.getSystemService(LocationManager::class.java)
    private var lastGps: Location? = null

    @SuppressLint("MissingPermission")
    fun start() {
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { lm.isProviderEnabled(it) }
        // Start from the freshest position the phone already knows.
        providers.mapNotNull { lm.getLastKnownLocation(it) }
            .maxByOrNull { it.elapsedRealtimeNanos }?.let(::onLocationChanged)
        providers.forEach { lm.requestLocationUpdates(it, 1000L, 0f, this, Looper.getMainLooper()) }
    }

    fun stop() = lm.removeUpdates(this)

    override fun onLocationChanged(location: Location) {
        if (location.provider == LocationManager.GPS_PROVIDER) {
            lastGps = location
            onLocation(location)
            return
        }
        // Network position: only when GPS has been silent for a minute (indoors). It can be ~100 m off,
        // so a short GPS gap while driving must not make the arrow jump.
        val gps = lastGps
        if (gps == null || ageMs(gps) > GPS_FRESH_MS) onLocation(location)
    }

    private fun ageMs(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000

    private companion object { const val GPS_FRESH_MS = 60_000L }
}
