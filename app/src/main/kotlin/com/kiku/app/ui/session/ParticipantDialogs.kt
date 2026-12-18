package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietRow
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextField
import com.kiku.core.MeetingParticipant
import com.kiku.core.SpeakerProfile

@Composable
internal fun AddParticipantDialog(
    profiles: List<SpeakerProfile>,
    onAdd: (name: String, profileId: String?) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var profileId by remember { mutableStateOf<String?>(null) }
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("participant-add-dialog"),
        title = { Text("Add a participant") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "A meeting-only name is enough to assign turns. Linking a saved profile stores only its id " +
                        "here; it does not rename the profile or write a voiceprint.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                QuietTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "Name in this meeting",
                    modifier = Modifier.testTag("participant-add-name")
                )
                Spacer(Modifier.height(8.dp))
                Text("Saved profile (optional)", color = colors.ink, fontSize = 14.sp)
                QuietRadioOption(
                    label = "Meeting-only name (no saved profile)",
                    selected = profileId == null,
                    onSelect = { profileId = null },
                    modifier = Modifier.testTag("participant-add-profile-none")
                )
                profiles.forEach { profile ->
                    QuietRadioOption(
                        label = profile.displayName,
                        detail = "${profile.nameSource.name.lowercase()} · ${profile.enrolledSegments} segments",
                        selected = profileId == profile.id.value,
                        onSelect = {
                            profileId = profile.id.value
                            name = profile.displayName
                        },
                        modifier = Modifier.testTag("participant-add-profile-${profile.id.value}")
                    )
                }
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Add participant",
                onClick = { if (name.isNotBlank()) onAdd(name.trim(), profileId) },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("participant-add-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@Composable
internal fun RenameParticipantDialog(
    participant: MeetingParticipant,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(participant.id, participant.displayName) { mutableStateOf(participant.displayName) }
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("participant-rename-dialog"),
        title = { Text("Rename in this meeting") },
        text = {
            Column {
                Text(
                    "Only this meeting's transcript and participant list change. A saved profile keeps its own " +
                        "name and voiceprint.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                QuietTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "Name",
                    modifier = Modifier.testTag("participant-rename-input")
                )
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Rename",
                onClick = { if (name.isNotBlank()) onRename(name.trim()) },
                enabled = name.isNotBlank() && name.trim() != participant.displayName,
                modifier = Modifier.testTag("participant-rename-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@Composable
internal fun RemoveParticipantDialog(
    participant: MeetingParticipant,
    onRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("participant-remove-dialog"),
        title = { Text("Remove ${participant.displayName} from this meeting?") },
        text = {
            Text(
                "Their speech stays in the transcript and is labelled Unknown. The saved profile and voiceprint " +
                    "are untouched, and no other meeting changes. Undo can restore the assignment.",
                color = colors.inkMuted,
                fontSize = 13.sp
            )
        },
        confirmButton = {
            QuietPrimaryButton(
                "Remove participant",
                onRemove,
                modifier = Modifier.testTag("participant-remove-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@Composable
internal fun LinkProfileDialog(
    participant: MeetingParticipant,
    profiles: List<SpeakerProfile>,
    onLink: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("participant-link-dialog"),
        title = { Text("Link ${participant.displayName} to a saved profile") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Linking stores the profile id on this meeting participant only. The profile's name, " +
                        "voiceprint and other meetings are untouched.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                QuietRow(
                    title = "No saved profile",
                    detail = "Unlink; the meeting-only name stays.",
                    onClick = { onLink(null) },
                    modifier = Modifier.testTag("participant-link-none")
                )
                profiles.forEach { profile ->
                    QuietRow(
                        title = profile.displayName,
                        detail = "${profile.nameSource.name.lowercase()} · ${profile.enrolledSegments} segments",
                        onClick = { onLink(profile.id.value) },
                        modifier = Modifier.testTag("participant-link-${profile.id.value}")
                    )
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
internal fun MergeParticipantDialog(
    source: MeetingParticipant,
    targets: List<MeetingParticipant>,
    onMerge: (targetId: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("participant-merge-dialog"),
        title = { Text("Merge ${source.displayName} into…") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Every turn assigned to ${source.displayName} moves to the chosen participant, then " +
                        "${source.displayName} leaves this meeting roster. One Undo restores it. Saved profiles " +
                        "and other meetings are untouched.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                targets.forEach { target ->
                    QuietRow(
                        title = target.displayName,
                        detail = if (target.profileId != null) "Linked saved profile" else "Meeting participant",
                        onClick = { onMerge(target.id) },
                        modifier = Modifier.testTag("participant-merge-target-${target.id}")
                    )
                }
            }
        },
        confirmButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}
