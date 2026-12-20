package com.kiku.app.ui.settings

import androidx.compose.runtime.Composable
import com.kiku.app.controller.CaptureUiState
import com.kiku.app.ui.captureTierLabel
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.core.CaptureTier

/** Availability is a platform fact, never inferred from the currently selected preference. */
@Composable
internal fun CaptureTierChoice(
    tier: CaptureTier,
    selected: CaptureTier,
    capture: CaptureUiState,
    enabled: Boolean,
    onChoose: (CaptureTier) -> Unit
) {
    val available = capture.availability(tier)
    QuietRadioOption(
        label = captureTierLabel(tier), selected = tier == selected,
        enabled = enabled && available.available,
        onSelect = { onChoose(tier) },
        detail = available.reason ?: when (tier) {
            CaptureTier.MIC_ONLY -> "Microphone only"
            CaptureTier.PLAYBACK -> "Eligible app media only; protected audio and calls are not unlocked"
            CaptureTier.PRIVILEGED -> "Experimental microphone + cellular downlink; no VoIP/uplink support"
        }
    )
}
