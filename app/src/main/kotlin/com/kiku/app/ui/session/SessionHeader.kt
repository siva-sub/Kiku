package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.controller.SessionDocument
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.SwipeConversation
import com.kiku.app.ui.formatDuration
import com.kiku.app.ui.sessions.LibraryTab
import com.kiku.app.ui.titleSourceLabel

/** Only the header swipes: seeking, selecting text and scrolling the document must never move it to Trash. */
@Composable
internal fun SessionHeader(
    document: SessionDocument,
    durationMs: Long,
    archived: Boolean,
    draft: Boolean,
    canMove: Boolean,
    onArchive: () -> Unit,
    overlays: SessionOverlayState,
    onBack: () -> Unit
) {
    val focus = LocalFocusManager.current
    val content: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).background(KikuTheme.colors.surface)
                .testTag("meeting-header").padding(start = 4.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QuietIconAction("Back", onBack, icon = R.drawable.ic_chevron_left)
            MeetingTitle(document, durationMs, archived, draft, Modifier.weight(1f)) {
                focus.clearFocus()
                overlays.metadataOpen = true
            }
            QuietIconAction("Meeting actions", { focus.clearFocus(); overlays.actionsOpen = true })
        }
    }
    if (!canMove) content() else SwipeConversation(
        key = document.id,
        archived = archived,
        onArchive = { focus.clearFocus(); onArchive() },
        onDelete = { focus.clearFocus(); overlays.deleteSessionOpen = true },
        content = content
    )
}

@Composable
private fun MeetingTitle(
    document: SessionDocument,
    durationMs: Long,
    archived: Boolean,
    draft: Boolean,
    modifier: Modifier,
    onEdit: () -> Unit
) {
    val colors = KikuTheme.colors
    Column(
        modifier.heightIn(min = 48.dp).clickable(onClickLabel = "Edit title & tags", onClick = onEdit)
            .padding(vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                document.title, Modifier.weight(1f, fill = false), color = colors.ink,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Icon(painterResource(R.drawable.ic_edit), contentDescription = null, tint = colors.inkMuted,
                modifier = Modifier.padding(start = 6.dp).size(16.dp))
        }
        val source = titleSourceLabel(document.titleSource)
        val lineCount = document.transcript.count { it.droppedReason == null }
        val details = listOfNotNull(
            when {
                archived -> "Archived · Excluded from AI"
                draft -> "Draft · Excluded from AI"
                source == "user" -> "Named by you"
                else -> "Auto · $source"
            },
            formatDuration(durationMs).takeIf { durationMs > 0 },
            if (lineCount == 0) "Notes only" else "$lineCount lines"
        )
        Text(details.joinToString("  ·  "), color = colors.inkMuted, style = MaterialTheme.typography.bodySmall)
        if (document.tags.isNotEmpty()) {
            Text(
                document.tags.joinToString("  ") { "#$it" },
                color = colors.info, style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun SessionSegments(selected: SessionPane, onSelect: (SessionPane) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LibraryTab(
            "Transcript", selected == SessionPane.TRANSCRIPT, Modifier.weight(1f).testTag("pane-transcript")
        ) { onSelect(SessionPane.TRANSCRIPT) }
        LibraryTab("Notes", selected == SessionPane.NOTES, Modifier.weight(1f).testTag("pane-notes")) {
            onSelect(SessionPane.NOTES)
        }
    }
}
