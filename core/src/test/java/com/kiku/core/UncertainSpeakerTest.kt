package com.kiku.core

import org.junit.Assert.assertEquals
import org.junit.Test

class UncertainSpeakerTest {
    @Test fun `a mic voice not established as the owner is never labelled You`() {
        assertEquals("You?", SpeakerLabel.UncertainYou.display)
        assertEquals("you_uncertain", SpeakerLabel.UncertainYou.storageKey)
        assertEquals("Speaker (mic)", SpeakerLabel.MicrophoneOther.display)
        assertEquals("microphone_other", SpeakerLabel.MicrophoneOther.storageKey)
    }
}
