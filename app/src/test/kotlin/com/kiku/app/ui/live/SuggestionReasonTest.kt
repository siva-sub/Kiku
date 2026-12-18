package com.kiku.app.ui.live

import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import org.junit.Assert.assertEquals
import org.junit.Test

class SuggestionReasonTest {
    @Test
    fun `prompt headers describe sources and never label an explicit answer as an automatic cue`() {
        assertEquals("You asked", suggestionTitle(SuggestionKind.SURFACE, isAskResult = true))
        assertEquals("Talking point", suggestionTitle(SuggestionKind.SURFACE, isAskResult = false))
        assertEquals("Recall", suggestionTitle(SuggestionKind.RECALL, isAskResult = false))
        assertEquals("Pushback", suggestionTitle(SuggestionKind.PUSHBACK, isAskResult = false))
    }

    @Test
    fun `an explicit answer never claims that a model detected a question`() {
        assertEquals("You asked about this meeting.",
            suggestionReason(TriggerKind.QUESTION, SuggestionKind.SURFACE, isAskResult = true))
    }

    @Test
    fun `automatic prompts describe the detected cue without naming a speaker or provider`() {
        assertEquals("A question or choice came up.",
            suggestionReason(TriggerKind.QUESTION, SuggestionKind.RECALL, false))
        assertEquals("A source may contradict a claim.",
            suggestionReason(TriggerKind.CLAIM, SuggestionKind.PUSHBACK, false))
        assertEquals("Kiku picked up a claim.",
            suggestionReason(TriggerKind.CLAIM, SuggestionKind.SURFACE, false))
        assertEquals("A topic or decision came up.",
            suggestionReason(TriggerKind.TOPIC, SuggestionKind.SURFACE, false))
    }
}
