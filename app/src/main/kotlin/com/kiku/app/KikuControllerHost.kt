package com.kiku.app

import com.kiku.app.controller.AppController

/**
 * The integration seam between this UI module and the backend owner.
 *
 * The parent integration creates the one production [AppController] (service/repository lifetimes, Hilt or a
 * plain application container) and calls [install] before `MainActivity` is created — for example from an
 * `Application.onCreate`. The UI never constructs an implementation and has no fallback controller: until it is
 * installed, MainActivity says so plainly rather than showing a fake session or a dead record button.
 */
object KikuControllerHost {
    @Volatile
    private var controller: AppController? = null

    fun install(controller: AppController) {
        this.controller = controller
    }

    fun controllerOrNull(): AppController? = controller
}
