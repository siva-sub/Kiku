package com.kiku.pipeline.text

/** A bounded text call. Grammar is GBNF; providers must reject a grammar they cannot honour. */
data class GenerationRequest(
    val system: String,
    val prompt: String,
    val grammar: String = "",
    val maxTokens: Int = 120,
    val deadlineMs: Long = 6_000,
    /**
     * Ask for greedy decoding. A restraint model must not sample: a random seed and a repeat penalty are what
     * make an otherwise correct transcript differ on every run (ADR-0031). Backends that cannot be greedy
     * ignore the flag rather than pretending.
     */
    val greedy: Boolean = false,
    /** Only the external cited-notes prompt opts into a provider-enforced JSON object. */
    val structuredNotes: Boolean = false
)

/** Where a text runtime stopped, used to keep notes failure reasons content-free. */
enum class TextFailureStage { LOAD, GRAMMAR, CONTEXT, GENERATION }

/**
 * A runtime failure that is safe to surface: a stable code and an optional code-like cause.
 *
 * Implementations must never put a prompt, transcript, model output or credential in [code] or [safeCause].
 */
interface TextFailureReport {
    val stage: TextFailureStage
    val code: String
    val safeCause: String?
}

/** Model-produced text, not a locally fabricated answer. */
data class GeneratedText(
    val text: String,
    val providerId: String,
    val tokenCount: Int,
    val durationMs: Long,
    val complete: Boolean = true
)

/** Runtime-free port for notes, independent gate calls, and grounded answers (ADR-0011/0023). */
interface TextGenerator : AutoCloseable {
    val providerId: String

    /**
     * GBNF enforcement. A backend that cannot enforce a grammar must say so and the caller falls back to
     * prompt formatting plus the parser's re-validation instead of sending a grammar the runtime would ignore.
     */
    val supportsGrammar: Boolean get() = true

    /** Transcript characters one notes chunk may carry. Small-context models must declare a smaller size. */
    val suggestedChunkChars: Int get() = 6_000
    suspend fun generate(request: GenerationRequest): GeneratedText

    /**
     * Select a named adapter bundled with the pack, e.g. `live` or `tidy` for the Gemma 4 E2B notes pair.
     * Runtimes without adapters return false rather than silently using the base weights.
     */
    fun useAdapter(name: String): Boolean = false

    override fun close()
}
