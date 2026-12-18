package com.kiku.app.ui.session

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.kiku.app.controller.SessionDocument
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.core.MeetingParticipant
import com.kiku.core.SpeakerProfile

/**
 * The roster belongs to one meeting. Adding, renaming, linking, merging and removing participants never
 * renames a saved person, writes a voiceprint, or edits another meeting.
 */
@Composable
internal fun ParticipantSheet(
    document: SessionDocument,
    profiles: List<SpeakerProfile>,
    onAdd: (name: String, profileId: String?) -> Unit,
    onRename: (participantId: String, name: String) -> Unit,
    onRemove: (participantId: String) -> Unit,
    onLinkProfile: ((participantId: String, profileId: String?) -> Unit)?,
    onMerge: ((sourceId: String, targetId: String) -> Unit)?,
    onDismiss: () -> Unit,
    onNameSpeaker: (storageKey: String, name: String) -> Unit,
    onConfirmSpeaker: (personId: String, name: String) -> Unit,
    onMoveSpeaker: (sourceKey: String, targetKey: String?) -> Unit
) {
    var addOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<MeetingParticipant?>(null) }
    var removing by remember { mutableStateOf<MeetingParticipant?>(null) }
    var linking by remember { mutableStateOf<MeetingParticipant?>(null) }
    var merging by remember { mutableStateOf<MeetingParticipant?>(null) }

    QuietSheet(
        title = "People in this meeting",
        onDismiss = onDismiss,
        fraction = 0.8f,
        modifier = Modifier.testTag("participant-sheet")
    ) {
        ParticipantIntro(onAdd = { addOpen = true })
        MeetingSpeakerReview(
            document = document,
            onName = onNameSpeaker,
            onConfirm = onConfirmSpeaker,
            onMove = onMoveSpeaker
        )
        if (document.participants.isEmpty()) EmptyParticipantsNote()
        ParticipantRows(
            participants = document.participants,
            canLink = onLinkProfile != null,
            canMerge = onMerge != null && document.participants.size > 1,
            onRename = { renaming = it },
            onRemove = { removing = it },
            onLink = { linking = it },
            onMerge = { merging = it }
        )
    }

    ParticipantDialogsHost(
        profiles = profiles,
        participants = document.participants,
        addOpen = addOpen,
        renaming = renaming,
        removing = removing,
        linking = linking,
        merging = merging,
        onAdd = { name, profileId ->
            onAdd(name, profileId)
            addOpen = false
        },
        onRename = { participant, name ->
            onRename(participant.id, name)
            renaming = null
        },
        onRemove = { participant ->
            onRemove(participant.id)
            removing = null
        },
        onLink = { participant, profileId ->
            onLinkProfile?.invoke(participant.id, profileId)
            linking = null
        },
        onMerge = { source, targetId ->
            onMerge?.invoke(source.id, targetId)
            merging = null
        },
        onDismissAdd = { addOpen = false },
        onDismissRename = { renaming = null },
        onDismissRemove = { removing = null },
        onDismissLink = { linking = null },
        onDismissMerge = { merging = null }
    )
}

@Composable
private fun ParticipantDialogsHost(
    profiles: List<SpeakerProfile>,
    participants: List<MeetingParticipant>,
    addOpen: Boolean,
    renaming: MeetingParticipant?,
    removing: MeetingParticipant?,
    linking: MeetingParticipant?,
    merging: MeetingParticipant?,
    onAdd: (String, String?) -> Unit,
    onRename: (MeetingParticipant, String) -> Unit,
    onRemove: (MeetingParticipant) -> Unit,
    onLink: (MeetingParticipant, String?) -> Unit,
    onMerge: (MeetingParticipant, String) -> Unit,
    onDismissAdd: () -> Unit,
    onDismissRename: () -> Unit,
    onDismissRemove: () -> Unit,
    onDismissLink: () -> Unit,
    onDismissMerge: () -> Unit
) {
    if (addOpen) {
        AddParticipantDialog(profiles = profiles, onAdd = onAdd, onDismiss = onDismissAdd)
    }
    renaming?.let { participant ->
        RenameParticipantDialog(
            participant = participant,
            onRename = { name -> onRename(participant, name) },
            onDismiss = onDismissRename
        )
    }
    removing?.let { participant ->
        RemoveParticipantDialog(
            participant = participant,
            onRemove = { onRemove(participant) },
            onDismiss = onDismissRemove
        )
    }
    linking?.let { participant ->
        LinkProfileDialog(
            participant = participant,
            profiles = profiles,
            onLink = { profileId -> onLink(participant, profileId) },
            onDismiss = onDismissLink
        )
    }
    merging?.let { source ->
        MergeParticipantDialog(
            source = source,
            targets = participants.filterNot { it.id == source.id },
            onMerge = { targetId -> onMerge(source, targetId) },
            onDismiss = onDismissMerge
        )
    }
}

@Composable
private fun ParticipantRow(
    participant: MeetingParticipant,
    canLink: Boolean,
    canMerge: Boolean,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    onLink: () -> Unit,
    onMerge: () -> Unit
) {
    val colors = KikuTheme.colors
    Column(Modifier.testTag("participant-row-${participant.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                participant.displayName,
                color = colors.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            QuietChip(
                if (participant.profileId != null) "saved profile linked" else "meeting only",
                tone = if (participant.profileId != null) ChipTone.INFO else ChipTone.NEUTRAL
            )
        }
        FlowRow {
            QuietTextAction("Rename", onRename, modifier = Modifier.testTag("participant-rename-${participant.id}"))
            QuietTextAction("Remove", onRemove, modifier = Modifier.testTag("participant-remove-${participant.id}"))
            if (canLink) {
                QuietTextAction(
                    if (participant.profileId != null) "Change link" else "Link profile",
                    onLink,
                    modifier = Modifier.testTag("participant-link-${participant.id}")
                )
            }
            if (canMerge) {
                QuietTextAction(
                    "Merge into…",
                    onMerge,
                    modifier = Modifier.testTag("participant-merge-${participant.id}")
                )
            }
        }
    }
}

@Composable
private fun ParticipantRows(
    participants: List<MeetingParticipant>,
    canLink: Boolean,
    canMerge: Boolean,
    onRename: (MeetingParticipant) -> Unit,
    onRemove: (MeetingParticipant) -> Unit,
    onLink: (MeetingParticipant) -> Unit,
    onMerge: (MeetingParticipant) -> Unit
) {
    participants.forEach { participant ->
        ParticipantRow(
            participant = participant,
            canLink = canLink,
            canMerge = canMerge,
            onRename = { onRename(participant) },
            onRemove = { onRemove(participant) },
            onLink = { onLink(participant) },
            onMerge = { onMerge(participant) }
        )
    }
}


@Composable
private fun ParticipantIntro(onAdd: () -> Unit) {
    Text(
        "These are meeting participants, not global contacts. Renaming or removing one keeps the saved " +
            "profile and voiceprint untouched and never changes another meeting.",
        color = KikuTheme.colors.inkMuted,
        fontSize = 13.sp
    )
    Spacer(Modifier.height(12.dp))
    QuietPrimaryButton(
        "Add participant",
        onClick = onAdd,
        modifier = Modifier.testTag("participant-add")
    )
    Spacer(Modifier.height(8.dp))
}


@Composable
private fun EmptyParticipantsNote() {
    Text(
        "No manual participants yet. Add a participant to assign turns to a meeting-only name.",
        color = KikuTheme.colors.inkMuted,
        fontSize = 13.sp
    )
}
