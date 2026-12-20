package com.kiku.app.capture

import android.media.MediaRecorder.AudioSource
import com.kiku.core.CaptureTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MicrophoneEffectsTest {
    @Test
    fun `mic processing is never implicit even when capturing both streams`() {
        for (tier in CaptureTier.entries) {
            val request = CaptureRequest("test", tier)
            assertFalse(request.communicationEffects)
            assertFalse(request.noiseSuppression)
            assertEquals(listOf(AudioSource.UNPROCESSED, AudioSource.VOICE_RECOGNITION),
                microphoneSources(request.communicationEffects, unprocessed = true))
            assertEquals(listOf(AudioSource.VOICE_RECOGNITION),
                microphoneSources(request.communicationEffects, unprocessed = false))
        }
    }

    @Test
    fun `only the explicit communication setting requests the old Android processor`() {
        val request = CaptureRequest("test", CaptureTier.MIC_ONLY, communicationEffects = true)
        assertFalse(request.noiseSuppression)
        assertEquals(listOf(AudioSource.VOICE_COMMUNICATION), microphoneSources(request.communicationEffects, true))
    }
}
