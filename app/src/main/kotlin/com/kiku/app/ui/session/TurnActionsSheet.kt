package com.kiku.app.ui.session

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.formatClock
import com.kiku.core.Utterance

/** A single scrollable action list, sized to its content even with large text or landscape. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionListSheet(
    onDismiss: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss, containerColor = KikuTheme.colors.surfaceRaised,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp), content = content)
    }
}

@Composable
internal fun SheetAction(
    label: String, @DrawableRes icon: Int, onClick: () -> Unit, modifier: Modifier = Modifier,
    caption: String? = null, destructive: Boolean = false
) {
    val colors = KikuTheme.colors
    Row(modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 22.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(22.dp),
            tint = if (destructive) colors.error else colors.inkMuted)
        Column(Modifier.padding(start = 18.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge,
                color = if (destructive) colors.error else colors.ink)
            if (caption != null) Text(caption, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
        }
    }
}

@Composable
internal fun ActionDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 22.dp, vertical = 6.dp), color = KikuTheme.colors.edge)
}

@Composable
internal fun TurnActionsSheet(
    line: Utterance, onEdit: () -> Unit, onTiming: () -> Unit, onChangeSpeaker: () -> Unit,
    onViewOriginal: () -> Unit, onRemove: () -> Unit, onSelect: () -> Unit, onInsert: () -> Unit,
    onCopy: () -> Unit, onDismiss: () -> Unit, dual: Boolean = false
) {
    val colors = KikuTheme.colors
    ActionListSheet(onDismiss, Modifier.testTag("turn-actions-sheet")) {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 6.dp)) {
            val source = if (dual || line.source != com.kiku.core.UtteranceSource.ASR) " · ${inputLabel(line)}" else ""
            Text("${line.speaker.display}  ·  ${formatClock(line.startMs)}$source",
                color = colors.inkMuted, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line.displayText, Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        }
        ActionDivider()
        SheetAction("Edit text", R.drawable.ic_edit, onEdit, Modifier.testTag("turn-action-edit"))
        SheetAction("Adjust timing", R.drawable.ic_clock, onTiming, Modifier.testTag("turn-action-timing"))
        SheetAction("Change speaker", R.drawable.ic_voice_profile, onChangeSpeaker,
            Modifier.testTag("turn-action-change-speaker"))
        SheetAction("Add turn after", R.drawable.ic_insert_below, onInsert, Modifier.testTag("turn-action-add"))
        ActionDivider()
        SheetAction("Select turns", R.drawable.ic_select_turns, onSelect, Modifier.testTag("turn-action-select"))
        SheetAction("Copy text", R.drawable.ic_copy, onCopy, Modifier.testTag("turn-action-copy"))
        SheetAction("View original", R.drawable.ic_turn_original, onViewOriginal,
            Modifier.testTag("turn-action-original"))
        ActionDivider()
        SheetAction("Remove from view", R.drawable.ic_trash, onRemove, Modifier.testTag("turn-action-remove"),
            destructive = true)
    }
}
