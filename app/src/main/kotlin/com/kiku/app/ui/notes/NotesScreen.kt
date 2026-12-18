package com.kiku.app.ui.notes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.components.QuietEmpty
import com.kiku.app.ui.components.AppNotice
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.sessions.CreateMeetingDialog
import com.kiku.app.ui.sessions.SessionDateRange
import com.kiku.app.ui.sessions.SessionRow
import com.kiku.app.ui.sessions.filterSessions

/** Personal notes and saved summaries remain browsable regardless of generation settings. */
@Composable
fun NotesScreen(
    snapshot: AppSnapshot,
    onOpenNotes: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    controller: AppController? = null
) {
    var creating by remember { mutableStateOf(false) }
    var pendingTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var previousId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val sessions = snapshot.sessions
    val summaries = sessions.any { it.hasNotes }
    var filter by rememberSaveable(summaries) { mutableStateOf(NotesFilter.ALL) }
    val visible = remember(sessions, query, filter) {
        filterSessions(sessions, query, SessionDateRange.ALL, 0).filter(filter::includes)
    }
    LaunchedEffect(snapshot.document?.id, snapshot.error, pendingTitle) {
        val created = snapshot.document
        if (pendingTitle == null) return@LaunchedEffect
        if (created != null && created.id != previousId && created.title == pendingTitle) {
            pendingTitle = null
            onOpenNotes(created.id)
        } else if (snapshot.error != null) {
            pendingTitle = null
        }
    }
    Column(modifier.fillMaxSize().imePadding().padding(horizontal = KikuSpacing.screen)) {
        NotesHeader(
            onCreate = if (controller != null && pendingTitle == null) { { creating = true } } else null,
            onSettings = onOpenSettings.takeIf { snapshot.aiEnabled }
        )
        if (snapshot.error != null) AppNotice(snapshot, Modifier.padding(vertical = 4.dp))
        if (sessions.isEmpty()) {
            QuietEmpty("No notes yet", "Start a note without recording, or open a saved meeting here.")
        } else {
            QuietTextField(query, { query = it }, "Title, speaker or #tag",
                leadingIcon = R.drawable.ic_search, modifier = Modifier.testTag("notes-search"))
            NoteFilters(filter, summaries) { filter = it }
            if (visible.isEmpty()) {
                QuietEmpty("No matching meetings", "Try another search or collection.",
                    actionLabel = "Show all", onAction = { query = ""; filter = NotesFilter.ALL })
            }
            LazyColumn(
                contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(KikuSpacing.medium)
            ) {
                items(visible, key = { it.sessionId }) { session ->
                    SessionRow(session, { onOpenNotes(session.sessionId) }, tag = "notes-session-${session.sessionId}")
                }
            }
        }
    }
    if (creating && controller != null) {
        CreateMeetingDialog(
            onCreate = { title ->
                creating = false
                previousId = snapshot.document?.id
                pendingTitle = title
                controller.createMeeting(title)
            },
            onDismiss = { creating = false },
            note = true
        )
    }
}
