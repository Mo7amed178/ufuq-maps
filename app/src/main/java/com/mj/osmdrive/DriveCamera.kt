package com.mj.osmdrive

import android.location.Location
import org.maplibre.android.location.LocationComponent
import org.maplibre.android.location.OnCameraTrackingChangedListener
import org.maplibre.android.location.OnLocationCameraTransitionListener
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import kotlin.math.abs

/**
 * Waze-style driving camera:
 *  - the blue arrow sits in the lower part of the screen, so you see more road ahead
 *  - zooms out when you drive fast, in when you drive slowly
 *  - when stopped, the arrow keeps the last driving direction
 *  - stops following when you touch the map; [recenter] brings it back
 */
class DriveCamera(
    private val location: LocationComponent,
    private val settings: Settings,
    /** How far down the arrow sits (share of the screen height pushed down as top padding). */
    private val arrowLow: Double = 0.58,
    /** Car: own zoom settings ([Settings.carZoomOffset], [Settings.carFixedZoom]) and its own default, one step further out. */
    private val car: Boolean = false,
    /** Called with true when following stopped (show the re-center button), false when it resumed. */
    private val onFollowingChanged: (dismissed: Boolean) -> Unit,
) {
    var following = true
        private set
    private var speedKmh = 0f
    private var lastZoom = 0.0
    /** Car: + / − and pinch, kept in memory and saved a moment later (pinch changes it every frame). */
    private val carZoom = CarZoom(settings.carZoomOffset.toDouble(), settings.carFixedZoom.toDouble())
    private val saver = android.os.Handler(android.os.Looper.getMainLooper())
    private var savePending = false
    private val save = Runnable { settings.carZoomOffset = carZoom.offset.toFloat(); settings.carFixedZoom = carZoom.fixed.toFloat(); savePending = false }
    /** The slide back to the car was cut off: set the arrow's spot, tilt and zoom anyway. */
    private val finishFollow = Runnable { if (following) driveView() }
    private var mapHeightPx = 0
    /** Car split screen: map width hidden on each side (Android Auto's cards), so the arrow is centred on what you see. */
    private var padLeft = 0.0
    private var padRight = 0.0

    private fun padding() = doubleArrayOf(padLeft, mapHeightPx * arrowLow, padRight, 0.0)

    /** Put the arrow's spot back (changing the arrow's look resets the camera spacing). */
    fun refreshPadding() {
        if (following && mapHeightPx > 0) location.paddingWhileTracking(padding(), 0L)
    }

    fun setSides(left: Int, right: Int) {
        if (left.toDouble() == padLeft && right.toDouble() == padRight) return
        padLeft = left.toDouble(); padRight = right.toDouble()
        if (following && mapHeightPx > 0) location.paddingWhileTracking(padding(), 400L)
    }

    private val trackingListener = object : OnCameraTrackingChangedListener {
        override fun onCameraTrackingDismissed() {
            following = false
            dropLookZoom()
            onFollowingChanged(true)
        }
        override fun onCameraTrackingChanged(currentMode: Int) = Unit
    }

    fun start(mapHeightPx: Int) {
        this.mapHeightPx = mapHeightPx
        location.renderMode = RenderMode.GPS          // the white circle with the blue arrow
        location.addOnCameraTrackingChangedListener(trackingListener)
        follow()
    }

    fun stop() {
        location.removeOnCameraTrackingChangedListener(trackingListener)
        saver.removeCallbacks(finishFollow)
    }

    /** Re-center button: follow the car again with the zoom and tilt from Settings. */
    fun recenter() {
        following = true
        onFollowingChanged(false)
        follow()
    }

    fun onLocation(loc: Location) {
        speedKmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
        if (following) applyZoom(force = false)
    }

    /**
     * Padding/tilt/zoom only work once the camera has finished switching into
     * tracking mode, so they run in the transition callback.
     */
    private fun follow() {
        saver.removeCallbacks(finishFollow)
        location.setCameraMode(CameraMode.TRACKING_GPS, object : OnLocationCameraTransitionListener {
            override fun onLocationCameraTransitionFinished(cameraMode: Int) {
                driveView()
            }
            override fun onLocationCameraTransitionCanceled(cameraMode: Int) {
                saver.removeCallbacks(finishFollow); saver.postDelayed(finishFollow, 300L)
            }
        })
    }

    private fun driveView() {
        // Push the map centre down: arrow ends up ~70% from the top of the screen.
        location.paddingWhileTracking(padding(), 600L)
        location.tiltWhileTracking(TILT, 600L)
        applyZoom(force = true)
    }

    /** Car: zoomed only to look around the map: Re-center goes back to the zoom you were driving with. */
    private fun dropLookZoom() {
        if (!car || !carZoom.lookedAround(android.os.SystemClock.elapsedRealtime())) return
        saver.removeCallbacks(save); save.run()
    }

    /** + / − buttons: one half step closer (+1) or further (−1), remembered. */
    fun zoomStep(dir: Int) {
        if (settings.autoZoom) settings.zoomOffset = (settings.zoomOffset + dir * 0.5f).coerceIn(-3f, 3f)
        else settings.fixedZoom = (settings.fixedZoom + dir * 0.5f).coerceIn(12f, 19.5f)
        applyZoom(force = true, ms = 300L)
    }

    /**
     * Car: zoom by [delta] while following, kept for the next drives (turning the car off and on
     * starts at your last zoom), unless you move the map right after (see [CarZoom]).
     * [ms] 0 for fingers (the map moves with them), a short slide for the buttons.
     */
    fun zoomByHand(delta: Double, ms: Long) {
        carZoom.byHand(delta, settings.autoZoom, android.os.SystemClock.elapsedRealtime())
        saver.removeCallbacks(save); savePending = true; saver.postDelayed(save, 800L)
        val z = target()
        lastZoom = z
        location.zoomWhileTracking(z, ms)
    }

    /** Car pan mode: stop following until re-center. */
    fun pause() {
        following = false
        dropLookZoom()
        location.setCameraMode(CameraMode.NONE)
        onFollowingChanged(true)
    }

    /** Auto zoom switched on/off in Settings. */
    fun settingsChanged() {
        // Car zoom reset in Settings (or changed on another screen): take the saved values.
        if (car && !savePending) carZoom.take(settings.carZoomOffset, settings.carFixedZoom)
        if (following) applyZoom(force = true)
    }

    private fun applyZoom(force: Boolean, ms: Long = 600L) {
        val target = target()
        if (force || abs(target - lastZoom) > 0.15) {
            lastZoom = target
            location.zoomWhileTracking(target, if (force) ms else 1500L)
        }
    }

    private fun target(): Double = when {
        car && settings.autoZoom -> zoomForSpeed(speedKmh) + CAR_ZOOM_OUT + carZoom.offset
        car -> carZoom.fixed
        settings.autoZoom -> zoomForSpeed(speedKmh) + settings.zoomOffset
        else -> settings.fixedZoom.toDouble()
    }

    companion object {
        private const val TILT = 55.0
        /** Car default: one step further out than the phone (like two taps on −). */
        private const val CAR_ZOOM_OUT = -1.0

        /** City streets close up, highways further out. */
        fun zoomForSpeed(kmh: Float): Double {
            val points = listOf(0f to 17.2, 30f to 17.0, 60f to 16.1, 100f to 15.3, 140f to 14.7)
            if (kmh <= points.first().first) return points.first().second
            for (i in 1 until points.size) {
                val (s1, z1) = points[i - 1]
                val (s2, z2) = points[i]
                if (kmh <= s2) return z1 + (z2 - z1) * ((kmh - s1) / (s2 - s1))
            }
            return points.last().second
        }
    }
}
