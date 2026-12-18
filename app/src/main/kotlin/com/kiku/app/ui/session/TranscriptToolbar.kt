package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextAction

/** The explicit entry points for correcting more than one turn at once. */
@Composable
internal fun TranscriptToolbar(
    selectionMode: Boolean,
    selectedCount: Int,
    onToggleSelectionMode: () -> Unit,
    onAddTurn: () -> Unit,
    onAssign: () -> Unit
) {
    val colors = KikuTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (selectionMode) {
            Text(
                "$selectedCount selected",
                color = colors.ink,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f).testTag("transcript-selected-count")
            )
            QuietTextAction(
                "Assign speaker",
                onAssign,
                enabled = selectedCount > 0,
                modifier = Modifier.testTag("transcript-batch-assign")
            )
            QuietTextAction(
                "Cancel",
                onToggleSelectionMode,
                modifier = Modifier.testTag("transcript-cancel-selection")
            )
        } else {
            QuietTextAction(
                "Select turns",
                onToggleSelectionMode,
                modifier = Modifier.testTag("transcript-select-mode")
            )
            QuietTextAction(
                "Add turn",
                onAddTurn,
                modifier = Modifier.testTag("transcript-add-turn")
            )
            Text("Tap text to edit", color = colors.inkMuted, fontSize = 12.sp, lineHeight = 16.sp,
                modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}
