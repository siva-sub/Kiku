package com.kiku.pipeline.query

/**
 * The grounded-answer parser (ADR-0023).
 *
 * The contract is fixed: a status, an answer, at least one cited chunk id, and — for a recall — at least one
 * cited utterance id. A malformed or uncited answer is rejected as a whole, because a card the reader cannot
 * verify is worse than no card. This is deliberately a strict line parser rather than a heuristic that guesses
 * what the model meant.
 */
object AnswerParser {

    sealed interface Parsed {
        data class Answered(
            val text: String,
            val citedChunkIds: List<String>,
            val citedUtteranceIds: List<String>,
            val disagreeingChunkIds: List<String>
        ) : Parsed

        data class Insufficient(val nearestChunkIds: List<String>, val reason: String) : Parsed
        data class Malformed(val reason: String) : Parsed
    }

    private val knownFields = setOf("STATUS", "ANSWER", "CITES", "UTTERANCES", "DISAGREES", "NEAREST")

    fun parse(raw: String, allowedChunkIds: Set<String>, allowedUtteranceIds: Set<String>): Parsed {
        val fields = fields(raw) ?: return Parsed.Malformed("output is not the tab-separated contract")
        val status = fields["STATUS"]?.lowercase() ?: return Parsed.Malformed("missing STATUS")
        return when (status) {
            "answered" -> parseAnswered(fields, allowedChunkIds, allowedUtteranceIds)
            "insufficient" -> parseInsufficient(fields, allowedChunkIds)
            else -> Parsed.Malformed("unknown STATUS '$status'")
        }
    }

    private fun parseAnswered(
        fields: Map<String, String>,
        allowedChunkIds: Set<String>,
        allowedUtteranceIds: Set<String>
    ): Parsed {
        val text = fields["ANSWER"]?.trim().orEmpty()
        if (text.isEmpty()) return Parsed.Malformed("answered output has no ANSWER")
        val cites = ids(fields["CITES"]).filter { it.isNotEmpty() }
        if (cites.isEmpty()) return Parsed.Malformed("answered output cites no chunk")
        if (cites.any { it !in allowedChunkIds }) return Parsed.Malformed("cited chunk is not in the evidence set")
        val utterances = ids(fields["UTTERANCES"])
        if (utterances.any { it !in allowedUtteranceIds }) {
            return Parsed.Malformed("cited utterance is outside the transcript window")
        }
        val disagrees = ids(fields["DISAGREES"])
        if (disagrees.any { it !in allowedChunkIds }) return Parsed.Malformed("disagreement cites unknown chunk")
        return Parsed.Answered(
            text = text,
            citedChunkIds = cites.distinct(),
            citedUtteranceIds = utterances.distinct(),
            disagreeingChunkIds = disagrees.distinct()
        )
    }

    private fun parseInsufficient(fields: Map<String, String>, allowedChunkIds: Set<String>): Parsed {
        val nearest = ids(fields["NEAREST"])
        if (nearest.any { it !in allowedChunkIds }) return Parsed.Malformed("NEAREST cites an unknown chunk")
        val reason = fields["ANSWER"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: "the evidence did not contain an answer"
        return Parsed.Insufficient(nearest.distinct(), reason)
    }

    private fun fields(raw: String): Map<String, String>? {
        val result = LinkedHashMap<String, String>()
        for (rawLine in raw.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("```")) continue
            val separator = separatorIndex(line)
            if (separator <= 0) return null
            val key = line.substring(0, separator).trim().uppercase()
            if (key !in knownFields || result.containsKey(key)) return null
            result[key] = line.substring(separator + 1).trim()
        }
        return result
    }

    private fun separatorIndex(line: String): Int {
        val tab = line.indexOf('\t')
        if (tab >= 0) return tab
        val colon = line.indexOf(':')
        return colon
    }

    private fun ids(value: String?): List<String> =
        value?.split(Regex("[,;\\s]+"))
            ?.map { it.trim().trim('[', ']') }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
}
