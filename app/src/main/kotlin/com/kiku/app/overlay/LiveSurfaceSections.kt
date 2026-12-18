package com.kiku.app.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.LiveSurfaceAction
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.controller.SurfaceNotice
import com.kiku.app.controller.SurfaceNoticeKind
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.live.suggestionReason
import com.kiku.app.ui.live.suggestionTitle

@Composable
internal fun NoticeLine(notice: SurfaceNotice, onAction: (LiveSurfaceAction) -> Unit) {
    val colors = KikuTheme.colors
    val tone = when (notice.kind) {
        SurfaceNoticeKind.INFO -> colors.info
        SurfaceNoticeKind.WARN -> colors.warn
        SurfaceNoticeKind.ERROR -> colors.error
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(tone.copy(alpha = 0.08f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            notice.text,
            color = tone,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f)
        )
        val action = notice.action
        val label = notice.actionLabel
        if (action != null && label != null) {
            SurfaceTextAction(
                label = label,
                description = label,
                onClick = { onAction(action) }
            )
        }
    }
}

/** The recorder, prompt, and transcript each have their own explicit activation. */
@Composable
internal fun SuggestionLine(
    state: LiveSurfaceState,
    revealed: Boolean,
    onOpen: () -> Unit,
    onAction: (LiveSurfaceAction) -> Unit
) {
    val sessionId = state.sessionId ?: return
    val suggestion = state.suggestion ?: return
    val colors = KikuTheme.colors
    val canPreview = state.promptAction() is LiveSurfaceAction.ReadPrompt
    val preview = suggestion.previewLine?.takeIf { revealed && state.previewEnabled }
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .background(colors.info.copy(alpha = 0.08f)).padding(horizontal = 6.dp)
    ) {
        if (preview != null) {
            val title = suggestionTitle(suggestion.kind, suggestion.isAskResult)
            Column(Modifier.padding(start = 6.dp, top = 10.dp, end = 6.dp), Arrangement.spacedBy(4.dp)) {
                SurfaceChip(title, colors.info)
                Text(
                    preview, color = colors.ink, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 5, overflow = TextOverflow.Ellipsis
                )
                Text(
                    suggestionReason(suggestion.trigger, suggestion.kind, suggestion.isAskResult),
                    color = colors.inkMuted, style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (preview == null) {
                val label = if (canPreview) "Show prompt" else "Read in Kiku"
                SurfaceTextAction(
                    label, "$label: ${SurfaceText.promptBadge(suggestion.unreadCount)}", onOpen,
                    Modifier.weight(1.5f).testTag("live-surface-suggestion")
                )
            } else {
                SurfaceTextAction(
                    SurfaceText.evidenceLabel(suggestion.evidenceCount), "Open full prompt and sources in Kiku",
                    { onAction(LiveSurfaceAction.OpenCitations(sessionId, suggestion.id)) },
                    Modifier.weight(1.5f).testTag("live-surface-citations")
                )
            }
            SurfaceTextAction(
                "Ask", "Ask about this meeting in Kiku",
                { onAction(LiveSurfaceAction.OpenAsk(sessionId, suggestion.id)) },
                Modifier.weight(0.8f).testTag("live-surface-ask")
            )
            SurfaceTextAction(
                "Dismiss", "Dismiss this prompt",
                { onAction(LiveSurfaceAction.DismissPrompt(sessionId, suggestion.id)) },
                Modifier.weight(1.1f).testTag("live-surface-dismiss-prompt")
            )
        }
    }
}
