package com.kiku.app.ui.session

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextField
import com.kiku.pipeline.meeting.MetadataEdit

/** Save both fields as one deliberate edit. A refresh must not reset the draft or mask a newer edit. */
@Composable
internal fun MetadataDialog(
    id: String,
    title: String,
    tags: List<String>,
    onSave: (String, List<String>) -> Unit,
    onDismiss: () -> Unit,
    tagPrefix: String = "meeting",
    source: String? = null
) {
    val savedTags = tags.joinToString(", ")
    val initialTitle = rememberSaveable(id) { title }
    val initialTags = rememberSaveable(id) { savedTags }
    var name by rememberSaveable(id) { mutableStateOf(initialTitle) }
    var labels by rememberSaveable(id) { mutableStateOf(initialTags) }
    var discard by rememberSaveable(id) { mutableStateOf(false) }
    var replace by remember(id, title, savedTags) { mutableStateOf(false) }
    var rejectedPaste by rememberSaveable(id) { mutableStateOf(false) }
    val draft = remember(name, labels) { MetadataEdit(name, labels.split(',')) }
    val changed = name != initialTitle || labels != initialTags
    val error = if (rejectedPaste) "That paste was too long. Try a shorter value." else draft.error
    val dismiss = { if (changed) discard = true else onDismiss() }
    val save = { onSave(draft.title, draft.tags) }
    val colors = KikuTheme.colors

    // Bound even invalid pasted drafts before they reach the shared saved-instance-state transaction.
    fun accept(value: String): Boolean {
        rejectedPaste = value.length > 8_192
        return !rejectedPaste
    }

    MetadataWindow(
        onDismiss = dismiss,
        onSave = { if (title != initialTitle || savedTags != initialTags) replace = true else save() },
        enabled = changed && error == null,
        tagPrefix = tagPrefix
    ) {
        Text("Edit title & tags", style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() })
        QuietTextField(name, { if (accept(it)) name = it }, "Title",
            modifier = Modifier.testTag("$tagPrefix-title-input"))
        QuietTextField(labels, { if (accept(it)) labels = it }, "Tags", singleLine = false,
            modifier = Modifier.testTag("$tagPrefix-tags-input"))
        if (error != null) Text(error, color = colors.error)
        Text("Separate tags with commas. Clear the field to remove all tags.",
            color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
        if (source != null) Text(source, color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
        Text("Your edits take priority over automatic updates.",
            color = colors.inkMuted, style = MaterialTheme.typography.bodyMedium)
    }

    if (discard || replace) {
        MetadataConfirmation(
            discard = discard, title = title, savedTags = savedTags,
            onDiscard = onDismiss, onReplace = save,
            onKeep = { discard = false; replace = false }
        )
    }
}

@Composable
private fun MetadataConfirmation(
    discard: Boolean,
    title: String,
    savedTags: String,
    onDiscard: () -> Unit,
    onReplace: () -> Unit,
    onKeep: () -> Unit
) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(if (discard) "Discard changes?" else "Replace newer changes?") },
        text = {
            Text(
                if (discard) "Your edits to the title and tags won’t be saved."
                else "The title or tags changed while you were editing. Replace these saved values?\n\n" +
                    "$title\n${savedTags.ifBlank { "No tags" }}",
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = {
            if (discard) QuietPrimaryButton("Discard", onDiscard) else QuietPrimaryButton("Replace", onReplace)
        },
        dismissButton = { QuietSecondaryButton("Keep editing", onKeep) },
        containerColor = colors.surfaceRaised, titleContentColor = colors.ink, textContentColor = colors.inkMuted
    )
}

/** The dialog owns its IME insets. Only the fields scroll; the actions stay above the keyboard. */
@Composable
private fun MetadataWindow(
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    enabled: Boolean,
    tagPrefix: String,
    content: @Composable () -> Unit
) {
    val colors = KikuTheme.colors
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().pointerInput(onDismiss) { detectTapGestures { onDismiss() } })
            Surface(
                modifier = Modifier.padding(KikuSpacing.screen).widthIn(max = 560.dp).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceRaised, contentColor = colors.ink
            ) {
                Column(Modifier.padding(KikuSpacing.large)) {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(KikuSpacing.medium)
                    ) { content() }
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = KikuSpacing.large),
                        horizontalArrangement = Arrangement.spacedBy(KikuSpacing.small, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(KikuSpacing.small)
                    ) {
                        QuietSecondaryButton("Cancel", onDismiss)
                        QuietPrimaryButton("Save", onSave, Modifier.testTag("$tagPrefix-metadata-save"), enabled)
                    }
                }
            }
        }
    }
}
