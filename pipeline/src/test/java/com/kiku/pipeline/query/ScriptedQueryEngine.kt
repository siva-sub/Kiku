package com.kiku.pipeline.query

/** Test-only engine: records exactly what the coordinator asked for and returns a scripted outcome. */
class ScriptedQueryEngine(
    private var responder: (QueryRequest) -> QueryOutcome
) : QueryEngine {

    val requests = mutableListOf<QueryRequest>()

    override suspend fun query(request: QueryRequest): QueryOutcome {
        requests += request
        return responder(request)
    }

    fun respondWith(responder: (QueryRequest) -> QueryOutcome) {
        this.responder = responder
    }
}
