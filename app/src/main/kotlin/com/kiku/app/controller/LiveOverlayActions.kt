package com.kiku.app.controller

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.kiku.app.overlay.FloatingOverlayHost
import com.kiku.core.SuggestionFeedback
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The production live-overlay adapter. It implements the narrow [LiveSurfaceController] over the existing bridge
 * and capture state, owns the one real [FloatingOverlayHost], and never starts capture, a foreground service, the
 * Shizuku server or any provider/network work.
 *
 * The host is attached only while all of these are true: the reader opted in, capture is active, Kiku is in the
 * background, the device granted overlay access, and the keyguard is unlocked. Attach is also gated on the
 * overlay access fact this class reads itself; a revoked permission detaches the window. A host app calling
 * `Window.setHideOverlayWindows(true)` cannot be observed, so this adapter never claims the window is visible in
 * that case; the notification/in-app fallback remains authoritative.
 */
internal class LiveOverlayActions(
    private val env: AppEnvironment,
    private val bridge: AppController,
    private val onNavigate: (LiveSurfaceNavigation) -> Unit,
    private val modelHealth: () -> SurfaceModelHealth = { SurfaceModelHealth.NOT_CHECKED }
) : LiveSurfaceController {

    private val preferences = LiveOverlayPreferenceStore(env.preferences)
    private val keyguard: KeyguardManager? = env.context.getSystemService(KeyguardManager::class.java)
    private var appVisible = false
    private var localNotice: SurfaceNotice? = null
    private var hostStarted = false
    private var bridgeObserver: Job? = null
    private var captureObserver: Job? = null
    private var pauseRequestedFor: String? = null
    private var screenReceiverRegistered = false
    private val reads = LiveOverlayReads()
    private val _state = MutableStateFlow(project(Settings.canDrawOverlays(env.context)))

    override val state: StateFlow<LiveSurfaceState> = _state.asStateFlow()

    private val host = FloatingOverlayHost(env.context, this)

    /** Starts observing the bridge and capture state. Main thread; idempotent. */
    fun start() {
        if (bridgeObserver != null) return
        registerScreenReceiver()
        bridgeObserver = env.scope.launch { bridge.state.collect { publish() } }
        captureObserver = env.scope.launch { env.capture.state.collect { publish() } }
        publish()
    }

    /** Stops observation, detaches the window and unregisters every receiver. Main thread; idempotent. */
    fun close() {
        bridgeObserver?.cancel()
        bridgeObserver = null
        captureObserver?.cancel()
        captureObserver = null
        unregisterScreenReceiver()
        detachHost()
    }

    /** True only while a Kiku activity is visible; injected by the parent activity, never inferred from the window. */
    fun setAppVisible(visible: Boolean) {
        appVisible = visible
        if (visible) localNotice = null
        publish()
    }

    fun setFloatingControlsEnabled(enabled: Boolean) {
        preferences.saveFloatingControlsEnabled(enabled)
        if (!enabled) detachHost()
        publish()
    }

    fun setPreviewEnabled(enabled: Boolean) {
        preferences.savePreviewEnabled(enabled)
        publish()
    }

    fun currentPreferences(): LiveOverlayPreferences = preferences.load()

    /** Called after the live sheet actually composes, not when Android is asked to open Kiku. */
    fun markSuggestionsRead(latestId: String) {
        if (appVisible && reads.open(bridge.state.value, latestId, all = true)) publish()
    }

    /** The special-access settings intent; the parent launches it only for an explicit reader action. */
    fun overlayAccessIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${env.context.packageName}"))

    /** The notification settings intent; opening it is also an explicit parent navigation action. */
    fun notificationSettingsIntent(): Intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, env.context.packageName)

    override fun dispatch(action: LiveSurfaceAction) {
        val snapshot = bridge.state.value
        if (!action.accepts(state.value) || !bridgeAccepts(action, snapshot)) return
        when (action) {
            is LiveSurfaceAction.TogglePause -> bridge.pauseResume()
            is LiveSurfaceAction.ToggleMute -> bridge.toggleMute()
            is LiveSurfaceAction.Stop -> bridge.stop()
            is LiveSurfaceAction.DismissPrompt -> bridge.feedback(action.suggestionId, SuggestionFeedback.DISMISSED)
            is LiveSurfaceAction.ReadPrompt -> {
                if (reads.open(snapshot, action.suggestionId, all = false)) publish()
            }
            else -> navigationFor(action, state.value.sessionId)?.let(onNavigate)
        }
    }

    private fun project(canDraw: Boolean): LiveSurfaceState {
        val snapshot = bridge.state.value
        return LiveOverlayProjection.project(
            snapshot = snapshot,
            capture = env.capture.state.value,
            preferences = preferences.load(),
            appVisible = appVisible,
            overlayAccess = if (canDraw) SurfaceAccess.GRANTED else SurfaceAccess.DENIED,
            notificationAvailable = notificationsAvailable(),
            modelHealth = modelHealth(),
            notice = localNotice,
            unreadCount = reads.unreadCount(snapshot),
            latestSeen = reads.latestSeen(snapshot)
        )
    }

    private fun publish() {
        val canDraw = Settings.canDrawOverlays(env.context)
        val projected = project(canDraw)
        _state.value = projected
        refreshHost(projected, canDraw)
        observeFallback()
    }

    private fun refreshHost(projected: LiveSurfaceState, canDraw: Boolean) {
        val action = floatingHostAction(
            state = projected,
            appVisible = appVisible,
            canDrawOverlays = canDraw,
            keyguardLocked = keyguard?.isKeyguardLocked == true
        )
        when {
            action == FloatingHostAction.ATTACH && !hostStarted -> {
                host.attach()
                hostStarted = true
            }
            action == FloatingHostAction.DETACH && hostStarted -> detachHost()
        }
    }

    private fun observeFallback() {
        val projected = state.value
        if (projected.sessionId != pauseRequestedFor) pauseRequestedFor = null
        val fallback = controlsFallback(projected, host.isWindowVisible)
        if (!fallback.pauseCapture) {
            if (projected.appVisible || projected.notificationAvailable) localNotice = null
            return
        }
        val sessionId = projected.sessionId ?: return
        if (pauseRequestedFor == sessionId) return
        if (bridge.state.value.paused) return
        if (!bridgeAccepts(LiveSurfaceAction.TogglePause(sessionId), bridge.state.value)) return
        pauseRequestedFor = sessionId
        bridge.pauseResume()
        localNotice = fallback.notice
        _state.value = projected.copy(notice = fallback.notice)
    }

    private fun detachHost() {
        if (!hostStarted) return
        hostStarted = false
        host.detach()
    }

    private fun notificationsAvailable(): Boolean =
        NotificationManagerCompat.from(env.context).areNotificationsEnabled()

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(env.context, screenReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        screenReceiverRegistered = true
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        screenReceiverRegistered = false
        runCatching { env.context.unregisterReceiver(screenReceiver) }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> detachHost()
                Intent.ACTION_USER_PRESENT -> publish()
            }
        }
    }
}

/** Persists two explicit preferences; both default to off and are never inferred from a running capture. */
internal class LiveOverlayPreferenceStore(private val preferences: SharedPreferences) {

    fun load(): LiveOverlayPreferences = LiveOverlayPreferences(
        floatingControlsEnabled = preferences.getBoolean(KEY_FLOATING_CONTROLS, false),
        previewEnabled = preferences.getBoolean(KEY_PREVIEW, false)
    )

    fun saveFloatingControlsEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_FLOATING_CONTROLS, enabled).apply()
    }

    fun savePreviewEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_PREVIEW, enabled).apply()
    }

    private companion object {
        const val KEY_FLOATING_CONTROLS = "live-overlay-floating-controls"
        const val KEY_PREVIEW = "live-overlay-preview"
    }
}
