package com.kiku.app.controller

import com.kiku.app.capture.CaptureInterruption
import com.kiku.app.capture.CaptureNotice
import com.kiku.app.capture.CaptureNoticeKind
import com.kiku.app.capture.CaptureNotices
import com.kiku.app.capture.CaptureRecoveryAction
import com.kiku.app.capture.CaptureState
import com.kiku.core.Stream

/**
 * A visible capture warning with the recovery the capture layer actually supports. There is deliberately no
 * reattach/retry action: a stopped projection or Shizuku binder needs a fresh start, never a silent resume.
 */
data class CaptureSourceWarning(
    val kind: CaptureNoticeKind,
    val message: String,
    val stream: Stream,
    val recovery: CaptureRecoveryAction = CaptureRecoveryAction.NONE,
    val requiresFreshProjection: Boolean = false
)

/**
 * Projects [CaptureNotices] plus the structured [CaptureInterruption] into one warning list. The interruption is
 * the source of truth for recovery; the notice supplies the sentence already shown by the capture layer.
 */
object CaptureSourceWarnings {

    fun of(state: CaptureState): List<CaptureSourceWarning> {
        val notices = CaptureNotices.of(state).map(::warning)
        val interruption = state.interruption ?: return notices
        if (notices.none { it.kind == CaptureNoticeKind.REMOTE_STOPPED }) {
            return notices + interruptionWarning(interruption)
        }
        return notices.map { notice ->
            if (notice.kind == CaptureNoticeKind.REMOTE_STOPPED) {
                notice.copy(
                    recovery = interruption.action,
                    requiresFreshProjection = interruption.requiresFreshProjection
                )
            } else {
                notice
            }
        }
    }

    private fun warning(notice: CaptureNotice) = CaptureSourceWarning(
        kind = notice.kind,
        message = notice.message,
        stream = notice.stream
    )

    private fun interruptionWarning(interruption: CaptureInterruption) = CaptureSourceWarning(
        kind = CaptureNoticeKind.REMOTE_STOPPED,
        message = "Remote capture stopped: ${interruption.reason}. Stop and restart the meeting; it is not " +
            "resumed silently.",
        stream = interruption.stream,
        recovery = interruption.action,
        requiresFreshProjection = interruption.requiresFreshProjection
    )
}
