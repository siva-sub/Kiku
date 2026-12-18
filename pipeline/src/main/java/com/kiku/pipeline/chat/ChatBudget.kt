package com.kiku.pipeline.chat

import com.kiku.pipeline.text.GenerationRequest

/**
 * Bounds for one chat turn. These are guards, not quality claims: 160 tokens / 6 s matches the existing query
 * budget headroom, and callers may inject a measured [ChatBudget] for the selected runtime. The other limits keep
 * a conversation from pasting a library or an unbounded history into a prompt.
 */
data class ChatBudget(
    val maxTokens: Int = 160,
    val deadlineMs: Long = 6_000,
    val retrievalLimit: Int = 6,
    val bm25Floor: Double = 0.01,
    val maxExcerpts: Int = 6,
    val maxHistoryMessages: Int = 6,
    val maxHistoryChars: Int = 2_000,
    val maxQuestionChars: Int = 1_000,
    val maxPromptChars: Int = 12_000,
    val maxAnswerChars: Int = 2_000
) {
    init {
        require(maxTokens > 0) { "maxTokens must be positive" }
        require(deadlineMs > 0) { "deadlineMs must be positive" }
        require(retrievalLimit > 0) { "retrievalLimit must be positive" }
        require(bm25Floor >= 0.0) { "bm25Floor must not be negative" }
        require(maxExcerpts > 0) { "maxExcerpts must be positive" }
        require(maxHistoryMessages >= 0) { "maxHistoryMessages must not be negative" }
        require(maxHistoryChars >= 0) { "maxHistoryChars must not be negative" }
        require(maxQuestionChars > 0) { "maxQuestionChars must be positive" }
        require(maxPromptChars > 0) { "maxPromptChars must be positive" }
        require(maxAnswerChars > 0) { "maxAnswerChars must be positive" }
    }

    fun generationRequest(system: String, prompt: String): GenerationRequest = GenerationRequest(
        system = system,
        prompt = prompt,
        maxTokens = maxTokens,
        deadlineMs = deadlineMs
    )
}
