// Model, file and native boundaries throw runtime exceptions that become named UI outcomes.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import android.net.Uri
import com.kiku.core.SuggestionFeedback
import com.kiku.core.Utterance
import com.kiku.core.Verbosity
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.speaker.OwnerMatch
import com.kiku.pipeline.suggest.ConversationStateTracker
import com.kiku.pipeline.suggest.FeedbackPolicy
import com.kiku.pipeline.suggest.LiveSuggestionEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A single worker reads a one-slot channel so AI never stalls speech capture. New triggers replace the
 * waiting one. On meeting end or AI shutdown, cancel both producers before releasing their shared models.
 * Feedback adjusts the next decision for that source, scoped to this meeting (ADR-0008/0010/0023/0027).
 */
internal class IntelligenceActions(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val providers: ProviderActions
) {
    internal val texts = TextRuntimes(env, providers)
    private val knowledge = KnowledgeDiskCache(env, texts)
    private val gate = Mutex()
    private val stateLock = Any()
    private val askFeedback = FeedbackPolicy()
    private val window = TranscriptWindow()
    private val identityEpoch = java.util.concurrent.atomic.AtomicLong()

    private val notes = NotesFlow(env, sessions, texts)
    private val assistant = AssistantQuery(
        env = env,
        providers = providers,
        texts = texts,
        knowledge = knowledge,
        gate = gate,
        target = { AskSessionSelector.fromLiveSurface(env.snapshot.value) },
        liveFor = { sessionId -> synchronized(stateLock) {
            live.takeIf { liveSessionId == sessionId && liveWorker?.isActive == true }
        } },
        liveFeedback = askFeedback,
        verbosity = { verbosity }
    )

    private var liveSessionId: String? = null
    private var lastTopic: String? = null
    private var live: LiveSuggestionEngine? = null
    private var liveInputs: PromptInbox? = null
    private var liveWorker: Job? = null
    private var auditedDecisions = 0
    @Volatile
    private var verbosity: Verbosity = env.snapshot.value.verbosity

    fun beginSession(sessionId: String) {
        if (!env.snapshot.value.aiEnabled) return
        synchronized(stateLock) {
            if (liveSessionId == sessionId && live != null) return
        }
        stopLiveWorker()
        assistant.cancel()
        askFeedback.reset()
        window.clear()
        auditedDecisions = 0
        synchronized(stateLock) { lastTopic = null }
        texts.beginSession(sessionId)
        knowledge.beginSession()
        synchronized(stateLock) { liveSessionId = sessionId }
        val suggestionEngine = LiveSuggestionEngine(
            query = LiveQueryEngine(
                texts = texts,
                providers = providers,
                knowledge = knowledge,
                window = window,
                live = { synchronized(stateLock) { live } },
                feedback = askFeedback,
                sessionId = sessionId
            ),
            transcript = window.access(),
            window = { window.through(it, LIVE_WINDOW) },
            conversation = ConversationStateTracker()
        )
        suggestionEngine.setVerbosity(verbosity)
        synchronized(stateLock) { live = suggestionEngine }
        startLiveWorker(sessionId, suggestionEngine)
        env.update {
            it.copy(suggestions = emptyList(), queryMessage = null, promptStatus = null, notesProgress = null)
        }
    }

    fun onUtterance(
        utterance: Utterance,
        ownerMatch: OwnerMatch? = null,
        ownerId: com.kiku.core.SpeakerId? = null
    ) {
        if (!env.snapshot.value.aiEnabled || utterance.hiddenByUser || utterance.droppedReason != null) return
        val needsSession = synchronized(stateLock) { live == null || liveSessionId != utterance.sessionId }
        if (needsSession) {
            if (env.snapshot.value.liveSessionId != utterance.sessionId) return
            beginSession(utterance.sessionId)
        }
        val excerpt = utterance.forAssistance()
        window.put(excerpt)
        val channel = synchronized(stateLock) { liveInputs } ?: return
        channel.offer(LiveInput(excerpt, ownerMatch, ownerId, identityEpoch.get()))
    }

    /** Invalidate old-perspective work without closing a native model that is still being drained. */
    fun identityChanged() {
        identityEpoch.incrementAndGet()
        assistant.cancel()
        window.clear()
        env.update { it.copy(suggestions = emptyList(), queryMessage = null) }
    }

    fun generateNotes(sessionId: String, templateId: String, thinking: ThinkingLevel? = null) =
        if (env.snapshot.value.aiEnabled) notes.generate(sessionId, templateId, thinking) else null

    fun automaticNotes(id: String) = notes.generate(id, "generic", auto = true)
    val autoNotesRunning: Boolean get() = notes.autoRunning
    fun yieldAutoNotes() = notes.yieldAuto()
    fun cancelNotes() = notes.cancel()
    fun cancelNotesFor(id: String) = notes.cancelFor(id)

    fun chooseKnowledgeFolder(uri: Uri) { if (env.snapshot.value.aiEnabled) knowledge.chooseFolder(uri) }
    fun refreshKnowledge() = knowledge.refresh()
    fun indexWithVoyage(key: String?) = knowledge.voyage.index.prepare(key)
    fun setVoyage(id: String, key: String?, rerank: Boolean) = knowledge.voyage.set(id, key, rerank)
    fun revokeVoyage() = knowledge.voyage.clear()

    fun ask(question: String, thinking: ThinkingLevel? = null) {
        if (env.snapshot.value.aiEnabled) assistant.ask(question, thinking)
    }

    fun feedback(suggestionId: String, feedback: SuggestionFeedback) {
        val activeLive = synchronized(stateLock) { liveSessionId }
        val engine = synchronized(stateLock) { live }
        val shown = engine?.shownSuggestions()?.firstOrNull { it.id == suggestionId }
        val targetSession = if (shown != null) {
            activeLive
        } else {
            AskSessionSelector.fromLiveSurface(env.snapshot.value)?.sessionId
        }
        if (shown != null) {
            engine?.feedback(suggestionId, feedback)
        } else if (targetSession != null) {
            val source = env.snapshot.value.suggestions.firstOrNull { it.id == suggestionId }
                ?.evidence?.firstOrNull()?.sourceFile.orEmpty()
            assistant.recordFeedback(targetSession, suggestionId, source, feedback, System.currentTimeMillis())
        }
        if (targetSession != null) {
            val records = (if (shown != null) engine?.feedbackRecords().orEmpty() else emptyList()) +
                assistant.feedbackRecords(targetSession)
            val distinct = records.distinctBy { it.suggestionId }
            env.work("suggestion-feedback") {
                env.store.updateContent(targetSession) { content ->
                    com.kiku.pipeline.session.MeetingPatch.metadata(
                        content, mapOf("x_kiku_feedback" to NotesPersistence.feedbackJson(distinct))
                    )
                }
            }
        }
        if (feedback == SuggestionFeedback.DISMISSED) {
            env.update { snapshot ->
                snapshot.copy(suggestions = snapshot.suggestions.filterNot { it.id == suggestionId })
            }
        }
    }

    fun setVerbosity(verbosity: Verbosity) {
        this.verbosity = verbosity
        env.preferences.edit().putString("verbosity", verbosity.name).apply()
        synchronized(stateLock) { live }?.setVerbosity(verbosity)
        env.update { it.copy(verbosity = verbosity) }
    }

    /** Cancel all producers before awaiting any of them. Speech recording remains active. */
    suspend fun disableAi() {
        identityEpoch.incrementAndGet()
        providers.disableAi()
        notes.cancel()
        endSession()
        window.clear()
        synchronized(stateLock) { lastTopic = null }
    }

    suspend fun endSession() {
        val sessionId = synchronized(stateLock) { liveSessionId }
        val stoppedTopic = synchronized(stateLock) {
            live?.conversation?.state?.currentTopic?.takeIf { it.isNotBlank() }
        }
        val worker = stopLiveWorker()
        assistant.cancelAndDrain()
        worker?.join()
        if (sessionId != null) providers.persistAudit(sessionId)
        gate.withLock { texts.endSession() }
        knowledge.endSession()
        askFeedback.reset()
        synchronized(stateLock) {
            lastTopic = stoppedTopic
            liveSessionId = null
            live = null
        }
    }

    fun topic(): String? = synchronized(stateLock) {
        live?.conversation?.state?.currentTopic?.takeIf { it.isNotBlank() } ?: lastTopic
    }

    private fun eligible(input: LiveInput): Boolean {
        if (input.stale() || !env.snapshot.value.aiEnabled || input.epoch != identityEpoch.get()) return false
        return input.ownerMatch == null || input.ownerId == env.voices.all().singleOrNull { it.profile.isOwner }?.person
    }

    private fun startLiveWorker(sessionId: String, engine: LiveSuggestionEngine) {
        val channel = PromptInbox()
        val worker = env.scope.launch(Dispatchers.IO + CoroutineName("kiku-live-suggestions")) {
            var contextEpoch = identityEpoch.get()
            for (input in channel.waiting) {
                try {
                    gate.withLock {
                        if (!eligible(input)) return@withLock
                        if (contextEpoch != input.epoch) {
                            engine.conversation.reset()
                            contextEpoch = input.epoch
                        }
                        env.update { it.copy(promptStatus = "Checking this turn…") }
                        val outcome = engine.onUtterance(input.utterance, input.ownerMatch)
                        if (!isActive || !env.snapshot.value.aiEnabled) return@launch
                        env.update {
                            if (it.aiEnabled && input.epoch == identityEpoch.get()) it.withSuggestion(outcome) else it
                        }
                        auditDecisions(sessionId, engine, input.epoch != identityEpoch.get())
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    env.update {
                        if (it.aiEnabled) it.copy(promptStatus = gateProblem(error)) else it
                    }
                }
            }
        }
        synchronized(stateLock) {
            liveInputs = channel
            liveWorker = worker
        }
    }

    private fun stopLiveWorker(): Job? = synchronized(stateLock) {
        liveInputs?.cancel()
        liveInputs = null
        liveWorker.also { liveWorker = null; it?.cancel() }
    }

    private fun auditDecisions(sessionId: String, engine: LiveSuggestionEngine, superseded: Boolean) {
        val decisions = engine.decisions()
        val fresh = synchronized(stateLock) {
            if (decisions.size <= auditedDecisions) return
            decisions.drop(auditedDecisions).also { auditedDecisions = decisions.size }
        }
        val shown = engine.shownSuggestions()
        fresh.forEach { recorded ->
            // The engine keeps a shown card's angle; a pre-answer suppression never had one, so the audit
            // records an empty angle rather than inventing a description the model never produced.
            val card = shown.firstOrNull { it.shownAtMs == recorded.atMs && it.kind == recorded.kind }
            val appended = env.store.append(
                SessionEvent.Gated(
                    sessionId = sessionId,
                    atMs = recorded.atMs,
                    angle = card?.angle.orEmpty(),
                    kind = recorded.kind,
                    perspective = recorded.perspective,
                    shown = recorded.decision.shouldSurface && !superseded,
                    reason = if (superseded) "speaker identity changed before surfacing" else recorded.decision.reason,
                    evidenceCount = card?.evidence?.size ?: 0
                )
            )
            if (!appended) env.update { it.copy(error = "Suggestion decisions could not be recorded") }
        }
    }


    private companion object {
        const val LIVE_WINDOW = 8
    }
}
