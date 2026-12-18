package com.kiku.app.ui.sessions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietEmpty
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.formatDate
import com.kiku.core.TrashedMeeting

/**
 * Trash is a complete, restorable meeting. Restore is the ordinary action; permanent deletion is a second,
 * separately labelled act and is never offered on a live session row.
 */
internal fun LazyListScope.trashContent(
    meetings: List<TrashedMeeting>,
    query: String,
    onQueryChange: (String) -> Unit,
    onRestore: (String) -> Unit,
    onPermanentDelete: (TrashedMeeting) -> Unit
) {
    val needle = query.trim()
    val trashed = if (needle.isEmpty()) meetings else meetings.filter { meeting ->
        meeting.title.contains(needle, ignoreCase = true) ||
            meeting.participants.any { it.contains(needle, ignoreCase = true) }
    }
    if (trashed.isEmpty()) {
        item(key = "trash/empty") {
            if (needle.isNotEmpty()) {
                QuietEmpty(
                    title = "No match for \"$query\"", guidance = "Search trashed meeting titles or speakers.",
                    actionLabel = "Clear search", onAction = { onQueryChange("") }
                )
            } else {
                QuietEmpty(
                    title = "Trash is empty",
                    guidance = "Deleted meetings appear here with their audio and history, ready to restore."
                )
            }
        }
    }
    items(trashed, key = { "trash/${it.sessionId}" }) { meeting ->
        TrashRow(meeting, onRestore, onPermanentDelete)
    }
}

@Composable
private fun TrashRow(
    meeting: TrashedMeeting,
    onRestore: (String) -> Unit,
    onPermanentDelete: (TrashedMeeting) -> Unit
) {
    val colors = KikuTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("trash-row-${meeting.sessionId}")
            .padding(vertical = 10.dp)
    ) {
        Text(meeting.title, color = colors.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(2.dp))
        Text(
            "${meeting.utteranceCount} lines · moved ${formatDate(meeting.trashedAtMs)}" +
                if (meeting.participants.isNotEmpty()) " · ${meeting.participants.take(3).joinToString(", ")}" else "",
            color = colors.inkMuted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Any audio and the correction history are kept with this Trash copy.",
            color = colors.inkMuted,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietSecondaryButton(
                "Restore",
                onClick = { onRestore(meeting.sessionId) },
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("trash-restore-${meeting.sessionId}")
            )
            QuietSecondaryButton(
                "Delete permanently",
                onClick = { onPermanentDelete(meeting) },
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("trash-delete-${meeting.sessionId}")
            )
        }
    }
}
