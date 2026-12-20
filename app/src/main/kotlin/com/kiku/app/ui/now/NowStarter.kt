package com.kiku.app.ui.now

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import com.kiku.app.controller.AppController
import com.kiku.app.ui.components.PermissionState
import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase

class NowStarterRef(var value: NowStarter? = null)

/**
 * A press can recompose Now before release. Only the controller knows whether that request still exists;
 * the idle phase alone cannot distinguish a prepared session from a refused or cancelled one.
 */
class NowStarter(
    private val controller: AppController,
    private val microphone: PermissionState,
    private val context: Context,
    private val tier: CaptureTier,
    private val launchProjection: (Intent) -> Unit,
    private val setError: (String?) -> Unit
) {
    val canStart: Boolean
        get() = controller.state.value.phase in setOf(SessionPhase.IDLE, SessionPhase.DONE, SessionPhase.FAILED)

    fun label(armed: Boolean, recordOnly: Boolean, personal: Boolean) = when {
        !microphone.granted -> "Allow microphone"
        armed -> "Release to start"
        !canStart -> "Finishing"
        recordOnly -> "Record only"
        personal -> "Start with personal mic"
        else -> "Start a meeting"
    }

    fun start(personalMic: Boolean = false): Boolean {
        if (!canStart || !microphone.granted || controller.pendingCaptureTier != null) return false
        setError(null)
        controller.prepareStart(personalMic)
        return controller.pendingCaptureTier == tier
    }

    fun commit() {
        if (!canStart) {
            controller.cancelStart()
            return
        }
        if (!microphone.granted) {
            if (controller.pendingCaptureTier != null) controller.cancelStart()
            microphone.request()
            return
        }
        if (controller.pendingCaptureTier != tier) return
        if (tier == CaptureTier.PLAYBACK) {
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            if (manager == null) {
                controller.cancelStart()
                setError("This device has no MediaProjection service, so playback capture cannot start.")
            } else {
                try {
                    launchProjection(manager.createScreenCaptureIntent())
                } catch (_: RuntimeException) {
                    controller.cancelStart()
                    setError("Could not open screen-capture consent. Try again.")
                }
            }
        } else {
            controller.commitStart()
        }
    }

    /** TalkBack cannot hold a touch down; this is the same prepare-and-commit path, without a synthetic tap. */
    fun accessibilityStart(personalMic: Boolean = false) {
        if (start(personalMic) || !microphone.granted) commit()
    }

    fun projectionResult(resultCode: Int, data: Intent?) {
        if (controller.pendingCaptureTier != CaptureTier.PLAYBACK) return
        if (resultCode == Activity.RESULT_OK && data != null) {
            controller.commitStart(resultCode, data)
            setError(null)
        } else {
            controller.cancelStart()
            setError("Screen-capture consent was cancelled, so nothing was recorded.")
        }
    }
}
