package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.SessionDocument
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.AppNotice
import com.kiku.app.ui.sessions.canMoveSession
import com.kiku.core.Citation
import com.kiku.core.TranscriptIndex
import com.kiku.core.Utterance

@Composable
internal fun SessionBody(
    controller: AppController,
    snapshot: AppSnapshot,
    document: SessionDocument,
    index: TranscriptIndex,
    player: SessionPlayer,
    pane: SessionPane,
    onPane: (SessionPane) -> Unit,
    selectedId: String?,
    focusLineId: String?,
    onFocusConsumed: () -> Unit,
    onSelectLine: (Utterance) -> Unit,
    onSpeakerClick: (Utterance) -> Unit,
    onCitation: (Citation) -> Unit,
    transcriptListState: LazyListState,
    notesListState: LazyListState,
    onBack: () -> Unit,
    overlays: SessionOverlayState,
    onParticipants: () -> Unit,
    edit: TranscriptEditState,
    notice: String?,
    onDismissNotice: () -> Unit,
    onToggleSelectionMode: () -> Unit,
    onToggleSelection: (String) -> Unit,
    onTurnActions: (Utterance) -> Unit,
    onAddTurn: () -> Unit,
    onAssignSelection: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxSize().background(KikuTheme.colors.surface)) {
        val reader = pane == SessionPane.TRANSCRIPT
        val shown = remember(document.transcript) { readableTurns(document.transcript) }
        if (edit.editingId != null) {
            EditingHeader(document.title)
        } else if (reader && edit.selectionMode) {
            SelectionToolbar(edit, shown, onAssignSelection) { ids ->
                controller.removeTranscriptTurns(document.id, ids)
            }
        } else if (reader && edit.finding) {
            FindTurnsBar(edit, shown, transcriptListState)
        } else {
            SessionHeader(
                document = document,
                durationMs = sessionDurationMs(index, player),
                archived = snapshot.isArchived(document.id),
                draft = snapshot.isDraft(document.id),
                canMove = snapshot.canMoveSession(document.id),
                onArchive = { overlays.requestArchive(controller, snapshot, document.id) },
                overlays = overlays,
                onBack = onBack
            )
            SessionSegments(selected = pane, onSelect = onPane)
            if (pane == SessionPane.TRANSCRIPT) MeetingEditBar(
                speakerCount = remember(document.transcript, document.participants) {
                    speakerTracks(document.transcript, document.participants).size
                },
                canUndo = document.canUndo,
                canRedo = document.canRedo,
                onParticipants = onParticipants,
                onUndo = onUndo,
                onRedo = onRedo,
                onFind = { player.pause(); edit.finding = true },
                onSelect = { player.pause(); onToggleSelectionMode() },
                onAdd = onAddTurn
            )
            ReviewTools(snapshot, document, controller, pane, onPane, player)
        }
        SessionStatus(snapshot, controller)
        when (pane) {
            SessionPane.TRANSCRIPT -> TranscriptPane(
                document = document,
                index = index,
                player = player,
                listState = transcriptListState,
                selectedId = selectedId,
                focusLineId = focusLineId,
                onFocusConsumed = onFocusConsumed,
                onSelectLine = onSelectLine,
                controller = controller,
                onSpeakerClick = onSpeakerClick,
                edit = edit,
                notice = notice,
                onDismissNotice = onDismissNotice,
                onToggleSelection = onToggleSelection,
                onTurnActions = onTurnActions,
                modifier = Modifier.weight(1f)
            )
            SessionPane.NOTES -> NotesPane(
                document = document,
                index = index,
                snapshot = snapshot,
                notesListState = notesListState,
                onSaveMyNotes = { controller.saveMyNotes(document.id, it) },
                onGenerate = { template, thinking ->
                    if (thinking == null) controller.generateNotes(document.id, template)
                    else controller.generateNotesWithThinking(document.id, template, thinking)
                },
                onCancel = controller::cancelNotes,
                onRestoreVersion = { controller.restoreVersion(document.id, it) },
                onEditBullet = { position, text -> controller.editBullet(document.id, position, text) },
                onCitation = onCitation,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ReviewTools(
    snapshot: AppSnapshot, document: SessionDocument, controller: AppController, pane: SessionPane,
    onPane: (SessionPane) -> Unit, player: SessionPlayer
) {
    val allowAi = snapshot.aiEnabled && snapshot.availableToAi(document.id)
    if (pane == SessionPane.TRANSCRIPT && allowAi) VoiceReview(snapshot, document, controller, player::pause)
    val readingNotes = pane == SessionPane.NOTES
    NotesReviewBanner(
        visible = allowAi && document.notesNeedReview,
        reviewLabel = if (readingNotes) "Review transcript" else "Review notes",
        onReview = { onPane(if (readingNotes) SessionPane.TRANSCRIPT else SessionPane.NOTES) }
    )
}

@Composable
private fun sessionDurationMs(index: TranscriptIndex, player: SessionPlayer): Long {
    val transcriptDuration = remember(index) { index.durationMs }
    val recordingDuration by remember(player) { derivedStateOf { player.cursor.durationMs } }
    return maxOf(transcriptDuration, recordingDuration)
}

@Composable
private fun SessionStatus(snapshot: AppSnapshot, controller: AppController) {
    AppNotice(snapshot, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), controller::refresh)
    snapshot.finalProgress?.let { progress ->
        LinearProgressIndicator(
            progress = { progress.coerceIn(0.0, 1.0).toFloat() },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp)
                .testTag("final-pass-progress"),
            color = KikuTheme.colors.live,
            trackColor = KikuTheme.colors.edge
        )
    }
}
