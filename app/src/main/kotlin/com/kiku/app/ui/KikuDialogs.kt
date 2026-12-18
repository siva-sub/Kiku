package com.kiku.app.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.kiku.app.ui.components.QuietSecondaryButton

@Composable
fun LiveLeaveDialog(
    open: Boolean, onStay: () -> Unit, onStop: () -> Unit, importing: Boolean = false, replay: Boolean = false
) {
    if (!open) return
    val colors = KikuTheme.colors
    val stop = when {
        replay -> "Cancel rerun"
        importing -> "Cancel import"
        else -> "Stop meeting"
    }
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text(if (importing) "Cancel transcription?" else "Leave the live meeting?") },
        text = {
            Text(
                if (replay) "Stop making the new transcript? Your recording and earlier versions will be kept."
                else if (importing) "Stop this file and remove any waiting files? Finished meetings and originals are kept."
                else "The transcript is already saved when you stop. Leaving without stopping keeps capture " +
                    "running, which is why this is an explicit choice."
            )
        },
        confirmButton = { QuietSecondaryButton(stop, onStop) },
        dismissButton = { QuietSecondaryButton("Stay", onStay) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}
