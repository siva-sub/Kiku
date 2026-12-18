package com.kiku.app.ui.session

import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.EnrolmentProgress
import com.kiku.app.controller.ProviderSetting
import com.kiku.core.SessionPhase
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptRerunTest {
    private val idle = AppSnapshot(aiEnabled = false)

    @Test fun `version changes are hidden throughout capture, import and rerun transitions`() {
        for (phase in SessionPhase.entries) {
            val ready = phase in setOf(SessionPhase.IDLE, SessionPhase.DONE, SessionPhase.FAILED)
            assertEquals(phase.name, ready, idle.copy(phase = phase).canBrowseTranscriptVersions)
        }
        assertFalse(idle.copy(liveSessionId = "other").canBrowseTranscriptVersions)
        assertFalse(idle.copy(importingAudio = true).canBrowseTranscriptVersions)
        assertFalse(idle.copy(reprocessing = true).canBrowseTranscriptVersions)
    }

    @Test fun `only local ASR and the two dedicated speech services can run from audio`() {
        for (provider in ProviderClass.entries) {
            val result = idle.copy(providers = listOf(
                ProviderSetting(Role.NOTES), ProviderSetting(Role.ASR, provider, model = "file-model", hasKey = true)
            )).transcriptRerun(audioAvailable = true)
            assertEquals(provider, result.provider)
            val supported = provider in setOf(ProviderClass.ON_DEVICE, ProviderClass.DEEPGRAM, ProviderClass.ELEVENLABS)
            assertEquals(provider.name, supported, result.unavailableReason == null)
            assertEquals(provider == ProviderClass.ON_DEVICE, result.onDevice)
        }
    }

    @Test fun `an absent or ambiguous speech setting never claims the audio stays on device`() {
        val local = ProviderSetting(Role.ASR)
        val cloud = ProviderSetting(Role.ASR, ProviderClass.DEEPGRAM)
        val unconfigured = idle.copy(providers = listOf(cloud)).transcriptRerun(audioAvailable = true)
        assertEquals(ProviderClass.DEEPGRAM, unconfigured.provider)
        assertNotNull(unconfigured.unavailableReason)
        for (choices in listOf(emptyList(), listOf(local, cloud))) {
            val result = idle.copy(providers = choices).transcriptRerun(audioAvailable = true)
            assertFalse(result.onDevice)
            assertNotNull(result.unavailableReason)
        }
    }

    @Test fun `no recording or a busy runtime prevents rerunning but does not conceal history`() {
        assertTrue(idle.canBrowseTranscriptVersions)
        assertNull(idle.transcriptRerun(audioAvailable = true).unavailableReason)
        assertNotNull(idle.transcriptRerun(audioAvailable = false).unavailableReason)
        for (busy in listOf(
            idle.copy(notesProgress = "Writing notes"),
            idle.copy(enrolment = EnrolmentProgress("Read aloud")),
            idle.copy(modelChecks = idle.modelChecks.copy(runningPackId = "speech"))
        )) {
            assertTrue(busy.canBrowseTranscriptVersions)
            assertNotNull(busy.transcriptRerun(audioAvailable = true).unavailableReason)
        }
    }
}
