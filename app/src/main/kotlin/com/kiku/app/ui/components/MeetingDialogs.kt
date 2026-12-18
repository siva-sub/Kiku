package com.kiku.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme

/**
 * Ordinary deletion is a reversible move to Trash (ADR-0028). The wording says what survives, because the
 * reader is about to stop seeing a meeting they may still want its audio or corrections from.
 */
@Composable
fun MoveMeetingToTrashDialog(
    title: String,
    lineCount: Int,
    hasAudio: Boolean? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("move-to-trash-dialog"),
        title = { Text("Move this meeting to Trash?") },
        text = {
            Column {
                Text("\"$title\" is not deleted.", color = colors.ink, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                val audioClause = when (hasAudio) {
                    true -> "The recorded audio is kept too. "
                    false -> "This meeting has no recorded audio. "
                    null -> "Any recorded audio is kept too. "
                }
                Text(
                    "$lineCount transcript lines, the notes and every correction move together. " +
                        "Restore the complete meeting any time from Sessions → Trash. " +
                        "Speakers and voiceprints are not touched. $audioClause",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Move to Trash",
                onConfirm,
                modifier = Modifier.testTag("move-to-trash-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Keep meeting", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

/** Permanent deletion only reaches the Trash copy; this confirmation is deliberately a separate act. */
@Composable
fun PermanentDeleteMeetingDialog(
    title: String,
    lineCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("permanent-delete-dialog"),
        title = { Text("Permanently delete this trashed meeting?") },
        text = {
            Column {
                Text("\"$title\" and its $lineCount transcript lines", color = colors.ink, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Its markdown, audit trail, audio directory and correction history are deleted from Kiku. " +
                        "Saved speaker profiles and voiceprints are not touched. This cannot be undone.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Delete permanently",
                onConfirm,
                modifier = Modifier.testTag("permanent-delete-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}
