package com.kiku.pipeline.query

import com.kiku.core.Perspective
import com.kiku.core.Utterance
import com.kiku.pipeline.suggest.ConversationState

/**
 * Everything the gate and the prompt need beyond the frozen [QueryRequest]: the local conversation state, the
 * angles already shown, and whose claim this is (ADR-0008/0026). The live coordinator passes it directly through
 * [ContextualQueryEngine], so one engine instance can serve every utterance without owning the session.
 */
data class QueryContext(
    val conversationState: ConversationState = ConversationState(),
    val recentAngles: List<String> = emptyList(),
    val msSinceLastShown: Long? = null,
    val perspective: Perspective = Perspective.AMBIENT
)

/** The transcript window a request is allowed to read, by utterance id. Never scans the whole session. */
interface TranscriptAccess {
    fun byIds(ids: List<String>): List<Utterance>

    companion object {
        val Empty: TranscriptAccess = object : TranscriptAccess {
            override fun byIds(ids: List<String>): List<Utterance> = emptyList()
        }
    }
}

/**
 * An engine that accepts the caller's conversation/perspective context directly, so the live coordinator and the
 * gate cannot drift apart. `GroundedQueryEngine` implements it; a plain [QueryEngine] still works through the
 * three-intent contract.
 */
interface ContextualQueryEngine {
    suspend fun query(request: QueryRequest, context: QueryContext): QueryOutcome
    suspend fun surface(request: QueryRequest, context: QueryContext): QueryOutcome
}
