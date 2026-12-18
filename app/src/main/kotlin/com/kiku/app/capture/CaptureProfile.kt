package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.core.Stream

/** What one physical capture stream is, named without implying more than the implementation does. */
enum class CaptureSourceKind { MICROPHONE, APP_PLAYBACK, TELEPHONY_DOWNLINK }

/** One stream and the claims the app is allowed to make about it. */
data class CaptureStreamSource(
    val kind: CaptureSourceKind,
    val stream: Stream,
    val capturesVoipCallAudio: Boolean,
    val capturesTelephonyDownlink: Boolean,
    val capturesTelephonyUplink: Boolean,
    val limitation: String
)

/**
 * The honest source projection the parent persists and the UI renders (ADR-0003, ADR-0030). It deliberately
 * separates "plays app audio" from "telephony downlink": the public playback tier never captures a call, and the
 * Privileged tier captures the cellular downlink only. No tier in this app may claim VoIP or both sides.
 */
data class CaptureProfile(
    val tier: CaptureTier,
    val me: CaptureStreamSource,
    val them: CaptureStreamSource?,
    val appScopeApplies: Boolean,
    val caveats: List<String>
) {
    val capturesVoipCallAudio: Boolean
        get() = listOfNotNull(me, them).any { it.capturesVoipCallAudio }

    val capturesTelephonyDownlink: Boolean
        get() = listOfNotNull(me, them).any { it.capturesTelephonyDownlink }

    val capturesTelephonyUplink: Boolean
        get() = listOfNotNull(me, them).any { it.capturesTelephonyUplink }

    /** There is no implementation behind a "both sides" promise, including the telephony tier. */
    val capturesBothSidesOfCalls: Boolean get() = false
}

object CaptureProfiles {

    private val microphone = CaptureStreamSource(
        kind = CaptureSourceKind.MICROPHONE,
        stream = Stream.ME,
        capturesVoipCallAudio = false,
        capturesTelephonyDownlink = false,
        capturesTelephonyUplink = false,
        limitation = "Your microphone only; it is not the other side of a call."
    )

    private val appPlayback = CaptureStreamSource(
        kind = CaptureSourceKind.APP_PLAYBACK,
        stream = Stream.THEM,
        capturesVoipCallAudio = false,
        capturesTelephonyDownlink = false,
        capturesTelephonyUplink = false,
        limitation = "Only MEDIA/GAME/UNKNOWN players that allow playback capture; calls and protected audio " +
            "stay silent."
    )

    private val telephonyDownlink = CaptureStreamSource(
        kind = CaptureSourceKind.TELEPHONY_DOWNLINK,
        stream = Stream.THEM,
        capturesVoipCallAudio = false,
        capturesTelephonyDownlink = true,
        capturesTelephonyUplink = false,
        limitation = "Cellular downlink through a shell-UID AudioRecord; VoIP and uplink are not captured."
    )

    fun of(tier: CaptureTier): CaptureProfile = when (tier) {
        CaptureTier.MIC_ONLY -> CaptureProfile(
            tier = tier,
            me = microphone,
            them = null,
            appScopeApplies = false,
            caveats = listOf("The other side is not captured at all.")
        )
        CaptureTier.PLAYBACK -> CaptureProfile(
            tier = tier,
            me = microphone,
            them = appPlayback,
            appScopeApplies = true,
            caveats = listOf(
                "Only players whose usage is MEDIA, GAME or UNKNOWN and whose capture policy allows it are audible.",
                "Playback capture stops when the screen locks or the status-bar projection chip is tapped.",
                "The capturing and playing apps must be in the same Android user profile.",
                "A selected package captures every package that shares its UID.",
                "Only launcher apps can be listed without QUERY_ALL_PACKAGES; an app without a launcher " +
                    "activity cannot be selected."
            )
        )
        CaptureTier.PRIVILEGED -> CaptureProfile(
            tier = tier,
            me = microphone,
            them = telephonyDownlink,
            appScopeApplies = false,
            caveats = listOf(
                "The remote stream is the cellular downlink, not VoIP playback and not the uplink.",
                "Do not describe this tier as both sides of a call; that guarantee is not implemented.",
                "Shizuku must run as the shell, hold CAPTURE_AUDIO_OUTPUT and be re-armed after a reboot; " +
                    "OEM audio routing is unverified."
            )
        )
    }
}

/** Convenience for the controller's source-metadata DTO; it does not add any capture behaviour. */
fun CaptureTier.captureProfile(): CaptureProfile = CaptureProfiles.of(this)
