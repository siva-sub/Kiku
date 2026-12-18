package com.kiku.app.capture

import com.kiku.core.Stream

/** A visible explanation of a stream condition the capture layer already detected. */
enum class CaptureNoticeKind {
    MIC_SILENT,
    MIC_PLATFORM_SILENCED,
    REMOTE_SILENT,
    REMOTE_PLATFORM_SILENCED,
    REMOTE_STOPPED
}

data class CaptureNotice(val kind: CaptureNoticeKind, val message: String, val stream: Stream)

/** The only recovery this slice supports for a platform-stopped remote stream. */
enum class CaptureRecoveryAction { NONE, STOP_AND_RESTART }

/**
 * A remote stream that ended on its own is interrupted, not paused: the projection token is single-use and a
 * fresh consent needs a new start, while a dead Shizuku binder needs a new service. Exposing
 * [requiresFreshProjection] stops the controller offering a "resume" that would leave a half-silent session.
 */
data class CaptureInterruption(
    val reason: String,
    val stream: Stream,
    val action: CaptureRecoveryAction,
    val requiresFreshProjection: Boolean
) {
    companion object {
        fun of(remoteStoppedReason: String?): CaptureInterruption? {
            if (remoteStoppedReason == null) return null
            return CaptureInterruption(
                reason = remoteStoppedReason,
                stream = Stream.THEM,
                action = CaptureRecoveryAction.STOP_AND_RESTART,
                requiresFreshProjection = remoteStoppedReason.startsWith("projection")
            )
        }
    }
}

/**
 * Turns [CaptureState]'s silent/silenced/stopped fields into sentences the dock can show (recording-ux §5).
 * Digital silence and platform silencing are different facts: the latter means Android stopped delivering audio.
 */
object CaptureNotices {

    fun of(state: CaptureState): List<CaptureNotice> = buildList {
        when {
            state.micSilenced -> add(
                CaptureNotice(
                    CaptureNoticeKind.MIC_PLATFORM_SILENCED,
                    "Android has silenced the microphone; another app may be using it.",
                    Stream.ME
                )
            )
            state.micSilent -> add(
                CaptureNotice(CaptureNoticeKind.MIC_SILENT, "No microphone audio yet — check input.", Stream.ME)
            )
        }
        val stoppedReason = state.remoteStoppedReason
        when {
            stoppedReason != null -> add(
                CaptureNotice(
                    CaptureNoticeKind.REMOTE_STOPPED,
                    "Remote capture stopped: $stoppedReason. Stop and restart the meeting; it is not resumed " +
                        "silently.",
                    Stream.THEM
                )
            )
            state.remoteSilenced -> add(
                CaptureNotice(
                    CaptureNoticeKind.REMOTE_PLATFORM_SILENCED,
                    "Android has silenced the other side; it may be a protected call or a concurrent capture.",
                    Stream.THEM
                )
            )
            state.remoteSilent -> add(
                CaptureNotice(CaptureNoticeKind.REMOTE_SILENT, "No audio from the other side yet.", Stream.THEM)
            )
        }
    }
}
