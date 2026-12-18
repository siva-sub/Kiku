package com.kiku.app.overlay

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.MainThread
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.kiku.app.controller.LiveSurfaceController
import com.kiku.app.controller.LiveSurfaceFallback
import com.kiku.app.controller.LiveSurfaceFallbackDecision
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.controller.SurfaceAccess
import com.kiku.app.controller.shouldShowFloatingWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The real `TYPE_APPLICATION_OVERLAY` host. It is started by the existing capture lifetime adapter, never by a
 * foreground service of its own, and it shows nothing until all three conditions hold: the reader enabled
 * floating controls, the device granted special access, and capture is active.
 *
 * The window is non-focusable and `FLAG_SECURE`; it has no text field, never requests the lock screen and
 * never starts the microphone. `Window.setHideOverlayWindows(true)` in another app cannot be detected, so this
 * host never claims the overlay is visible when a host app chooses to hide it; the notification/in-app fallback
 * policy remains the source of truth.
 */
class FloatingOverlayHost(
    context: Context,
    private val controller: LiveSurfaceController,
    positionStore: OverlayPositionStore = SharedPreferencesOverlayPositionStore(context),
    private val listener: OverlayHostListener = OverlayHostListener { }
) {
    private val appContext = context.applicationContext
    private val keyguard: KeyguardManager? = appContext.getSystemService(KeyguardManager::class.java)
    private val displayManager: DisplayManager? = appContext.getSystemService(DisplayManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val latestState = mutableStateOf(controller.state.value)
    private val window = OverlayWindow(
        context = appContext,
        state = latestState,
        onAction = { action -> controller.dispatchIfAccepted(action) },
        positionStore = positionStore,
        onFailure = { state -> fail(OverlayUnavailableReason.WINDOW_FAILED, state) }
    )
    private var collector: Job? = null
    private var started = false
    private var screenReceiverRegistered = false
    private var configRegistered = false
    private var displayRegistered = false
    private var everAttached = false
    private var screenOff = false
    private var lastFallback: LiveSurfaceFallbackDecision? = null
    private var lastAccessCheckMs = 0L
    private var lastAccess = false

    /** True only while the window view is attached; it says nothing about a host app's overlay-hiding policy. */
    val isWindowVisible: Boolean get() = window.isVisible

    /** Starts observing the narrow surface state. Main thread; a second call is a no-op. */
    @MainThread
    fun attach() {
        checkMainThread()
        if (started) return
        started = true
        lastAccessCheckMs = 0L
        lastFallback = null
        screenOff = keyguard?.isKeyguardLocked == true
        registerObservers()
        collector = scope.launch {
            controller.state.collect { state -> onState(state) }
        }
    }

    /** Stops observation and destroys the window and every Compose owner. Main thread; idempotent. */
    @MainThread
    fun detach() {
        checkMainThread()
        val wasStarted = started
        started = false
        collector?.cancel()
        collector = null
        unregisterObservers()
        window.hide()
        lastFallback = null
        if (wasStarted) emit(OverlayHostEvent.Detached)
    }

    private fun onState(state: LiveSurfaceState) {
        latestState.value = state
        if (!started) return
        val canDraw = canDrawOverlays()
        val locked = screenOff || keyguard?.isKeyguardLocked == true
        if (!shouldShowFloatingWindow(state, canDraw, locked)) {
            when {
                !state.floatingControlsEnabled || !state.isCaptureActive -> {
                    window.hide()
                    reportFallback(state)
                }
                state.overlayAccess == SurfaceAccess.DENIED || !canDraw -> {
                    fail(if (everAttached) OverlayUnavailableReason.PERMISSION_REVOKED else {
                        OverlayUnavailableReason.PERMISSION_MISSING
                    }, state)
                }
                else -> {
                    window.hide()
                    reportFallback(state)
                }
            }
            return
        }
        if (window.isVisible) {
            window.applyPosition()
        } else if (window.show()) {
            everAttached = true
            emit(OverlayHostEvent.Attached)
        } else {
            return
        }
        reportFallback(state)
    }

    private fun reportFallback(state: LiveSurfaceState) {
        val decision = state.fallback(window.isVisible)
        val previous = lastFallback
        lastFallback = decision
        if (decision.fallback == LiveSurfaceFallback.REQUIRES_FOREGROUND &&
            previous?.fallback != LiveSurfaceFallback.REQUIRES_FOREGROUND
        ) {
            emit(OverlayHostEvent.Unavailable(OverlayUnavailableReason.CONTROLS_UNAVAILABLE, decision))
        }
    }

    private fun fail(reason: OverlayUnavailableReason, state: LiveSurfaceState) {
        val fallback = state.fallback(false)
        started = false
        collector?.cancel()
        collector = null
        unregisterObservers()
        window.hide()
        emit(OverlayHostEvent.Unavailable(reason, fallback))
    }

    private fun canDrawOverlays(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastAccessCheckMs != 0L && now - lastAccessCheckMs < ACCESS_CHECK_MS) return lastAccess
        lastAccessCheckMs = now
        lastAccess = Settings.canDrawOverlays(appContext)
        return lastAccess
    }

    private fun emit(event: OverlayHostEvent) {
        runCatching { listener.onEvent(event) }
    }

    private fun registerObservers() {
        if (!configRegistered) {
            appContext.registerComponentCallbacks(configurationCallbacks)
            configRegistered = true
        }
        val displays = displayManager
        if (!displayRegistered && displays != null) {
            displays.registerDisplayListener(displayListener, mainHandler)
            displayRegistered = true
        }
        if (!screenReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            // ACTION_SCREEN_* and ACTION_USER_PRESENT are protected system broadcasts; the exported
            // filter is what lets the host react to the lock screen without any app-supplied action.
            ContextCompat.registerReceiver(
                appContext,
                screenReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            screenReceiverRegistered = true
        }
    }

    private fun unregisterObservers() {
        if (configRegistered) runCatching { appContext.unregisterComponentCallbacks(configurationCallbacks) }
        if (displayRegistered) runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        if (screenReceiverRegistered) runCatching { appContext.unregisterReceiver(screenReceiver) }
        configRegistered = false
        displayRegistered = false
        screenReceiverRegistered = false
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "FloatingOverlayHost must be attached and detached on the main thread"
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOff = true
                    window.hide()
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (keyguard?.isKeyguardLocked != true) {
                        screenOff = false
                        lastAccessCheckMs = 0L
                        onState(latestState.value)
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    screenOff = false
                    lastAccessCheckMs = 0L
                    onState(latestState.value)
                }
            }
        }
    }

    @Suppress("OVERRIDE_DEPRECATION") // ComponentCallbacks still requires the deprecated callback.
    private val configurationCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            lastAccessCheckMs = 0L
            onState(latestState.value)
        }

        override fun onLowMemory() = Unit
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            lastAccessCheckMs = 0L
            onState(latestState.value)
        }
    }

    private companion object {
        const val ACCESS_CHECK_MS = 750L
    }
}
