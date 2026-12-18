package com.kiku.app.ui.now

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.controller.CaptureUiState
import com.kiku.app.ui.captureTierConsequence
import com.kiku.app.ui.captureTierLabel
import com.kiku.app.ui.captureTierRequirement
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
    onChoose: (CaptureTier) -> Unit,
    onDismiss: () -> Unit,
    availability: CaptureUiState = CaptureUiState()
) {
    val colors = KikuTheme.colors
    QuietSheet(title = "What will Kiku hear?", onDismiss = onDismiss, modifier = Modifier.testTag("tier-sheet")) {
        Text(
            "The tier decides which streams exist. A tier that cannot work says why; Kiku never silently " +
                "downgrades.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(8.dp))
        CaptureTier.entries.forEach { tier ->
            QuietRadioOption(
                label = captureTierLabel(tier),
                detail = availability.availability(tier).reason
                    ?: "${captureTierConsequence(tier)} ${captureTierRequirement(tier)}",
                enabled = availability.availability(tier).available,
                selected = tier == current,
                onSelect = { onChoose(tier) }
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            if (current == CaptureTier.PLAYBACK) {
                "Screen-capture consent is asked after you release the start disc. If you cancel it, " +
                    "nothing is recorded. Android may stop playback capture if the screen locks."
            } else if (current == CaptureTier.PRIVILEGED) {
                "Shizuku is checked when you start. If it is absent, the start stops and the reason is " +
                    "shown; the session does not quietly become microphone-only."
            } else {
                "Microphone only: the other side is not captured at all. Choose playback if the meeting is " +
                    "in another app."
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
