package com.kiku.app.ui.chat

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.ChatUiState
import com.kiku.app.controller.LibraryHits
import com.kiku.app.controller.LibraryQuery
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.components.InlineNotice
import com.kiku.app.ui.components.SwipeConversation
import com.kiku.app.ui.session.MetadataDialog
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatScope

/**
 * The standalone library Chat destination. It is presentational: every action is a callback supplied by the
 * controller integration, and nothing here creates a conversation, picks a model, or sends a request.
 *
 * Scope is explicit, saved conversations and the current history are separate surfaces, and every assistant
 * card exposes its own status, retry and provenance. The parent integration owns CHAT routing, egress consent
 * and audio playback; [onCitation] and [onSeek] are the exact seams for those later actions.
 */
@Composable
fun ChatScreen(
    state: ChatUiState,
    onScopeChange: (ChatScope) -> Unit,
    onNewConversation: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onSend: (String) -> Unit,
    onCancel: () -> Unit,
    onRetry: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onCitation: (ChatCitation) -> Unit,
    onSeek: (String, Long) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    focusTicket: Long? = null,
    onSettings: (() -> Unit)? = null,
    onFind: (suspend (LibraryQuery) -> LibraryHits)? = null,
    onDraftChange: ((String?, String) -> Unit)? = null,
    onArchiveConversation: (String) -> Unit = {},
    onUnarchiveConversation: (String) -> Unit = {},
    onRenameConversation: (String, String) -> Unit = { _, _ -> },
    onSetChatTags: (String, List<String>) -> Unit = { _, _ -> },
    promptOptions: @Composable () -> Unit = {}
) {
    val current = state.current
    // The controller owns drafts and clears only a durably accepted question. Standalone hosts can
    // still use the composer without a controller; never mirror a controlled draft into saved state.
    val localDraft = if (onDraftChange == null) {
        rememberSaveable(current?.id) { mutableStateOf(state.draft) }
    } else null
    val question = localDraft?.value ?: state.draft
    val composerLocked = state.busy || state.switching
    fun updateDraft(text: String) {
        if (composerLocked) return
        if (onDraftChange != null) onDraftChange(current?.id, text) else localDraft?.value = text
    }
    val focus = remember { FocusRequester() }
    var scopeOpen by remember { mutableStateOf(false) }
    var conversationsOpen by rememberSaveable { mutableStateOf(false) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    var finding by remember { mutableStateOf(false) }
    var destination by remember { mutableStateOf<Pair<String, String>?>(null) }
    val messages = current?.messages.orEmpty()
    LaunchedEffect(focusTicket) {
        if (focusTicket != null) { focus.requestFocus(); keyboard?.show() }
    }

    var following by remember(current?.id) { mutableStateOf(true) }
    LaunchedEffect(listState, current?.id) {
        listState.interactionSource.interactions.collect { event ->
            if (event is DragInteraction.Start) following = false
        }
    }
    LaunchedEffect(current?.id, listState.isScrollInProgress, listState.canScrollForward) {
        if (!listState.isScrollInProgress && !listState.canScrollForward) following = true
    }
    val last = messages.lastOrNull()
    LaunchedEffect(current?.id, last?.id, last?.status, destination, following) {
        val target = destination
        if (target != null && target.first == current?.id) {
            val index = messages.indexOfFirst { it.id == target.second }
            if (index >= 0) {
                listState.scrollToItem(index)
                following = !listState.canScrollForward
                destination = null
            }
        } else if (following && last != null) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    fun startNewConversation() {
        destination = null
        onNewConversation()
    }

    fun requestDelete(id: String) {
        keyboard?.hide()
        conversationsOpen = false
        deleteId = id
    }

    Column(modifier.fillMaxSize().imePadding().testTag("chat-screen")) {
        // Measure the composer first so even a tall keyboard leaves Send in reach.
        Column(Modifier.weight(1f)) {
            ChatHeader(
                modelName = state.modelName,
                title = current?.title,
                onEdit = { editId = current?.id },
                busy = composerLocked,
                onFind = if (onFind != null) ({ finding = true }) else null,
                onConversations = { keyboard?.hide(); destination = null; conversationsOpen = true },
                onNew = ::startNewConversation
            )
            ChatHistoryArea(current?.id, onArchiveConversation, ::requestDelete, Modifier.weight(1f)) {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState, modifier = Modifier.fillMaxSize().testTag("chat-history"),
                        contentPadding = PaddingValues(bottom = KikuSpacing.small)
                    ) {
                        if (messages.isEmpty()) {
                            item {
                                ChatWelcome(state.modelName != null, state.meetings.isNotEmpty(), question.isBlank(),
                                    onPrompt = { updateDraft(it); focus.requestFocus(); keyboard?.show() },
                                    onSettings, Modifier.fillParentMaxHeight())
                            }
                        }
                        items(messages, key = { it.id }) { message ->
                            ChatMessageRow(message, state.meetings, onRetry, onCitation, onSeek,
                                Modifier.padding(horizontal = 20.dp, vertical = 3.dp), state.progress)
                        }
                        if (state.busy && last?.status != ChatMessageStatus.PENDING) {
                            item { AnswerProgress(state.progress, Modifier.padding(horizontal = 20.dp)) }
                        }
                    }
                    if (!following && listState.canScrollForward) {
                        LatestAnswerButton({
                            destination = null
                            following = true
                        }, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
            state.error?.let {
                InlineNotice(it, true, Modifier.padding(horizontal = KikuSpacing.screen, vertical = KikuSpacing.small),
                    onDismiss = onDismissError)
            }
        }
        ChatScopePicker(state, onChange = { keyboard?.hide(); scopeOpen = true })
        promptOptions()
        key(current?.id) {
            ChatComposer(
                question = question,
                onQuestionChange = ::updateDraft,
                busy = state.busy, switching = state.switching, onCancel = onCancel,
                focusRequester = focus,
                onSend = {
                    val text = question.trim()
                    if (text.isNotEmpty() && !composerLocked) {
                        keyboard?.hide()
                        destination = null
                        following = true
                        onSend(text)
                        localDraft?.value = ""
                    }
                }
            )
        }
    }

    if (finding && onFind != null) key(state.meetings, state.conversations, current?.id) {
        FindInLibrary(state.scope, current?.id, onFind,
            onSource = { source ->
                finding = false
                if (state.meetings.any { it.id == source.meetingId }) onCitation(source)
            },
            onMessage = { hit ->
                finding = false
                if (state.conversations.any { it.id == hit.conversationId }) {
                    destination = hit.conversationId to hit.messageId
                    if (hit.conversationId != current?.id) onOpenConversation(hit.conversationId)
                }
            },
            onDismiss = { finding = false },
            onAsk = if (question.isBlank() && !composerLocked) ({ text ->
                updateDraft(text)
                finding = false
                focus.requestFocus()
            }) else null
        )
    }
    if (scopeOpen) {
        ChatScopeSheet(
            scope = state.scope,
            meetings = state.meetings,
            onSelectScope = { destination = null; onScopeChange(it) },
            onDismiss = { scopeOpen = false }
        )
    }
    if (conversationsOpen) {
        ChatConversationsSheet(
            conversations = state.conversations,
            archivedConversations = state.archivedConversations,
            currentId = current?.id,
            onOpen = onOpenConversation,
            onNew = ::startNewConversation,
            onArchive = onArchiveConversation,
            onRestore = onUnarchiveConversation,
            onEdit = { editId = it },
            onDelete = { requestDelete(it.id) },
            onDismiss = { conversationsOpen = false }
        )
    }
    (editId ?: deleteId)?.let { id ->
        val summary = state.conversations.firstOrNull { it.id == id }
            ?: state.archivedConversations.firstOrNull { it.id == id }
        val title = summary?.title ?: current?.takeIf { it.id == id }?.title ?: return@let
        if (editId != null) {
            val tags = summary?.tags.orEmpty()
            MetadataDialog(
                id = id, title = title, tags = tags, tagPrefix = "chat",
                onSave = { newTitle, newTags ->
                    // Leave unedited fields automatic, including tags inferred from future questions.
                    if (newTitle != title) onRenameConversation(id, newTitle)
                    if (newTags != tags) onSetChatTags(id, newTags)
                    editId = null
                },
                onDismiss = { editId = null }
            )
        } else {
            DeleteChatDialog(title,
                onConfirm = { onDeleteConversation(id); deleteId = null },
                onDismiss = { deleteId = null }
            )
        }
    }
}

/** Swiping manages the open conversation, not a message, the composer, or its text selection. */
@Composable
private fun ChatHistoryArea(
    id: String?,
    onArchive: (String) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit
) {
    Box(modifier) {
        if (id == null) content() else SwipeConversation(
            key = id, archived = false,
            onArchive = { onArchive(id) },
            onDelete = { onDelete(id) },
            content = content
        )
    }
}
