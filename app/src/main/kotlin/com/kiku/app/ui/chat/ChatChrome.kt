package com.kiku.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.ChatUiState
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietEmpty
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietTextField

@Composable
internal fun ChatHeader(
    modelName: String?,
    title: String?,
    onEdit: () -> Unit,
    busy: Boolean,
    onConversations: () -> Unit,
    onFind: (() -> Unit)?,
    onNew: () -> Unit
) {
    val colors = KikuTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = KikuSpacing.screen, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            if (title == null) {
                Text("Chat", color = colors.ink, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold)
            } else {
                Row(
                    Modifier.fillMaxWidth().testTag("chat-current-edit")
                        .clickable(role = Role.Button, onClickLabel = "Edit title and tags", onClick = onEdit),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                        color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(painterResource(com.kiku.app.R.drawable.ic_edit), null,
                        Modifier.padding(start = KikuSpacing.hairline).size(18.dp), tint = colors.info)
                }
            }
            Text(
                modelName ?: "No model",
                color = if (modelName == null) colors.warn else colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("chat-model")
            )
        }
        if (onFind != null) {
            QuietIconAction("Search transcripts and chats", onFind, Modifier.testTag("chat-find"),
                icon = com.kiku.app.R.drawable.ic_search, enabled = !busy)
        }
        QuietIconAction(
            "Saved conversations",
            onConversations,
            icon = com.kiku.app.R.drawable.ic_chat,
            modifier = Modifier.testTag("chat-conversations")
        )
        Spacer(Modifier.width(KikuSpacing.hairline))
        QuietSecondaryButton(
            "New chat",
            onNew,
            enabled = !busy,
            modifier = Modifier.testTag("chat-new")
        )
    }
}

@Composable
internal fun ChatScopeCard(state: ChatUiState, onChange: () -> Unit) {
    val colors = KikuTheme.colors
    QuietSurface(
        Modifier
            .padding(horizontal = KikuSpacing.screen)
            .testTag("chat-scope")
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val scope = state.scope as? com.kiku.core.chat.ChatScope.Selected
                val only = scope?.meetingIds?.singleOrNull()
                val name = only?.let { id -> state.meetings.firstOrNull { it.id == id }?.title }
                Text(name ?: chatScopeLabel(state.scope), color = colors.ink,
                    style = MaterialTheme.typography.titleSmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            QuietSecondaryButton(
                "Change",
                onChange,
                enabled = !state.busy,
                modifier = Modifier.testTag("chat-scope-change")
            )
        }
        Text(
            "Excludes archived meetings, trash, hidden lines and unfinished speech.",
            color = colors.inkMuted, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}


@Composable
internal fun ChatBusyRow(onCancel: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = KikuSpacing.screen, vertical = KikuSpacing.hairline),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "Working on this question…",
            color = KikuTheme.colors.inkMuted,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
        QuietTextAction("Cancel answer", onCancel, modifier = Modifier.testTag("chat-cancel"))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatEmptyState(
    modelName: String?,
    hasSavedChats: Boolean,
    onNew: () -> Unit,
    onOpenSaved: () -> Unit,
    onSettings: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    if (WindowInsets.isImeVisible && modelName == null && onSettings != null) {
        Row(modifier.fillMaxWidth().padding(horizontal = KikuSpacing.screen, vertical = KikuSpacing.small),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Set up chat", color = KikuTheme.colors.ink, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            QuietTextAction("Open settings", onSettings)
        }
        return
    }
    Column(modifier.fillMaxWidth()) {
        QuietEmpty(
            title = if (modelName == null) "Set up chat" else "Ask your meetings",
            guidance = if (modelName == null) {
                "Choose a chat model in Settings → Setup & providers."
            } else {
                "Try “What did we agree to?” Chat history stays on this device."
            },
            actionLabel = if (modelName == null) "Open settings" else "Start a chat",
            onAction = if (modelName == null) onSettings else onNew
        )
        if (hasSavedChats) {
            QuietSecondaryButton(
                "Open saved chats",
                onOpenSaved,
                modifier = Modifier.padding(horizontal = KikuSpacing.screen)
            )
        }
    }
}

@Composable
internal fun ChatFirstQuestionHint() {
    Text(
        "Ask a question about the selected meetings. Nothing is sent until you choose Send.",
        color = KikuTheme.colors.inkMuted,
        fontSize = 13.sp,
        modifier = Modifier.padding(horizontal = KikuSpacing.screen, vertical = KikuSpacing.small)
    )
}

@Composable
internal fun ChatComposer(
    question: String,
    onQuestionChange: (String) -> Unit,
    busy: Boolean,
    onSend: () -> Unit,
    focusRequester: FocusRequester
) {
    val colors = KikuTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceRaised)
            .padding(horizontal = KikuSpacing.screen, vertical = KikuSpacing.small)
    ) {
        QuietTextField(
            value = question,
            onValueChange = onQuestionChange,
            label = "Ask your meetings",
            singleLine = false,
            minLines = 1,
            enabled = !busy,
            modifier = Modifier.weight(1f, fill = false).heightIn(max = 144.dp)
                .focusRequester(focusRequester).testTag("chat-question")
        )
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Text only · No audio",
                color = colors.inkMuted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(KikuSpacing.small))
            QuietPrimaryButton(
                "Send",
                onSend,
                enabled = !busy && question.isNotBlank(),
                modifier = Modifier.testTag("chat-send")
            )
        }
    }
}
