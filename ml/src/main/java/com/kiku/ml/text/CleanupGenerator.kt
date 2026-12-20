package com.kiku.ml.text

import com.kiku.pipeline.text.GenerationRequest
import java.io.Closeable
import java.io.File

/**
 * One optional, local correction pass. Callers supply verified files and keep them leased through [close].
 * Use one instance per pass on a worker dispatcher; never include a real speaker label or timestamp.
 */
class CleanupGenerator internal constructor(
    model: File,
    adapter: File?,
    runtime: SpecialistRuntime,
) : Closeable {
    private val contextual = adapter != null
    private val session = SpecialistSession(
        model, adapter, runtime,
        providerId = if (contextual) "lectio-correct" else "spokenly",
        contextTokens = if (contextual) 4096 else 2048,
    )

    /** Returns only a complete correction. The vocabulary is used exclusively by Lectio. */
    suspend fun clean(text: String, vocabulary: List<String>): String =
        session.generate { request(text, vocabulary) }.text.trim()

    /**
     * A review counts an empty proposal as rejected and keeps the original turn. Only an invalid answer
     * or a token limit can reject one turn; configuration, runtime and deadline failures still stop the pass.
     */
    suspend fun cleanForReview(text: String, vocabulary: List<String>): String =
        session.generate(allowRejectedTurn = true) { request(text, vocabulary) }.text.trim()

    private fun request(text: String, vocabulary: List<String>): GenerationRequest {
        require(text.length <= 1024 && text.isTurnContent())
        return GenerationRequest(
            system = "",
            prompt = if (contextual) lectioPrompt(text, vocabulary) else "text: $text\nout:",
            maxTokens = if (contextual) 1024 else 768,
            deadlineMs = 120_000,
            greedy = true,
        )
    }

    private fun lectioPrompt(text: String, vocabulary: List<String>): String {
        require(vocabulary.size in 1..64 && vocabulary.sumOf { it.length } <= 1024)
        require(vocabulary.all { it.length <= 80 && it.isTurnContent() })
        // Match Lectio's `correct` training task, but never ask the model to invent lecture metadata.
        return buildString {
            appendLine("<|im_start|>user")
            appendLine(LECTIO_TASK)
            appendLine()
            appendLine("Course: Meeting")
            appendLine("Earlier lectures: none yet (first lecture)")
            appendLine("Course vocabulary: ${vocabulary.joinToString(", ") { it.trim() }}")
            appendLine()
            appendLine("Transcript:")
            append(text)
            append("<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n")
        }
    }

    private fun String.isTurnContent(): Boolean = isNotBlank() && isPromptContent() && none(Char::isISOControl)

    override fun close() = session.close()

    companion object {
        private const val LECTIO_TASK = "You are Lectio's transcript corrector. The text below is a " +
            "speech-recognition transcript of a meeting. Fix recognition errors, using the course vocabulary " +
            "to repair broken technical terms. Remove filler sounds, stutters and noise, but keep the " +
            "speakers' own words. Do not add or summarise content. If a word cannot be recovered, write " +
            "(unclear). Return only the corrected transcript."

        /** Open Spokenly for raw, greedy per-turn cleanup without a chat template. */
        fun spokenly(model: File): CleanupGenerator = CleanupGenerator(model, null, NativeSpecialistRuntime())

        /** Open Qwen3.5 2B with its required Lectio correction LoRA, never the unadapted base. */
        fun lectio(model: File, adapter: File): CleanupGenerator =
            CleanupGenerator(model, adapter, NativeSpecialistRuntime())
    }
}
