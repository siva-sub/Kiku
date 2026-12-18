package com.kiku.app.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import com.kiku.app.platform.shizuku.ShizukuCaptureSupport
import com.kiku.app.platform.shizuku.ShizukuStatus
import com.kiku.core.CaptureTier

/**
 * The pre-flight tier rows (recording-ux §1). Every "available" is a checked fact, and a missing privilege is a
 * sentence the reader can act on, never a silent downgrade.
 */
internal object CaptureAvailability {

    fun of(context: Context, tier: CaptureTier): TierAvailability {
        val hasMicrophone = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        return when (tier) {
            CaptureTier.MIC_ONLY -> if (hasMicrophone) {
                TierAvailability(tier, true, null)
            } else {
                TierAvailability(tier, false, "Microphone permission is not granted")
            }
            CaptureTier.PLAYBACK -> when {
                !hasMicrophone -> TierAvailability(tier, false, "Microphone permission is not granted")
                context.getSystemService(MediaProjectionManager::class.java) == null ->
                    TierAvailability(tier, false, "This device has no media projection service")
                else -> TierAvailability(
                    tier,
                    true,
                    "Captures app media audio; calls are not captured. Stops if you lock the screen."
                )
            }
            CaptureTier.PRIVILEGED -> when (val status = ShizukuCaptureSupport.status()) {
                is ShizukuStatus.Ready -> TierAvailability(
                    tier,
                    true,
                    "Records microphone plus cellular downlink; VoIP and both sides are not implemented. " +
                        "Reboot requires re-arming Shizuku."
                )
                is ShizukuStatus.PermissionRequired -> TierAvailability(tier, false, status.reason)
                is ShizukuStatus.Unavailable -> TierAvailability(tier, false, status.reason)
            }
        }
    }
}
