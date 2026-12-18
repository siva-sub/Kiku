package com.kiku.pipeline.suggest

import com.kiku.core.Evidence
import com.kiku.core.Perspective
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionDecision
import com.kiku.core.SuggestionFeedback
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import com.kiku.core.Utterance
import com.kiku.core.Verbosity
import com.kiku.pipeline.query.ContextualQueryEngine
import com.kiku.pipeline.query.QueryContext
import com.kiku.pipeline.query.QueryEngine
import com.kiku.pipeline.query.QueryIntent
import com.kiku.pipeline.query.QueryOutcome
import com.kiku.pipeline.query.QueryRequest
import com.kiku.pipeline.query.SurfaceQueryEngine
import com.kiku.pipeline.query.TranscriptAccess
import com.kiku.pipeline.speaker.OwnerMatch
import java.util.UUID

/** Every way a live run can end. Failure is a named outcome so the dock never renders an empty card. */
sealed interface SuggestionOutcome {
    data object NoTrigger : SuggestionOutcome
    data class Answered(val suggestion: Suggestion) : SuggestionOutcome
    data class Insufficient(val nearest: List<Evidence>) : SuggestionOutcome
    data class Suppressed(val decision: SuggestionDecision) : SuggestionOutcome
    data class TimedOut(val deadlineMs: Long) : SuggestionOutcome
    data class Unavailable(val reason: String) : SuggestionOutcome
    data class Failed(val primary: String, val fallback: String?) : SuggestionOutcome
}

data class RecordedDecision(
    val atMs: Long,
    val perspective: Perspective,
    val trigger: TriggerKind,
    val kind: SuggestionKind,
    val decision: SuggestionDecision
)

data class SuggestionMetrics(
    val triggered: Long = 0,
    val queried: Long = 0,
    val shown: Long = 0,
    val suppressed: Long = 0,
    val timedOut: Long = 0,
    val unavailable: Long = 0,
    val failed: Long = 0,
    val insufficient: Long = 0
)

/**
 * The live coordinator (ADR-0008/0023/0026).
 *
 * A finished utterance is classified before anything is fetched, so a question becomes a RECALL, a claim
 * becomes a PUSHBACK when its perspective allows one, and a topic becomes a SURFACE. The query engine owns
 * retrieval, generation and the gate; this class owns trigger state, perspective eligibility, per-angle
 * cooldowns, feedback and the decision log. ASK goes straight to the engine because the reader asked.
 *
 * A [com.kiku.pipeline.query.ContextualQueryEngine] receives `context` directly, so the gate sees the same
 * conversation state, perspective and angle history this coordinator maintains. `context()` remains available for
 * a plain [com.kiku.pipeline.query.GroundedQueryEngine] constructed with a contextProvider.
 */
class LiveSuggestionEngine(
    private val query: QueryEngine,
    private val transcript: TranscriptAccess = TranscriptAccess.Empty,
    private val clock: () -> Long = System::currentTimeMillis,
    private val feedbackPolicy: FeedbackPolicy = FeedbackPolicy(),
    private val cooldowns: CooldownTracker = CooldownTracker(),
    private val window: (Utterance) -> List<String> = { listOf(it.id) },
    val conversation: ConversationStateTracker = ConversationStateTracker()
) {

    private var verbosity: Verbosity = Verbosity.BALANCED
    private var lastPerspective: Perspective = Perspective.AMBIENT
    private var lastShownAtMs: Long? = null
    private var counts = SuggestionMetrics()
    private val decisionLog = mutableListOf<RecordedDecision>()
    private val shown = mutableMapOf<String, Suggestion>()

    fun setVerbosity(verbosity: Verbosity) {
        this.verbosity = verbosity
    }

    /**
     * The gate's `msSinceLastShown` is left null here: ADR-0026 keys cooldown on `(perspective, angle)`, which
     * this coordinator enforces after the answer names its angle. A global cooldown in the gate would block a
     * fresh-claim pushback because a topic card was shown seconds earlier — exactly what ADR-0026 forbids.
     */
    fun context(): QueryContext = QueryContext(
        conversationState = conversation.state,
        recentAngles = conversation.state.recentAngles,
        msSinceLastShown = null,
        perspective = lastPerspective
    )

    fun lastShownAtMs(): Long? = lastShownAtMs

    suspend fun onUtterance(utterance: Utterance, ownerMatch: OwnerMatch? = null): SuggestionOutcome {
        conversation.onUtterance(utterance)
        val trigger = TriggerDetector.detect(utterance.displayText) ?: return SuggestionOutcome.NoTrigger
        counts = counts.copy(triggered = counts.triggered + 1)

        val context = PerspectiveClassifier.classify(utterance, ownerMatch)
        lastPerspective = context.perspective
        val readerSpoke = PerspectiveClassifier.isOwner(utterance, ownerMatch)
        val kind = kindFor(trigger, context.perspective, utterance.displayText, readerSpoke)
        val intent = intentFor(kind)
        val now = clock()
        val request = QueryRequest(
            intent = intent,
            question = if (intent == QueryIntent.PUSHBACK) null else utterance.displayText,
            claimUtteranceId = if (intent == QueryIntent.PUSHBACK) utterance.id else null,
            transcriptWindow = windowFor(utterance),
            verbosity = verbosity,
            atMs = now
        )
        counts = counts.copy(queried = counts.queried + 1)
        val queryContext = QueryContext(
            conversationState = conversation.state.copy(readerSpoke = readerSpoke),
            recentAngles = conversation.state.recentAngles,
            msSinceLastShown = null,
            perspective = context.perspective
        )
        val outcome = when {
            query is ContextualQueryEngine && kind == SuggestionKind.SURFACE ->
                query.surface(request, queryContext)
            query is ContextualQueryEngine -> query.query(request, queryContext)
            query is SurfaceQueryEngine && kind == SuggestionKind.SURFACE -> query.surface(request)
            else -> query.query(request)
        }
        return handle(outcome, utterance, context.perspective, trigger, kind, now)
    }

    suspend fun ask(question: String, transcriptWindow: List<String>, atMs: Long? = null): QueryOutcome {
        counts = counts.copy(queried = counts.queried + 1)
        return query.query(
            QueryRequest(
                intent = QueryIntent.ASK,
                question = question,
                transcriptWindow = transcriptWindow,
                verbosity = verbosity,
                atMs = atMs ?: clock()
            )
        )
    }

    fun feedback(suggestionId: String, feedback: SuggestionFeedback) {
        val suggestion = shown[suggestionId] ?: return
        val source = suggestion.evidence.firstOrNull()?.sourceFile ?: ""
        feedbackPolicy.onFeedback(suggestionId, source, feedback, clock())
    }

    fun feedbackRecords(): List<FeedbackPolicy.Record> = feedbackPolicy.records

    /** The function a [com.kiku.pipeline.query.GroundedQueryEngine] should use for source threshold bonuses. */
    fun sourceThresholdBonus(sourceFile: String): Double = feedbackPolicy.thresholdBonus(sourceFile)

    fun decisions(): List<RecordedDecision> = decisionLog.toList()

    fun metrics(): SuggestionMetrics = counts

    fun shownSuggestions(): List<Suggestion> = shown.values.toList()

    private fun handle(
        outcome: QueryOutcome,
        utterance: Utterance,
        perspective: Perspective,
        trigger: TriggerKind,
        kind: SuggestionKind,
        now: Long
    ): SuggestionOutcome = when (outcome) {
        is QueryOutcome.Answered -> show(outcome.result, utterance, perspective, trigger, kind, now)
        is QueryOutcome.Suppressed -> {
            recordDecision(now, perspective, trigger, kind, outcome.decision)
            counts = counts.copy(suppressed = counts.suppressed + 1)
            SuggestionOutcome.Suppressed(outcome.decision)
        }
        is QueryOutcome.Insufficient -> {
            counts = counts.copy(insufficient = counts.insufficient + 1)
            SuggestionOutcome.Insufficient(outcome.nearest)
        }
        is QueryOutcome.TimedOut -> {
            counts = counts.copy(timedOut = counts.timedOut + 1)
            SuggestionOutcome.TimedOut(outcome.deadlineMs)
        }
        is QueryOutcome.Unavailable -> {
            counts = counts.copy(unavailable = counts.unavailable + 1)
            SuggestionOutcome.Unavailable(outcome.reason)
        }
        is QueryOutcome.Failed -> {
            counts = counts.copy(failed = counts.failed + 1)
            SuggestionOutcome.Failed(outcome.primary, outcome.fallback)
        }
    }

    private fun show(
        result: com.kiku.pipeline.query.QueryResult,
        utterance: Utterance,
        perspective: Perspective,
        trigger: TriggerKind,
        kind: SuggestionKind,
        now: Long
    ): SuggestionOutcome {
        val angle = SuggestionAngle.from(result.text)
        if (!cooldowns.canShow(perspective, angle, verbosity, now)) {
            val decision = result.gate.copy(
                shouldSurface = false,
                reason = "cooldown: ${PerspectivePolicy.cooldownKey(perspective, angle)} shown too recently"
            )
            recordDecision(now, perspective, trigger, kind, decision)
            counts = counts.copy(suppressed = counts.suppressed + 1)
            return SuggestionOutcome.Suppressed(decision)
        }
        cooldowns.record(perspective, angle, now)
        conversation.recordAngle(angle)
        lastShownAtMs = now
        val suggestion = Suggestion(
            id = UUID.randomUUID().toString(),
            kind = kind,
            angle = angle,
            text = result.text,
            evidence = result.evidence,
            decision = result.gate.copy(trigger = trigger),
            shownAtMs = now,
            perspective = perspective,
            subjectUtteranceId = utterance.id
        )
        shown[suggestion.id] = suggestion
        recordDecision(now, perspective, trigger, kind, result.gate)
        counts = counts.copy(shown = counts.shown + 1)
        return SuggestionOutcome.Answered(suggestion)
    }

    private fun recordDecision(
        atMs: Long,
        perspective: Perspective,
        trigger: TriggerKind,
        kind: SuggestionKind,
        decision: SuggestionDecision
    ) {
        decisionLog += RecordedDecision(atMs, perspective, trigger, kind, decision)
    }

    private fun windowFor(utterance: Utterance): List<String> {
        val ids = window(utterance)
        return if (ids.isNotEmpty()) ids else transcript.byIds(listOf(utterance.id)).map { it.id }
    }

    private fun kindFor(
        trigger: TriggerKind, perspective: Perspective, text: String, readerSpoke: Boolean
    ): SuggestionKind = when (trigger) {
        // Help the reader advance their own question instead of treating it as a request made to them.
        TriggerKind.QUESTION -> if (!readerSpoke && TriggerDetector.asksQuestion(text)) {
            SuggestionKind.RECALL
        } else {
            SuggestionKind.SURFACE
        }
        TriggerKind.CLAIM ->
            if (PerspectivePolicy.allows(perspective, SuggestionKind.PUSHBACK)) SuggestionKind.PUSHBACK
            else SuggestionKind.SURFACE
        TriggerKind.TOPIC -> SuggestionKind.SURFACE
    }

    private fun intentFor(kind: SuggestionKind): QueryIntent = when (kind) {
        SuggestionKind.SURFACE -> QueryIntent.RECALL
        SuggestionKind.PUSHBACK -> QueryIntent.PUSHBACK
        SuggestionKind.RECALL -> QueryIntent.RECALL
    }
}
