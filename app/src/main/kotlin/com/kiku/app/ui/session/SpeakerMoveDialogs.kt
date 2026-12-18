package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRow
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.core.SpeakerLabel

@Composable
internal fun SpeakerMoveOptions(
    source: SpeakerTrack,
    tracks: List<SpeakerTrack>,
    onMove: (String, String?) -> Unit
) {
    var pending by remember(source, tracks) { mutableStateOf<PendingSpeakerMove?>(null) }
    QuietRow(
        title = "Remove label",
        detail = "Keep the speech and mark ${turnCount(source.count)} as Unknown.",
        onClick = { pending = PendingSpeakerMove(source, null) },
        modifier = Modifier.testTag("speaker-remove-${source.key}")
    )
    if (tracks.size > 1) {
        Text("Merge ${source.label} into", color = KikuTheme.colors.ink, fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold)
        SpeakerTargets(source, tracks) { pending = it }
    }
    pending?.let { move -> ConfirmSpeakerMove(move, onMove) { pending = null } }
}

@Composable
internal fun SpeakerTargetDialog(
    source: SpeakerTrack,
    tracks: List<SpeakerTrack>,
    onChoose: (PendingSpeakerMove) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Merge ${source.label} into…") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Move ${turnCount(source.count)} to one speaker in this meeting.")
                SpeakerTargets(source, tracks, onChoose)
            }
        },
        confirmButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = KikuTheme.colors.surfaceRaised,
        titleContentColor = KikuTheme.colors.ink,
        textContentColor = KikuTheme.colors.inkMuted
    )
}

@Composable
private fun SpeakerTargets(source: SpeakerTrack, tracks: List<SpeakerTrack>, onChoose: (PendingSpeakerMove) -> Unit) {
    tracks.filterNot { it.key == source.key }.forEach { target ->
        val kind = if (target.speaker is SpeakerLabel.LocalParticipant) "Meeting participant" else "Transcript voice"
        val detail = target.firstStamp?.let { "${turnCount(target.count)} · first at $it" } ?: "no turns yet"
        QuietRow(
            title = target.label,
            detail = "$kind · $detail",
            onClick = { onChoose(PendingSpeakerMove(source, target)) },
            modifier = Modifier.testTag("speaker-target-${target.key}")
        )
    }
}

@Composable
internal fun ConfirmSpeakerMove(move: PendingSpeakerMove, onMove: (String, String?) -> Unit, onDismiss: () -> Unit) {
    val (source, target) = move
    val change = if (target == null) {
        "${turnCount(source.count)} from ${source.label} will show as Unknown."
    } else {
        "${source.label} → ${target.label}: ${turnCount(source.count)}\n" +
            "After merge: ${target.label} · ${turnCount(source.count + target.count)}"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (target == null) "Remove speaker label?" else "Merge speakers?") },
        text = {
            Text(
                "$change\n\nOnly visible turns in this meeting change. No speech is deleted. " +
                    "Saved profiles stay unchanged. You can undo this edit.",
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = {
            QuietPrimaryButton(
                if (target == null) "Remove label" else "Merge speakers",
                onClick = {
                    onDismiss()
                    onMove(source.key, target?.key)
                },
                modifier = Modifier.testTag("speaker-move-confirm")
            )
        },
        dismissButton = {
            QuietSecondaryButton("Cancel", onDismiss, modifier = Modifier.testTag("speaker-move-cancel"))
        },
        containerColor = KikuTheme.colors.surfaceRaised,
        titleContentColor = KikuTheme.colors.ink,
        textContentColor = KikuTheme.colors.inkMuted
    )
}
