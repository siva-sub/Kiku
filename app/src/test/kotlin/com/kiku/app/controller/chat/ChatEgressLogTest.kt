package com.kiku.app.controller.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.chat.ChatCorpusCoverage
import com.kiku.pipeline.chat.ChatHistoryEntry
import com.kiku.pipeline.chat.PreparedChatRequest
import com.kiku.pipeline.chat.ChatRetrievalMode
import com.kiku.pipeline.chat.ChatSearchReport
import com.kiku.pipeline.gateway.EgressRecord
import com.kiku.pipeline.gateway.ProviderId
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatEgressLogTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `event ids make repeated gateway reads idempotent and keep contributing meetings`() {
        val log = ChatEgressLog(tmp.newFolder("egress"))
        val request = request()
        val first = record("event-1", 10)
        val second = record("event-2", 20)

        log.append("conv-1", request, listOf(first))
        log.append("conv-1", request, listOf(first, second))

        val text = log.readText()
        assertEquals(1, Regex("\"eventId\":\"event-1\"").findAll(text).count())
        assertEquals(1, Regex("\"eventId\":\"event-2\"").findAll(text).count())
        assertTrue(text.contains("\"conversationId\":\"conv-1\""))
        assertTrue(text.contains("\"scopeRevision\":\"rev-1\""))
        assertTrue(text.contains("\"scopeEpoch\":2"))
        assertTrue(text.contains("\"m1\""))
        assertTrue(text.contains("\"m2\""))
    }

    @Test
    fun `the journal keeps a bounded number of batches`() {
        val log = ChatEgressLog(tmp.newFolder("bounded"))
        val request = request()
        repeat(205) { index -> log.append("conv-1", request, listOf(record("event-$index", 1))) }

        val text = log.readText()
        assertEquals(200, text.lines().count { it.isNotBlank() })
        assertTrue(text.contains("\"eventId\":\"event-204\""))
    }

    private fun record(eventId: String, bytes: Long) = EgressRecord(
        role = Role.CHAT,
        providerId = ProviderId("openai-compatible"),
        bytesOut = bytes,
        durationMs = 5,
        consentedThisSession = true,
        atMs = 1_000,
        sessionId = "chat-virtual",
        eventId = eventId,
        endpoint = "https://example.invalid/v1"
    )

    private fun request(): PreparedChatRequest {
        val citation = ChatCitation.Transcript(
            "t:m1:abc", "m1", "Roadmap", "We launch in May.", "hash",
            utteranceId = "u1", timestampMs = 1_000, speaker = "You"
        )
        return PreparedChatRequest(
            conversationId = "conv-1",
            question = "When?",
            scope = ChatScopeSnapshot(ChatScope.Selected(listOf("m1", "m2")), listOf("m1", "m2"),
                emptyList(), "rev-1"),
            scopeEpoch = 2,
            history = emptyList<ChatHistoryEntry>(),
            excerpts = listOf(citation),
            search = ChatSearchReport(
                ChatCorpusCoverage(2, 2, 1, truncated = false),
                "corpus",
                ChatRetrievalMode.LEXICAL_BM25,
                1,
                0,
                evidenceTruncated = false,
                historyTruncated = false
            ),
            systemPrompt = "system",
            prompt = "QUESTION:\nWhen?",
            maxTokens = 160
        )
    }
}
