package com.kiku.app.controller.chat

import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.app.controller.AppEnvironment
import com.kiku.app.controller.ProviderActions
import com.kiku.app.controller.TextRuntimes
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatBudget
import com.kiku.pipeline.chat.ChatStore
import com.kiku.pipeline.chat.ChatTurnResult
import com.kiku.pipeline.chat.GroundedChatEngine
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingOverride
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Manual library chat (ADR-0029). Generation tickets invalidate late results; drain native and network
 * calls before switching scope. The UI only sees the projection, never the journal.
 */
internal class LibraryChatActions(
    private val env: AppEnvironment,
    private val providers: ProviderActions,
    private val textRuntimes: TextRuntimes
) {
    private val store = ChatStore(File(env.context.filesDir, "chat"))
    val search = LibrarySearch(env, store)
    private val egressLog = ChatEgressLog(File(env.context.filesDir, "chat-egress"))
    private val cloud = LibraryChatCloud(env, providers, egressLog)
    private val slot = ChatGeneratorSlot()
    private val budget = ChatBudget()
    private val engine = GroundedChatEngine(
        conversations = store,
        sessions = env.store,
        notes = env.notes,
        generator = slot,
        budget = budget
    )
    private val ticket = AtomicLong()
    private val generation = LibraryChatGeneration(env, textRuntimes, engine, slot, cloud, budget, ticket)
    private val drafts = LibraryChatDrafts(store, env.scope, onFailure = {
        env.update { it.copy(error = "Chat draft could not be saved. Keep the conversation open and retry.") }
    })
    private val publisher = LibraryChatPublisher(env, store, engine, drafts)
    private val changes = Mutex()
    private val recovery = Mutex()
    private val lock = Any()
    private var recovered = false
    @Volatile private var currentId: String? = null
    @Volatile private var pendingScope: ChatScope = ChatScope.AllActive
    @Volatile private var busy = false
    @Volatile private var error: String? = null
    @Volatile private var generationJob: Job? = null

    fun refresh() = env.work("chat-refresh") {
        recoverOnce()
        cloud.revokeIfRoutingChanged()
        publish()
    }

    fun newConversation(scopeOverride: ChatScope? = null, ready: () -> Unit = {}) = switch("chat-new") {
        stopAndDrain()
        preserveDraft()
        val scope = scopeOverride ?: synchronized(lock) { pendingScope }
        val conversation = engine.createConversation(scope, "New chat")
        synchronized(lock) { currentId = conversation.id; pendingScope = conversation.scope; error = null }
        publish()
        ready()
    }

    fun openConversation(conversationId: String) = switch("chat-open") {
        stopAndDrain()
        val conversation = store.load(conversationId)
        if (conversation != null) preserveDraft()
        synchronized(lock) {
            if (conversation == null) {
                error = "This conversation no longer exists"
            } else {
                currentId = conversation.id
                pendingScope = conversation.scope
                error = null
            }
        }
        publish()
    }

    fun setScope(scope: ChatScope) = change("chat-scope") {
        stopAndDrain()
        search.clear()
        val id = synchronized(lock) { currentId }
        if (id == null) {
            synchronized(lock) { pendingScope = scope; error = null }
            publish()
            return@change
        }
        val before = store.load(id)
        val snapshot = engine.setScope(id, scope)
        synchronized(lock) {
            if (snapshot == null) {
                error = "This conversation no longer exists"
            } else {
                pendingScope = scope
                error = null
            }
        }
        before?.let { cloud.revokeConversation(it.id, it.scopeRevision, it.scopeEpoch) }
        publish()
    }

    fun refreshScope() = change("chat-refresh-scope") {
        stopAndDrain()
        search.clear()
        val id = synchronized(lock) { currentId } ?: return@change
        val before = store.load(id)
        engine.refreshScope(id)
        before?.let { cloud.revokeConversation(it.id, it.scopeRevision, it.scopeEpoch) }
        publish()
    }

    fun send(question: String, thinking: ThinkingLevel? = null) = submit(question.trim(), false, thinking)

    fun retry(assistantMessageId: String) = submit(assistantMessageId, true, null)

    private fun submit(text: String, retry: Boolean, thinking: ThinkingLevel?) {
        synchronized(lock) {
            if (busy || changes.isLocked || currentId != env.snapshot.value.chat.current?.id) return
            error = when {
                retry && currentId == null -> "Open a conversation before retrying"
                text.isEmpty() -> "Enter a question before sending"
                else -> null
            }
            busy = error == null
            env.update { it.copy(chat = it.chat.copy(busy = busy, error = error)) }
            if (!busy) return
            val generationId = ticket.incrementAndGet()
            generationJob = env.work("chat-send") { runTurn(generationId, text, retry, thinking) }
        }
    }

    private suspend fun runTurn(generationId: Long, text: String, retry: Boolean, thinking: ThinkingLevel?) {
        try {
            recoverOnce()
            val id = conversationFor(text)
            val result = search.prepare(engine, id, text, retry)
            if (result is ChatTurnResult.Rejected) {
                error = LibraryChatProjection.errorFor(result.failure, LibraryChatProjection.modelName(env))
                return
            }
            if (!retry) drafts.accepted(id, text)
            if (result is ChatTurnResult.Started) {
                publish()
                withContext(ThinkingOverride(thinking)) {
                    generation.answer(generationId, result.turn) { message -> error = message }
                }
            }
        } finally {
            if (generationId == ticket.get()) {
                busy = false
                publish()
            }
        }
    }

    fun cancel() {
        ticket.incrementAndGet()
        generationJob?.cancel()
        change("chat-cancel") {
            stopAndDrain()
            publish()
        }
    }

    fun saveDraft(conversationId: String?, text: String) = synchronized(lock) {
        val visible = env.snapshot.value.chat
        if (visible.switching || visible.current?.id != conversationId || currentId != conversationId) {
            return@synchronized
        }
        drafts.save(conversationId, text)
        env.update { snapshot ->
            if (snapshot.chat.current?.id != conversationId) snapshot
            else snapshot.copy(chat = snapshot.chat.copy(draft = text))
        }
    }

    suspend fun flushDrafts() = drafts.flush()

    fun archiveConversation(conversationId: String) = remove(conversationId, permanent = false)
    fun deleteConversation(conversationId: String) = remove(conversationId, permanent = true)

    private fun remove(id: String, permanent: Boolean) = switch("chat-remove") {
        if (currentId == id) stopAndDrain()
        if (!permanent) drafts.flush(id)
        store.load(id)?.let { cloud.revokeConversation(it.id, it.scopeRevision, it.scopeEpoch) }
        val removed = if (permanent) store.delete(id) else store.archive(id)
        if (removed) {
            if (permanent) drafts.discard(id)
            search.clear()
            if (currentId == id) {
                currentId = null
                pendingScope = ChatScope.AllActive
            }
        }
        error = if (removed) null else "This conversation could not be removed"
        publish()
    }

    fun unarchiveConversation(conversationId: String) = edit("chat-restore") {
        store.unarchive(conversationId)
    }

    fun renameConversation(conversationId: String, title: String) = edit("chat-rename") {
        store.rename(conversationId, title)
    }

    fun setConversationTags(conversationId: String, tags: List<String>) = edit("chat-tags") {
        store.setTags(conversationId, tags)
    }

    private fun edit(name: String, write: () -> Boolean) = change(name) {
        error = if (write()) null else "Changes to this conversation could not be saved"
        publish()
    }

    // Close input under the same short lock as saveDraft; disk writes never hold it.
    private fun switch(name: String, action: suspend () -> Unit) = change(name) {
        synchronized(lock) { env.update { it.copy(chat = it.chat.copy(switching = true)) } }
        try {
            action()
        } finally {
            env.update { it.copy(chat = it.chat.copy(switching = false)) }
        }
    }

    private fun change(name: String, action: suspend () -> Unit) = env.work(name) {
        changes.withLock {
            recoverOnce()
            action()
        }
    }

    fun clearError() {
        synchronized(lock) { error = null }
        env.update { it.copy(chat = it.chat.copy(error = null)) }
    }

    private suspend fun preserveDraft() {
        drafts.beforeSwitch(currentId) { engine.createConversation(pendingScope, "Draft").id }
    }

    private suspend fun conversationFor(question: String): String {
        // A stale id must be rejected by prepare, never silently re-sent to a new chat.
        val existing = currentId
        val attached = drafts.beforeSwitch(existing) {
            engine.createConversation(pendingScope, titleFor(question)).id
        }
        val id = existing ?: attached ?: engine.createConversation(pendingScope, titleFor(question)).id
        currentId = id
        return id
    }

    /** Cancel, await the runtime, and only then let a caller change the conversation or scope. */
    private suspend fun stopAndDrain() {
        ticket.incrementAndGet()
        synchronized(lock) { generationJob }?.cancelAndJoin()
        val turn = generation.active()
        if (turn != null) {
            engine.fail(turn, ChatFailure(ChatFailureReason.CANCELLED, ChatFailureStage.GENERATION),
                generation.activeProviderId() ?: providerId())
        }
        synchronized(lock) { currentId }?.let { textRuntimes.endChat(it) }
        generation.clear()
        synchronized(lock) {
            generationJob = null
            busy = false
        }
    }

    private suspend fun recoverOnce() = recovery.withLock {
        if (recovered) return@withLock
        store.recoverInterrupted()
        recovered = true
    }

    @Synchronized
    private fun publish() = publisher.publish(currentId, pendingScope, busy, error)

    private fun providerId(): String = env.gateway.selected(Role.CHAT).id.value

    private fun titleFor(question: String): String =
        question.replace(Regex("\\s+"), " ").trim().take(60).ifBlank { "New chat" }
}
