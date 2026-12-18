package com.kiku.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.LibraryHit
import com.kiku.app.controller.LibraryHits
import com.kiku.app.controller.LibraryQuery
import com.kiku.app.controller.SearchArea
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.formatClock
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

/** No draft, query, embedding, or result is saved to the activity state or Chat journal. */
@Composable
internal fun FindInLibrary(
    scope: ChatScope,
    conversationId: String?,
    onFind: suspend (LibraryQuery) -> LibraryHits,
    onSource: (ChatCitation) -> Unit,
    onMessage: ((LibraryHit.Saved) -> Unit)?,
    onDismiss: () -> Unit,
    initial: String = "",
    onAsk: ((String) -> Unit)? = null
) {
    var area by remember(scope, conversationId) { mutableStateOf(SearchArea.MEETINGS) }
    var query by remember { mutableStateOf(initial) }
    val request = LibraryQuery(query.trim(), area, scope, conversationId.takeIf { area == SearchArea.THREAD })
    var running by remember(request) { mutableStateOf(false) }
    var result by remember(request) { mutableStateOf<LibraryHits?>(null) }
    val focus = LocalFocusManager.current
    LaunchedEffect(request, running) {
        if (running) {
            val matches = runCatching { onFind(request) }.getOrElse {
                if (it is CancellationException) throw it
                LibraryHits(unavailable = true)
            }
            ensureActive()
            result = matches
            running = false
        }
    }
    QuietSheet("Search", onDismiss, expanded = true, onExpandedChange = {},
        modifier = Modifier.testTag("library-find")) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onMessage != null) SearchAreas(area, conversationId != null) { area = it }
            Text(scopeDescription(area, scope), style = MaterialTheme.typography.bodyMedium,
                color = KikuTheme.colors.inkMuted)
            QuietTextField(query, { query = it.take(500) }, "Find words or ideas",
                leadingIcon = com.kiku.app.R.drawable.ic_search, modifier = Modifier.testTag("find-query"))
            val action = when {
                running -> "Cancel search"
                result?.canSearchMore == true -> "Search more passages"
                else -> "Search on device"
            }
            QuietPrimaryButton(action, {
                focus.clearFocus()
                result = null
                running = !running
            }, modifier = Modifier.fillMaxWidth().testTag("find-submit"), enabled = query.isNotBlank())
            if (running) Text("Searching locally…", style = MaterialTheme.typography.bodyMedium)
            result?.let { found ->
                Text(status(found), color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodySmall)
                if (onAsk != null && area == SearchArea.MEETINGS && found.rows.isNotEmpty()) {
                    QuietTextAction("Use as a question", { onAsk(request.text) })
                }
                found.rows.forEachIndexed { i, hit ->
                    SearchResult(i, hit, onSource, onMessage)
                }
            }
        }
    }
}

@Composable
private fun SearchAreas(area: SearchArea, hasThread: Boolean, select: (SearchArea) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(area == SearchArea.MEETINGS, { select(SearchArea.MEETINGS) }, { Text("Meetings") },
            modifier = Modifier.testTag("find-meetings"))
        FilterChip(area == SearchArea.CHATS, { select(SearchArea.CHATS) }, { Text("All chats") },
            modifier = Modifier.testTag("find-chats"))
        if (hasThread) FilterChip(area == SearchArea.THREAD, { select(SearchArea.THREAD) }, { Text("This chat") },
            modifier = Modifier.testTag("find-thread"))
    }
}

private fun scopeDescription(area: SearchArea, scope: ChatScope): String = when (area) {
    SearchArea.MEETINGS -> "${chatScopeLabel(scope)} · Transcripts and My notes"
    SearchArea.CHATS -> "Questions and replies across saved chats. Search stays on this device."
    SearchArea.THREAD -> "Questions and replies in this chat only."
}

private fun status(result: LibraryHits): String {
    if (result.unavailable) return "Search is unavailable. Please try again."
    val matches = when (result.rows.size) {
        0 -> "No matches"
        1 -> "1 match"
        else -> "${result.rows.size} matches"
    }
    val mode = if (result.semantic) "Keywords + meaning" else "Keywords only"
    val warning = if (result.partial) " · Partial coverage" else ""
    return "$matches · $mode$warning"
}

private fun location(citation: ChatCitation): String = when (citation) {
    is ChatCitation.Transcript -> "${citation.speaker} · ${formatClock(citation.timestampMs)}"
    is ChatCitation.ReaderNote -> "My notes"
}

@Composable
private fun SearchResult(
    index: Int, hit: LibraryHit, onSource: (ChatCitation) -> Unit, onMessage: ((LibraryHit.Saved) -> Unit)?
) {
    val colors = KikuTheme.colors
    Surface(shape = MaterialTheme.shapes.medium, color = colors.surface) {
        Column(Modifier.fillMaxWidth().clickable {
            when (hit) {
                is LibraryHit.Source -> onSource(hit.citation)
                is LibraryHit.Saved -> onMessage?.invoke(hit)
            }
        }.testTag("find-hit-$index").padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val source = (hit as? LibraryHit.Source)?.citation
            val saved = hit as? LibraryHit.Saved
            val info = source?.let { location(it) } ?: if (saved?.answer == true) "AI reply" else "Your question"
            Text(source?.meetingTitle ?: saved?.title.orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = colors.ink, style = MaterialTheme.typography.titleSmall)
            Text(info, color = colors.live, style = MaterialTheme.typography.labelMedium)
            Text(source?.excerpt ?: saved?.text.orEmpty(), color = colors.ink,
                style = MaterialTheme.typography.bodyLarge, maxLines = 5, overflow = TextOverflow.Ellipsis)
            saved?.sources?.take(2)?.forEach { original ->
                QuietTextAction("${original.meetingTitle} · ${location(original)}", { onSource(original) })
            }
        }
    }
}
