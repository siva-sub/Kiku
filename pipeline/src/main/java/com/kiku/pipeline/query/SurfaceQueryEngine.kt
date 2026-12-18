package com.kiku.pipeline.query

/**
 * A model-initiated talking point (ADR-0008's `SURFACE`) without widening ADR-0023's three-intent external
 * contract. The request uses RECALL's shape (a question or topic in scope); only the prompt and the requirement
 * to cite a transcript utterance differ, and those are the engine's business.
 */
interface SurfaceQueryEngine {
    suspend fun surface(request: QueryRequest): QueryOutcome
}
