package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.formatClock
import com.kiku.core.Utterance


@Composable
internal fun OriginalTranscriptTurnDialog(line: Utterance, onDismiss: () -> Unit) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("original-turn-dialog"),
        title = { Text("Original transcript text") },
        text = {
            Column {
                Text(line.text, color = colors.ink, fontSize = 15.sp)
                val cleaned = line.cleaned
                if (cleaned != null && cleaned != line.text) {
                    Spacer(Modifier.height(8.dp))
                    Text("Cleaned text", color = colors.inkMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text(cleaned, color = colors.inkMuted, fontSize = 14.sp)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "This raw record is never overwritten. ${formatClock(line.startMs)} – " +
                        "${formatClock(line.endMs)} · ${line.source.name.lowercase()} source",
                    color = colors.inkMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        },
        confirmButton = { QuietSecondaryButton("Close", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@Composable
internal fun RemoveTranscriptTurnDialog(line: Utterance, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("remove-turn-dialog"),
        title = { Text("Remove this turn from view?") },
        text = {
            Column {
                Text("\"${line.displayText}\"", color = colors.ink, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "It disappears from the transcript, notes and exports. The raw record, its timestamps and " +
                        "the audio are kept until the meeting is permanently deleted. Undo restores it.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Remove from view",
                onConfirm,
                modifier = Modifier.testTag("remove-turn-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}
