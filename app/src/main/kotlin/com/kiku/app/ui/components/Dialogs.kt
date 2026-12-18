package com.kiku.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false
) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            if (destructive) {
                QuietPrimaryButton(confirmLabel, onConfirm)
            } else {
                QuietPrimaryButton(confirmLabel, onConfirm)
            }
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RenameSpeakerDialog(
    speaker: SpeakerLabel,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (() -> Unit)? = null
) {
    var name by remember(speaker.display) { mutableStateOf(speaker.display) }
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Who was ${speaker.display}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Naming a cluster relabels every past line in this session. Kiku does not invent names.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                QuietTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "Name",
                    modifier = Modifier.testTag("rename-speaker-input")
                )
            }
        },
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onConfirm != null) {
                    QuietPrimaryButton(
                        "Confirm ${speaker.display.removePrefix("maybe ")}",
                        onClick = onConfirm,
                        modifier = Modifier.testTag("rename-speaker-confirm-maybe")
                    )
                }
                QuietSecondaryButton(
                    "Rename",
                    onClick = { if (name.isNotBlank()) onRename(name.trim()) },
                    enabled = name.isNotBlank() && name.trim() != "You" && name.trim() != "Them",
                    modifier = Modifier.testTag("rename-speaker-confirm")
                )
            }
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@Composable
fun EditBulletDialog(
    initialText: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit this generated line") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "The line is marked edited, so a later regeneration will not silently replace your words.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                QuietTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = "Line",
                    singleLine = false,
                    minLines = 3,
                    modifier = Modifier.testTag("edit-bullet-input")
                )
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Save line",
                onClick = { if (text.isNotBlank()) onSave(text.trim()) },
                enabled = text.isNotBlank(),
                modifier = Modifier.testTag("edit-bullet-save")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@Composable
fun EnrolSpeakerDialog(
    onEnrol: (name: String, isOwner: Boolean) -> Unit,
    onDismiss: () -> Unit,
    replacing: SpeakerProfile? = null,
    ownerExists: Boolean = false,
    defaultOwner: Boolean = false
) {
    var name by remember(replacing?.id) { mutableStateOf(replacing?.displayName.orEmpty()) }
    var isOwner by remember(replacing?.id) { mutableStateOf(replacing?.isOwner ?: defaultOwner) }
    val valid = replacing != null || (name.trim().length in 1..120 && name.none { it in "*:[]\r\n" })
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (replacing == null) "Enrol a voice" else "Re-enrol ${replacing.displayName}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Only this person should speak. Answer three 10-second prompts in a quiet room. " +
                        "Use any language. If you use several, switch between prompts.",
                    color = colors.inkMuted, fontSize = 14.sp
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "The recording is discarded. The biometric voiceprint stays encrypted on this device.",
                    color = colors.inkMuted, fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                if (replacing != null) {
                    Text("This replaces only the voiceprint after a successful check. The profile, tags and " +
                        "owner selection stay the same.", color = colors.ink, fontSize = 13.sp)
                } else {
                    QuietTextField(name, { name = it }, "Person's name", modifier = Modifier.testTag("enrol-name"))
                    if (!ownerExists) {
                        QuietToggleRow(
                            label = "This is me (the owner)",
                            checked = isOwner,
                            onCheckedChange = { isOwner = it },
                            detail = "The owner print anchors which microphone segments are 'You'."
                        )
                    }
                }
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Start enrolment",
                onClick = { onEnrol(name.trim(), isOwner) },
                enabled = valid,
                modifier = Modifier.testTag("enrol-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}
