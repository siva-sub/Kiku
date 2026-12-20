package com.kiku.app.ui.session

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.R

@Composable
internal fun MeetingEditBar(
    speakerCount: Int, canUndo: Boolean, canRedo: Boolean, onParticipants: () -> Unit,
    onUndo: () -> Unit, onRedo: () -> Unit, onFind: () -> Unit, onSelect: () -> Unit, onAdd: () -> Unit
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
        TurnIcon(R.drawable.ic_voice_profile, "Speakers · $speakerCount", onParticipants,
            Modifier.testTag("open-participants"))
        TurnIcon(R.drawable.ic_undo, "Undo", onUndo, Modifier.testTag("undo-meeting-edit"), canUndo)
        TurnIcon(R.drawable.ic_redo, "Redo", onRedo, Modifier.testTag("redo-meeting-edit"), canRedo)
        TurnIcon(R.drawable.ic_search, "Find in transcript", onFind, Modifier.testTag("transcript-find"))
        TurnIcon(R.drawable.ic_select_turns, "Select turns", onSelect, Modifier.testTag("transcript-select-mode"))
        TurnIcon(R.drawable.ic_add, "Add turn", onAdd, Modifier.testTag("transcript-add-turn"))
    }
}
