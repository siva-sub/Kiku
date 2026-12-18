package com.kiku.app.models.runtime

import java.io.File
import java.io.RandomAccessFile

/**
 * The canonical 16 kHz mono 16-bit PCM WAV reader used by the optional speech fixture.
 *
 * The checker never infers anything from a synthetic or silent buffer, so the only accepted fixture is a real
 * WAV the caller supplies. Reading is bounded to [DEFAULT_MAX_SAMPLES] so a long public recording cannot turn a
 * health check into a memory spike; the first 30 seconds are enough to prove the runtime decoded audio.
 */
internal object PcmWav {

    data class Audio(val samples: FloatArray, val sampleRateHz: Int)

    fun read(file: File, maxSamples: Int = DEFAULT_MAX_SAMPLES): Audio {
        require(maxSamples > 0) { "maxSamples must be positive" }
        RandomAccessFile(file, "r").use { input ->
            val header = ByteArray(12)
            input.readFully(header)
            require(ascii(header, 0) == "RIFF" && ascii(header, 8) == "WAVE") { "not a RIFF/WAVE file" }

            var fmt: Fmt? = null
            var dataOffset = -1L
            var dataBytes = 0L
            var chunk = readChunk(input)
            while (chunk != null) {
                val current = chunk
                when (current.id) {
                    "fmt " -> {
                        require(current.size >= 16) { "fmt chunk is shorter than 16 bytes" }
                        val bytes = ByteArray(current.size.toInt())
                        input.readFully(bytes)
                        fmt = parseFmt(bytes)
                    }

                    "data" -> {
                        dataOffset = current.body
                        dataBytes = current.size
                    }
                }
                if (!current.truncated) input.seek(current.next)
                chunk = if (current.truncated) null else readChunk(input)
            }

            val format = fmt ?: error("WAV has no fmt chunk")
            require(format.audioFormat == PCM && format.channels == MONO) { "expected mono PCM WAV" }
            require(format.sampleRateHz == SAMPLE_RATE_HZ) { "expected 16 kHz WAV" }
            require(format.bitsPerSample == BITS_PER_SAMPLE) { "expected 16-bit WAV" }
            require(dataOffset >= 0 && dataBytes >= 2) { "WAV has no PCM data" }

            input.seek(dataOffset)
            val sampleCount = minOf(dataBytes / 2, maxSamples.toLong()).toInt()
            val bytes = ByteArray(sampleCount * 2)
            input.readFully(bytes)
            return Audio(
                samples = FloatArray(sampleCount) { index ->
                    val unsigned = leShort(bytes, index * 2)
                    val signed = if (unsigned >= 0x8000) unsigned - 0x1_0000 else unsigned
                    signed / 32768f
                },
                sampleRateHz = format.sampleRateHz
            )
        }
    }

    private fun readChunk(input: RandomAccessFile): Chunk? {
        if (input.filePointer + 8 > input.length()) return null
        val id = readAscii(input)
        val declared = readLeInt(input).toLong() and 0xFFFF_FFFFL
        val body = input.filePointer
        val available = input.length() - body
        return Chunk(id = id, body = body, size = minOf(declared, available), truncated = declared > available)
    }

    private fun parseFmt(bytes: ByteArray): Fmt = Fmt(
        audioFormat = leShort(bytes, 0),
        channels = leShort(bytes, 2),
        sampleRateHz = leInt(bytes, 4),
        bitsPerSample = leShort(bytes, 14)
    )

    private fun readAscii(input: RandomAccessFile): String {
        val bytes = ByteArray(4)
        input.readFully(bytes)
        return ascii(bytes, 0)
    }

    private fun ascii(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    private fun readLeInt(input: RandomAccessFile): Int {
        val bytes = ByteArray(4)
        input.readFully(bytes)
        return leInt(bytes, 0)
    }

    private fun leInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun leShort(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private data class Chunk(val id: String, val body: Long, val size: Long, val truncated: Boolean) {
        val next: Long get() = body + size + (size and 1L)
    }

    private data class Fmt(
        val audioFormat: Int,
        val channels: Int,
        val sampleRateHz: Int,
        val bitsPerSample: Int
    )

    const val SAMPLE_RATE_HZ = 16_000
    const val DEFAULT_MAX_SAMPLES = SAMPLE_RATE_HZ * 30
    private const val PCM = 1
    private const val MONO = 1
    private const val BITS_PER_SAMPLE = 16
}
