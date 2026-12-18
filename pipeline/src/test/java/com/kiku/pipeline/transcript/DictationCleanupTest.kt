package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationCleanupTest {

    @Test
    fun `the request is the verbatim system prompt plus the transcript`() {
        val request = DictationCleanup.request("I'll review it tonight.")
        assertEquals(DictationCleanup.SYSTEM_PROMPT, request.system)
        assertEquals("I'll review it tonight.", request.prompt)
        assertEquals("", request.grammar)
        assertTrue(request.maxTokens >= 128)
    }

    @Test
    fun `the system prompt keeps its boundary rules`() {
        assertTrue(DictationCleanup.SYSTEM_PROMPT.startsWith("You clean up SpeakoFlow dictation."))
        assertTrue(DictationCleanup.SYSTEM_PROMPT.contains("If nothing needs fixing, return the text exactly as it is"))
        assertTrue(DictationCleanup.SYSTEM_PROMPT.contains("Never use an em dash."))
    }

    @Test
    fun `a blank transcript asks for nothing`() {
        assertTrue(DictationCleanup.chunks("").isEmpty())
        assertEquals(1, DictationCleanup.request("  ").maxTokens)
    }

    @Test
    fun `chunks cut at sentence boundaries under the word budget`() {
        val sentence = "This is a sentence of exactly eight words here. "
        val transcript = sentence.repeat(40).trim()
        val chunks = DictationCleanup.chunks(transcript, maxWords = 50)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.split(Regex("\\s+")).count { word -> word.isNotEmpty() } <= 50 })
        assertTrue(chunks.all { it.trim().endsWith(".") })
    }

    @Test
    fun `a single long sentence is split without losing words`() {
        val transcript = (1..120).joinToString(" ") { "word$it" }
        val chunks = DictationCleanup.chunks(transcript, maxWords = 50)
        assertEquals(3, chunks.size)
        assertEquals(120, chunks.sumOf { it.split(Regex("\\s+")).count { word -> word.isNotEmpty() } })
    }
}
