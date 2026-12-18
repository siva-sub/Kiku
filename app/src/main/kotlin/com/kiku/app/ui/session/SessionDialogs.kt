package com.kiku.app.ui.session

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.MoveMeetingToTrashDialog
import com.kiku.app.ui.components.QuietSecondaryButton

@Composable
internal fun MeetingActionsDialog(
    open: Boolean,
    archived: Boolean,
    canMove: Boolean,
    onDismiss: () -> Unit,
    onEditMetadata: () -> Unit,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    onTranscriptVersions: (() -> Unit)? = null,
    onChat: (() -> Unit)? = null
) {
    if (!open) return
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Meeting actions") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (onChat != null) MeetingAction("Chat with this meeting", R.drawable.ic_chat, onChat)
                MeetingAction("Edit title & tags", R.drawable.ic_edit, onEditMetadata)
                if (onTranscriptVersions != null) {
                    MeetingAction("Transcript versions", R.drawable.ic_notes, onTranscriptVersions)
                }
                MeetingAction("Copy as markdown", R.drawable.ic_copy, onCopy,
                    caption = "Includes participant names and My notes.")
                MeetingAction("Export or share", R.drawable.ic_share, onExport)
                if (canMove) {
                    if (archived) {
                        MeetingAction("Restore", R.drawable.ic_undo, onArchive, caption = "Return to Sessions.")
                    } else {
                        MeetingAction("Archive", R.drawable.ic_folder, onArchive,
                            caption = "Keep the meeting but exclude it from AI.")
                    }
                    MeetingAction("Move to Trash", R.drawable.ic_trash, onDelete, destructive = true)
                } else {
                    Text("Finish recording or processing before moving this meeting.")
                }
            }
        },
        confirmButton = { QuietSecondaryButton("Close", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@Composable
private fun MeetingAction(
    label: String,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    caption: String? = null,
    destructive: Boolean = false
) {
    val colors = KikuTheme.colors
    val tint = if (destructive) colors.error else colors.ink
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Column(Modifier.padding(start = 16.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = tint)
            if (caption != null) Text(caption, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
        }
    }
}

@Composable
fun DeleteMeetingDialog(
    open: Boolean,
    title: String,
    lineCount: Int,
    hasAudio: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!open) return
    MoveMeetingToTrashDialog(
        title = title,
        lineCount = lineCount,
        hasAudio = hasAudio,
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}
