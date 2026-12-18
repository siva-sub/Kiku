package com.kiku.ml.text

import com.kiku.pipeline.text.TextFailureReport
import com.kiku.pipeline.text.TextFailureStage

/** Stable failure codes a caller can branch on without parsing a message. */
enum class TextFailure(val stage: TextFailureStage) {
    /** The APK was built without `-Pkiku.native=true`; the wrapper never pretends to generate. */
    NATIVE_MISSING(TextFailureStage.LOAD),
    MODEL_FILE_MISSING(TextFailureStage.LOAD),
    MODEL_SIZE_MISMATCH(TextFailureStage.LOAD),
    MODEL_LOAD_FAILED(TextFailureStage.LOAD),
    BACKEND_INIT_FAILED(TextFailureStage.LOAD),
    MODEL_SLOT_MISMATCH(TextFailureStage.LOAD),
    CONTEXT_INIT_FAILED(TextFailureStage.CONTEXT),
    PROMPT_OVERFLOW(TextFailureStage.CONTEXT),
    GRAMMAR_REJECTED(TextFailureStage.GRAMMAR),
    DEADLINE(TextFailureStage.GENERATION),
    ENGINE_ERROR(TextFailureStage.GENERATION),
    UNAVAILABLE(TextFailureStage.GENERATION),
    ALREADY_CLOSED(TextFailureStage.GENERATION),
}

class TextGenerationException(
    val failure: TextFailure,
    message: String,
    cause: Throwable? = null,
    override val safeCause: String? = null,
) : Exception(message, cause), TextFailureReport {
    override val stage: TextFailureStage get() = failure.stage
    override val code: String get() = failure.name
}

/** The one-device answer ADR-0010 needs: available, or why the reader gets the next rung. */
sealed interface TextGeneratorAvailability {
    data class Available(
        val providerId: String,
        val baseModel: String?,
    ) : TextGeneratorAvailability

    data class Unavailable(
        val status: Int,
        val reason: String,
    ) : TextGeneratorAvailability
}

/**
 * Bounds for the local notes runtime. Context and output are capped together because a prompt that leaves
 * no room for the answer is refused, never truncated. 4096 is a phone-sized note chunk; the ADR-0010 chain
 * sends chunks, not a whole hour. The 1024 output cap is sized for the integrated 700-token notes request —
 * a 512 cap would make the local notes rung impossible while still looking present.
 */
data class LlamaTextOptions(
    val nCtx: Int = 4096,
    val maxOutputTokens: Int = 1024,
    val threads: Int = Runtime.getRuntime().availableProcessors().coerceAtMost(4),
) {
    init {
        require(nCtx in 128..8192) { "nCtx must be 128..8192, was $nCtx" }
        require(maxOutputTokens in 1..(nCtx - 24)) {
            "maxOutputTokens must leave room in nCtx, was $maxOutputTokens for nCtx=$nCtx"
        }
        require(threads in 1..4) { "threads must be 1..4, was $threads" }
    }
}
