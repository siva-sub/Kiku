package com.kiku.app.ui.now

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import com.kiku.app.controller.AppController
import com.kiku.app.ui.components.PermissionState
import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase

/**
 * The tap-down/tap-up state machine, kept out of composition so its branches are testable by reasoning and
 * the screen stays declarative. A cancelled projection is a named zero, never a silent microphone session.
 */
class NowStarterRef(var value: NowStarter? = null)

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

    fun start() {
        if (canStart && microphone.granted) controller.prepareStart()
    }

    fun commit() {
        if (!canStart) return
        if (!microphone.granted) {
            microphone.request()
            return
        }
        if (tier == CaptureTier.PLAYBACK) {
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            if (manager == null) {
                controller.cancelStart()
                setError("This device has no MediaProjection service, so playback capture cannot start.")
            } else {
                launchProjection(manager.createScreenCaptureIntent())
            }
        } else {
            controller.commitStart()
        }
    }

    /** TalkBack cannot hold a touch down; this is the same prepare-and-commit path, without a synthetic tap. */
    fun accessibilityStart() {
        if (!canStart) return
        if (!microphone.granted) {
            microphone.request()
            return
        }
        controller.prepareStart()
        commit()
    }

    fun projectionResult(resultCode: Int, data: Intent?) {
        if (resultCode == Activity.RESULT_OK) {
            controller.commitStart(resultCode, data)
            setError(null)
        } else {
            controller.cancelStart()
            setError("Screen-capture consent was cancelled, so nothing was recorded.")
        }
    }
}
