package com.kiku.app

import android.app.Application
import com.kiku.app.controller.ProductionAppController

/** Installs the real backend before any activity or RecognitionService; construction loads no models. */
class KikuApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        KikuControllerHost.install(ProductionAppController(this))
    }
}
