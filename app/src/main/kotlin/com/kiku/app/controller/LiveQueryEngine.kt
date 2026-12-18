// Model and native boundaries throw runtime exceptions that become a named Unavailable outcome.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import com.kiku.pipeline.query.ContextualQueryEngine
import com.kiku.pipeline.query.GroundedQueryEngine
import com.kiku.pipeline.query.LlmGateScorer
import com.kiku.pipeline.query.QueryContext
import com.kiku.pipeline.query.QueryEngine
import com.kiku.pipeline.query.QueryOutcome
import com.kiku.pipeline.query.QueryRequest
import com.kiku.pipeline.query.SurfaceQueryEngine
import com.kiku.pipeline.query.suggestionTranscriptBytes
import com.kiku.pipeline.suggest.FeedbackPolicy
import com.kiku.pipeline.suggest.LiveSuggestionEngine
import kotlinx.coroutines.CancellationException

/**
 * The bridge between the live coordinator and ADR-0023's grounded engine.
 *
 * The suggestion model is opened lazily on the first trigger, so starting a meeting loads no notes weights.
 * A missing runtime becomes [QueryOutcome.Unavailable] with its reason; it is never turned into an answer.
 * The source threshold combines live feedback and feedback on a reader-asked card, which is what makes
 * "not helpful" change the next gate decision for that file (ADR-0008).
 */
internal class LiveQueryEngine(
    private val texts: TextRuntimes,
    private val providers: ProviderActions,
    private val knowledge: KnowledgeDiskCache,
    private val window: TranscriptWindow,
    private val live: () -> LiveSuggestionEngine?,
    private val feedback: FeedbackPolicy,
    private val sessionId: String
) : QueryEngine, SurfaceQueryEngine, ContextualQueryEngine {

    override suspend fun query(request: QueryRequest) = query(request, contextFor())

    override suspend fun query(request: QueryRequest, context: QueryContext) =
        attempt(request) { it.query(request, context) }

    override suspend fun surface(request: QueryRequest) = surface(request, contextFor())

    override suspend fun surface(request: QueryRequest, context: QueryContext) =
        attempt(request) { it.surface(request, context) }

    private suspend fun attempt(
        request: QueryRequest,
        call: suspend (GroundedQueryEngine) -> QueryOutcome
    ): QueryOutcome {
        val turns = window.access().byIds(request.transcriptWindow)
        val estimate = suggestionTranscriptBytes(turns)
        val budget = providers.prepareSuggestions(sessionId, estimate, automatic = true)
            ?: return QueryOutcome.Unavailable("Live suggestions paused for this meeting")
        return try {
            val evidence = MeetingEvidence(sessionId, turns, knowledge.retriever(sessionId, live = true))
            val generator = texts.queryGenerator(sessionId)
            val engine = GroundedQueryEngine(
                retriever = evidence, transcript = evidence, budget = budget,
                generator = generator, sourceThresholdBonus = ::thresholdBonus,
                gateScorer = LlmGateScorer(generator, budget.gateMaxTokens, budget.gateDeadlineMs)
            )
            call(engine)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            QueryOutcome.Unavailable("Suggestions model unavailable: ${error.describe()}")
        }
    }

    private fun contextFor(): QueryContext = live()?.context() ?: QueryContext()

    private fun thresholdBonus(source: String): Double =
        (live()?.sourceThresholdBonus(source) ?: 0.0) + feedback.thresholdBonus(source)
}
