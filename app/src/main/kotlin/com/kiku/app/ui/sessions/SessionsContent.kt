package com.kiku.app.ui.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kiku.app.R
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.chat.FindInLibrary
import com.kiku.app.ui.components.AppNotice
import com.kiku.app.ui.components.QuietEmpty
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.components.SwipeConversation
import com.kiku.core.TrashedMeeting
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.session.SessionSummary
import java.time.ZoneId

/** Controls and rows share a scroll range, even when the keyboard leaves only a short viewport. */
@Composable
internal fun SessionsBody(
    controller: AppController, snapshot: AppSnapshot, view: SessionsView,
    query: String, onQueryChange: (String) -> Unit, onView: (SessionsView) -> Unit,
    onOpenSession: (String) -> Unit, onActions: (SessionSummary) -> Unit,
    onArchive: (SessionSummary) -> Unit, onMoveToTrash: (SessionSummary) -> Unit,
    onCreateMeeting: () -> Unit, onRestore: (String) -> Unit, onPermanentDelete: (TrashedMeeting) -> Unit,
    modifier: Modifier = Modifier
) {
    val focus = LocalFocusManager.current
    var searching by remember(view, snapshot.aiEnabled) { mutableStateOf(false) }
    val archived = view == SessionsView.ARCHIVE
    val meetings = when (view) {
        SessionsView.MEETINGS -> snapshot.sessions
        SessionsView.ARCHIVE -> snapshot.archivedMeetings
        SessionsView.TRASH -> emptyList()
    }
    // A tag or date selected in Meetings must not hide the archive or vice versa.
    val choices: SessionLibraryChoices = viewModel(key = "session-library-$archived")
    val range by choices.range
    val sort by choices.sort
    val grouping by choices.grouping
    val tag by choices.tag
    val zone = ZoneId.systemDefault()
    val sections = remember(meetings, query, range, sort, grouping, tag, zone) {
        val filtered = filterSessions(meetings, query, range, System.currentTimeMillis())
        organizeSessions(filtered, sort, grouping, tag, zone)
    }
    LazyColumn(
        modifier.fillMaxSize().background(KikuTheme.colors.surface).imePadding().testTag("sessions-list"),
        contentPadding = PaddingValues(horizontal = KikuSpacing.screen, vertical = KikuSpacing.small),
        verticalArrangement = Arrangement.spacedBy(KikuSpacing.medium)
    ) {
        item(key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(KikuSpacing.small)) {
                SessionsHeader(view, onCreateMeeting)
                SessionsViewTabs(view, snapshot, onView)
                SessionSearch(
                    view = view, query = query, onQueryChange = onQueryChange,
                    aiEnabled = snapshot.aiEnabled, onFind = { searching = true }
                )
                if (view != SessionsView.TRASH) {
                    SessionLibraryControls(
                        range = range, onRange = { choices.range.value = it },
                        tag = tag, onTag = { choices.tag.value = it },
                        counts = remember(meetings) { sessionTagCounts(meetings) }, total = meetings.size,
                        sort = sort, onSort = { choices.sort.value = it },
                        grouping = grouping, onGroup = { choices.grouping.value = it }
                    )
                }
                AppNotice(snapshot, onRefresh = controller::refresh)
            }
        }
        if (view == SessionsView.TRASH) {
            trashContent(snapshot.trashedMeetings, query, onQueryChange, onRestore, onPermanentDelete)
        } else {
            meetingRows(
                canMove = snapshot::canMoveSession,
                archived = archived, empty = meetings.isEmpty(), sections = sections,
                showLines = sort == SessionSort.MOST_LINES, dateOnly = query.isBlank() && tag == null,
                onReset = {
                    focus.clearFocus()
                    choices.tag.value = null
                    choices.range.value = SessionDateRange.ALL
                    onQueryChange("")
                },
                onOpenSession = onOpenSession, onActions = onActions,
                onArchive = onArchive, onMoveToTrash = onMoveToTrash
            )
        }
    }
    if (searching) {
        FindInLibrary(ChatScope.AllActive, null, controller::findInLibrary,
            onSource = { searching = false; controller.openChatCitation(it, false) },
            onMessage = null, onDismiss = { searching = false }, initial = query)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionsHeader(view: SessionsView, onCreateMeeting: () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(KikuSpacing.small)
    ) {
        Text(
            "Sessions", color = KikuTheme.colors.ink, style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.CenterVertically).heightIn(min = 48.dp)
                .wrapContentHeight().semantics { heading() }
        )
        if (view == SessionsView.MEETINGS) {
            QuietPrimaryButton(
                "New meeting", onCreateMeeting, Modifier.testTag("create-meeting"),
                icon = R.drawable.ic_add, shape = MaterialTheme.shapes.medium
            )
        } else {
            Text(
                if (view == SessionsView.ARCHIVE) "Excluded from AI" else "Recently deleted",
                color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
        }
    }
}

@Composable
private fun SessionsViewTabs(view: SessionsView, snapshot: AppSnapshot, onView: (SessionsView) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(KikuSpacing.hairline)
    ) {
        SessionsView.entries.forEach { tab ->
            LibraryTab(
                label = tab.label, selected = view == tab,
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("sessions-view-${tab.name.lowercase()}"),
                count = when (tab) {
                    SessionsView.MEETINGS -> snapshot.sessions.size
                    SessionsView.ARCHIVE -> snapshot.archivedMeetings.size
                    SessionsView.TRASH -> snapshot.trashedMeetings.size
                }
            ) { onView(tab) }
        }
    }
}

@Composable
private fun SessionSearch(
    view: SessionsView, query: String, onQueryChange: (String) -> Unit, aiEnabled: Boolean, onFind: () -> Unit
) {
    val focus = LocalFocusManager.current
    QuietTextField(
        value = query, onValueChange = onQueryChange,
        label = if (view == SessionsView.TRASH) "Search Trash" else "Title, speaker or #tag",
        placeholder = if (view == SessionsView.TRASH) "Title or speaker" else "Try a name or #budget",
        leadingIcon = R.drawable.ic_search, modifier = Modifier.testTag("session-search"),
        imeAction = ImeAction.Search, keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() })
    )
    if (view == SessionsView.MEETINGS && aiEnabled && query.isNotBlank()) {
        QuietTextAction("Search inside active meetings", { focus.clearFocus(); onFind() },
            Modifier.fillMaxWidth().testTag("session-find"))
    }
}

private fun LazyListScope.meetingRows(
    canMove: (String) -> Boolean,
    archived: Boolean, empty: Boolean, sections: List<SessionSection>,
    showLines: Boolean, dateOnly: Boolean, onReset: () -> Unit,
    onOpenSession: (String) -> Unit, onActions: (SessionSummary) -> Unit,
    onArchive: (SessionSummary) -> Unit, onMoveToTrash: (SessionSummary) -> Unit
) {
    if (sections.isEmpty()) {
        item(key = "empty") {
            when {
                empty && archived -> QuietEmpty(
                    "Archive is empty",
                    "Swipe right on a meeting or choose Archive from its menu. " +
                        "Archived meetings stay out of AI searches."
                )
                empty -> QuietEmpty("No sessions yet", "Record, import, or start a new meeting without recording.")
                else -> QuietEmpty(
                    title = if (dateOnly) "No meetings in this period" else "No matching meetings",
                    guidance = "Try a wider date range, another title, speaker or #tag.",
                    actionLabel = "Clear filters", onAction = onReset
                )
            }
        }
    }
    sections.forEach { section ->
        section.title?.let { title ->
            item(key = "section/${section.key}", contentType = "heading") {
                SectionHeading(title, section.key, section.meetings.size)
            }
        }
        items(section.meetings, key = { "meeting/${it.sessionId}" }) { session ->
            val row: @Composable () -> Unit = {
                SessionRow(
                    session = session, onClick = { onOpenSession(session.sessionId) },
                    onActions = { onActions(session) }, showLines = showLines
                )
            }
            if (canMove(session.sessionId)) {
                SwipeConversation(
                    key = session.sessionId, archived = archived,
                    onArchive = { onArchive(session) }, onDelete = { onMoveToTrash(session) },
                    content = row
                )
            } else {
                row()
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String, key: String, count: Int) {
    val colors = KikuTheme.colors
    Row(
        Modifier.fillMaxWidth().testTag("session-section-$key").semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KikuSpacing.small)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = colors.ink,
            modifier = Modifier.weight(1f, fill = false))
        Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = colors.inkMuted)
    }
}
