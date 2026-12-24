package com.mj.osmdrive.car

import android.Manifest
import android.app.Presentation
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.widget.FrameLayout
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.core.content.ContextCompat
import com.mj.osmdrive.DriveView
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapView

/**
 * Draws the normal driving screen (DriveView: map + overlay) onto the car's surface.
 * Trick: the car surface becomes a virtual display, and the driving screen is shown on it
 * as a Presentation - so the car gets exactly the same map and overlay as the phone.
 */
class CarSurface(
    private val carContext: CarContext,
    /** true when the camera is not as Settings say (moved, or zoomed by hand): show Re-center. */
    private val onFollowingChanged: (dismissed: Boolean) -> Unit,
    /** A tap on the map: bring Android Auto's buttons (re-center, pan, zoom) back. */
    private val onTap: () -> Unit = {},
) : SurfaceCallback {

    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var drive: DriveView? = null
    private var root: FrameLayout? = null
    private var visible: Rect? = null

    fun attach() = carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
    fun detach() { teardown() }

    /** The car switched day/night (its lights): Auto map look follows right away. */
    fun dayNightChanged() { drive?.applyTheme() }

    fun recenter() { drive?.recenter() }
    fun zoom(dir: Int) { drive?.zoom(dir) }

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val surface = container.surface ?: return
        teardown()
        MapLibre.getInstance(carContext.applicationContext)
        org.maplibre.android.module.http.HttpRequestUtil.setPrintRequestUrlOnFailure(false)   // traffic addresses hold the user's key
        val dm = carContext.getSystemService(DisplayManager::class.java)
        // The map (labels, signs, arrow) is drawn bigger for the car; DriveView keeps the overlay at normal size.
        val dpi = (container.dpi * CAR_SCALE).toInt()
        val vd = dm.createVirtualDisplay("UfuqCar", container.width, container.height, dpi, surface, 0)
        display = vd
        val p = object : Presentation(carContext, vd.display) {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                val ctx: Context = context
                val mapView = MapView(ctx)
                // Map fills the whole car screen; the overlay keeps clear of Android Auto's own buttons.
                val overlay = FrameLayout(ctx)
                val frame = FrameLayout(ctx).apply { addView(mapView); addView(overlay) }
                root = overlay
                setContentView(frame)
                mapView.onCreate(null)
                val dv = DriveView(ctx, overlay, mapView, isCar = true, onFollowingChanged = onFollowingChanged,
                    onMapStatus = { _, missing -> if (missing) overlay.addView(android.widget.TextView(ctx).apply {
                        text = "No map yet\nDownload it in Ufuq on your phone, then open Ufuq here again."
                        textSize = 20f; setTextColor(android.graphics.Color.WHITE); gravity = android.view.Gravity.CENTER
                    }, android.widget.FrameLayout.LayoutParams(-1, -1)) },
                    carIsDark = { carContext.isDarkMode })
                dv.styleReady = { style ->
                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                        dv.startDriving(style)
                }
                drive = dv
                mapView.onStart(); mapView.onResume(); dv.onResume()
                visible?.let { applyVisibleArea(it) }
            }
        }
        presentation = p
        p.show()
    }

    /** Keep our overlay out from under Android Auto's own buttons and rail. */
    override fun onVisibleAreaChanged(visibleArea: Rect) {
        visible = visibleArea
        applyVisibleArea(visibleArea)
    }

    private fun applyVisibleArea(a: Rect) {
        val r = root ?: return
        val w = display?.display?.let { val pt = android.graphics.Point(); @Suppress("DEPRECATION") it.getRealSize(pt); pt } ?: return
        r.setPadding(a.left, a.top, (w.x - a.right).coerceAtLeast(0), (w.y - a.bottom).coerceAtLeast(0))
        // Centre the map on what's visible (split screen: Android Auto's cards cover one side).
        // Only the side panels count: Android Auto's own buttons are a few px in, ignore those.
        val left = if (a.left > w.x / 4) a.left else 0
        val right = if (w.x - a.right > w.x / 4) w.x - a.right else 0
        drive?.setVisibleSides(left, right)
    }

    override fun onClick(x: Float, y: Float) = onTap()
    override fun onScroll(distanceX: Float, distanceY: Float) { drive?.pan(distanceX, distanceY) }
    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) { drive?.scale(scaleFactor) }

    override fun onSurfaceDestroyed(container: SurfaceContainer) = teardown()

    private fun teardown() {
        drive?.let { d ->
            d.onPause(); d.destroy()
            d.mapView.onPause(); d.mapView.onStop(); d.mapView.onDestroy()
        }
        drive = null; root = null
        presentation?.dismiss(); presentation = null
        display?.release(); display = null
    }

    private companion object { const val CAR_SCALE = 1.5f }
}
