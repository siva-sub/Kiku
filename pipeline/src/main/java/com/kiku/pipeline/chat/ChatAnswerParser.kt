package com.kiku.pipeline.chat

/** Why a model answer did not satisfy the chat contract. No model prose is copied into the reason. */
enum class ChatParseReason {
    NOT_CONTRACT,
    UNKNOWN_STATUS,
    MISSING_ANSWER,
    NO_CITATION,
    UNKNOWN_CITATION
}

sealed interface ChatParsed {
    data class Answered(val text: String, val citationIds: List<String>) : ChatParsed
    data class Insufficient(val nearestCitationIds: List<String>) : ChatParsed
    data class Malformed(val reason: ChatParseReason) : ChatParsed
}

/**
 * The grounded chat output contract (ADR-0029): a status, a bounded answer, and citation ids that came from the
 * frozen request. Any id the request did not supply rejects the answer as a whole; an uncited answer is not a
 * grounded answer.
 */
object ChatAnswerParser {

    private val KNOWN_FIELDS = setOf("STATUS", "ANSWER", "CITES", "NEAREST")

    fun parse(raw: String, allowedCitationIds: Set<String>): ChatParsed {
        val fields = fields(raw) ?: return ChatParsed.Malformed(ChatParseReason.NOT_CONTRACT)
        return when (fields["STATUS"]?.lowercase()) {
            null -> ChatParsed.Malformed(ChatParseReason.NOT_CONTRACT)
            "answered" -> answered(fields, allowedCitationIds)
            "insufficient" -> insufficient(fields, allowedCitationIds)
            else -> ChatParsed.Malformed(ChatParseReason.UNKNOWN_STATUS)
        }
    }

    private fun answered(fields: Map<String, String>, allowed: Set<String>): ChatParsed {
        val text = fields["ANSWER"]?.trim().orEmpty()
        if (text.isEmpty()) return ChatParsed.Malformed(ChatParseReason.MISSING_ANSWER)
        val cites = ids(fields["CITES"])
        if (cites.isEmpty()) return ChatParsed.Malformed(ChatParseReason.NO_CITATION)
        if (cites.any { it !in allowed }) return ChatParsed.Malformed(ChatParseReason.UNKNOWN_CITATION)
        return ChatParsed.Answered(text, cites.distinct())
    }

    private fun insufficient(fields: Map<String, String>, allowed: Set<String>): ChatParsed {
        val nearest = ids(fields["NEAREST"])
        if (nearest.any { it !in allowed }) return ChatParsed.Malformed(ChatParseReason.UNKNOWN_CITATION)
        return ChatParsed.Insufficient(nearest.distinct())
    }

    @Suppress("LoopWithTooManyJumpStatements") // a malformed line rejects the whole output
    private fun fields(raw: String): Map<String, String>? {
        val result = LinkedHashMap<String, String>()
        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("```")) continue
            val separator = separator(trimmed)
            if (separator <= 0) {
                val keyOnly = trimmed.uppercase()
                if (keyOnly !in KNOWN_FIELDS || result.containsKey(keyOnly)) return null
                result[keyOnly] = ""
                continue
            }
            val key = trimmed.substring(0, separator).trim().uppercase()
            if (key !in KNOWN_FIELDS || result.containsKey(key)) return null
            result[key] = trimmed.substring(separator + 1).trim()
        }
        return result.takeIf { it.isNotEmpty() }
    }

    private fun separator(line: String): Int {
        val tab = line.indexOf('\t')
        return if (tab >= 0) tab else line.indexOf(':')
    }

    private fun ids(value: String?): List<String> =
        value?.split(Regex("[,;\\s]+"))
            ?.map { it.trim().trim('[', ']') }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
}
