package com.kiku.app.controller

import com.kiku.pipeline.asr.VadChunkClassifier
import org.junit.Assert.*
import org.junit.Test

class QuietSpeechTest {
    @Test fun retainConfirmedSoftWordsButNotDitherOrLoudPeaksOnTheExtraPass() {
        val gate = QuietSpeech(VadChunkClassifier { false }, VadChunkClassifier { true })
        val block = FloatArray(4096)
        block[200] = 2f / 32768
        assertFalse(gate.isSpeech(block))
        block[200] = 11f / 32768
        assertTrue(gate.isSpeech(block))
        block[200] = 0.6f
        assertFalse(gate.isSpeech(block))
    }

    @Test fun analysisCopyLiftsFaintVoicesButBoundsTransientPeaksAndDigitalSilence() {
        val peaks = mutableListOf<Float>()
        val gate = QuietSpeech(VadChunkClassifier { false },
            VadChunkClassifier { input -> peaks.add(input.max()); input.max() >= .04f })
        assertTrue(gate.isSpeech(FloatArray(4096) { .002f }))
        assertTrue(gate.isSpeech(FloatArray(4096) { .12f }))
        assertFalse(gate.isSpeech(FloatArray(4096) { .0001f }))
        assertFalse(gate.isSpeech(FloatArray(4096) { .45f }))
        assertTrue(peaks.all { it in 0f..1f })
    }

    @Test fun keepsBothClassifiersOnTheSameClockAndNeverChangesTheAudio() {
        val raw = mutableListOf<Float>()
        val boosted = mutableListOf<Float>()
        val gate = QuietSpeech(VadChunkClassifier { raw.add(it[0]); it[0] > .3f },
            VadChunkClassifier { boosted.add(it[0]); it[0] in .10f..0.25f })
        val input = FloatArray(4096) { .02f }
        assertTrue(gate.isSpeech(input))
        assertTrue(gate.isSpeech(FloatArray(4096) { .75f }))
        assertFalse(gate.isSpeech(FloatArray(4096)))
        assertEquals(listOf(.02f, .75f, 0f), raw)
        assertEquals(3, boosted.size)
        assertTrue(boosted.all { it in 0f..1f })
        assertTrue(input.all { it == .02f })
    }
}
