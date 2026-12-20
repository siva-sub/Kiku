package com.kiku.pipeline.cleanup

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoAudioGateTest {
    @Test
    fun `a half second reply under a louder copy survives a short shared window`() {
        val playback = tone(0.12)
        val mic = FloatArray(playback.size) { i ->
            val reply = if (i in 4_000 until 12_000) 0.010 * sin(2 * PI * 411 * i / 16_000) else 0.0
            (reply + playback[i] * 0.2).toFloat()
        }
        assertFalse(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `a partial last block containing independent audio is not ignored`() {
        val playback = tone(0.12, samples = 16_640)
        val mic = FloatArray(playback.size) { i ->
            if (i < 16_000) playback[i] * 0.2f else (0.02 * sin(2 * PI * 411 * i / 16_000)).toFloat()
        }
        assertFalse(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `similar pauses in two different recordings do not make the room voice an echo`() {
        val playback = tone(0.16)
        val room = FloatArray(playback.size) { i -> (0.026 * sin(2 * PI * 473 * i / 16_000)).toFloat() }
        for (i in playback.indices) {
            if (i in 4_000 until 8_000) {
                playback[i] *= 0.05f
                room[i] *= 0.08f
            }
        }
        assertFalse(EchoAudioGate().isEcho(room, playback, correlate = true))
    }

    @Test
    fun `a brief room voice survives when the rest of a long turn is playback leakage`() {
        val playback = tone(0.12, samples = 8 * 16_000)
        val mic = FloatArray(playback.size) { i ->
            val room = if (i in 32_000 until 41_600) 0.024 * sin(2 * PI * 411 * i / 16_000) else 0.0
            (room + playback[i] * 0.2).toFloat()
        }
        assertFalse(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `a room voice sharing the playback rhythm still explains half the mic energy`() {
        val playback = tone(0.12)
        val mic = FloatArray(playback.size) { i ->
            val gain = if (i in 4_000 until 8_000) 0.05f else 1f
            playback[i] *= gain
            val room = gain * 0.026 * sin(2 * PI * 411 * i / 16_000)
            (room + playback[i] * 0.2).toFloat()
        }
        assertFalse(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `a brief second voice near the smoothing notch survives loud playback`() {
        val playback = tone(0.12, 64_000)
        val mic = FloatArray(playback.size) { i ->
            val phase = 2 * PI * i / 16_000
            val burst = if (i in 18_000 until 22_800) {
                0.018 * sin(1_800 * phase) + 0.012 * sin(2_100 * phase) + 0.007 * sin(2_200 * phase)
            } else 0.0
            (0.2 * playback[i] + burst).toFloat()
        }
        assertFalse(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `a rapidly changing echo halfway between envelope hops is still a copy`() {
        val noise = kotlin.random.Random(1137)
        val playback = FloatArray(64_000) { i ->
            val level = if (i % 1_600 < 800) 0.04f else 0.25f
            level * (noise.nextFloat() * 2f - 1f)
        }
        val mic = FloatArray(playback.size) { i -> if (i < 400) 0f else -0.2f * playback[i - 400] }
        assertTrue(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `speaker filtering of a high frequency burst does not create an extra voice`() {
        val playback = tone(0.15, 48_000)
        val mic = FloatArray(playback.size)
        for (i in playback.indices) {
            if (i in 4_000 until 12_000) playback[i] *= 0.05f
            if (i in 24_000 until 25_600) playback[i] += (0.09 * sin(2 * PI * 3_500 * i / 16_000)).toFloat()
            val prior = if (i > 0) mic[i - 1] else 0f
            mic[i] = playback[i] * 0.11f + prior * 0.45f
        }
        assertTrue(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `a polarity reversed echo between envelope hops is still a copy`() {
        val samples = kotlin.random.Random(781)
        val playback = FloatArray(16_000) { i ->
            (samples.nextFloat() - 0.5f) * if (i in 5_000 until 10_000) 0.02f else 0.3f
        }
        val delay = 677
        val mic = FloatArray(playback.size) { i -> if (i < delay) 0f else -0.2f * playback[i - delay] }
        assertTrue(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `a quiet second voice under loud playback is not echo`() {
        val playback = tone(0.16)
        val mic = FloatArray(16_000) { i -> (0.026 * sin(2 * PI * 473 * i / 16_000)).toFloat() }
        assertFalse(EchoAudioGate().isEcho(mic, playback, correlate = true))
    }

    @Test
    fun `a short matching prefix cannot erase speech after playback stops`() {
        val mic = tone(0.02)
        assertFalse(EchoAudioGate().isEcho(mic, tone(0.2, samples = 1_600), correlate = true))
    }

    @Test
    fun `a local interjection survives a strongly correlated playback leak`() {
        val playback = tone(0.12)
        val mixed = FloatArray(playback.size) { i ->
            val voice = if (i in 5_600..10_400) 0.025 * sin(2 * PI * 411 * i / 16_000) else 0.0
            (voice + playback[i] * 0.2).toFloat()
        }
        assertFalse(EchoAudioGate().isEcho(mixed, playback, correlate = true))
    }

    @Test
    fun `a quiet delayed copy of speech with changing volume is still echo`() {
        val playback = tone(0.12).apply { indices.forEach { i -> this[i] *= if (i % 3360 < 1300) 0.05f else 1f } }
        val delayed = FloatArray(playback.size) { i -> if (i < 800) 0f else playback[i - 800] * 0.2f }
        assertTrue(EchoAudioGate().isEcho(delayed, playback, correlate = true))
    }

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
