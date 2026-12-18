package com.kiku.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.kiku.app.R
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietEmpty
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.SwipeConversation
import com.kiku.app.ui.formatDate
import com.kiku.core.chat.ChatConversationSummary

/** Archived conversations are manageable here but cannot be opened as chat context until restored. */
@Composable
fun ChatConversationsSheet(
    conversations: List<ChatConversationSummary>,
    archivedConversations: List<ChatConversationSummary>,
    currentId: String?,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onArchive: (String) -> Unit,
    onRestore: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (ChatConversationSummary) -> Unit,
    onDismiss: () -> Unit
) {
    var archived by rememberSaveable { mutableStateOf(false) }
    val visible = if (archived) archivedConversations else conversations
    QuietSheet(
        title = "Conversations",
        onDismiss = onDismiss,
        expanded = true,
        modifier = Modifier.testTag("chat-conversations-sheet")
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(KikuSpacing.small)) {
            FilterChip(!archived, { archived = false }, { Text("Active") },
                modifier = Modifier.testTag("chat-view-active"))
            FilterChip(archived, { archived = true }, { Text("Archive (${archivedConversations.size})") },
                modifier = Modifier.testTag("chat-view-archive"))
        }
        if (visible.isEmpty()) {
            if (archived) {
                QuietEmpty("No archived chats", "Archive a chat to keep it on this device but out of AI search.")
            } else {
                QuietEmpty("No saved chats", "Ask your meetings a question. Answers are saved on this device.")
            }
        } else {
            Text(
                if (archived) "Archived chats stay out of AI search. Swipe right to restore or left to delete."
                else "Swipe right to archive or left to delete.",
                color = KikuTheme.colors.inkMuted, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = KikuSpacing.small)
            )
        }
        visible.forEach { chat ->
            key(chat.id) {
                val move = if (archived) onRestore else onArchive
                ConversationCard(
                    chat = chat, archived = archived, current = chat.id == currentId,
                    onOpen = { onOpen(chat.id); onDismiss() },
                    onEdit = { onEdit(chat.id) },
                    onMove = { move(chat.id) },
                    onDelete = { onDelete(chat) }
                )
            }
        }
        Spacer(Modifier.height(KikuSpacing.medium))
        QuietSecondaryButton("New chat", { onNew(); onDismiss() }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ConversationCard(
    chat: ChatConversationSummary,
    archived: Boolean,
    current: Boolean,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = KikuTheme.colors
    SwipeConversation(chat.id, archived, onMove, onDelete) {
        QuietSurface(Modifier.padding(vertical = KikuSpacing.hairline).testTag("chat-conversation-${chat.id}")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(chat.title, color = colors.ink, style = MaterialTheme.typography.titleMedium)
                    if (current) QuietChip("open", tone = ChipTone.INFO)
                }
                QuietIconAction("Edit title and tags for ${chat.title}", onEdit,
                    icon = R.drawable.ic_edit, modifier = Modifier.testTag("chat-conversation-edit-${chat.id}"))
                QuietIconAction("Delete chat ${chat.title}", onDelete,
                    icon = R.drawable.ic_trash, modifier = Modifier.testTag("chat-conversation-delete-${chat.id}"))
            }
            Text(
                "${formatDate(chat.updatedAtMs)} · ${chat.messageCount} messages · ${chatScopeLabel(chat.scope)}",
                color = colors.inkMuted, style = MaterialTheme.typography.bodySmall
            )
            if (chat.tags.isNotEmpty()) {
                Text(chat.tags.joinToString("  ") { "#$it" },
                    color = colors.info, style = MaterialTheme.typography.bodyMedium)
            }
            Row {
                if (!archived) QuietTextAction("Open chat", onOpen,
                    modifier = Modifier.testTag("chat-conversation-open-${chat.id}"))
                QuietTextAction(if (archived) "Restore" else "Archive", onMove,
                    modifier = Modifier.testTag("chat-conversation-move-${chat.id}"))
            }
        }
    }
}
