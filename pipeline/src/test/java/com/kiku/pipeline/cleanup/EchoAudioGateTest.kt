package com.kiku.pipeline.cleanup

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoAudioGateTest {
    private fun tone(amplitude: Double, samples: Int = 16_000): FloatArray =
        FloatArray(samples) { index -> (amplitude * sin(2 * PI * 220 * index / 16_000)).toFloat() }

    @Test
    fun `a quiet mic window under a loud playback reference is echo`() {
        val gate = EchoAudioGate()
        assertTrue(gate.isEcho(tone(0.02), tone(0.2)))
    }

    @Test
    fun `a loud but correlated echo is caught by waveform correlation`() {
        val gate = EchoAudioGate()
        val playback = tone(0.05)
        val delayed = FloatArray(playback.size) { index -> if (index < 40) 0f else playback[index - 40] * 2.0f }
        assertTrue(gate.isEcho(delayed, playback, correlate = true))
    }

    @Test
    fun `a local voice louder than the playback leakage is kept`() {
        val gate = EchoAudioGate()
        assertFalse(gate.isEcho(tone(0.2), tone(0.05)))
    }

    @Test
    fun `silence on the mic and silence on playback are not echo`() {
        val gate = EchoAudioGate()
        assertFalse(gate.isEcho(FloatArray(16_000), FloatArray(16_000)))
        assertFalse(gate.isEcho(FloatArray(16_000), tone(0.2)))
    }
}
