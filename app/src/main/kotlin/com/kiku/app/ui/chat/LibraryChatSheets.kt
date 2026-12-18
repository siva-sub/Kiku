package com.kiku.app.ui.chat

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.ChatMeetingChoice
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietToggleRow
import com.kiku.core.chat.ChatScope

/** Scope is explicit: every active meeting, or an exact selected set. Trash and hidden turns never appear. */
@Composable
fun ChatScopeSheet(
    scope: ChatScope,
    meetings: List<ChatMeetingChoice>,
    onSelectScope: (ChatScope) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    var selected by remember(scope, meetings) {
        val ids = (scope as? ChatScope.Selected)?.meetingIds.orEmpty()
        mutableStateOf(ids.intersect(meetings.map { it.id }.toSet()))
    }
    QuietSheet(
        title = "Chat scope",
        onDismiss = onDismiss,
        expanded = true,
        onExpandedChange = {},
        modifier = Modifier.testTag("chat-scope-sheet")
    ) {
        Text(
            "Archived and deleted meetings, hidden turns and unfinished speech are excluded. " +
                "Adding a meeting to the all-meetings scope requires a fresh grant.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(KikuSpacing.medium))
        QuietRadioOption(
            label = "All active meetings",
            selected = scope is ChatScope.AllActive,
            onSelect = {
                onSelectScope(ChatScope.AllActive)
                onDismiss()
            },
            modifier = Modifier.testTag("chat-scope-all")
        )
        Spacer(Modifier.height(KikuSpacing.medium))
        Text("Or choose meetings", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (meetings.isEmpty()) {
            Text("No active meetings are available.", color = colors.warn, fontSize = 13.sp)
        }
        meetings.forEach { meeting ->
            QuietToggleRow(
                label = meeting.title,
                checked = meeting.id in selected,
                onCheckedChange = { checked ->
                    selected = if (checked) selected + meeting.id else selected - meeting.id
                },
                modifier = Modifier.testTag("chat-scope-meeting-${meeting.id}")
            )
        }
        Spacer(Modifier.height(KikuSpacing.medium))
        QuietPrimaryButton(
            "Use selected meetings",
            onClick = {
                val ids = meetings.filter { it.id in selected }.map { it.id }
                if (ids.isNotEmpty()) {
                    onSelectScope(ChatScope.Selected(ids))
                    onDismiss()
                }
            },
            enabled = selected.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().testTag("chat-scope-apply")
        )
        Spacer(Modifier.height(KikuSpacing.small))
        Text(
            "Changing scope invalidates a pending cloud grant; the next question asks again.",
            color = colors.inkMuted,
            fontSize = 11.sp
        )
    }
}

@Composable
fun DeleteChatDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete “$title”?", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Text(
                "This permanently deletes this chat, its answers and any unsent draft. Meetings, transcripts " +
                    "and text already quoted in other chats are unchanged.",
                modifier = Modifier.verticalScroll(rememberScrollState()),
                color = colors.inkMuted,
                fontSize = 13.sp
            )
        },
        confirmButton = {
            QuietPrimaryButton(
                "Delete chat",
                onConfirm,
                modifier = Modifier.testTag("chat-delete-confirm")
            )
        },
        dismissButton = {
            QuietSecondaryButton(
                "Keep chat",
                onDismiss,
                modifier = Modifier.testTag("chat-delete-cancel")
            )
        },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted,
        modifier = Modifier.testTag("chat-delete-dialog")
    )
}
