package com.kiku.pipeline.cleanup

import com.kiku.core.CleanupStatus
import com.kiku.core.Utterance
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator

/**
 * The optional model-assisted batch cleaner from ADR-0018.
 *
 * Its contract is narrower than "rewrite the transcript": it may re-punctuate and true-case, and nothing else.
 * Every response is checked against the original token sequence; a single changed word, number or name rejects
 * the whole chunk and keeps the raw lines. That check is what makes a model-assisted pass safe to run at all.
 */
class BatchTextCleaner(
    private val generator: TextGenerator,
    private val maxChunkChars: Int = 6_000
) {

    data class Result(
        val utterances: List<Utterance>,
        val repaired: Int,
        val rejectedChunks: Int,
        val cancelled: Boolean
    )

    suspend fun clean(
        utterances: List<Utterance>,
        shouldCancel: () -> Boolean = { false }
    ): Result {
        if (utterances.isEmpty()) return Result(utterances, 0, 0, cancelled = false)
        if (shouldCancel()) return Result(utterances, 0, 0, cancelled = true)

        val output = mutableListOf<Utterance>()
        var repaired = 0
        var rejected = 0
        for (chunk in chunks(utterances)) {
            if (shouldCancel()) return Result(utterances, 0, 0, cancelled = true)
            val cleaned = cleanChunk(chunk)
            if (cleaned == null) {
                rejected++
                output += chunk.map { it.copy(cleaned = null, cleanupStatus = CleanupStatus.FAILED) }
            } else {
                repaired += cleaned.size
                output += cleaned
            }
        }
        return Result(output, repaired, rejected, cancelled = false)
    }

    private suspend fun cleanChunk(chunk: List<Utterance>): List<Utterance>? {
        val prompt = chunk.joinToString("\n") { it.displayText.replace(Regex("\\s+"), " ").trim() }
        val generated = runCatching {
            generator.generate(
                GenerationRequest(
                    system = SYSTEM_PROMPT,
                    prompt = prompt,
                    maxTokens = chunk.sumOf { it.displayText.length / 3 } + 120,
                    deadlineMs = 30_000
                )
            )
        }.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            return null
        }
        if (!generated.complete) return null

        val lines = generated.text
            .replace("```", "")
            .lines()
            .filter { it.isNotBlank() }
        if (lines.size != chunk.size) return null

        val accepted = mutableListOf<Utterance>()
        for ((utterance, line) in chunk.zip(lines)) {
            val candidate = line.trim()
            if (candidate.isEmpty() || words(candidate) != words(utterance.displayText)) return null
            accepted += utterance.copy(cleaned = candidate, cleanupStatus = CleanupStatus.COMPLETED)
        }
        return accepted
    }

    private fun chunks(utterances: List<Utterance>): List<List<Utterance>> {
        val result = mutableListOf<List<Utterance>>()
        var current = mutableListOf<Utterance>()
        var size = 0
        for (utterance in utterances) {
            val length = utterance.displayText.length + 1
            if (current.isNotEmpty() && size + length > maxChunkChars) {
                result += current
                current = mutableListOf()
                size = 0
            }
            current += utterance
            size += length
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    private fun words(text: String): List<String> =
        Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).map { it.value }.toList()

    private companion object {
        // The line count and word-sequence checks are the enforcement; the prompt states the same contract.
        const val SYSTEM_PROMPT =
            "Re-punctuate and true-case this transcript. Do not add, remove, reorder or change any word, " +
                "number or name. Return exactly one line per input line, in the same order, with no " +
                "commentary or numbering."
    }
}
