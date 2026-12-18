package com.kiku.app.controller

import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistancePreferenceTest {
    @Test fun turningOffClearsRememberOffersAndStaleAiStatus() {
        val voice = VoiceHint("s", com.kiku.core.SpeakerLabel.Local(2), 2, 6100, "u1")
        val state = AppSnapshot(status = "Notes generation cancelled", voiceHints = listOf(voice))
        assertEquals("Ready", state.withAssistance(false).status)
        assertTrue(state.withAssistance(false).voiceHints.isEmpty())
        assertEquals("Recording", state.copy(status = "Recording").withAssistance(false).status)
    }

    @Test fun thinkingControlsAreTaskScopedAndDoNotAppearForOtherProviders() {
        val direct = ProviderSetting(Role.CHAT, com.kiku.pipeline.gateway.ProviderClass.NETWORK,
            "https://api.deepseek.com/v1", "deepseek-flash")
        val level = com.kiku.pipeline.gateway.ThinkingLevel.HIGH
        val state = AppSnapshot(providers = listOf(direct), thinkingLevels = mapOf(Role.CHAT to level))
        assertTrue(state.usesDeepSeek(Role.CHAT))
        assertEquals(level, state.thinkingFor(Role.CHAT))
        assertFalse(state.usesDeepSeek(Role.NOTES))
        assertFalse(state.withAssistance(false).usesDeepSeek(Role.CHAT))
        listOf("http://api.deepseek.com", "https://api.deepseek.com.example.org",
            "https://api.deepseek.com:8443", "https://example.org@api.deepseek.com").forEach { url ->
            assertFalse(state.copy(providers = listOf(direct.copy(endpoint = url))).usesDeepSeek(Role.CHAT))
        }
    }

    @Test fun disablingDoesNotCancelSpeechConsentOrAffectTranscription() {
        val state = AppSnapshot(pendingEgressRole = Role.ASR, egressDescription = "Audio",
            provisional = "Budget approved", liveSessionId = "demo", notesProgress = "Writing",
            queryMessage = "Thinking", fastOverlap = true)
        val off = state.withAssistance(false)
        assertFalse(off.aiEnabled)
        assertEquals(Role.ASR, off.pendingEgressRole)
        assertEquals("Audio", off.egressDescription)
        assertEquals("Budget approved", off.provisional)
        assertTrue(off.fastOverlap)
        assertEquals("demo", off.liveSessionId)
        assertNull(off.queryMessage)
        assertNull(off.notesProgress)
    }

    @Test fun staleCallbacksCannotReopenDisabledPrompts() {
        for (role in Role.entries.filterNot { it == Role.ASR }) {
            val off = AppSnapshot(pendingEgressRole = role, egressDescription = "Send text").withAssistance(false)
            assertNull(off.pendingEgressRole)
            assertEquals("", off.egressDescription)
            assertNull(off.copy(queryMessage = "late result").withoutDisabledPrompts().queryMessage)
            assertTrue(off.withAssistance(true).aiEnabled)
        }
    }
}
