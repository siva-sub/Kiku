package com.kiku.pipeline.query

/**
 * Post-parse grounding check for an answer that cited evidence.
 *
 * Citations prove the model chose a passage, not that the sentence is supported by it. This guard rejects
 * answers whose numbers or proper names do not occur in the cited passage, converting them into the engine's
 * explicit "insufficient" outcome rather than showing an invented owner, date or amount.
 */
object AnswerGrounding {

    data class Verdict(val grounded: Boolean, val unsupported: List<String> = emptyList())

    private val ignoredCapitalised = setOf(
        "the", "this", "that", "these", "those", "we", "you", "they", "he", "she", "it", "i",
        "answered", "insufficient", "status", "answer", "cites", "nearest", "disagrees", "utterances"
    )

    private val promptOpeners = setOf("Clarify", "Confirm", "Before", "Ask", "Check", "Verify", "Pin")

    private val questionOpeners = setOf(
        "who", "when", "what", "which", "where", "why", "how", "does", "did", "can", "could", "would",
        "will", "should", "has", "have", "are", "was", "were"
    )

    fun check(answer: String, citedText: String): Verdict {
        if (answer.isBlank()) return Verdict(false, listOf("empty answer"))
        val cited = citedText.lowercase()
        val unsupported = mutableListOf<String>()
        for (number in numbers(answer)) {
            if (!cited.replace(",", "").contains(number)) unsupported += number
        }
        for (name in properNames(answer)) {
            if (!cited.contains(name.lowercase())) unsupported += name
        }
        return Verdict(unsupported.isEmpty(), unsupported.distinct())
    }

    private fun numbers(text: String): List<String> =
        Regex("""\d[\d,]*(?:\.\d+)?""").findAll(text)
            .map { it.value.replace(",", "").trimEnd('.') }
            .filter { it.isNotEmpty() }
            .toList()

    /** Capitalised words that are not sentence starts or parser vocabulary; compared case-insensitively. */
    private fun properNames(text: String): List<String> =
        Regex("""\b[A-Z][a-zA-Z][a-zA-Z'-]+\b""").findAll(text).mapNotNull { match ->
            val value = match.value
            val before = text.take(match.range.first).trimEnd()
            val sentenceStart = before.isEmpty() || before.last() in ".!?\n:;"
            when {
                sentenceStart && value in promptOpeners -> null
                sentenceStart && text.endsWith('?') && value.lowercase() in questionOpeners -> null
                value.lowercase() in ignoredCapitalised -> null
                else -> value
            }
        }.toList()
}
