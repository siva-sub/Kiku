package com.kiku.ml.embedding

/** Stable reasons a caller can branch on; the embedding slot falls back to BM25 rather than failing a search. */
enum class EmbeddingFailure {
    NATIVE_MISSING,
    MODEL_FILE_MISSING,
    MODEL_SIZE_MISMATCH,
    MODEL_SLOT_MISMATCH,
    MODEL_LOAD_FAILED,
    INPUT_TOO_LONG,
    EMPTY_VECTOR,
    ENGINE_ERROR,
    ALREADY_CLOSED,
}

class EmbeddingException(
    val failure: EmbeddingFailure,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Bounds for the embedding slot. A 500-word chunk is roughly 700 tokens; 1024 leaves room for the
 * EmbeddingGemma special tokens without letting one document allocate an hour-sized context.
 */
data class LlamaEmbeddingOptions(
    val nCtx: Int = 1024,
    val threads: Int = Runtime.getRuntime().availableProcessors().coerceAtMost(4),
) {
    init {
        require(nCtx in 64..2048) { "nCtx must be 64..2048, was $nCtx" }
        require(threads in 1..4) { "threads must be 1..4, was $threads" }
    }
}
