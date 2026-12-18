package com.kiku.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.ChatMeetingChoice
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.formatClock
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole

/**
 * One persisted turn. User text is plain; an assistant card owns its status, failure and evidence. A transcript
 * citation offers a seek only when the cited meeting actually kept audio; a reader note never invents one.
 */
@Composable
fun ChatMessageRow(
    message: ChatMessage,
    meetings: List<ChatMeetingChoice>,
    onRetry: (String) -> Unit,
    onCitation: (ChatCitation) -> Unit,
    onSeek: (String, Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = KikuTheme.colors
    if (message.role == ChatRole.USER) {
        Row(
            modifier.fillMaxWidth().testTag("chat-message-${message.id}"),
            horizontalArrangement = Arrangement.End
        ) {
            QuietSurface(Modifier.widthIn(max = 320.dp)) {
                Text(message.text, color = colors.ink, fontSize = 15.sp)
            }
        }
        return
    }
    QuietSurface(modifier.testTag("chat-message-${message.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuietChip("Kiku", tone = ChipTone.INFO)
            Spacer(Modifier.width(KikuSpacing.small))
            Text(
                when (message.status) {
                    ChatMessageStatus.PENDING -> "Answering"
                    ChatMessageStatus.INSUFFICIENT -> "No evidence"
                    ChatMessageStatus.MODEL_UNAVAILABLE -> "Model unavailable"
                    ChatMessageStatus.CANCELLED -> "Cancelled"
                    ChatMessageStatus.TIMED_OUT -> "Timed out"
                    ChatMessageStatus.INTERRUPTED -> "Interrupted"
                    ChatMessageStatus.FAILED -> "Failed"
                    ChatMessageStatus.ASKED, ChatMessageStatus.ANSWERED -> "Answer"
                },
                color = colors.inkMuted,
                fontSize = 11.sp
            )
        }
        if (message.text.isNotBlank()) {
            Spacer(Modifier.height(KikuSpacing.small))
            Text(
                message.text,
                color = colors.ink,
                fontSize = 15.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        chatStatusLabel(message.status, message.failure)?.let { status ->
            Spacer(Modifier.height(KikuSpacing.small))
            Text(
                status,
                color = when (message.status) {
                    ChatMessageStatus.PENDING -> colors.info
                    ChatMessageStatus.INSUFFICIENT -> colors.warn
                    else -> colors.error
                },
                fontSize = 13.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        message.engine?.let { engine ->
            val mode = if (engine.retrievalMode == "hybrid") "Keywords + meaning" else "Keywords only"
            val coverage = if (engine.searchComplete) "" else " · Partial coverage"
            Spacer(Modifier.height(KikuSpacing.small))
            Text("$mode$coverage", color = colors.inkMuted, fontSize = 12.sp, lineHeight = 16.sp)
        }
        if (message.citations.isNotEmpty()) {
            Spacer(Modifier.height(KikuSpacing.medium))
            Text("Evidence", color = colors.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            message.citations.forEach { citation ->
                ChatCitationEvidence(citation, meetings, onCitation, onSeek)
            }
        }
        if (chatMessageCanRetry(message.status)) {
            Spacer(Modifier.height(KikuSpacing.small))
            QuietSecondaryButton(
                "Retry answer",
                { onRetry(message.id) },
                modifier = Modifier.testTag("chat-retry-${message.id}")
            )
        }
    }
}

/** The source kind, real location and excerpt, with a seek only when the meeting kept playable audio. */
@Composable
private fun ChatCitationEvidence(
    citation: ChatCitation,
    meetings: List<ChatMeetingChoice>,
    onCitation: (ChatCitation) -> Unit,
    onSeek: (String, Long) -> Unit
) {
    val colors = KikuTheme.colors
    val transcript = citation as? ChatCitation.Transcript
    val canSeek = transcript != null && chatCitationCanSeek(citation, meetings)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("chat-citation-${citation.citationId}")
    ) {
        Spacer(Modifier.height(KikuSpacing.small))
        Text(
            "${chatCitationSourceLabel(citation)} · ${chatCitationLocation(citation)}",
            color = colors.info,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
        Text(citation.meetingTitle, color = colors.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(citation.excerpt, color = colors.inkMuted, fontSize = 12.sp)
        Row {
            QuietTextAction(
                "Open source",
                { onCitation(citation) },
                enabled = meetings.any { it.id == citation.meetingId },
                modifier = Modifier.testTag("chat-citation-open-${citation.citationId}")
            )
            if (transcript != null && canSeek) {
                QuietTextAction(
                    "Play from ${formatClock(transcript.timestampMs)}",
                    { onSeek(transcript.meetingId, transcript.timestampMs) },
                    modifier = Modifier.testTag("chat-citation-seek-${citation.citationId}")
                )
            }
        }
        if (citation is ChatCitation.Transcript && !canSeek) {
            Text(
                "This meeting kept no audio. Its transcript timestamp is still shown.",
                color = colors.inkMuted,
                fontSize = 11.sp
            )
        }
    }
}
