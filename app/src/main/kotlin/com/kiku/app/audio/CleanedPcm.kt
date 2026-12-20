package com.kiku.app.audio

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Single-worker sink for existing 16 kHz AAC/WAV sessions. The remote FIFO contains exactly the
 * lookahead still owed by the mic filter, never the rest of the meeting. Reject format changes
 * and discontinuities instead of concatenating across a missing packet and moving every later word.
 */
internal class CleanedPcm(
    private val wav: CleanWave,
    private val denoiser: MicDenoiser,
    private val checkActive: () -> Unit = {},
    private val onSize: (Long) -> Unit = {},
    private val progress: (Int) -> Unit = {}
) : DecodedPcm {
    private var channels = 0
    private var expected = 0L
    private var inputFrames = 0L
    private var outputFrames = 0L
    private val remote = ShortArray(maxCleanupLag + BLOCK)
    private var reported = -1

    override fun begin(durationUs: Long, channels: Int) {
        require(channels in 1..2 && durationUs in 1..Long.MAX_VALUE / 32)
        this.channels = channels
        expected = frame(durationUs)
        val bytes = expected * channels * 2
        require(bytes in 1..0xffffffffL - 36)
        onSize(bytes + 44)
    }

    override fun add(data: ByteBuffer, atUs: Long, rate: Int, channels: Int, encoding: Int) {
        require(rate == 16000 && channels in 1..2 && encoding == AudioFormat.ENCODING_PCM_16BIT)
        require(data.remaining() % (channels * 2) == 0)
        require(this.channels == 0 || channels == this.channels)
        this.channels = channels
        require(abs(frame(atUs) - inputFrames) <= 1L)
        data.order(ByteOrder.LITTLE_ENDIAN)
        while (data.hasRemaining()) {
            checkActive()
            val count = minOf(BLOCK, data.remaining() / (channels * 2))
            val mic = ShortArray(count)
            val offset = (inputFrames - outputFrames).toInt()
            for (i in 0 until count) {
                mic[i] = data.short
                if (channels == 2) remote[offset + i] = data.short
            }
            inputFrames += count
            write(denoiser.process(mic))
            val percent = (inputFrames * 100 / expected.coerceAtLeast(1)).coerceAtMost(99).toInt()
            if (percent != reported) {
                reported = percent
                progress(percent)
            }
        }
    }

    fun finish() {
        check(inputFrames > 0)
        // AAC duration metadata can differ by one 1024-sample access unit; never pad to that estimate.
        if (expected > 0L) check(abs(expected - inputFrames) <= 1024)
        write(denoiser.finish(checkActive))
        check(outputFrames == inputFrames)
    }

    private fun write(mic: ShortArray) {
        checkActive()
        outputFrames += mic.size
        val lag = inputFrames - outputFrames
        check(lag in 0..maxCleanupLag.toLong())
        if (mic.isEmpty()) return
        if (channels == 1) {
            wav.append(mic, channels)
        } else {
            val stereo = ShortArray(mic.size * 2)
            for (i in mic.indices) {
                stereo[i * 2] = mic[i]
                stereo[i * 2 + 1] = remote[i]
            }
            remote.copyInto(remote, 0, mic.size, mic.size + lag.toInt())
            wav.append(stereo, channels)
        }
    }

    private fun frame(timeUs: Long) = Math.floorDiv(timeUs * 16 + 500, 1000L)

    private companion object { const val BLOCK = 4_096 }
}
