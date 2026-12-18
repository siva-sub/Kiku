// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

/**
 * Connects [CaptureProcessingPolicy] to the service's one foreground surface. The policy decides whether a
 * post-capture hold exists and who owns it; this class performs the Android transition only after that decision,
 * so a stale session id can never end a newer recording's hold or its notification.
 */
internal class CaptureProcessing(
    private val policy: CaptureProcessingPolicy,
    private val foreground: CaptureForeground,
    private val onMain: (() -> Unit) -> Unit,
    private val releaseService: () -> Unit
) {

    fun startSession(sessionId: String) = policy.startSession(sessionId)

    /** Runs on the service's serialized command worker; only a real transition is posted to the main thread. */
    fun keepProcessing(sessionId: String, enabled: Boolean, message: String) {
        when (val action = policy.keepProcessing(sessionId, enabled, message)) {
            is ProcessingAction.Show -> onMain { showOrRelease(action.message) }
            ProcessingAction.Release -> onMain { releaseServiceForeground() }
            ProcessingAction.Stored, null -> Unit
        }
    }

    /** Runs after the terminal capture state is published, while the session lock still excludes prepare. */
    fun finishSession(sessionId: String?, processed: Boolean) {
        when (val action = policy.finishSession(sessionId, processed)) {
            is ProcessingAction.Show -> showOrRelease(action.message)
            ProcessingAction.Release -> releaseServiceForeground()
            ProcessingAction.Stored -> Unit
        }
    }

    fun clear() = policy.clear()

    private fun showOrRelease(message: String) {
        try {
            foreground.showProcessing(message)
        } catch (failure: Exception) {
            CaptureLog.error(
                CaptureError(
                    CaptureErrorCode.SERVICE_UNAVAILABLE,
                    "post-processing foreground could not start: ${failure.message}"
                )
            )
            releaseServiceForeground()
        }
    }

    private fun releaseServiceForeground() {
        foreground.leave()
        releaseService()
    }
}
