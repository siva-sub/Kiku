package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.core.Utterance

/** Every correction for one turn, opened by long-press or the row overflow. */
@Composable
internal fun TurnActionsSheet(
    line: Utterance,
    onEdit: () -> Unit,
    onTiming: () -> Unit,
    onChangeSpeaker: () -> Unit,
    onViewOriginal: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    QuietSheet(
        title = "Transcript turn",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("turn-actions-sheet"),
        fraction = 0.73f
    ) {
        Text(line.displayText, color = colors.ink, fontSize = 15.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            "${line.speaker.display} · ${line.source.name.lowercase()} source · this meeting only",
            color = colors.inkMuted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(16.dp))
        QuietPrimaryButton("Edit text", onEdit, modifier = Modifier.testTag("turn-action-edit"))
        Spacer(Modifier.height(8.dp))
        QuietSecondaryButton("Adjust timing", onTiming, modifier = Modifier.testTag("turn-action-timing"))
        Spacer(Modifier.height(8.dp))
        QuietSecondaryButton(
            "Change speaker",
            onChangeSpeaker,
            modifier = Modifier.testTag("turn-action-change-speaker")
        )
        Spacer(Modifier.height(8.dp))
        QuietSecondaryButton(
            "View original",
            onViewOriginal,
            modifier = Modifier.testTag("turn-action-original")
        )
        Spacer(Modifier.height(8.dp))
        QuietSecondaryButton(
            "Remove from view",
            onRemove,
            modifier = Modifier.testTag("turn-action-remove")
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Removing hides the turn from notes and exports. Its raw audit record and the audio stay until the " +
                "meeting is permanently deleted.",
            color = colors.inkMuted,
            fontSize = 11.sp
        )
    }
}
