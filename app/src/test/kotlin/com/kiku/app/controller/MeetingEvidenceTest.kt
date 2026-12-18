package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.query.Retriever
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingEvidenceTest {
    private val line = Utterance("u1", "meeting", Stream.THEM, SpeakerLabel.Them, "draft",
        startMs = 1_000L, endMs = 2_000L, correctedText = "We agreed to ship on Monday.")

    @Test
    fun `only visible display text from the requested meeting can become fallback evidence`() = runBlocking {
        val context = MeetingEvidence("meeting", listOf(
            line, line.copy(id = "u2", hiddenByUser = true), line.copy(id = "u3", droppedReason = "echo"),
            line.copy(id = "u4", sessionId = "other")
        ), knowledge())
        val turns = context.byIds(listOf("u1", "u2", "u3", "u4"))
        assertEquals(listOf("u1"), turns.map { it.id })
        val result = context.retrieve("When do we ship?", 5, 0.35).single()
        assertEquals(line.displayText, result.text)
        assertTrue(result.headerBreadcrumb.contains(line.stamp))
        assertTrue(result.chunkId.isNotEmpty())
    }

    @Test
    fun `unbroken transcript turns are bounded consistently for generation and citation`() = runBlocking {
        val huge = line.copy(correctedText = "最".repeat(20_000) + "last detail")
        val context = MeetingEvidence("meeting", listOf(huge), knowledge())
        val turn = context.byIds(listOf("u1")).single()
        assertTrue(turn.displayText.length <= 1_000)
        assertTrue(turn.displayText.endsWith("last detail"))
        assertEquals(turn.displayText, context.retrieve("detail", 5, 0.35).single().text)
    }

    @Test
    fun `knowledge matches keep their citations and empty context never manufactures evidence`() = runBlocking {
        val source = Evidence("handbook", "Release", "Ship on Friday", 0.9, "k1")
        val context = MeetingEvidence("meeting", listOf(line), knowledge(listOf(source)))
        assertEquals(listOf(source), context.retrieve("ship", 1, 0.35))
        assertTrue(MeetingEvidence("meeting", emptyList(), knowledge()).retrieve("ship", 1, 0.35).isEmpty())
    }

    @Test
    fun `cloud reasoning has more time but automatic prompts expire before manual answers`() {
        val quick = suggestionBudget(true, ThinkingLevel.OFF, automatic = true)
        val live = suggestionBudget(true, ThinkingLevel.HIGH, automatic = true)
        val manual = suggestionBudget(true, ThinkingLevel.HIGH, automatic = false)
        assertTrue(live.deadlineMs > quick.deadlineMs)
        assertTrue(live.gateDeadlineMs < live.deadlineMs)
        assertTrue(manual.deadlineMs > live.deadlineMs)
        assertEquals(suggestionBudget(false, ThinkingLevel.OFF, true),
            suggestionBudget(false, ThinkingLevel.MAX, true))
    }

    private fun knowledge(matches: List<Evidence> = emptyList()) = object : Retriever {
        override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> = matches
    }
}
