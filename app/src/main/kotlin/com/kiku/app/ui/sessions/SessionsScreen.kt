package com.kiku.app.ui.sessions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.components.MoveMeetingToTrashDialog
import com.kiku.app.ui.components.PermanentDeleteMeetingDialog
import com.kiku.app.ui.session.MetadataDialog
import com.kiku.core.TrashedMeeting
import com.kiku.pipeline.session.SessionSummary

/** Do not offer a move while the recorder, importer or summary writer owns this meeting. */
internal fun AppSnapshot.canMoveSession(id: String): Boolean =
    liveSessionId != id && (notesProgress == null || document?.id != id)

/** Browse active or archived meetings. Only Trash offers permanent deletion. */
@Composable
fun SessionsScreen(
    controller: AppController,
    snapshot: AppSnapshot,
    onOpenSession: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var view by rememberSaveable { mutableStateOf(SessionsView.MEETINGS) }
    var actionSession by remember { mutableStateOf<SessionSummary?>(null) }
    var archiveDraft by remember { mutableStateOf<SessionSummary?>(null) }
    var moveToTrash by remember { mutableStateOf<SessionSummary?>(null) }
    var permanentDelete by remember { mutableStateOf<TrashedMeeting?>(null) }
    var createOpen by rememberSaveable { mutableStateOf(false) }
    val archived = view == SessionsView.ARCHIVE
    fun archive(session: SessionSummary) {
        when {
            archived -> controller.unarchiveSession(session.sessionId)
            session.unfinished -> archiveDraft = session
            else -> controller.archiveSession(session.sessionId)
        }
    }

    SessionsBody(
        controller = controller, snapshot = snapshot, view = view, query = query,
        onQueryChange = { query = it },
        onView = { next ->
            focus.clearFocus()
            if (next != view) query = ""
            view = next
        },
        onOpenSession = { focus.clearFocus(); onOpenSession(it) },
        onActions = { focus.clearFocus(); actionSession = it },
        onArchive = { focus.clearFocus(); archive(it) },
        onMoveToTrash = { focus.clearFocus(); moveToTrash = it },
        onCreateMeeting = { focus.clearFocus(); createOpen = true },
        onRestore = { focus.clearFocus(); controller.restoreTrashedSession(it) },
        onPermanentDelete = { focus.clearFocus(); permanentDelete = it },
        modifier = modifier
    )

    MeetingActions(
        controller, snapshot, actionSession, archived,
        onArchive = ::archive, onMoveToTrash = { moveToTrash = it }, onDismiss = { actionSession = null }
    )
    MeetingCreation(
        controller, snapshot, open = createOpen, onOpenSession = onOpenSession,
        onDismiss = { createOpen = false },
        onSubmitted = { query = ""; view = SessionsView.MEETINGS }
    )
    archiveDraft?.let { session ->
        ArchiveDraftDialog(
            title = session.title,
            onConfirm = { controller.archiveSession(session.sessionId); archiveDraft = null },
            onDismiss = { archiveDraft = null }
        )
    }
    moveToTrash?.let { session ->
        MoveMeetingToTrashDialog(
            title = session.title, lineCount = session.utteranceCount,
            onConfirm = { controller.deleteSession(session.sessionId); moveToTrash = null },
            onDismiss = { moveToTrash = null }
        )
    }
    permanentDelete?.let { meeting ->
        PermanentDeleteMeetingDialog(
            title = meeting.title, lineCount = meeting.utteranceCount,
            onConfirm = { controller.permanentlyDeleteSession(meeting.sessionId); permanentDelete = null },
            onDismiss = { permanentDelete = null }
        )
    }
}

@Composable
private fun MeetingActions(
    controller: AppController, snapshot: AppSnapshot, actionSession: SessionSummary?, archived: Boolean,
    onArchive: (SessionSummary) -> Unit, onMoveToTrash: (SessionSummary) -> Unit, onDismiss: () -> Unit
) {
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    actionSession?.let { session ->
        SessionActionsDialog(
            title = session.title, archived = archived, canMove = snapshot.canMoveSession(session.sessionId),
            onEdit = { onDismiss(); editingId = session.sessionId },
            onArchive = { onDismiss(); onArchive(session) },
            onMoveToTrash = { onDismiss(); onMoveToTrash(session) },
            onExport = { onDismiss(); controller.exportSession(session.sessionId) },
            onDismiss = onDismiss
        )
    }
    editingId?.let { id ->
        val meetings = if (archived) snapshot.archivedMeetings else snapshot.sessions
        meetings.firstOrNull { it.sessionId == id }?.let { session ->
            MetadataDialog(
                id, session.title, session.tags,
                onSave = { title, tags ->
                    controller.updateSessionMetadata(id, title, tags)
                    editingId = null
                },
                onDismiss = { editingId = null }
            )
        }
    }
}

@Composable
private fun MeetingCreation(
    controller: AppController, snapshot: AppSnapshot, open: Boolean, onOpenSession: (String) -> Unit,
    onDismiss: () -> Unit, onSubmitted: () -> Unit
) {
    var awaitingCreatedMeeting by rememberSaveable { mutableStateOf(false) }
    var creationBaseDocumentId by rememberSaveable { mutableStateOf<String?>(null) }

    // Wait for the actual document rather than navigating to a previous restore or an invented id.
    LaunchedEffect(awaitingCreatedMeeting, snapshot.document?.id, snapshot.error) {
        val created = snapshot.document
        if (snapshot.error != null) {
            awaitingCreatedMeeting = false
        } else if (awaitingCreatedMeeting && created != null && created.id != creationBaseDocumentId) {
            awaitingCreatedMeeting = false
            onOpenSession(created.id)
        }
    }

    if (open) {
        CreateMeetingDialog(
            onCreate = { title ->
                onDismiss()
                onSubmitted()
                creationBaseDocumentId = snapshot.document?.id
                awaitingCreatedMeeting = true
                controller.createMeeting(title)
            },
            onDismiss = onDismiss
        )
    }
}
