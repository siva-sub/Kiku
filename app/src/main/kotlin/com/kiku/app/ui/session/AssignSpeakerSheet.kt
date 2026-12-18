package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietRow
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietTextField
import com.kiku.core.MeetingParticipant
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile
import com.kiku.core.Utterance

/**
 * Start with just the selected turns. A whole-speaker move or two-way swap is always an explicit choice.
 */
@Composable
internal fun AssignSpeakerSheet(
    lines: List<Utterance>,
    transcript: List<Utterance>,
    participants: List<MeetingParticipant>,
    profiles: List<SpeakerProfile>,
    onAssign: (SpeakerCorrectionScope, String?) -> Unit,
    onSwap: (String, String) -> Unit,
    onMove: (String, String?) -> Unit,
    onAssignNew: (name: String, scope: SpeakerCorrectionScope, profileId: String?) -> Unit,
    onManageParticipants: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    val ids = remember(lines) { lines.mapTo(LinkedHashSet()) { it.id } }
    val choices = remember(ids, transcript) { speakerScopeChoices(ids, transcript) }
    val swap = remember(ids, transcript) { speakerSwapOptions(ids, transcript) }
    var chosenScope by remember(ids, transcript) { mutableIntStateOf(0) }
    var createOpen by remember(ids, transcript) { mutableStateOf(false) }
    val scope = choices.getOrNull(chosenScope)?.scope
    QuietSheet(
        title = if (lines.size == 1) "Change speaker" else "Assign speaker",
        onDismiss = onDismiss,
        fraction = 0.8f,
        modifier = Modifier.testTag("assign-speaker-sheet")
    ) {
        if (choices.isEmpty()) {
            Text("These turns are no longer visible. Select the turns again.", color = colors.ink)
            return@QuietSheet
        }
        Text(
            "This meeting only. Saved profiles and voiceprints stay unchanged.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        ScopeChoices(choices, chosenScope) { chosenScope = it }
        if (swap != null) {
            val swapping = chosenScope == choices.size
            QuietRadioOption(
                label = "Swap speakers",
                detail = "Exchange both sets of turns. ${swap.source.label}: ${turnCount(swap.source.count)}.",
                selected = swapping,
                onSelect = { chosenScope = choices.size },
                modifier = Modifier.testTag("assign-scope-swap")
            )
            if (swapping) {
                SwapTargets(swap, onSwap)
                return@QuietSheet
            }
        }
        Spacer(Modifier.height(12.dp))
        TargetRows(transcript, participants, scope, onAssign, onMove)
        Spacer(Modifier.height(8.dp))
        QuietPrimaryButton(
            "Create participant and assign",
            onClick = { createOpen = true },
            enabled = scope != null,
            modifier = Modifier.testTag("assign-create-participant")
        )
        Spacer(Modifier.height(8.dp))
        QuietSecondaryButton(
            "Add or manage participants",
            onClick = onManageParticipants,
            modifier = Modifier.testTag("assign-manage-participants")
        )
    }
    if (createOpen && scope != null) {
        AssignNewParticipantDialog(
            profiles = profiles,
            onAssign = { name, profileId ->
                onAssignNew(name, scope, profileId)
                createOpen = false
            },
            onDismiss = { createOpen = false }
        )
    }
}

@Composable
private fun ScopeChoices(
    choices: List<SpeakerScopeChoice>,
    chosenScope: Int,
    onChosen: (Int) -> Unit
) {
    Spacer(Modifier.height(12.dp))
    choices.forEachIndexed { index, choice ->
        QuietRadioOption(
            label = if (index == 0 && choice.count == 1) "This turn only" else choice.label,
            selected = chosenScope == index,
            onSelect = { onChosen(index) },
            modifier = Modifier.testTag(if (index == 0) "assign-scope-selected" else "assign-scope-speaker"),
            enabled = choice.enabled,
            detail = if (choice.enabled) null else "Select turns from one identified speaker or voice cluster."
        )
    }
}

@Composable
private fun SwapTargets(options: SpeakerSwapOptions, onSwap: (String, String) -> Unit) {
    val colors = KikuTheme.colors
    val source = options.source
    var pending by remember(options) { mutableStateOf<SpeakerTrack?>(null) }
    Spacer(Modifier.height(12.dp))
    Text("Swap ${source.label} with", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    options.targets.forEach { target ->
        QuietRow(
            title = target.label,
            detail = "${turnCount(target.count)} · first at ${target.firstStamp}",
            onClick = { pending = target },
            modifier = Modifier.testTag("swap-target-${target.key}")
        )
    }
    pending?.let { target ->
        AlertDialog(
            onDismissRequest = { pending = null },
            modifier = Modifier.testTag("swap-speakers-dialog"),
            title = { Text("Swap speakers in this meeting?") },
            text = {
                Text(
                    "${source.label} → ${target.label}: ${turnCount(source.count)}\n" +
                        "${target.label} → ${source.label}: ${turnCount(target.count)}\n\n" +
                        "Hidden turns stay unchanged. You can undo both changes together.",
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                QuietPrimaryButton(
                    "Swap speakers",
                    onClick = {
                        pending = null
                        onSwap(source.key, target.key)
                    },
                    modifier = Modifier.testTag("swap-speakers-confirm")
                )
            },
            dismissButton = { QuietSecondaryButton("Cancel", { pending = null }) },
            containerColor = colors.surfaceRaised,
            titleContentColor = colors.ink,
            textContentColor = colors.inkMuted
        )
    }
}

@Composable
private fun TargetRows(
    transcript: List<Utterance>,
    participants: List<MeetingParticipant>,
    scope: SpeakerCorrectionScope?,
    onAssign: (SpeakerCorrectionScope, String?) -> Unit,
    onMove: (String, String?) -> Unit
) {
    if (scope is SpeakerCorrectionScope.Speaker) {
        val tracks = remember(transcript, participants) { speakerTracks(transcript, participants) }
        val source = tracks.firstOrNull { it.key == scope.storageKey }
        if (source != null && source.speaker !is SpeakerLabel.LocalParticipant) {
            SpeakerMoveOptions(source, tracks, onMove)
            return
        }
    }
    Text("Assign to", color = KikuTheme.colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    QuietRow(
        title = participantScopeLabel(null),
        detail = "The speech stays; the identity is removed.",
        onClick = { scope?.let { onAssign(it, null) } },
        modifier = Modifier.testTag("assign-target-unknown")
    )
    participants.forEach { participant ->
        QuietRow(
            title = participant.displayName,
            detail = if (participant.profileId != null) {
                "Linked saved profile · this meeting"
            } else {
                "Meeting participant"
            },
            onClick = { scope?.let { onAssign(it, participant.id) } },
            modifier = Modifier.testTag("assign-target-${participant.id}")
        )
    }
    if (participants.isEmpty()) {
        Text(
            "No one is in this meeting's roster yet. Add a participant, then assign the turns to them.",
            color = KikuTheme.colors.inkMuted,
            fontSize = 13.sp
        )
    }
}

/** Creates the meeting participant and assigns the chosen scope in one atomic controller operation. */
@Composable
private fun AssignNewParticipantDialog(
    profiles: List<SpeakerProfile>,
    onAssign: (name: String, profileId: String?) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var profileId by remember { mutableStateOf<String?>(null) }
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("assign-new-participant-dialog"),
        title = { Text("New participant for this assignment") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "One Undo step creates the participant and assigns the selected turns. A linked profile keeps " +
                        "its own name and voiceprint.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                QuietTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "Name in this meeting",
                    modifier = Modifier.testTag("assign-new-name")
                )
                QuietRadioOption(
                    label = "Meeting-only name (no saved profile)",
                    selected = profileId == null,
                    onSelect = { profileId = null },
                    modifier = Modifier.testTag("assign-new-profile-none")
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
                        modifier = Modifier.testTag("assign-new-profile-${profile.id.value}")
                    )
                }
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Create and assign",
                onClick = { if (name.isNotBlank()) onAssign(name.trim(), profileId) },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("assign-new-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}
