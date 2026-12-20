package com.kiku.app.ui.session

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.MoveMeetingToTrashDialog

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
    onCleanup: (() -> Unit)? = null,
    onChat: (() -> Unit)? = null
) {
    if (!open) return
    ActionListSheet(onDismiss) {
        Text("Meeting actions", Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleLarge, color = KikuTheme.colors.ink)
        if (onChat != null) SheetAction("Chat with this meeting", R.drawable.ic_chat, onChat)
        SheetAction("Edit title & tags", R.drawable.ic_edit, onEditMetadata)
        if (onCleanup != null) SheetAction("Clean up transcript", R.drawable.ic_edit, onCleanup,
            caption = "Review suggestions before saving a version.")
        if (onTranscriptVersions != null) SheetAction("Transcript versions", R.drawable.ic_notes, onTranscriptVersions)
        ActionDivider()
        SheetAction("Copy as markdown", R.drawable.ic_copy, onCopy,
            caption = "Includes participant names and My notes.")
        SheetAction("Export or share", R.drawable.ic_share, onExport)
        ActionDivider()
        if (canMove) {
            if (archived) SheetAction("Restore", R.drawable.ic_undo, onArchive, caption = "Return to Sessions.")
            else SheetAction("Archive", R.drawable.ic_folder, onArchive,
                caption = "Keep the meeting but exclude it from AI.")
            SheetAction("Move to Trash", R.drawable.ic_trash, onDelete, destructive = true)
        } else {
            Text("Finish recording or processing before moving this meeting.", Modifier.padding(horizontal = 22.dp))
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
