package com.kiku.app.controller.chat

import com.kiku.pipeline.chat.PreparedChatRequest

/**
 * The GBNF form of [com.kiku.pipeline.chat.ChatAnswerParser]'s contract for the on-device Qwen runtime.
 *
 * The grammar is built from the exact citation ids in the frozen [PreparedChatRequest], never recovered from
 * the prompt with a regex: a model can only name evidence the request already carried. It fixes the four TSV
 * lines in parser order, caps the single answer and citation list, and always ends in a newline so a complete
 * decode needs no post-hoc repair. [ChatAnswerParser] still validates every field because a provider may reject
 * or ignore a grammar.
 */
internal object LibraryChatGrammar {

    const val MAX_ANSWER_CHARS = 200
    const val MAX_CITATIONS = 3

    fun build(request: PreparedChatRequest): String = forIds(request.excerpts.map { it.citationId }.distinct())

    internal fun forIds(ids: List<String>): String {
        require(ids.isNotEmpty()) { "a chat grammar needs the frozen evidence ids" }
        val citation = ids.joinToString(" | ", transform = ::quoted)
        val cites = buildString {
            append("citation (\",\" citation){0,")
            append(MAX_CITATIONS - 1)
            append('}')
        }
        return buildString {
            appendLine("root ::= answered | insufficient")
            appendLine(
                "answered ::= \"STATUS\\tanswered\\nANSWER\\t\" answer \"\\nCITES\\t\" " +
                    "$cites \"\\nNEAREST\\t\\n\""
            )
            appendLine(
                "insufficient ::= \"STATUS\\tinsufficient\\nANSWER\\t\\nCITES\\t\\nNEAREST\\t\" " +
                    "nearest \"\\n\""
            )
            appendLine("answer ::= [^\\t\\r\\n]{1,$MAX_ANSWER_CHARS}")
            appendLine("nearest ::= \"\" | $cites")
            appendLine("citation ::= $citation")
        }
    }

    private fun quoted(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
