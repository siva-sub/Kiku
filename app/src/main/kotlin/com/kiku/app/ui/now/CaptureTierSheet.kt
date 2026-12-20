package com.kiku.app.ui.now

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.CaptureUiState
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.captureTierConsequence
import com.kiku.app.ui.captureTierLabel
import com.kiku.app.ui.captureTierRequirement
import com.kiku.app.ui.components.MicrophoneAccess
import com.kiku.app.ui.components.PermissionState
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.core.CaptureTier

/**
 * What the session will hear, with the consequence of each tier stated before the meeting starts
 * (ADR-0003, recording-ux.md). Selecting a row is the real choice; the sheet does not start anything.
 */
@Composable
fun CaptureTierSheet(
    current: CaptureTier,
    microphone: PermissionState,
    availability: CaptureUiState,
    onChoose: (CaptureTier) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    QuietSheet(title = "What will Kiku hear?", onDismiss = onDismiss, modifier = Modifier.testTag("tier-sheet")) {
        Text(
            "Choose audio for your next meeting. This does not start recording.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(8.dp))
        MicrophoneAccess(microphone)
        CaptureTier.entries.forEach { tier ->
            val option = availability.availability(tier)
            QuietRadioOption(
                label = captureTierLabel(tier),
                detail = option.reason
                    ?: "${captureTierConsequence(tier)} ${captureTierRequirement(tier)}",
                enabled = microphone.granted && option.available,
                selected = tier == current,
                onSelect = { onChoose(tier) }
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            if (current == CaptureTier.PLAYBACK) {
                "Phone audio comes from eligible apps here. A computer is heard only through the mic. " +
                    "Release the start disc to approve screen capture. Cancel to stop. Locking can end phone audio."
            } else if (current == CaptureTier.PRIVILEGED) {
                "Shizuku is checked when you start. If it is absent, the start stops and the reason is " +
                    "shown; the session does not quietly become microphone-only."
            } else {
                "The mic hears the room, including computer speakers. Choose playback to also capture " +
                    "eligible audio from this phone."
            },
            color = colors.inkMuted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(16.dp))
        QuietChip(
            when (current) {
                CaptureTier.MIC_ONLY -> "Microphone audio only"
                CaptureTier.PLAYBACK -> "Only eligible player audio"
                CaptureTier.PRIVILEGED -> "Experimental · no VoIP or uplink"
            },
            tone = if (current == CaptureTier.MIC_ONLY) com.kiku.app.ui.components.ChipTone.WARN
            else com.kiku.app.ui.components.ChipTone.INFO
        )
        Spacer(Modifier.height(16.dp))
        QuietSecondaryButton("Done", onDismiss)
    }
}
