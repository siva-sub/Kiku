// Model, gateway and native boundaries throw runtime exceptions that become a named answer outcome.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.core.Perspective
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionKind
import com.kiku.core.Verbosity
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.gateway.ThinkingOverride
import com.kiku.pipeline.query.GroundedQueryEngine
import com.kiku.pipeline.query.QueryContext
import com.kiku.pipeline.query.QueryIntent
import com.kiku.pipeline.query.QueryOutcome
import com.kiku.pipeline.query.QueryRequest
import com.kiku.pipeline.query.QueryResult
import com.kiku.pipeline.query.suggestionTranscriptBytes
import com.kiku.pipeline.suggest.FeedbackPolicy
import com.kiku.pipeline.suggest.LiveSuggestionEngine
import com.kiku.pipeline.suggest.SuggestionAngle
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The reader's ASK path (ADR-0023): retrieval, grounded generation, a cited answer or an explicit
 * "I don't have that", never a sentence the evidence does not support.
 *
 * It shares the live worker's query mutex, so a question and a proactive lookup never run two model calls at
 * once. A question owns its transcript window: asking about an older meeting while another one records must
 * not mutate the live window or borrow the live context, thresholds or audit. The resident generator is
 * scoped to the target session, and a superseded question never closes the generator a newer one is using.
 */
internal class AssistantQuery(
    private val env: AppEnvironment,
    private val providers: ProviderActions,
    private val texts: TextRuntimes,
    private val knowledge: KnowledgeDiskCache,
    private val gate: Mutex,
    private val target: () -> AskTarget?,
    private val liveFor: (String) -> LiveSuggestionEngine?,
    private val liveFeedback: FeedbackPolicy,
    private val verbosity: () -> Verbosity
) {
    private val jobLock = Any()
    private var job: Job? = null
    private val runs = AtomicInteger(0)
    private val feedbackBySession = ConcurrentHashMap<String, FeedbackPolicy>()

    fun ask(question: String, thinking: ThinkingLevel? = null) {
        if (!env.snapshot.value.aiEnabled) return
        val clean = question.trim()
        if (clean.isEmpty() || clean.length > 4_000) {
            val hint = if (clean.isEmpty()) "Ask a question first" else "Keep your question under 4,000 characters"
            env.update { it.copy(queryMessage = hint) }
            return
        }
        val askTarget = target()
        if (askTarget == null) {
            env.update { it.copy(queryMessage = "Open a meeting or start recording first") }
            return
        }
        synchronized(jobLock) { job?.cancel() }
        val run = runs.incrementAndGet()
        val started = env.scope.launch(
            Dispatchers.IO + CoroutineName("kiku-ask") + ThinkingOverride(thinking),
            start = CoroutineStart.LAZY
        ) { runAsk(run, askTarget, clean) }
        synchronized(jobLock) { job = started }
        started.start()
    }

    /** Cancel and wait for the in-flight question so no native call survives the session close. */
    suspend fun cancelAndDrain() {
        runs.incrementAndGet()
        val pending = synchronized(jobLock) { job.also { job = null } } ?: return
        pending.cancel()
        pending.join()
    }

    fun cancel() {
        runs.incrementAndGet()
        synchronized(jobLock) { job?.cancel() }
    }

    fun recordFeedback(
        sessionId: String,
        suggestionId: String,
        sourceFile: String,
        feedback: com.kiku.core.SuggestionFeedback,
        atMs: Long
    ) {
        val policy = policyFor(sessionId, env.snapshot.value.liveSessionId == sessionId)
        synchronized(policy) { policy.onFeedback(suggestionId, sourceFile, feedback, atMs) }
    }

    fun feedbackRecords(sessionId: String): List<FeedbackPolicy.Record> {
        val policy = policyFor(sessionId, env.snapshot.value.liveSessionId == sessionId)
        return synchronized(policy) { policy.records.toList() }
    }

    private suspend fun runAsk(run: Int, askTarget: AskTarget, question: String) {
        publish(run) { it.copy(queryMessage = "Thinking…", error = null) }
        try {
            val transcript = if (askTarget.isLive) {
                env.snapshot.value.transcript
            } else {
                env.store.transcript(askTarget.sessionId)
            }.filter { it.sessionId == askTarget.sessionId && !it.hiddenByUser && it.droppedReason == null }
            if (transcript.isEmpty()) {
                publish(run) { it.copy(queryMessage = "There is no transcript to ask about yet") }
                return
            }
            val askWindow = TranscriptWindow().apply { putAll(transcript) }
            val requestWindow = askWindow.recent(if (askTarget.isLive) LIVE_WINDOW else ASK_WINDOW)
            suspend fun answer() {
                val primary = runQuery(askTarget, question, requestWindow, askWindow, forceOnDevice = false)
                render(run, fallbackIfNeeded(askTarget, question, requestWindow, askWindow, primary))
            }
            if (askTarget.isLive) answer() else env.withModelStage(ModelStage.QUERY) {
                try { answer() } finally { texts.releaseQuery(askTarget.sessionId) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            publish(run) { it.copy(queryMessage = "Question failed: ${error.describe()}") }
        }
    }

    private suspend fun runQuery(
        askTarget: AskTarget,
        question: String,
        requestWindow: List<String>,
        askWindow: TranscriptWindow,
        forceOnDevice: Boolean
    ): QueryOutcome = gate.withLock {
        val sessionId = askTarget.sessionId
        val live = liveFor(sessionId)
        if (askTarget.isLive && (target() != askTarget || live == null)) {
            return@withLock QueryOutcome.Unavailable("Live assistance is paused")
        }
        val turns = askWindow.access().byIds(requestWindow)
        val estimate = question.toByteArray().size + suggestionTranscriptBytes(turns)
        val budget = if (forceOnDevice) suggestionBudget(false, ThinkingLevel.OFF, automatic = false)
        else providers.prepareSuggestions(sessionId, estimate, automatic = false)
            ?: return@withLock QueryOutcome.Unavailable("Cloud sharing was not approved for this meeting")
        val base = knowledge.retriever(sessionId, live = askTarget.isLive)
        val sources = if (askTarget.isLive && !forceOnDevice) {
            val ranked = knowledge.voyage.augment(sessionId, question, base)
            providers.web.augment(sessionId, ranked, automatic = false)
        } else base
        val evidence = MeetingEvidence(sessionId, turns, sources)
        val generator = texts.queryGenerator(sessionId, forceOnDevice)
        val policy = policyFor(sessionId, askTarget.isLive)
        val engine = GroundedQueryEngine(
            retriever = evidence, generator = generator, transcript = evidence, budget = budget,
            contextProvider = { live?.context() ?: QueryContext() },
            sourceThresholdBonus = { source ->
                (live?.sourceThresholdBonus(source) ?: 0.0) + synchronized(policy) { policy.thresholdBonus(source) }
            }
        )
        engine.query(
            QueryRequest(
                intent = QueryIntent.ASK,
                question = question,
                transcriptWindow = requestWindow,
                verbosity = verbosity(),
                atMs = env.snapshot.value.elapsedMs
            )
        )
    }

    private suspend fun fallbackIfNeeded(
        askTarget: AskTarget,
        question: String,
        requestWindow: List<String>,
        askWindow: TranscriptWindow,
        primary: QueryOutcome
    ): AnswerAttempt {
        val providerClass = env.gateway.selected(Role.SUGGESTIONS).providerClass
        if (!providerClass.mayEgress || !env.snapshot.value.aiEnabled) return AnswerAttempt(primary, null)
        val reason = when (primary) {
            is QueryOutcome.Unavailable -> primary.reason
            is QueryOutcome.TimedOut -> "request timed out"
            else -> return AnswerAttempt(primary, null)
        }
        return try {
            val fallback = runQuery(askTarget, question, requestWindow, askWindow, forceOnDevice = true)
            AnswerAttempt(
                fallback,
                "${providerClass.name.lowercase().replace('_', ' ')} unavailable ($reason); tried on-device instead."
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AnswerAttempt(primary, "The on-device fallback also failed: ${error.describe()}")
        }
    }

    private fun render(run: Int, attempt: AnswerAttempt) {
        if (runs.get() != run) return
        when (val outcome = attempt.outcome) {
            is QueryOutcome.Answered -> {
                val result = outcome.result
                val suggestion = Suggestion(
                    id = UUID.randomUUID().toString(),
                    kind = SuggestionKind.SURFACE,
                    angle = SuggestionAngle.from(result.text),
                    text = result.text,
                    evidence = result.evidence,
                    decision = result.gate,
                    shownAtMs = System.currentTimeMillis(),
                    perspective = Perspective.AMBIENT,
                    isAskResult = true
                )
                publish(run) { snapshot ->
                    snapshot.copy(
                        queryMessage = answeredMessage(attempt.note, result),
                        suggestions = (listOf(suggestion) + snapshot.suggestions).take(MAX_SUGGESTIONS)
                    )
                }
            }
            is QueryOutcome.Insufficient -> publish(run) {
                it.copy(queryMessage = insufficientMessage(outcome.nearest))
            }
            is QueryOutcome.TimedOut -> publish(run) {
                it.copy(queryMessage = "No answer within ${outcome.deadlineMs / 1_000}s; the card was discarded.")
            }
            is QueryOutcome.Suppressed -> publish(run) {
                it.copy(queryMessage = "The answer was withheld: ${outcome.decision.reason}")
            }
            is QueryOutcome.Unavailable -> publish(run) {
                it.copy(
                    queryMessage = listOfNotNull(attempt.note, "No model answered: ${outcome.reason}")
                        .joinToString("\n\n")
                )
            }
            is QueryOutcome.Failed -> publish(run) {
                it.copy(queryMessage = "The answer failed: ${outcome.primary}")
            }
        }
    }

    private fun policyFor(sessionId: String, live: Boolean): FeedbackPolicy =
        if (live) liveFeedback else feedbackBySession.computeIfAbsent(sessionId) { FeedbackPolicy() }

    private fun publish(run: Int, block: (AppSnapshot) -> AppSnapshot) {
        if (runs.get() == run) env.update { if (it.aiEnabled && runs.get() == run) block(it) else it }
    }

    private fun answeredMessage(note: String?, result: QueryResult): String = buildString {
        note?.let { appendLine(it); appendLine() }
        appendLine(result.text)
        result.evidence.take(MAX_EVIDENCE).forEach {
            appendLine("- ${it.sourceFile} > ${it.headerBreadcrumb} (${"%.2f".format(it.score)})")
        }
    }.trimEnd()

    private fun insufficientMessage(nearest: List<Evidence>): String = buildString {
        append("I don't have that.")
        if (nearest.isEmpty()) {
            append(" ${knowledge.currentStatus()}.")
        } else {
            appendLine()
            appendLine("Nearest passages:")
            nearest.take(MAX_EVIDENCE).forEach {
                appendLine("- ${it.sourceFile} > ${it.headerBreadcrumb}: ${it.text.take(EVIDENCE_CHARS)}")
            }
        }
    }.trimEnd()

    private data class AnswerAttempt(val outcome: QueryOutcome, val note: String?)

    private companion object {
        const val LIVE_WINDOW = 8
        const val ASK_WINDOW = 30
        const val MAX_SUGGESTIONS = 3
        const val MAX_EVIDENCE = 3
        const val EVIDENCE_CHARS = 160
    }
}
