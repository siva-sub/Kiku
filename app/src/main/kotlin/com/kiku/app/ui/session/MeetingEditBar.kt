package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.QuietTextAction

/**
 * The post-meeting correction controls. Undo and redo are ordinary meeting operations; participants are
 * managed in a sheet because their scope is this meeting, not the global directory.
 */
@Composable
internal fun MeetingEditBar(
    speakerCount: Int,
    canUndo: Boolean,
    canRedo: Boolean,
    onParticipants: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        QuietTextAction(
            "Speakers · $speakerCount",
            onParticipants,
            modifier = Modifier.testTag("open-participants")
        )
        Spacer(Modifier.weight(1f))
        QuietIconAction(
            "Undo", onUndo, Modifier.testTag("undo-meeting-edit"),
            icon = R.drawable.ic_undo, enabled = canUndo
        )
        QuietIconAction(
            "Redo", onRedo, Modifier.testTag("redo-meeting-edit"),
            icon = R.drawable.ic_redo, enabled = canRedo
        )
    }
}
