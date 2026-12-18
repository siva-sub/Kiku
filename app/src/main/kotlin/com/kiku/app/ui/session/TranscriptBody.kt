package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.SessionDocument
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.TranscriptRow
import com.kiku.core.LineHighlight
import com.kiku.core.PlaybackState
import com.kiku.core.SpeakerLabel
import com.kiku.core.TranscriptIndex
import com.kiku.core.Utterance

@Composable
internal fun TranscriptBody(
    document: SessionDocument,
    index: TranscriptIndex,
    player: SessionPlayer,
    listState: LazyListState,
    selectedId: String?,
    focusLineId: String?,
    onFocusConsumed: () -> Unit,
    onSelectLine: (Utterance) -> Unit,
    controller: com.kiku.app.controller.AppController,
    onSpeakerClick: (Utterance) -> Unit,
    edit: TranscriptEditState,
    onToggleSelection: (String) -> Unit,
    onTurnActions: (Utterance) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = KikuTheme.colors
    val cursor = player.cursor
    // Echo-marked and user-hidden lines stay in the durable meeting, but never render in the transcript pane.
    val displayed = remember(document.id, document.transcript) {
        document.transcript.filter {
            it.droppedReason == null && !it.hiddenByUser &&
                it.displayText.isNotBlank()
        }
    }
    val concurrent = remember(displayed) { intersectingTurns(displayed) }
    val marks = remember(cursor.positionMs, selectedId, displayed) {
        index.highlights(cursor.positionMs, selectedId)
    }
    val activeId = index.activeAt(cursor.positionMs)?.id
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) {
        if (dragged) player.readerScrolled()
    }
    TranscriptScrollEffects(
        transcript = displayed,
        listState = listState,
        activeId = activeId,
        following = cursor.following && edit.editingId == null,
        focusLineId = focusLineId,
        onFocusConsumed = onFocusConsumed
    )
    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("session-transcript"),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                items(displayed, key = { it.id }) { line ->
                    if (line.id == edit.editingId) {
                        InlineTurnEditor(line, edit)
                        InlineTiming(document, displayed, line, edit, player, controller)
                    } else {
                        ReadingRow(line, marks[line.id], edit, onTurnActions, onToggleSelection,
                            onSelectLine, onSpeakerClick, line.id in concurrent || line.speaker == SpeakerLabel.Overlap)
                    }
                }
            }
            if (edit.editingId == null && !cursor.following && cursor.state != PlaybackState.UNAVAILABLE) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(colors.ink)
                ) {
                    QuietTextAction(
                        "Jump to the line",
                        onClick = {
                            player.resumeFollowing()
                            index.activeAt(cursor.positionMs)?.let { player.seekTo(it.startMs) }
                        },
                        modifier = Modifier.testTag("session-jump-to-line")
                    )
                }
            }
        }
        TurnEditBar(displayed, edit, player, listState) { line, text ->
            val time = edit.pendingTime
            if (time != null && time != edit.originalTime) {
                controller.retimeTranscriptTurn(document.id, line.id, time.start, time.end,
                    text.takeIf { it != edit.original.trim() })
            } else controller.editTranscriptTurn(document.id, line.id, text)
        }
    }
}

@Composable
fun TranscriptFooter(hasPersonalNotes: Boolean, onOpenNotes: () -> Unit) {
    val colors = KikuTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).background(colors.surfaceRaised).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (hasPersonalNotes) "My notes" else "Jot down a thought",
            color = colors.inkMuted,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f)
        )
        QuietPrimaryButton("Open notes", onOpenNotes, modifier = Modifier.testTag("open-notes"))
    }
}

@Composable
private fun TranscriptScrollEffects(
    transcript: List<Utterance>,
    listState: LazyListState,
    activeId: String?,
    following: Boolean,
    focusLineId: String?,
    onFocusConsumed: () -> Unit
) {
    LaunchedEffect(activeId, following, focusLineId) {
        if (focusLineId == null && following && activeId != null) {
            val position = transcript.indexOfFirst { it.id == activeId }
            if (position >= 0) listState.animateScrollToItem(position)
        }
    }
    LaunchedEffect(focusLineId) {
        val target = focusLineId ?: return@LaunchedEffect
        val position = transcript.indexOfFirst { it.id == target }
        if (position >= 0) listState.animateScrollToItem(position)
        onFocusConsumed()
    }
}

@Composable
private fun ReadingRow(
    line: Utterance, mark: LineHighlight?, edit: TranscriptEditState,
    onActions: (Utterance) -> Unit, toggle: (String) -> Unit,
    select: (Utterance) -> Unit, speaker: (Utterance) -> Unit, overlaps: Boolean
) {
    val reading = edit.editingId == null && !edit.selectionMode
    val editable = reading || (edit.editingId != null && !edit.changed)
    val more = if (reading) ({ onActions(line) }) else null
    TranscriptRow(
        line = line, highlight = mark ?: LineHighlight.UPCOMING,
        selected = line.id in edit.selectedIds, selectionMode = edit.selectionMode,
        onClick = when {
            edit.selectionMode -> ({ toggle(line.id) })
            editable -> ({ edit.begin(line) })
            else -> null
        },
        onTextTap = if (editable) ({ offset -> edit.begin(line, offset) }) else null,
        onLongClick = more, onActions = more,
        overlapAction = if (reading && overlaps) ({
            edit.begin(line)
            edit.timingOpen = true
        }) else null,
        onTimestampClick = if (reading) ({ select(line) }) else null,
        onSpeakerClick = if (reading) speakerAction(line, speaker) else null
    )
}

private fun speakerAction(line: Utterance, onSpeakerClick: (Utterance) -> Unit): (() -> Unit)? =
    if (line.speaker is SpeakerLabel.Remote || line.speaker is SpeakerLabel.Local ||
        line.speaker is SpeakerLabel.Named) {
        { onSpeakerClick(line) }
    } else {
        null
    }
