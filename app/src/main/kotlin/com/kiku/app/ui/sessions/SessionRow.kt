package com.kiku.app.ui.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.formatDate
import com.kiku.pipeline.session.SessionSummary

/** Shared metadata keeps the notes library and meeting list consistent without exposing private excerpts. */
@Composable
fun SessionRow(
    session: SessionSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onActions: (() -> Unit)? = null,
    tag: String = "session-row-${session.sessionId}",
    showLines: Boolean = false
) {
    val colors = KikuTheme.colors
    val typography = MaterialTheme.typography
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 88.dp)
            .clip(MaterialTheme.shapes.large).background(colors.surfaceRaised)
            .testTag(tag).clickable(onClick = onClick)
            .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = if (onActions == null) 16.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                session.title, color = colors.ink, style = typography.titleMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Text(
                listOfNotNull(
                    formatDate(session.startedAtMs),
                    session.participants.take(3).joinToString().ifBlank { null }
                ).joinToString("  ·  "),
                color = colors.inkMuted, style = typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            val detail = buildList {
                if (showLines) add(if (session.utteranceCount == 1) "1 line" else "${session.utteranceCount} lines")
                if (session.hasMyNotes) add("My notes")
                if (session.hasNotes) add("Summary")
                if (isEmpty()) add(if (session.utteranceCount > 0) "${session.utteranceCount} lines" else "Empty note")
                if (session.tags.isNotEmpty()) add(session.tags.joinToString("  ") { "#${it.removePrefix("#")}" })
            }
            Text(
                detail.joinToString("  ·  "), color = colors.info, style = typography.labelMedium,
                modifier = Modifier.padding(top = 5.dp), maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (session.unfinished) {
                QuietChip("Draft · not in AI", modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (onActions != null) QuietIconAction("Actions for ${session.title}", onActions)
    }
}
