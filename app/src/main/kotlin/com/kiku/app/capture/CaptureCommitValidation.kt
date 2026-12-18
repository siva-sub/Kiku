package com.kiku.app.capture

import com.kiku.app.platform.shizuku.ShizukuCaptureSupport
import com.kiku.app.platform.shizuku.ShizukuStatus
import com.kiku.core.CaptureTier

/** The visible-side commit gate: fail before starting the microphone FGS when a tier lacks its prerequisite. */
internal fun captureCommitRejection(tier: CaptureTier, projection: ProjectionGrant?): CaptureError? {
    if (tier == CaptureTier.PLAYBACK) {
        if (projection == null) {
            return CaptureError(
                CaptureErrorCode.PROJECTION_REQUIRED,
                "the playback tier needs a fresh MediaProjection consent"
            )
        }
        if (projection.isConsumed) {
            return CaptureError(
                CaptureErrorCode.PROJECTION_ALREADY_USED,
                "MediaProjection consent is single-use; request a fresh consent"
            )
        }
    }
    if (tier == CaptureTier.PRIVILEGED) {
        when (val status = ShizukuCaptureSupport.status()) {
            is ShizukuStatus.Ready -> Unit
            is ShizukuStatus.PermissionRequired ->
                return CaptureError(CaptureErrorCode.SHIZUKU_PERMISSION, status.reason)
            is ShizukuStatus.Unavailable ->
                return CaptureError(CaptureErrorCode.TIER_UNAVAILABLE, status.reason)
        }
    }
    return null
}
