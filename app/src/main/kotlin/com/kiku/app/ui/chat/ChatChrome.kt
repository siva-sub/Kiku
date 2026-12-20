package com.kiku.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.R
import com.kiku.app.controller.ChatUiState
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.core.chat.ChatScope

@Composable
internal fun ChatHeader(
    modelName: String?, title: String?, onEdit: () -> Unit, busy: Boolean,
    onConversations: () -> Unit, onFind: (() -> Unit)?, onNew: () -> Unit
) {
    val colors = KikuTheme.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        QuietIconAction("Saved conversations", onConversations, Modifier.testTag("chat-conversations"),
            icon = R.drawable.ic_chat_history)
        val edit = if (title == null) Modifier else Modifier.testTag("chat-current-edit")
            .clickable(role = Role.Button, onClickLabel = "Edit title and tags", onClick = onEdit)
        Column(Modifier.weight(1f).then(edit).padding(horizontal = 6.dp, vertical = 4.dp)) {
            Text(title ?: "Kiku", style = MaterialTheme.typography.titleMedium, color = colors.ink,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(modelName ?: "No model", color = if (modelName == null) colors.warn else colors.inkMuted,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("chat-model"),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onFind != null) QuietIconAction("Search transcripts and chats", onFind, Modifier.testTag("chat-find"),
            icon = R.drawable.ic_search, enabled = !busy)
        QuietIconAction("New chat", onNew, Modifier.testTag("chat-new"), R.drawable.ic_chat_new, enabled = !busy)
    }
}

@Composable
internal fun ChatScopePicker(state: ChatUiState, onChange: () -> Unit) {
    val colors = KikuTheme.colors
    val selected = (state.scope as? ChatScope.Selected)?.meetingIds?.singleOrNull()
    val title = selected?.let { id -> state.meetings.firstOrNull { it.id == id }?.title }
    Row(Modifier.padding(horizontal = 14.dp).clip(CircleShape)
        .clickable(enabled = !state.busy && !state.switching, role = Role.Button,
            onClickLabel = "Change meeting scope", onClick = onChange)
        .testTag("chat-scope-change").heightIn(min = 48.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_folder), null, Modifier.size(17.dp), tint = colors.inkMuted)
        Spacer(Modifier.width(7.dp))
        Text(title ?: chatScopeLabel(state.scope), color = colors.inkMuted, fontSize = 13.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(4.dp))
        ChatChevron(expanded = false)
    }
}

@Composable
internal fun ChatComposer(
    question: String, onQuestionChange: (String) -> Unit, busy: Boolean, switching: Boolean,
    onSend: () -> Unit, onCancel: () -> Unit, focusRequester: FocusRequester
) {
    val colors = KikuTheme.colors
    val shape = RoundedCornerShape(29.dp)
    var focused by remember { mutableStateOf(false) }
    val enabled = !busy && !switching && question.isNotBlank()
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
        .clip(shape).background(colors.surfaceRaised)
        .border(1.dp, if (focused) colors.info else colors.edge, shape)
        .padding(start = 18.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.Bottom) {
        BasicTextField(
            value = question, onValueChange = onQuestionChange, maxLines = 5, enabled = !busy && !switching,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.ink, lineHeight = 23.sp),
            cursorBrush = SolidColor(colors.info),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (enabled) onSend() }),
            modifier = Modifier.weight(1f).focusRequester(focusRequester).onFocusChanged { focused = it.isFocused }
                .testTag("chat-question").semantics { contentDescription = "Ask your meetings" },
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart) {
                    if (question.isEmpty()) Text(if (busy) "Answering…" else "Ask your meetings",
                        color = colors.inkMuted, style = MaterialTheme.typography.bodyLarge)
                    inner()
                }
            }
        )
        Spacer(Modifier.width(8.dp))
        if (busy) ComposerAction(true, true, onCancel) else ComposerAction(false, enabled, onSend)
    }
}

@Composable
private fun ComposerAction(stop: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = KikuTheme.colors
    val fill = if (enabled) colors.ink else colors.edge
    IconButton(onClick, enabled = enabled, modifier = Modifier.size(48.dp)
        .testTag(if (stop) "chat-cancel" else "chat-send")) {
        Box(Modifier.size(39.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(if (stop) R.drawable.ic_stop else R.drawable.ic_send_up),
                if (stop) "Stop answering" else "Send", Modifier.size(23.dp),
                tint = if (enabled) colors.surface else colors.inkMuted)
        }
    }
}

@Composable
internal fun LatestAnswerButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = KikuTheme.colors
    IconButton(onClick, modifier.size(48.dp).testTag("chat-latest")) {
        Box(Modifier.size(40.dp).background(colors.surfaceRaised, CircleShape).border(1.dp, colors.edge, CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_send_up), "Jump to latest",
                Modifier.size(22.dp).graphicsLayer { rotationZ = 180f }, tint = colors.ink)
        }
    }
}
