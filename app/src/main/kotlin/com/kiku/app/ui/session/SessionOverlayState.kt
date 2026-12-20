package com.kiku.app.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.SessionDocument
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.components.RenameSpeakerDialog
import com.kiku.app.ui.sessions.ArchiveDraftDialog
import com.kiku.app.ui.sessions.canMoveSession
import com.kiku.app.ui.titleSourceExplanation
import com.kiku.core.Citation
import com.kiku.core.TranscriptIndex
import com.kiku.core.Utterance
import com.kiku.pipeline.session.PersonalNotesMarkdown

/** All dialog state for a session detail, kept in one place so the screen body stays declarative. */
internal class SessionOverlayState(metadata: MutableState<Boolean>) {
    var actionsOpen by mutableStateOf(false)
    var metadataOpen by metadata
    var archiveDraftOpen by mutableStateOf(false)
    var deleteSessionOpen by mutableStateOf(false)
    var participantsOpen by mutableStateOf(false)
    var renameSpeaker by mutableStateOf<Utterance?>(null)
    var citation by mutableStateOf<Citation?>(null)
    var copied by mutableStateOf(false)

    fun requestArchive(controller: AppController, snapshot: AppSnapshot, id: String) {
        if (!snapshot.canMoveSession(id)) return
        when {
            snapshot.isArchived(id) -> controller.unarchiveSession(id)
            snapshot.isDraft(id) -> archiveDraftOpen = true
            else -> controller.archiveSession(id)
        }
    }
}

@Composable
internal fun rememberSessionOverlayState(documentId: String, versionId: String?): SessionOverlayState {
    val metadata = rememberSaveable(documentId) { mutableStateOf(false) }
    return remember(documentId, versionId) { SessionOverlayState(metadata) }
}

@Composable
internal fun SessionOverlayHost(
    controller: AppController,
    snapshot: AppSnapshot,
    document: SessionDocument,
    index: TranscriptIndex,
    player: SessionPlayer,
    audioAvailable: Boolean,
    state: SessionOverlayState,
    onBack: () -> Unit, onOpenTranscriptCitation: (Citation) -> Unit
) {
    MeetingActionsHost(controller, snapshot, document, player, audioAvailable, state)
    if (state.metadataOpen) {
        MetadataDialog(
            id = document.id,
            title = document.title,
            tags = document.tags,
            source = titleSourceExplanation(document.titleSource),
            onSave = { title, tags ->
                controller.updateSessionMetadata(document.id, title, tags)
                state.metadataOpen = false
            },
            onDismiss = { state.metadataOpen = false }
        )
    }
    MeetingMoveHost(state, document, controller, snapshot.canMoveSession(document.id), onBack)
    state.renameSpeaker?.let { line ->
        RenameSpeakerDialog(
            speaker = line.speaker,
            onRename = { name ->
                controller.renameSpeaker(document.id, line.speaker.storageKey, name)
                state.renameSpeaker = null
            },
            onDismiss = { state.renameSpeaker = null },
            onConfirm = (line.speaker as? com.kiku.core.SpeakerLabel.Maybe)?.let { maybe ->
                {
                    controller.confirmSpeaker(document.id, maybe.person.value, maybe.name)
                    state.renameSpeaker = null
                }
            }
        )
    }
    state.citation?.let { cited ->
        CitationPeekSheet(
            citation = cited,
            index = index,
            audioAvailable = audioAvailable,
            canUndo = document.canUndo,
            sourceHidden = cited.utteranceId in document.hiddenUtteranceIds,
            onDismiss = { state.citation = null },
            onPlay = {
                player.resumeFollowing()
                player.seekTo(cited.atMs)
                player.play()
                state.citation = null
            },
            onOpenTranscript = {
                onOpenTranscriptCitation(cited)
                state.citation = null
            }
        )
    }
}

@Composable
private fun MeetingActionsHost(
    controller: AppController,
    snapshot: AppSnapshot,
    document: SessionDocument,
    player: SessionPlayer,
    audioAvailable: Boolean,
    state: SessionOverlayState
) {
    val context = LocalContext.current
    val archived = snapshot.isArchived(document.id)
    val active = snapshot.availableToAi(document.id)
    val available = snapshot.canBrowseTranscriptVersions &&
        ((audioAvailable && active) || document.transcriptVersions.isNotEmpty())
    var versionsOpen by remember(state, available) { mutableStateOf(false) }
    val cleanup = controller.transcriptCleanup?.takeIf { snapshot.canClean(document, active) }
    var cleanupOpen by remember(state, cleanup) { mutableStateOf(false) }
    val showVersions = {
        state.actionsOpen = false
        versionsOpen = true
    }
    MeetingActionsDialog(
        open = state.actionsOpen,
        archived = archived,
        canMove = snapshot.canMoveSession(document.id),
        onDismiss = { state.actionsOpen = false },
        onEditMetadata = {
            state.actionsOpen = false
            state.metadataOpen = true
        },
        onCopy = {
            state.actionsOpen = false
            state.copied = copyMeetingMarkdown(context, document)
        },
        onExport = {
            state.actionsOpen = false
            controller.exportSession(document.id)
        },
        onArchive = {
            state.actionsOpen = false
            state.requestArchive(controller, snapshot, document.id)
        },
        onDelete = {
            state.actionsOpen = false
            state.deleteSessionOpen = true
        },
        onChat = if (snapshot.aiEnabled && active) ({
            state.actionsOpen = false
            controller.openChatForMeeting(document.id)
        }) else null,
        onCleanup = if (cleanup != null) ({
            state.actionsOpen = false
            cleanupOpen = true
        }) else null,
        onTranscriptVersions = showVersions.takeIf { available }
    )
    if (cleanupOpen && cleanup != null) {
        TranscriptCleanupSheet(document.id, cleanup) { cleanupOpen = false }
    }
    if (versionsOpen) {
        val rerun = snapshot.transcriptRerun(audioAvailable, player.audioVersions, player.selectedAudio)
        TranscriptVersionsSheet(
            versions = document.transcriptVersions,
            rerun = if (active) rerun else rerun.copy(
                unavailableReason = "Only finished meetings outside the archive can be transcribed again."
            ),
            onRestore = { controller.restoreTranscript(document.id, it) },
            onRun = { language, audio -> controller.rerunTranscript(document.id, language, audio) },
            onDismiss = { versionsOpen = false },
            restoreEnabled = snapshot.enrolment == null && snapshot.notesProgress == null
        )
    }
}

private fun AppSnapshot.canClean(document: SessionDocument, active: Boolean): Boolean {
    if (com.kiku.app.BuildConfig.PUBLIC_BUNDLE) return false
    val idle = enrolment == null && notesProgress == null && modelChecks.runningPackId == null
    return idle && active && aiEnabled && canBrowseTranscriptVersions && document.transcript.isNotEmpty()
}

private fun copyMeetingMarkdown(context: android.content.Context, document: SessionDocument): Boolean {
    val latest = PersonalNotesMarkdown.update(document.markdown, document.myNotes)
    val body = markdownWithoutKikuMetadata(latest)
    if (body.isBlank()) return false
    val clipboard: android.content.ClipboardManager =
        context.getSystemService(android.content.ClipboardManager::class.java) ?: return false
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText(document.title, body))
    return true
}

@Composable
private fun MeetingMoveHost(
    state: SessionOverlayState,
    document: SessionDocument,
    controller: AppController,
    canMove: Boolean,
    onBack: () -> Unit
) {
    if (!canMove) {
        // Cancel only pending moves, never other drafts, when a writer takes ownership.
        LaunchedEffect(state) {
            state.archiveDraftOpen = false
            state.deleteSessionOpen = false
        }
        return
    }
    if (state.archiveDraftOpen) {
        ArchiveDraftDialog(
            title = document.title,
            onConfirm = { state.archiveDraftOpen = false; controller.archiveSession(document.id) },
            onDismiss = { state.archiveDraftOpen = false }
        )
    }
    DeleteMeetingDialog(
        open = state.deleteSessionOpen,
        title = document.title,
        lineCount = document.transcript.count { it.droppedReason == null },
        hasAudio = document.audioFile != null,
        onConfirm = {
            controller.deleteSession(document.id)
            state.deleteSessionOpen = false
            onBack()
        },
        onDismiss = { state.deleteSessionOpen = false }
    )
}
