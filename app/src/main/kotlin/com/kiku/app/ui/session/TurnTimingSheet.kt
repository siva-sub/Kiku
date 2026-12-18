package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.padding
import com.kiku.app.controller.AppController
import com.kiku.app.models.OfflineSpeech
import com.kiku.app.ui.components.QuietTextAction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.SessionDocument
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.formatClock
import com.kiku.core.MeetingParticipant
import com.kiku.core.Utterance

/** Existing speech stays in the original LazyColumn item beside the editable words. */
@Composable
internal fun InlineTiming(
    document: SessionDocument, transcript: List<Utterance>, line: Utterance, edit: TranscriptEditState,
    player: SessionPlayer, controller: AppController
) {
    val focus = LocalFocusManager.current
    val colors = KikuTheme.colors
    val audio = remember(document.audioFile) { document.audioFile?.takeIf { it.isFile } }
    val duration = player.cursor.durationMs.takeIf { audio != null && it > 0 }
    val limit = duration ?: remember(transcript) { unrecordedLimit(transcript) }
    val original = edit.originalTime ?: return
    val selected = edit.pendingTime ?: original
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            QuietTextAction(if (edit.timingOpen) "Hide timing" else "Timing", {
                focus.clearFocus()
                edit.timingOpen = !edit.timingOpen
            }, Modifier.testTag("edit-turn-timing"))
            Text("${preciseClock(selected.start)} – ${preciseClock(selected.end)}",
                color = if (edit.timeChanged) colors.live else colors.inkMuted, fontSize = 13.sp)
        }
        if (edit.timingOpen) {
            val bounded = constrain(selected, limit)
            TimingPanel(document, transcript, line, bounded, limit, controller) { edit.pendingTime = it }
        }
    }
}

private fun constrain(range: TurnRange, limit: Long): TurnRange {
    val start = range.start.coerceAtMost(limit - 1)
    return TurnRange(start, range.end.coerceIn(start + 1, limit))
}

private fun unrecordedLimit(lines: List<Utterance>) = (lines.maxOfOrNull { it.endMs } ?: 0L) + 3_600_000L

@Composable
private fun TimingPanel(
    document: SessionDocument, transcript: List<Utterance>, line: Utterance?, selected: TurnRange,
    limit: Long, controller: AppController?, onEdit: (TurnRange) -> Unit
) {
    val colors = KikuTheme.colors
    val file = remember(document.audioFile) { document.audioFile?.takeIf { it.isFile } }
    val others = remember(transcript, line) { transcript.filterNot { it.id == line?.id } }
    var window by remember(limit, line) { mutableStateOf(selected.window(limit)) }
    val preview = rememberTimingPreview(file)
    val change: (TurnRange, Boolean) -> Unit = { next, reframe ->
        preview?.stop()
        onEdit(next)
        if (reframe && (next.start <= window.start || next.end >= window.end)) window = next.window(limit)
    }
    Column(Modifier.fillMaxWidth().testTag("inline-timing"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Drag either end to trim, or drag the middle to move.", color = colors.inkMuted, fontSize = 13.sp)
        WaveformTrack(file, window, selected, others, preview?.position, change)
        TimingControls(selected, limit, preview) { change(it, true) }
        val context = remember(transcript, line, selected) { neighbors(transcript, line?.id, selected) }
        OverlapLanes(window, selected, context.overlaps)
        NeighborContext(context)
        val canListen = file != null && OfflineSpeech.bundled
        if (controller != null && line != null && canListen) {
            ClipInspector(document, controller, line.id, selected)
        }
    }
}

/** Only adding a missing sentence needs the additional speaker chooser. */
@Composable
internal fun AddTurnSheet(
    document: SessionDocument, transcript: List<Utterance>, recordedDurationMs: Long?, player: SessionPlayer,
    onAdd: (String, Long, Long, String?) -> Unit, onDismiss: () -> Unit
) {
    val limit = recordedDurationMs ?: remember(transcript) { unrecordedLimit(transcript) }
    val cursor = remember(player) { player.cursor.positionMs }
    var selected by remember(limit) { mutableStateOf(TurnRange.at(cursor, limit)) }
    var text by remember { mutableStateOf("") }
    var speaker by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(player) { player.pause() }
    QuietSheet("Add a transcript turn", onDismiss, Modifier.testTag("manual-turn-dialog"), expanded = true) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TimingPanel(document, transcript, null, selected, limit, null) { selected = it }
            AddTurnFields(text, { text = it }, speaker, { speaker = it }, document.participants)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuietSecondaryButton("Cancel", onDismiss, Modifier.weight(1f))
                QuietPrimaryButton("Add turn", { onAdd(text.trim(), selected.start, selected.end, speaker) },
                    Modifier.weight(1f).testTag("manual-turn-confirm"), enabled = text.isNotBlank())
            }
        }
    }
}

@Composable
private fun NeighborContext(context: TurnNeighbors) {
    val colors = KikuTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        context.previous?.let { Neighbor("Before", it, "timing-previous") }
        context.overlaps.firstOrNull()?.let {
            val count = context.overlaps.size
            val more = if (count > 2) "+${count - 2} more overlapping. " else ""
            Text("${more}Other turns keep their times.", color = colors.inkMuted, fontSize = 12.sp,
                modifier = Modifier.testTag("timing-overlap"))
        }
        context.next?.let { Neighbor("After", it, "timing-next") }
    }
}

@Composable
private fun Neighbor(label: String, line: Utterance, tag: String) {
    val colors = KikuTheme.colors
    Row(Modifier.fillMaxWidth().testTag(tag), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontSize = 12.sp, color = colors.inkMuted,
            fontWeight = FontWeight.SemiBold)
        Text("${formatClock(line.startMs)}  ${line.speaker.display} · ${line.displayText}", fontSize = 13.sp,
            color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun AddTurnFields(
    text: String, onText: (String) -> Unit, participantId: String?, onParticipant: (String?) -> Unit,
    participants: List<MeetingParticipant>
) {
    val colors = KikuTheme.colors
    Column {
        QuietTextField(value = text, onValueChange = onText, label = "Missing words", singleLine = false,
            minLines = 2, modifier = Modifier.testTag("manual-turn-text"))
        Text("Speaker", color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        QuietRadioOption(
            label = participantScopeLabel(null),
            selected = participantId == null,
            onSelect = { onParticipant(null) },
            modifier = Modifier.testTag("manual-turn-participant-unknown")
        )
        participants.forEach { participant ->
            QuietRadioOption(
                label = participantScopeLabel(participant.displayName),
                selected = participantId == participant.id,
                onSelect = { onParticipant(participant.id) },
                modifier = Modifier.testTag("manual-turn-participant-${participant.id}")
            )
        }
    }
}
