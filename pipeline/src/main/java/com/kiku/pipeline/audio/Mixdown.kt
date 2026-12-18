package com.kiku.pipeline.audio

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns the two capture tapes into the one file the reader plays back (ADR-0002: two streams, one meeting).
 *
 * The mix is **stereo, not summed**: left is the microphone, right is the other side. That is a deliberate
 * product decision rather than a technical one — a reader scrubbing through a meeting can hear whose voice is
 * whose with headphones on, and nobody's echo canceller has to guess. It also means playback never needs the
 * diarization result to be useful: even an unnamed `Speaker 2` is audibly the right-hand channel.
 *
 * Pure JVM and free of Android types, so the arithmetic that decides what a reader hears is unit tested.
 */
object Mixdown {

    fun interleave(me: ShortArray, them: ShortArray, gainMe: Double = 1.0, gainThem: Double = 1.0): ShortArray {
        val frames = maxOf(me.size, them.size)
        val out = ShortArray(frames * 2)
        for (i in 0 until frames) {
            out[i * 2] = scale(me.getOrElse(i) { 0 }, gainMe)
            out[i * 2 + 1] = scale(them.getOrElse(i) { 0 }, gainThem)
        }
        return out
    }

    /**
     * Writes a complete 16-bit PCM WAV. A canonical 44-byte header, because this file is handed to other apps
     * (a player, an editor, a share target) and a header they cannot parse is a file they cannot open.
     */
    fun writeWav(
        out: File,
        interleaved: ShortArray,
        channels: Int = 2,
        sampleRateHz: Int = PcmTape.SAMPLE_RATE_HZ
    ): Long {
        val dataBytes = interleaved.size * PcmTape.BYTES_PER_SAMPLE
        val header = wavHeader(dataBytes, channels, sampleRateHz)
        val buffer = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        interleaved.forEach { buffer.putShort(it) }
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { stream ->
            stream.write(header)
            stream.write(buffer.array())
            stream.fd.sync()
        }
        return header.size + dataBytes.toLong()
    }

    /** Muxes two tapes into a stereo WAV in chunks, so a two-hour meeting is never held in memory at once. */
    fun muxTapes(me: PcmTape, them: PcmTape, out: File, chunkSamples: Int = 16_000): Long {
        val frames = maxOf(me.sampleCount(), them.sampleCount())
        val dataBytes = frames * 2 * PcmTape.BYTES_PER_SAMPLE
        out.parentFile?.mkdirs()
        var written = 44L
        FileOutputStream(out).use { stream ->
            stream.write(wavHeader(dataBytes.toInt(), 2, PcmTape.SAMPLE_RATE_HZ))
            var offset = 0L
            while (offset < frames) {
                val take = minOf(chunkSamples.toLong(), frames - offset).toInt()
                val chunk = interleave(me.read(offset, take), them.read(offset, take))
                val buffer = ByteBuffer.allocate(chunk.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                chunk.forEach { buffer.putShort(it) }
                stream.write(buffer.array())
                written += chunk.size * 2L
                offset += take
            }
            stream.fd.sync()
        }
        return written
    }

    fun wavHeader(dataBytes: Int, channels: Int = 2, sampleRateHz: Int = PcmTape.SAMPLE_RATE_HZ): ByteArray {
        val byteRate = sampleRateHz * channels * PcmTape.BYTES_PER_SAMPLE
        val blockAlign = channels * PcmTape.BYTES_PER_SAMPLE
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRateHz)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }.array()
    }

    /** One stream's peak level, 0..1, for the two meters the recording dock shows. */
    fun peak(samples: ShortArray, from: Int = 0, until: Int = samples.size): Float {
        if (until <= from) return 0f
        var peak = 0
        for (i in from until minOf(until, samples.size)) {
            val magnitude = kotlin.math.abs(samples[i].toInt())
            if (magnitude > peak) peak = magnitude
        }
        return (peak / Short.MAX_VALUE.toFloat()).coerceIn(0f, 1f)
    }

    private fun scale(sample: Short, gain: Double): Short {
        if (sample == 0.toShort()) return 0
        return (sample * gain).toLong().coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong()).toShort()
    }
}
