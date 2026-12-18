package com.kiku.app.recognition

import kotlin.math.roundToInt

/**
 * Brings external PCM to the one format every ASR slot accepts: 16 kHz mono 16-bit. External recogniser input
 * may be 8 kHz narrowband or 48 kHz from a headset; resampling here is linear and deliberately simple, because
 * inventing a better filter would be a quality claim this module cannot measure.
 */
object PcmResampler {

    fun toMono16k(samples: ShortArray, channels: Int, sampleRate: Int): ShortArray {
        val channelCount = channels.coerceAtLeast(1)
        val monoSamples = downmix(samples, channelCount)
        if (sampleRate == TARGET_RATE_HZ) return monoSamples
        if (monoSamples.isEmpty() || sampleRate <= 0) return ShortArray(0)
        val ratio = TARGET_RATE_HZ.toDouble() / sampleRate
        val outFrames = (monoSamples.size * ratio).roundToInt()
        return ShortArray(outFrames) { index ->
            val position = index / ratio
            val left = position.toInt().coerceIn(0, monoSamples.lastIndex)
            val right = (left + 1).coerceAtMost(monoSamples.lastIndex)
            val fraction = position - left
            val value = monoSamples[left] * (1.0 - fraction) + monoSamples[right] * fraction
            value.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun downmix(samples: ShortArray, channels: Int): ShortArray {
        if (channels == 1) return samples.copyOf()
        val frames = samples.size / channels
        return ShortArray(frames) { frame ->
            var sum = 0
            for (channel in 0 until channels) sum += samples[frame * channels + channel]
            (sum / channels).toShort()
        }
    }

    const val TARGET_RATE_HZ = 16_000
}
