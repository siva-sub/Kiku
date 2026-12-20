package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ProviderFailureCode
import com.kiku.pipeline.gateway.ProviderFailureException
import com.kiku.pipeline.suggest.SuggestionOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPromptsTest {
    private fun turn(n: Int, words: String) = Utterance("t$n", "live", Stream.THEM, com.kiku.core.SpeakerLabel.Them,
        text = words,
        startMs = n * 1000L, endMs = (n + 1) * 1000L)

    @Test fun fillerDuringConsentKeepsThePendingQuestion() = runBlocking {
        val window = TranscriptWindow()
        val inbox = PromptInbox()
        val first = turn(1, "What did we agree to?")
        val question = turn(2, "How can we solve this?")
        val turns = listOf(first, question) + (3..12).map { turn(it, "Okay.") }
        turns.forEach {
            window.put(it)
            inbox.offer(LiveInput(it, null, null, 0))
        }
        inbox.close()
        val saved = mutableListOf<String>()
        for (input in inbox.waiting) saved += input.utterance.id
        assertEquals(listOf("t2"), saved)
        val frozen = window.through(question, 8)
        assertEquals(listOf("t1", "t2"), frozen)
        assertEquals("t12", window.recent(1).single())
    }

    @Test fun failuresAreNotReportedAsQuietOrExposedAsProviderText() {
        val issue = gateProblem(ProviderFailureException(ProviderFailureCode.HTTP_RATE_LIMITED, "secret content"))
        assertTrue(issue.contains("rate limit", ignoreCase = true))
        assertFalse(issue.contains("secret"))
        val state = AppSnapshot(status = "Recording").withSuggestion(SuggestionOutcome.Unavailable(issue))
        assertEquals("Recording", state.status)
        assertTrue(state.promptStatus.orEmpty().contains(issue))
        assertTrue(state.withSuggestion(SuggestionOutcome.Insufficient(emptyList())).promptStatus != state.promptStatus)
    }
}
