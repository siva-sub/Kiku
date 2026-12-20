package com.kiku.app.audio

import com.kiku.app.capture.CaptureRequest
import com.kiku.app.capture.PcmChunkReader
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.audio.PcmTape
import java.io.File
import java.util.concurrent.CancellationException

/** Poll on the live transcription worker until all captured mic samples are available to both passes. */
internal interface LiveAudioInput : AudioSource, AutoCloseable {
    fun update(terminal: Boolean): Boolean
}

internal const val LIVE_AUDIO_RESERVE = 16L * 1024 * 1024

/** Only the named transcription worker opens a model. The one-shot choice replaces, never stacks, filters. */
internal fun CaptureRequest.liveCleanup(
    copies: AudioCopies, standard: () -> MicDenoiser, personal: () -> MicDenoiser,
    onFailure: () -> Unit, checkActive: () -> Unit = {}
): LiveMicCleanup? {
    val model = when {
        personalMic -> personal()
        noiseSuppression -> standard()
        else -> return null
    }
    return LiveMicCleanup(copies, model, onFailure, checkActive, personalMic = personalMic)
}

/**
 * The single named live transcription worker tails the raw tape; it never holds up either capture
 * thread. A delayed model can make live words late, not lose samples. The same source supplies VAD,
 * live speech and the final random-access pass. Only their temporary mono work tape is disposable.
 */
internal class LiveMicCleanup(
    private val copies: AudioCopies,
    private val denoiser: MicDenoiser,
    private val onFailure: () -> Unit,
    private val checkActive: () -> Unit = {},
    private val freeBytes: () -> Long = { copies.directory.usableSpace },
    private val personalMic: Boolean = false
) : LiveAudioInput {
    private val original = PcmTape(File(copies.directory, "me.pcm"))
    private val remote = PcmTape(File(copies.directory, "them.pcm"))
    private var work: PcmTape? = null
    private var consumed = 0L
    private var nextSpaceCheck = 0L
    private var released = false
    private var done = false
    private var failed = false
    @Volatile private var source: PcmTape? = null

    override val sampleCount: Long get() = source?.sampleCount() ?: 0L

    @Synchronized override fun read(startSample: Long, count: Int): FloatArray {
        val block = source?.read(startSample, count) ?: return FloatArray(0)
        return FloatArray(block.size) { block[it] / 32768f }
    }

    /** Advance by at most one batch per tail poll. Only expose terminal after flushing all lookahead. */
    @Suppress("TooGenericExceptionCaught") // Suppression is optional even if its storage disappears.
    override fun update(terminal: Boolean): Boolean {
        if (done || failed) return terminal
        try {
            checkActive()
            check(!personalMic || !denoiser.degraded)
            val clean = work ?: PcmTape(copies.temporaryMic()).also { work = it; source = it }
            val count = original.sampleCount()
            if (count > consumed) {
                if (consumed >= nextSpaceCheck) {
                    // Reserve more than the original 96 kbps stereo AAC mux plus room to keep capturing.
                    check(freeBytes() > maxOf(count, remote.sampleCount()) + LIVE_AUDIO_RESERVE)
                    nextSpaceCheck = consumed + 16_000
                }
                val block = original.read(consumed, minOf(count - consumed, BATCH.toLong()).toInt())
                check(block.isNotEmpty())
                append(clean, denoiser.process(block))
                consumed += block.size
            }
            if (!terminal || consumed < count) return false
            append(clean, denoiser.finish())
            releaseModel()
            check(clean.sampleCount() == count && count > 0)
            done = true
            savePlayback(clean)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            if (!done) synchronized(this) {
                source = original
                work?.delete()
                work = null
            }
            releaseModel()
            onFailure()
        }
        return terminal
    }

    private fun append(clean: PcmTape, samples: ShortArray) {
        // The general DSP fallback is useful for standard suppression, not evidence of a personal voice.
        check(!personalMic || !denoiser.degraded)
        clean.append(samples)
    }

    private fun savePlayback(clean: PcmTape) {
        val reader = PcmChunkReader(clean, remote.takeIf { it.sampleCount() > 0 }, chunkFrames = 16_000)
        check(freeBytes() > reader.totalFrames * reader.channels * 2 + LIVE_AUDIO_RESERVE)
        copies.publish(checkActive, personalMic = personalMic) { wav ->
            while (true) {
                checkActive()
                val block = reader.readChunk() ?: break
                wav.append(block, reader.channels)
            }
        }
    }

    private fun releaseModel() {
        if (released) return
        released = true
        denoiser.close()
    }

    override fun close() {
        try {
            releaseModel()
        } finally {
            work?.delete()
        }
    }

    private companion object {
        const val BATCH = 4_096
    }
}
