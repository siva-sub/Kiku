package com.kiku.app.capture

import android.app.NotificationManager
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import com.kiku.core.CaptureTier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns [CaptureService]'s foreground notification and elapsed ticker. The service keeps the command and teardown
 * state machine; this class keeps the Android foreground plumbing and its timer out of that state machine.
 *
 * Platform contract: `startForeground(id, notification, types)` may be called again while the service is running
 * to change a declared foreground type. Android 34+ requires the matching normal `FOREGROUND_SERVICE_*` permission
 * for every type used. API 35+ uses `mediaProcessing`; API 31-34 uses `dataSync`, because `mediaProcessing` does
 * not exist there. Verified against the platform API/manifest contract and compile-time permission model.
 *
 * NOT DEVICE-VERIFIED: changing an already-running microphone FGS to `dataSync`/`mediaProcessing` immediately
 * after the AudioRecord is closed, and OEM behaviour of that transition. Both post-processing types have a
 * 6-hour-per-24-hour cap on Android 15+ (handled by `CaptureService.onTimeout`); a meeting's post-processing is
 * minutes, so the cap is documented rather than hidden.
 */
internal class CaptureForeground(
    private val service: Service,
    private val scope: CoroutineScope,
    private val latest: () -> CaptureState,
    private val publish: (CaptureSession, CaptureState) -> Unit,
    private val active: () -> CaptureSession?
) {

    @Volatile
    private var foreground = false

    @Volatile
    private var ticker: Job? = null

    @Volatile
    private var processing = false

    fun enter(tier: CaptureTier) {
        val types = if (tier == CaptureTier.PLAYBACK) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        service.startForeground(
            CaptureNotification.NOTIFICATION_ID,
            CaptureNotification.build(service, latest()),
            types
        )
        foreground = true
        processing = false
        startTicker()
    }

    /** Shows the post-capture hold, or updates its message when the hold already owns the foreground. */
    fun showProcessing(message: String) {
        if (processing) {
            updateProcessing(message)
        } else {
            enterProcessing(message)
        }
    }

    private fun enterProcessing(message: String) {
        cancelTicker()
        service.startForeground(
            CaptureNotification.NOTIFICATION_ID,
            CaptureNotification.buildProcessing(service, message),
            processingType()
        )
        foreground = true
        processing = true
    }

    private fun updateProcessing(message: String) {
        if (!foreground || !processing) return
        val manager = service.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(CaptureNotification.NOTIFICATION_ID, CaptureNotification.buildProcessing(service, message))
    }

    private fun processingType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }

    fun leave() {
        cancelTicker()
        if (!foreground) return
        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        foreground = false
        processing = false
    }

    fun cancelTicker() {
        ticker?.cancel()
        ticker = null
    }

    fun update() {
        if (!foreground || processing) return
        val state = latest()
        if (state.phase == CapturePhase.FINISHED || state.phase == CapturePhase.FAILED ||
            state.phase == CapturePhase.IDLE) return
        val manager = service.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(CaptureNotification.NOTIFICATION_ID, CaptureNotification.build(service, state))
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val session = active() ?: break
                publish(session, session.state().copy(elapsedMs = session.elapsedMs()))
            }
        }
    }

    private companion object {
        const val TICK_MS = 500L
    }
}
