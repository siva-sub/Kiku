package com.kiku.app.ui.sessions

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.kiku.app.R
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextAction

/** Keep the title, content and actions in one scrollable viewport above the dialog window’s IME. */
@Composable
internal fun SessionDialog(
    title: String, tag: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0.32f) }
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().pointerInput(onDismiss) { detectTapGestures { onDismiss() } })
            Surface(
                modifier = Modifier.padding(horizontal = KikuSpacing.screen, vertical = KikuSpacing.small)
                    .widthIn(max = 440.dp).fillMaxWidth().testTag(tag),
                shape = MaterialTheme.shapes.large, color = KikuTheme.colors.surfaceRaised
            ) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(KikuSpacing.section),
                    verticalArrangement = Arrangement.spacedBy(KikuSpacing.medium)
                ) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, color = KikuTheme.colors.ink,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    content()
                }
            }
        }
    }
}

@Composable
internal fun ArchiveDraftDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    SessionDialog("Archive this draft?", "archive-draft-dialog", onDismiss) {
        Text(
            "“$title” is unfinished. You can restore it from Archive. It will still be a draft.",
            color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodyMedium
        )
        QuietPrimaryButton("Archive draft", onConfirm, Modifier.fillMaxWidth().testTag("archive-draft-confirm"))
        QuietSecondaryButton("Keep draft", onDismiss, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun SessionActionsDialog(
    title: String, archived: Boolean, canMove: Boolean,
    onEdit: () -> Unit, onArchive: () -> Unit, onMoveToTrash: () -> Unit,
    onExport: () -> Unit, onDismiss: () -> Unit
) {
    SessionDialog(title, "session-actions-dialog", onDismiss) {
        QuietPrimaryButton("Edit title & tags", onEdit, Modifier.fillMaxWidth(), icon = R.drawable.ic_edit)
        if (!canMove) {
            Text("Wait for recording or processing to finish before moving this meeting.",
                color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
        }
        QuietSecondaryButton(
            if (archived) "Restore" else "Archive", onArchive, Modifier.fillMaxWidth(),
            enabled = canMove, icon = if (archived) R.drawable.ic_undo else R.drawable.ic_folder
        )
        QuietSecondaryButton("Export or share", onExport, Modifier.fillMaxWidth(), icon = R.drawable.ic_share)
        QuietSecondaryButton("Move to Trash", onMoveToTrash, Modifier.fillMaxWidth(),
            enabled = canMove, icon = R.drawable.ic_trash)
        QuietTextAction("Close", onDismiss, Modifier.fillMaxWidth())
    }
}
