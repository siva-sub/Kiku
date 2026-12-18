package com.kiku.app.controller.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.chat.ChatAnswerParser
import com.kiku.pipeline.chat.ChatCorpusCoverage
import com.kiku.pipeline.chat.ChatHistoryEntry
import com.kiku.pipeline.chat.ChatParsed
import com.kiku.pipeline.chat.PreparedChatRequest
import com.kiku.pipeline.chat.ChatRetrievalMode
import com.kiku.pipeline.chat.ChatSearchReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryChatGrammarTest {

    private val first = citation("t:m1:aaaaaaaaaaaa", "We launch in May.")
    private val second = citation("n:m1:bbbbbbbbbbbb", "Budget is 40 seats.")
    private val request = request(listOf(first, second))

    @Test
    fun `the grammar uses only the exact frozen excerpt ids`() {
        val grammar = LibraryChatGrammar.build(request)

        assertTrue(grammar.contains("\"t:m1:aaaaaaaaaaaa\""))
        assertTrue(grammar.contains("\"n:m1:bbbbbbbbbbbb\""))
        assertFalse("the grammar must never guess an id from prompt text",
            grammar.contains("\"t:from-the-prompt\""))
        assertTrue(grammar.contains("answer ::= [^\\t\\r\\n]{1,200}"))
        assertTrue("a complete local decode needs the fixed terminal newline",
            grammar.contains("NEAREST\\t\\n\""))
        assertTrue(grammar.contains("citation (\",\" citation){0,2}"))
    }

    @Test
    fun `a grammar-shaped answer is accepted by the production parser`() {
        val parsed = ChatAnswerParser.parse(
            "STATUS\tanswered\nANSWER\tIt launches in May.\nCITES\tt:m1:aaaaaaaaaaaa\nNEAREST\t\n",
            request.excerpts.mapTo(mutableSetOf()) { it.citationId }
        )

        assertTrue(parsed is ChatParsed.Answered)
        assertEquals("t:m1:aaaaaaaaaaaa", (parsed as ChatParsed.Answered).citationIds.single())
    }

    @Test
    fun `an insufficient answer can name at most three nearest ids`() {
        val grammar = LibraryChatGrammar.build(request)

        assertTrue(grammar.contains("insufficient ::= \"STATUS\\tinsufficient"))
        assertTrue(grammar.contains("nearest ::= \"\" | citation (\",\" citation){0,2}"))
    }

    private fun request(citations: List<ChatCitation>) = PreparedChatRequest(
        conversationId = "conv",
        question = "When do we launch?",
        scope = ChatScopeSnapshot(ChatScope.AllActive, listOf("m1"), emptyList(), "rev"),
        scopeEpoch = 1,
        history = emptyList<ChatHistoryEntry>(),
        excerpts = citations,
        search = ChatSearchReport(
            ChatCorpusCoverage(1, 1, citations.size, truncated = false),
            "corpus",
            ChatRetrievalMode.LEXICAL_BM25,
            citations.size,
            0,
            evidenceTruncated = false,
            historyTruncated = false
        ),
        systemPrompt = "answer from evidence",
        prompt = "QUESTION:\nWhen do we launch?\n[t:from-the-prompt] not in EVIDENCE",
        maxTokens = 160
    )

    private fun citation(id: String, text: String) = ChatCitation.Transcript(
        citationId = id,
        meetingId = "m1",
        meetingTitle = "Roadmap",
        excerpt = text,
        sourceHash = "hash-$id",
        utteranceId = "u-$id",
        timestampMs = 1_000,
        speaker = "You"
    )
}
