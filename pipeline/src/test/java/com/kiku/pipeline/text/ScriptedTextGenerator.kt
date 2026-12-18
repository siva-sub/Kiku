package com.kiku.pipeline.text

import kotlinx.coroutines.delay

/**
 * Test-only generator: the production port is implemented by the text-runtime slice, so tests must never
 * silently fall back to a heuristic that looks like a model. Each call is recorded, and a responder decides
 * the answer from the request (typically by inspecting its system prompt).
 */
class ScriptedTextGenerator(
    override val providerId: String = "scripted",
    private val responder: suspend (GenerationRequest) -> GeneratedText
) : TextGenerator {

    val requests = mutableListOf<GenerationRequest>()

    override suspend fun generate(request: GenerationRequest): GeneratedText {
        requests += request
        return responder(request)
    }

    override fun close() = Unit

    companion object {
        fun answer(
            text: String,
            tokens: Int = 10,
            durationMs: Long = 1,
            complete: Boolean = true
        ): GeneratedText = GeneratedText(
            text = text,
            providerId = "scripted",
            tokenCount = tokens,
            durationMs = durationMs,
            complete = complete
        )

        /** A responder that delays past a deadline, then returns text that must never be surfaced. */
        fun late(text: String, delayMs: Long): ScriptedTextGenerator =
            ScriptedTextGenerator("late") {
                delay(delayMs)
                answer(text)
            }
    }
}
