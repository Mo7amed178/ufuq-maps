package com.mj.osmdrive.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/** Android Auto entry point. Personal app: accepts any host (Android Auto, Desktop Head Unit). */
class DriveCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = object : Session() {
        private var screen: CarMapScreen? = null
        override fun onCreateScreen(intent: Intent): Screen = CarMapScreen(carContext).also { screen = it }
        /** Day/night of the car changed (e.g. lights on): the Auto map look follows. */
        override fun onCarConfigurationChanged(newConfiguration: Configuration) { screen?.dayNightChanged() }
    }
}
