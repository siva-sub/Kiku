package com.kiku.app.audio

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal interface DecodedPcm {
    fun begin(durationUs: Long, channels: Int) = Unit
    fun add(data: ByteBuffer, atUs: Long, rate: Int, channels: Int, encoding: Int)
}

internal interface WindowPcm : DecodedPcm {
    fun finish(): FloatArray?
}

/** One serial IO request, up to 480,000 samples. Do not concatenate across gaps or fill past EOF. */
internal class Clip16k(private val startUs: Long, endUs: Long) : WindowPcm {
    private val samples = FloatArray(((endUs - startUs) * 16 / 1000).toInt())
    private var used = 0

    override fun add(data: ByteBuffer, atUs: Long, rate: Int, channels: Int, encoding: Int) {
        require(rate == 16_000)
        val stride = data.frameBytes(channels, encoding)
        // Round once per packet: frame boundaries at 16 kHz are 62.5 microseconds apart.
        val first = Math.floorDiv((atUs - startUs) * 16 + 500, 1000L)
        val frames = data.remaining() / stride
        if (first >= samples.size || first + frames <= 0) return
        val skip = maxOf(0L, -first).toInt()
        data.position(data.position() + skip * stride)
        for (frame in skip until frames) {
            val index = first.toInt() + frame
            if (index >= samples.size) break
            var total = 0f
            repeat(channels) {
                val sample = data.sample(encoding)
                require(sample.isFinite())
                total += sample.coerceIn(-1f, 1f)
            }
            samples[index] = total / channels
            used = maxOf(used, index + 1)
        }
    }

    override fun finish(): FloatArray? = when (used) {
        0 -> null
        samples.size -> samples
        else -> samples.copyOf(used)
    }
}

private fun ByteBuffer.frameBytes(channels: Int, encoding: Int): Int {
    val bytes = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> throw IllegalArgumentException("Unsupported PCM encoding")
    }
    require(channels in 1..64 && remaining() % (bytes * channels) == 0)
    order(ByteOrder.LITTLE_ENDIAN)
    return bytes * channels
}

private fun ByteBuffer.sample(encoding: Int): Float = when (encoding) {
    AudioFormat.ENCODING_PCM_8BIT -> ((get().toInt() and 255) - 128) / 128f
    AudioFormat.ENCODING_PCM_16BIT -> short / 32768f
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
        val low = short.toInt() and 0xffff
        ((get().toInt() shl 16) or low) / 8388608f
    }
    AudioFormat.ENCODING_PCM_32BIT -> int / 2147483648f
    else -> float
}

/** A single decoding worker owns this visible-window envelope. No sample arrays survive a buffer. */
internal class WaveformPeaks(private val startUs: Long, endUs: Long, bins: Int) : WindowPcm {
    private val durationUs = endUs - startUs
    private val values = FloatArray(bins)
    private var received = false

    /** Use the loudest channel at each frame: opposite-phase stereo must not cancel out. */
    override fun add(data: ByteBuffer, atUs: Long, rate: Int, channels: Int, encoding: Int) {
        require(rate > 0)
        val stride = data.frameBytes(channels, encoding)
        val frames = data.remaining() / stride
        for (frame in 0 until frames) {
            val elapsed = atUs - startUs + frame * 1_000_000L / rate
            if (elapsed >= durationUs) return
            if (elapsed < 0) {
                data.position(data.position() + stride)
                continue
            }
            val bin = (elapsed * values.size / durationUs).toInt()
            repeat(channels) {
                val sample = data.sample(encoding)
                if (sample.isFinite()) {
                    received = true
                    values[bin] = maxOf(values[bin], abs(sample).coerceAtMost(1f))
                }
            }
        }
    }

    /** Silence has a real zero envelope; an empty decode has none. */
    override fun finish(): FloatArray? {
        if (!received) return null
        val peak = values.max()
        if (peak > 0f) for (i in values.indices) values[i] /= peak
        return values
    }
}
