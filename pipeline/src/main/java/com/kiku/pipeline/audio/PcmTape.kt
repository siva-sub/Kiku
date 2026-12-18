package com.kiku.pipeline.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One stream's raw audio on disk: 16 kHz mono 16-bit little-endian PCM, which is what both ASR runtimes want
 * and what every encoder accepts as input.
 *
 * Raw PCM rather than an encoded file during capture, because a crash mid-meeting must leave *something*
 * playable: a half-written WAV is a truncated file with a correct header, while a half-written AAC stream is
 * often unreadable. The mixdown at stop turns these tapes into the file the reader keeps.
 */
class PcmTape(val file: File) {

    /** Appends samples; returns the number of bytes written, so a caller can detect a short write. */
    fun append(samples: ShortArray, count: Int = samples.size): Long {
        if (count <= 0) return 0
        val buffer = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) buffer.putShort(samples[i])
        file.parentFile?.mkdirs()
        val bytes = buffer.array()
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(raf.length())
            raf.write(bytes)
        }
        return bytes.size.toLong()
    }

    fun sampleCount(): Long = if (!file.exists()) 0 else file.length() / 2

    fun durationMs(sampleRateHz: Int = SAMPLE_RATE_HZ): Long =
        if (sampleRateHz <= 0) 0 else sampleCount() * 1_000L / sampleRateHz

    /**
     * Reads [count] samples from [fromSample]. Past the end it returns what exists rather than zeros, so a
     * caller can tell "the tape ended" from "the tape is silent" — those are different problems.
     */
    fun read(fromSample: Long = 0, count: Int = Int.MAX_VALUE): ShortArray {
        val total = sampleCount()
        if (fromSample >= total || count <= 0) return ShortArray(0)
        val available = minOf(count.toLong(), total - fromSample).toInt()
        val bytes = ByteArray(available * 2)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(fromSample * 2)
            var read = 0
            while (read < bytes.size) {
                val n = raf.read(bytes, read, bytes.size - read)
                if (n <= 0) break
                read += n
            }
            if (read < bytes.size) return decode(bytes, read)
        }
        return decode(bytes, bytes.size)
    }

    fun delete(): Boolean = file.delete()

    private fun decode(bytes: ByteArray, length: Int): ShortArray {
        val buffer = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        val out = ShortArray(length / 2)
        var i = 0
        while (buffer.remaining() >= 2) out[i++] = buffer.short
        return if (i == out.size) out else out.copyOf(i)
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val BYTES_PER_SAMPLE = 2
    }
}
