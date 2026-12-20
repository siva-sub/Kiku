package com.kiku.pipeline.query

import com.kiku.core.Evidence
import com.kiku.core.SuggestionDecision
import com.kiku.core.TriggerKind
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ProviderId
import com.kiku.pipeline.suggest.AxisScores
import com.kiku.pipeline.suggest.ConversationState
import com.kiku.pipeline.suggest.PerspectivePolicy
import com.kiku.pipeline.suggest.SuggestionAngle
import com.kiku.pipeline.suggest.SurfacingGate
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The one query engine behind ASK, PUSHBACK and RECALL (ADR-0023), with a proactive SURFACE wrapper that keeps
 * ADR-0023's three-intent external contract unchanged.
 *
 * Order is the ADR-0008 order: perspective eligibility, retrieval, the independent gate, and only then the
 * expensive answer generation. The gate sees a prospective angle and the evidence, never the generated answer,
 * so it cannot be self-confirming. Every deadline miss is counted and discarded, never shown late.
 */
class GroundedQueryEngine(
    private val retriever: Retriever,
    private val generator: TextGenerator,
    private val gate: SurfacingGate = SurfacingGate(),
    private val gateScorer: GateScorer = LlmGateScorer(generator),
    private val transcript: TranscriptAccess = TranscriptAccess.Empty,
    private val contextProvider: () -> QueryContext = { QueryContext() },
    private val budget: QueryBudget = QueryBudget(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sourceThresholdBonus: (String) -> Double = { 0.0 }
) : QueryEngine, SurfaceQueryEngine, ContextualQueryEngine {

    private var counts = QueryMetrics()
    private val providerId: ProviderId get() = ProviderId(generator.providerId)
    fun metrics(): QueryMetrics = counts

    override suspend fun query(request: QueryRequest): QueryOutcome =
        runRequest(request, request.intent.toGrounded(), contextProvider())

    override suspend fun query(request: QueryRequest, context: QueryContext): QueryOutcome =
        runRequest(request, request.intent.toGrounded(), context)

    override suspend fun surface(request: QueryRequest): QueryOutcome =
        runRequest(request, GroundedIntent.SURFACE, contextProvider())

    override suspend fun surface(request: QueryRequest, context: QueryContext): QueryOutcome =
        runRequest(request, GroundedIntent.SURFACE, context)

    private suspend fun runRequest(
        request: QueryRequest,
        intent: GroundedIntent,
        context: QueryContext
    ): QueryOutcome {
        val started = clock()
        val run = withTimeoutOrNull(budget.deadlineMs) {
            execute(request, intent, context, started)
        }
        if (run == null) {
            counts = counts.copy(timedOut = counts.timedOut + 1, lateDiscarded = counts.lateDiscarded + 1)
            return QueryOutcome.TimedOut(budget.deadlineMs, providerId)
        }
        return toOutcome(run)
    }
    private suspend fun execute(
        request: QueryRequest,
        intent: GroundedIntent,
        context: QueryContext,
        started: Long
    ): Run {
        val kind = intent.toKind()
        if (intent != GroundedIntent.ASK && !PerspectivePolicy.allows(context.perspective, kind)) {
            return Run.Suppressed(
                gateFailure("perspective ${context.perspective} does not allow $kind", intent.toTrigger())
            )
        }
        val window = transcript.byIds(request.transcriptWindow)
        val queryText = resolveQueryText(intent, request, window, context)
            ?: return Run.Failed("claim utterance is not in the transcript window")
        val evidence = retrieve(queryText)
        if (evidence.isEmpty()) return Run.Insufficient(emptyList())

        val preflight = preflight(request, intent, context, queryText, evidence)
        if (!preflight.decision.shouldSurface) return Run.Suppressed(preflight.decision)
        return answer(intent, queryText, window, evidence, preflight, context.conversationState, started)
    }

    private suspend fun answer(
        intent: GroundedIntent,
        queryText: String,
        window: List<Utterance>,
        evidence: List<RetrievedEvidence>,
        preflight: Preflight,
        state: ConversationState,
        started: Long
    ): Run {
        val generated = when (val result = generate(intent, queryText, window, evidence, state)) {
            is Generation.Error -> return Run.Unavailable(result.reason)
            is Generation.Ok -> result.text
        }
        if (!generated.complete || generated.text.isBlank()) {
            return Run.Rejected("model returned incomplete or empty text", evidence.map { it.evidence })
        }
        val decoded = if (compact(intent)) CompactCard.parse(generated.text, intent, queryText, window, evidence)
            else AnswerParser.parse(generated.text, evidence.map { it.chunkId }.toSet(), window.map { it.id }.toSet())
        return when (val parsed = decoded) {
            is AnswerParser.Parsed.Malformed ->
                Run.Rejected(parsed.reason, evidence.map { it.evidence })
            is AnswerParser.Parsed.Insufficient -> Run.Insufficient(nearestFor(parsed, evidence))
            is AnswerParser.Parsed.Answered -> {
                val cited = evidence.filter { it.chunkId in parsed.citedChunkIds }
                    .joinToString("\n") { it.evidence.text } +
                    window.filter { it.id in parsed.citedUtteranceIds }
                        .joinToString("\n") { it.displayText }
                val grounding = AnswerGrounding.check(parsed.text, cited)
                if (intent != GroundedIntent.ASK && !PromptUsefulness.supported(parsed.text, cited)) {
                    Run.Rejected("proposed exception is not supported by evidence", evidence.map { it.evidence })
                } else if (!grounding.grounded) {
                    Run.Rejected(
                        "answer is not supported by the cited passage: ${grounding.unsupported.joinToString()}",
                        evidence.map { it.evidence }
                    )
                } else {
                    finishAnswered(intent, parsed, evidence, preflight, started)
                }
            }
        }
    }

    private suspend fun preflight(
        request: QueryRequest,
        intent: GroundedIntent,
        context: QueryContext,
        queryText: String,
        evidence: List<RetrievedEvidence>
    ): Preflight {
        val trigger = intent.toTrigger()
        val angle = SuggestionAngle.from(queryText)
        if (intent == GroundedIntent.ASK) {
            val decision = gate.decide(
                AxisScores(0.0, 0.0, 0.0, 0.0), evidence.map { it.evidence }, trigger,
                context.recentAngles, angle, context.msSinceLastShown, request.verbosity, bypass = true
            )
            return Preflight(decision, emptySet())
        }
        val assessment = gateScorer.assess(
            GateScoreInput(request, intent, queryText, evidence, context.conversationState, angle)
        ) ?: return Preflight(gateFailure("gate scoring failed", trigger), emptySet())
        if (compact(intent) && !CompactCard.supported(queryText, evidence)) {
            return Preflight(gateFailure("no independent passage", trigger), emptySet())
        }
        if (intent == GroundedIntent.PUSHBACK && assessment.disagreeingChunkIds.isEmpty()) {
            return Preflight(gateFailure("pushback requires contradicting evidence", trigger), emptySet())
        }
        val bonus = PerspectivePolicy.thresholdBonus(context.perspective, intent.toKind()) +
            (evidence.maxOfOrNull { sourceThresholdBonus(it.evidence.sourceFile) } ?: 0.0)
        val decision = gate.decide(
            assessment.scores, evidence.map { it.evidence }, trigger, context.recentAngles,
            angle, context.msSinceLastShown, request.verbosity, thresholdBonus = bonus
        )
        return Preflight(decision, assessment.disagreeingChunkIds)
    }

    private fun finishAnswered(
        intent: GroundedIntent,
        parsed: AnswerParser.Parsed.Answered,
        evidence: List<RetrievedEvidence>,
        preflight: Preflight,
        started: Long
    ): Run {
        val cited = parsed.citedChunkIds.mapNotNull { id -> evidence.firstOrNull { it.chunkId == id } }
        if (cited.isEmpty()) return Run.Rejected("answer cites no supplied chunk", evidence.map { it.evidence })
        if (intent == GroundedIntent.RECALL && parsed.citedUtteranceIds.isEmpty()) {
            return Run.Rejected("recall answer cites no transcript utterance", evidence.map { it.evidence })
        }
        if (intent == GroundedIntent.PUSHBACK) {
            val citedIds = parsed.citedChunkIds.toSet()
            val declared = parsed.disagreeingChunkIds
            val disagreement = preflight.disagreeingChunkIds
            if (declared.none { it in disagreement && it in citedIds }) {
                return Run.Suppressed(
                    gateFailure("pushback answer does not cite contradicting evidence", intent.toTrigger())
                )
            }
        }
        return Run.Answered(
            QueryResult(
                text = parsed.text,
                evidence = cited.map { it.evidence },
                providerId = providerId,
                latencyMs = (clock() - started).coerceAtLeast(0),
                gate = preflight.decision,
                citedUtteranceIds = parsed.citedUtteranceIds,
                citedChunkIds = cited.map { it.evidence.chunkId.ifBlank { it.chunkId } }
            )
        )
    }

    private fun compact(intent: GroundedIntent) =
        intent != GroundedIntent.ASK && budget.localDecoding && generator.supportsGrammar

    private suspend fun generate(
        intent: GroundedIntent,
        queryText: String,
        window: List<Utterance>,
        evidence: List<RetrievedEvidence>,
        state: ConversationState
    ): Generation = runCatching {
        val request = if (compact(intent)) CompactCard.request(intent, queryText, window, evidence, budget)
            else budget.answerRequest(intent, queryText, window, evidence, state)
        generator.generate(request)
    }.fold(
        onSuccess = { Generation.Ok(it) },
        onFailure = { error ->
            if (error is CancellationException) throw error
            Generation.Error(
                "text generator '${generator.providerId}' is unavailable: " +
                    (error.message ?: error::class.simpleName)
            )
        }
    )

    private suspend fun retrieve(queryText: String): List<RetrievedEvidence> {
        val raw = runCatching {
            retriever.retrieve(queryText, budget.retrievalLimit, budget.minimumEvidenceScore)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            return emptyList()
        }
        return raw.promptEvidence()
    }

    private fun resolveQueryText(
        intent: GroundedIntent,
        request: QueryRequest,
        window: List<Utterance>,
        context: QueryContext
    ): String? = when (intent) {
        GroundedIntent.ASK -> request.question
        GroundedIntent.PUSHBACK -> window.firstOrNull { it.id == request.claimUtteranceId }?.displayText
        GroundedIntent.RECALL, GroundedIntent.SURFACE -> request.question
            ?: context.conversationState.currentTopic.takeIf { it.isNotBlank() }
            ?: window.lastOrNull()?.displayText
    }

    private fun nearestFor(
        parsed: AnswerParser.Parsed.Insufficient,
        evidence: List<RetrievedEvidence>
    ): List<Evidence> = if (parsed.nearestChunkIds.isEmpty()) {
        evidence.map { it.evidence }
    } else {
        evidence.filter { it.chunkId in parsed.nearestChunkIds }.map { it.evidence }
    }

    private fun toOutcome(run: Run): QueryOutcome = when (run) {
        is Run.Answered -> {
            counts = counts.copy(answered = counts.answered + 1)
            QueryOutcome.Answered(run.result)
        }
        is Run.Insufficient -> {
            counts = counts.copy(insufficient = counts.insufficient + 1)
            QueryOutcome.Insufficient(run.nearest, providerId)
        }
        is Run.Suppressed -> {
            counts = counts.copy(suppressed = counts.suppressed + 1)
            QueryOutcome.Suppressed(run.decision)
        }
        is Run.Rejected -> {
            counts = counts.copy(insufficient = counts.insufficient + 1, rejectedOutput = counts.rejectedOutput + 1)
            QueryOutcome.Insufficient(run.nearest, providerId)
        }
        is Run.Unavailable -> {
            counts = counts.copy(unavailable = counts.unavailable + 1)
            QueryOutcome.Unavailable(run.reason)
        }
        is Run.Failed -> {
            counts = counts.copy(failed = counts.failed + 1)
            QueryOutcome.Failed(run.reason, null)
        }
    }

    private fun gateFailure(reason: String, trigger: TriggerKind): SuggestionDecision = SuggestionDecision(
        shouldSurface = false,
        relevance = 0.0,
        helpfulness = 0.0,
        timing = 0.0,
        novelty = 0.0,
        reason = reason,
        trigger = trigger
    )

    private data class Preflight(
        val decision: SuggestionDecision,
        val disagreeingChunkIds: Set<String>
    )

    private sealed interface Generation {
        data class Ok(val text: com.kiku.pipeline.text.GeneratedText) : Generation
        data class Error(val reason: String) : Generation
    }

    private sealed interface Run {
        data class Answered(val result: QueryResult) : Run
        data class Insufficient(val nearest: List<Evidence>) : Run
        data class Suppressed(val decision: SuggestionDecision) : Run
        data class Rejected(val reason: String, val nearest: List<Evidence>) : Run
        data class Unavailable(val reason: String) : Run
        data class Failed(val reason: String) : Run
    }
}
