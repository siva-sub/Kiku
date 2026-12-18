package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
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
import com.kiku.app.controller.SessionDocument
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.RenameSpeakerDialog
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.session.isSpecificSpeaker

private fun SpeakerLabel.needsReview(): Boolean = when (this) {
    is SpeakerLabel.Maybe, SpeakerLabel.Unknown, SpeakerLabel.MicrophoneOther -> true
    is SpeakerLabel.LocalParticipant -> false
    else -> isSpecificSpeaker()
}

/** A stream fallback is not a person. Only a specific cluster can be reassigned as a group. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MeetingSpeakerReview(
    document: SessionDocument,
    onName: (String, String) -> Unit,
    onConfirm: (String, String) -> Unit,
    onMove: (String, String?) -> Unit
) {
    val colors = KikuTheme.colors
    val raw = remember(document.transcript) {
        document.transcript.filter { !it.hiddenByUser && it.droppedReason == null && it.speaker.needsReview() }
            .groupBy { it.speaker.storageKey }
    }
    if (raw.isEmpty()) return
    val tracks = remember(document.transcript, document.participants) {
        speakerTracks(document.transcript, document.participants)
    }
    var naming by remember(raw) { mutableStateOf<SpeakerLabel?>(null) }
    var choosing by remember(raw, tracks) { mutableStateOf<SpeakerTrack?>(null) }
    var pending by remember(raw, tracks) { mutableStateOf<PendingSpeakerMove?>(null) }
    TranscriptSpeakerIntro(tracks)
    for ((key, lines) in raw) {
        val speaker = lines.first().speaker
        val track = tracks.firstOrNull { it.key == key }
        Column(Modifier.testTag("speaker-review-$key")) {
            FlowRow {
                QuietChip(track?.label ?: speaker.display)
                Text(" · ${turnCount(lines.size)}", color = colors.inkMuted, fontSize = 12.sp)
            }
            Text(lines.first().displayText.take(80), color = colors.inkMuted, fontSize = 12.sp)
            when {
                speaker is SpeakerLabel.Maybe -> QuietTextAction("Confirm…", onClick = { naming = speaker })
                track != null -> SpeakerActions(
                    track, canMerge = tracks.size > 1,
                    onName = { naming = speaker },
                    onMerge = { choosing = track },
                    onRemove = { pending = PendingSpeakerMove(track, null) }
                )
                else -> Text("Select individual turns in the transcript to assign them.",
                    color = colors.inkMuted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
    naming?.let { speaker ->
        if (speaker is SpeakerLabel.Maybe) {
            ConfirmMatchDialog(speaker, raw.getValue(speaker.storageKey).size, onConfirm) { naming = null }
        } else {
            RenameSpeakerDialog(speaker, onRename = { name ->
                onName(speaker.storageKey, name)
                naming = null
            }, onDismiss = { naming = null })
        }
    }
    choosing?.let { source ->
        SpeakerTargetDialog(source, tracks, onChoose = {
            choosing = null
            pending = it
        }, onDismiss = { choosing = null })
    }
    pending?.let { move ->
        ConfirmSpeakerMove(move, onMove) { pending = null }
    }
}

@Composable
private fun TranscriptSpeakerIntro(tracks: List<SpeakerTrack>) {
    val colors = KikuTheme.colors
    Text("Speakers in the transcript", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = colors.ink)
    if (tracks.size > 1 && tracks.any { it.speaker !is SpeakerLabel.LocalParticipant }) {
        Text("Same person listed twice? Merge their turns under one label.",
            color = colors.inkMuted, fontSize = 13.sp)
    }
    Spacer(Modifier.height(6.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerActions(
    track: SpeakerTrack,
    canMerge: Boolean,
    onName: () -> Unit,
    onMerge: () -> Unit,
    onRemove: () -> Unit
) {
    FlowRow {
        if (track.speaker != SpeakerLabel.You && track.speaker !is SpeakerLabel.Named) {
            QuietTextAction("Name", onClick = onName)
        }
        if (canMerge) {
            QuietTextAction("Merge into…", onMerge, modifier = Modifier.testTag("speaker-merge-${track.key}"))
        }
        QuietTextAction("Remove label", onRemove, modifier = Modifier.testTag("speaker-remove-${track.key}"))
    }
}

@Composable
private fun ConfirmMatchDialog(
    speaker: SpeakerLabel.Maybe,
    count: Int,
    onConfirm: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Confirm ${speaker.name}?") },
        text = { Text("Confirm this suggested match for ${turnCount(count)} in this meeting.") },
        confirmButton = {
            QuietPrimaryButton("Confirm", onClick = {
                onConfirm(speaker.person.value, speaker.name)
                onDismiss()
            }, modifier = Modifier.testTag("rename-speaker-confirm-maybe"))
        },
        dismissButton = { QuietSecondaryButton("Cancel", onClick = onDismiss) },
        containerColor = KikuTheme.colors.surfaceRaised,
        titleContentColor = KikuTheme.colors.ink,
        textContentColor = KikuTheme.colors.inkMuted
    )
}
