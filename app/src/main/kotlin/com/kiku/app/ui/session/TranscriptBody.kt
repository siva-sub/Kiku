package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.SessionDocument
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.TranscriptRow
import com.kiku.core.LineHighlight
import com.kiku.core.SpeakerLabel
import com.kiku.core.TranscriptIndex
import com.kiku.core.Utterance

@Composable
internal fun TranscriptBody(
    document: SessionDocument,
    index: TranscriptIndex,
    player: SessionPlayer,
    hasAudio: Boolean,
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
    val displayed = remember(document.transcript) { readableTurns(document.transcript) }
    val concurrent = remember(displayed) { intersectingTurns(displayed) }
    val following by remember(player) { derivedStateOf { player.cursor.following } }
    val active by remember(index, player, hasAudio) {
        derivedStateOf { if (hasAudio) index.activeAt(player.cursor.positionMs) else null }
    }
    val highlights = remember(index, active) { TurnHighlights(index, active) }
    TranscriptScrollEffects(
        transcript = displayed,
        listState = listState,
        player = player,
        activeId = highlights.followedId(selectedId),
        following = following && edit.reading,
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
                        InlineTurnEditor(document, displayed, line, edit, player, controller)
                    } else {
                        val mark = highlights.visible(line.id, selectedId, edit)
                        ReadingRow(line, mark, hasAudio, document.dualRecording, edit, onTurnActions, onToggleSelection,
                            onSelectLine, onSpeakerClick, line.id in concurrent || line.speaker == SpeakerLabel.Overlap)
                    }
                }
            }
            if (edit.reading && !following && hasAudio) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(colors.ink)
                ) {
                    androidx.compose.material3.TextButton(
                        onClick = player::resumeFollowing, modifier = Modifier.testTag("session-jump-to-line")
                    ) { Text("Follow playback", color = colors.surface) }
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

/** Rebuild the full map only at turn boundaries, not on every player tick or tap. */
private class TurnHighlights(private val index: TranscriptIndex, private val active: Utterance?) {
    private val marks = active?.let { index.highlights(it.startMs, selectedId = null) }.orEmpty()

    // Simultaneous speakers can share a start. Follow the one the reader actually tapped.
    fun followedId(selectedId: String?): String? =
        selectedId?.takeIf { active != null && index.utterance(it)?.startMs == active.startMs } ?: active?.id

    fun visible(id: String, selectedId: String?, edit: TranscriptEditState): LineHighlight = when {
        edit.finding -> if (id == edit.foundId) LineHighlight.SELECTED else LineHighlight.UPCOMING
        edit.selectionMode -> LineHighlight.UPCOMING
        id == selectedId -> LineHighlight.SELECTED
        id == active?.id && id != followedId(selectedId) -> LineHighlight.UPCOMING
        else -> marks[id] ?: LineHighlight.UPCOMING
    }
}

@Composable
private fun TranscriptScrollEffects(
    transcript: List<Utterance>,
    listState: LazyListState,
    player: SessionPlayer,
    activeId: String?,
    following: Boolean,
    focusLineId: String?,
    onFocusConsumed: () -> Unit
) {
    val immediate = com.kiku.app.ui.LocalReduceMotion.current
    suspend fun show(position: Int) {
        if (position < 0) return
        if (immediate) listState.scrollToItem(position) else listState.animateScrollToItem(position)
    }
    LaunchedEffect(player, listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start && player.cursor.hasAudio) player.readerScrolled()
        }
    }
    LaunchedEffect(activeId, following, focusLineId) {
        if (focusLineId == null && following && activeId != null) {
            val position = transcript.indexOfFirst { it.id == activeId }
            show(position)
        }
    }
    LaunchedEffect(focusLineId) {
        val target = focusLineId ?: return@LaunchedEffect
        val position = transcript.indexOfFirst { it.id == target }
        show(position)
        onFocusConsumed()
    }
}

@Composable
private fun ReadingRow(
    line: Utterance, mark: LineHighlight, hasAudio: Boolean, dual: Boolean, edit: TranscriptEditState,
    onActions: (Utterance) -> Unit, toggle: (String) -> Unit,
    select: (Utterance) -> Unit, speaker: (Utterance) -> Unit, overlaps: Boolean
) {
    val reading = edit.editingId == null && !edit.selectionMode
    val selected = line.id in edit.selectedIds
    TranscriptRow(
        line = line, highlight = mark, showSource = dual,
        selected = selected, selectionMode = edit.selectionMode,
        onClick = when {
            edit.selectionMode -> ({ toggle(line.id) })
            reading -> ({ select(line) })
            else -> null
        },
        onClickLabel = turnActionLabel(edit.selectionMode, selected, hasAudio),
        onEdit = if (reading) ({ edit.begin(line) }) else null,
        onActions = if (reading) ({ onActions(line) }) else null,
        search = if (edit.finding) edit.query.trim() else "",
        overlapAction = if (reading && overlaps) ({
            edit.begin(line)
            edit.timingOpen = true
        }) else null,
        onSpeakerClick = if (reading) speakerAction(line, speaker) else null
    )
}

private fun turnActionLabel(selectionMode: Boolean, selected: Boolean, hasAudio: Boolean): String = when {
    selectionMode && selected -> "Deselect this turn"
    selectionMode || !hasAudio -> "Select this turn"
    else -> "Seek to this turn"
}

private fun speakerAction(line: Utterance, onSpeakerClick: (Utterance) -> Unit): (() -> Unit)? =
    if (line.speaker is SpeakerLabel.Remote || line.speaker is SpeakerLabel.Local ||
        line.speaker is SpeakerLabel.Named) {
        { onSpeakerClick(line) }
    } else {
        null
    }
