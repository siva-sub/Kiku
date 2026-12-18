package com.kiku.app.capture

import com.kiku.app.platform.shizuku.ShizukuCaptureSupport
import com.kiku.app.platform.shizuku.ShizukuStatus
import com.kiku.core.CaptureTier

/** The platform prerequisites a tier must satisfy before [CaptureSession.commit] opens its remote source. */
internal object CaptureCommitCheck {

    fun problem(tier: CaptureTier, hasFreshGrant: Boolean): CaptureError? {
        if (tier == CaptureTier.PLAYBACK && !hasFreshGrant) {
            return CaptureError(
                CaptureErrorCode.PROJECTION_REQUIRED,
                "a fresh screen-capture consent is required"
            )
        }
        if (tier == CaptureTier.PRIVILEGED) {
            val reason = when (val status = ShizukuCaptureSupport.status()) {
                is ShizukuStatus.Ready -> null
                is ShizukuStatus.PermissionRequired -> status.reason
                is ShizukuStatus.Unavailable -> status.reason
            }
            if (reason != null) return CaptureError(CaptureErrorCode.TIER_UNAVAILABLE, reason)
        }
        return null
    }
}
