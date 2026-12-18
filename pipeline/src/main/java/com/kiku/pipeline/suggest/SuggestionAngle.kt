package com.kiku.pipeline.suggest

/**
 * The short description of what a suggestion would say (ADR-0008). Kept so later cards avoid repeating it, and
 * used as half of the per-perspective cooldown key (ADR-0026).
 *
 * It is deliberately derived from the answer's first sentence: two answers that open with the same claim are the
 * same angle to a reader, whatever their later wording.
 */
object SuggestionAngle {

    private val MARKDOWN = Regex("[*_`#]")
    private val SENTENCE_END = Regex("(?<=[.!?])\\s+")

    fun from(text: String): String =
        text.trim()
            .replace(MARKDOWN, "")
            .split(SENTENCE_END)
            .firstOrNull()
            .orEmpty()
            .trim()
            .trimEnd('.', '!', '?', ',', ';', ':')
            .take(MAX_LENGTH)
            .trim()
            .lowercase()
            .ifBlank { "suggestion" }

    private const val MAX_LENGTH = 80
}
