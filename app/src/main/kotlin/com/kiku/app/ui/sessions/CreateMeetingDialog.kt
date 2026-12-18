package com.kiku.app.ui.sessions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietTextField
import com.kiku.pipeline.meeting.MetadataEdit
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Create a notes-only meeting without starting a recording or losing a draft on rotation. */
@Composable
fun CreateMeetingDialog(
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
    note: Boolean = false
) {
    var title by rememberSaveable(note) { mutableStateOf("") }
    var discard by rememberSaveable { mutableStateOf(false) }
    var rejectedPaste by rememberSaveable { mutableStateOf(false) }
    // Keep the visible suggestion stable across rotation and across the minute boundary.
    val suggested = rememberSaveable(note) {
        if (note) "" else "Meeting · " + LocalDateTime.now()
            .format(DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault()))
    }
    val draft = remember(title, suggested) { MetadataEdit(title.ifBlank { suggested }, emptyList()) }
    val error = if (rejectedPaste) "That paste was too long. Try a shorter title." else draft.error
    val submit: () -> Unit = { if (error == null) onCreate(draft.title) }
    val cancel: () -> Unit = { if (title.isBlank()) onDismiss() else discard = !discard }
    SessionDialog(
        title = when {
            discard -> "Discard this title?"
            note -> "New note"
            else -> "New meeting"
        },
        tag = "create-meeting-dialog",
        onDismiss = cancel
    ) {
        if (discard) {
            QuietPrimaryButton("Keep editing", { discard = false }, Modifier.fillMaxWidth())
            QuietSecondaryButton("Discard", onDismiss, Modifier.fillMaxWidth())
        } else {
            MeetingTitleForm(
                note = note, title = title, suggested = suggested, error = error,
                showError = title.isNotEmpty() || rejectedPaste,
                onValueChange = {
                    // Do not put an unbounded paste into saved instance state.
                    rejectedPaste = it.length > 8_192
                    if (!rejectedPaste) title = it
                },
                submit = submit, cancel = cancel
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeetingTitleForm(
    note: Boolean, title: String, suggested: String, error: String?, showError: Boolean,
    onValueChange: (String) -> Unit, submit: () -> Unit, cancel: () -> Unit
) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var wasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(focus) {
        // Request after the field subscribes to focus interactions so the floating label
        // and the editing cursor cannot occupy the same place on the first frame.
        withFrameNanos { }
        focus.requestFocus()
    }
    LaunchedEffect(keyboardOpen) {
        // Back hides the IME without necessarily clearing the text field’s focus.
        if (wasOpen && !keyboardOpen) manager.clearFocus()
        wasOpen = keyboardOpen
    }
    Text(
        if (note) "Your note will also appear in Sessions." else "Start with notes, without recording.",
        color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodyMedium
    )
    QuietTextField(
        value = title,
        onValueChange = onValueChange,
        label = if (note) "Note title" else "Meeting title (optional)",
        placeholder = if (note) "Weekly review" else suggested,
        imeAction = ImeAction.Done, keyboardActions = KeyboardActions(onDone = { submit() }),
        modifier = Modifier.focusRequester(focus).testTag("create-meeting-input")
    )
    if (error != null && showError) {
        Text(error, color = KikuTheme.colors.error, style = MaterialTheme.typography.bodyMedium)
    }
    FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        QuietTextAction("Cancel", cancel, Modifier.testTag("create-meeting-cancel"))
        QuietPrimaryButton(
            if (note) "Create note" else "Create meeting",
            onClick = submit, enabled = error == null, shape = MaterialTheme.shapes.medium,
            modifier = Modifier.testTag("create-meeting-confirm")
        )
    }
}
