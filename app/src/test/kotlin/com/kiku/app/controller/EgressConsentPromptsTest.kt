package com.kiku.app.controller

import com.kiku.pipeline.gateway.Role
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A settings change or a session revocation must retire the consent prompt it invalidated. */
@OptIn(ExperimentalCoroutinesApi::class)
class EgressConsentPromptsTest {

    private val prompts = EgressConsentPrompts()

    @Test
    fun `configuration cancels only the prompt for its role`() {
        val prompt = prompts.open(Role.ASR, "meeting-a")

        assertFalse(prompts.cancelRole(Role.NOTES))
        assertFalse(prompt.decision.isCompleted)

        assertTrue(prompts.cancelRole(Role.ASR))
        assertFalse(prompt.decision.getCompleted())
    }

    @Test
    fun `revocation cancels only the prompt for its session`() {
        val prompt = prompts.open(Role.ASR, "meeting-a")

        assertFalse(prompts.cancelSession("meeting-b"))
        assertFalse(prompt.decision.isCompleted)

        assertTrue(prompts.cancelSession("meeting-a"))
        assertFalse(prompt.decision.getCompleted())
    }

    @Test
    fun `allowing completes the matching prompt once`() {
        val prompt = prompts.open(Role.NOTES, "meeting-a")

        assertTrue(prompts.allow(Role.NOTES))
        assertTrue(prompt.decision.getCompleted())
        assertFalse("the deferred can only complete once", prompts.allow(Role.NOTES))
    }

    @Test
    fun `refusing completes the open prompt`() {
        val prompt = prompts.open(Role.ASR, "meeting-a")

        assertTrue(prompts.refuse())
        assertFalse(prompt.decision.getCompleted())
    }

    @Test
    fun `refusing live sharing silences repeated prompts for that meeting only`() {
        val first = prompts.open(Role.SUGGESTIONS, "meeting")
        assertTrue(prompts.refuse())
        prompts.close(first)
        assertTrue(prompts.declinedSuggestions("meeting"))
        assertFalse(prompts.declinedSuggestions("next"))
        prompts.cancelSession("meeting")
        assertFalse(prompts.declinedSuggestions("meeting"))
    }

    @Test
    fun `AI shutdown retires a text request but never the speech consent`() {
        val text = prompts.open(Role.CHAT, "chat")
        prompts.cancelAi()
        assertFalse(text.decision.getCompleted())
        prompts.close(text)
        val speech = prompts.open(Role.ASR, "meeting")
        prompts.cancelAi()
        assertFalse(speech.decision.isCompleted)
    }

    @Test
    fun `closing the prompt frees the slot for the next request`() {
        val first = prompts.open(Role.ASR, "meeting-a")
        prompts.close(first)

        val second = prompts.open(Role.NOTES, "meeting-b")
        assertTrue(prompts.allow(Role.NOTES))
        assertTrue(second.decision.getCompleted())
    }
}
