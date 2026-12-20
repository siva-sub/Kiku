package com.kiku.app.ui.chat

import android.content.ClipData
import android.os.PersistableBundle
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.R
import com.kiku.app.controller.ChatMeetingChoice
import com.kiku.app.controller.ChatProgress
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.formatClock
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** User turns have a soft bubble. Replies share the page, with evidence one tap away. */
@Composable
fun ChatMessageRow(
    message: ChatMessage, meetings: List<ChatMeetingChoice>, onRetry: (String) -> Unit,
    onCitation: (ChatCitation) -> Unit, onSeek: (String, Long) -> Unit, modifier: Modifier = Modifier,
    progress: ChatProgress? = null
) {
    val colors = KikuTheme.colors
    val tagged = modifier.fillMaxWidth().testTag("chat-message-${message.id}")
    if (message.role == ChatRole.USER) {
        Row(tagged.padding(start = 40.dp, top = 14.dp), horizontalArrangement = Arrangement.End) {
            SelectionContainer {
                Text(message.text, color = colors.ink, fontSize = 16.sp, lineHeight = 23.sp,
                    modifier = Modifier.widthIn(max = 420.dp)
                        .background(colors.info.copy(alpha = 0.13f), RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                        .padding(horizontal = 17.dp, vertical = 12.dp))
            }
        }
        return
    }
    val pending = message.status == ChatMessageStatus.PENDING
    val completed = message.status == ChatMessageStatus.ANSWERED
    val reduced = LocalReduceMotion.current
    val opacity = remember(message.id) { Animatable(if (pending && !reduced) 0f else 1f) }
    LaunchedEffect(pending, reduced) {
        if (!pending && opacity.value < 1f) opacity.animateTo(1f, tween(if (reduced) 0 else 200))
    }
    if (pending) {
        AnswerProgress(progress, tagged.padding(top = 14.dp))
        return
    }
    Column(tagged.padding(top = 19.dp, bottom = 8.dp).graphicsLayer { alpha = opacity.value }) {
        AnswerBody(message, onRetry)
        val hasSources = message.citations.isNotEmpty()
        var expanded by rememberSaveable(message.id, completed) { mutableStateOf(!completed) }
        if (completed) AnswerActions(message, expanded) { expanded = !expanded }
        if (expanded || message.engine?.searchComplete == false) SearchCoverage(message)
        if (hasSources && expanded) {
            message.citations.forEach { citation ->
                ChatCitationEvidence(citation, meetings, onCitation, onSeek)
            }
        }
    }
}

@Composable
private fun AnswerBody(message: ChatMessage, onRetry: (String) -> Unit) {
    val colors = KikuTheme.colors
    if (message.text.isNotBlank()) {
        SelectionContainer {
            Text(message.text, color = colors.ink, fontSize = 17.sp, lineHeight = 26.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
    chatStatusLabel(message.status, message.failure)?.let {
        Text(it, color = colors.inkMuted, fontSize = 15.sp, lineHeight = 22.sp,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (chatMessageCanRetry(message.status)) {
        QuietTextAction("Retry answer", { onRetry(message.id) }, Modifier.testTag("chat-retry-${message.id}"))
    }
}

@Composable
private fun SearchCoverage(message: ChatMessage) {
    message.engine?.let { engine ->
        val mode = if (engine.retrievalMode == "hybrid") "Keywords + meaning" else "Keywords only"
        val coverage = if (engine.searchComplete) "" else " · Partial coverage"
        Text("$mode$coverage", color = KikuTheme.colors.inkMuted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun AnswerActions(message: ChatMessage, expanded: Boolean, onToggle: () -> Unit) {
    val count = message.citations.size
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(1800); copied = false }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (count > 0) {
            val label = if (count == 1) "1 source" else "$count sources"
            TextButton(onClick = onToggle, modifier = Modifier.testTag("chat-sources-${message.id}")) {
                Text(if (expanded) "Hide sources" else label, color = KikuTheme.colors.info)
                Spacer(Modifier.width(6.dp))
                ChatChevron(expanded)
            }
        }
        Spacer(Modifier.weight(1f))
        QuietIconAction(if (copied) "Copied" else "Copy answer", {
            scope.launch {
                val clip = ClipData.newPlainText("Answer", message.text)
                clip.description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                clipboard.setClipEntry(ClipEntry(clip))
                copied = true
            }
        }, Modifier.testTag("chat-copy-${message.id}"), icon = if (copied) R.drawable.ic_check else R.drawable.ic_copy)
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
                    "Jump to ${formatClock(transcript.timestampMs)}",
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
