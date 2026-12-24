package com.mj.osmdrive.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.mj.osmdrive.R

/**
 * The car screen: our own map (drawn by [CarSurface]) inside Android Auto's navigation template.
 * Buttons: on the map (bottom right): pan, Re-center (only when the map moved or was zoomed), zoom in, zoom out.
 * Android Auto needs one button at the top too: "Ufuq" (also re-centers).
 * Traffic, signs, alerts and the traffic-ahead bar follow the phone's Settings.
 */
class CarMapScreen(carContext: CarContext) : Screen(carContext) {

    private var followingDismissed = false
    private val surface = CarSurface(carContext,
        onFollowingChanged = { dismissed ->
            if (dismissed != followingDismissed) { followingDismissed = dismissed; invalidate() }
        },
        onTap = { invalidate() })

    fun dayNightChanged() = surface.dayNightChanged()

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) = surface.attach()
            override fun onDestroy(owner: LifecycleOwner) = surface.detach()
        })
    }

    private fun icon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()

    override fun onGetTemplate(): Template {
        val top = ActionStrip.Builder()
            .addAction(Action.Builder()
                .setTitle("Ufuq")
                .setOnClickListener { surface.recenter() }
                .build())
            .build()
        val mapActions = ActionStrip.Builder()
            .addAction(Action.PAN)
            .apply {
                if (followingDismissed)
                    addAction(Action.Builder().setIcon(icon(R.drawable.ic_recenter)).setOnClickListener { surface.recenter() }.build())
            }
            .addAction(Action.Builder().setIcon(icon(R.drawable.ic_zoom_in)).setOnClickListener { surface.zoom(+1) }.build())
            .addAction(Action.Builder().setIcon(icon(R.drawable.ic_zoom_out)).setOnClickListener { surface.zoom(-1) }.build())
            .build()
        return NavigationTemplate.Builder()
            .setActionStrip(top)
            .setMapActionStrip(mapActions)
            .build()
    }
}
