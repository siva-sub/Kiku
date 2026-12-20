package com.kiku.app.audio

import com.kiku.app.controller.TapeAudioSource
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.audio.PcmTape
import java.util.concurrent.CancellationException

/**
 * The named transcription worker fits at most one new frame per poll, never on a capture thread.
 * Only committed PCM is shared with speech readers. The final pass and WAV reuse the same work
 * tape so neither random reads nor stopping a long meeting repeat the acoustic analysis.
 */
internal class LiveRoomRecovery(
    private val copies: AudioCopies,
    private val onFailure: () -> Unit,
    private val checkActive: () -> Unit = {}
) : LiveAudioInput {
    private val original = TapeAudioSource(copies.micTape)
    private val phone = TapeAudioSource(copies.phoneTape)
    private var speech: RoomSpeech? = RoomSpeech(original, phone, checkActive)
    private var work: PcmTape? = null
    private var written = 0L
    private var source: AudioSource? = null

    override val sampleCount: Long @Synchronized get() = source?.sampleCount ?: 0L

    @Synchronized override fun read(startSample: Long, count: Int): FloatArray =
        source?.read(startSample, count) ?: FloatArray(0)

    @Suppress("TooGenericExceptionCaught") // Optional recovery must not interrupt capture on storage failure.
    override fun update(terminal: Boolean): Boolean {
        val processor = speech ?: return terminal
        try {
            checkActive()
            val end = original.sampleCount
            // Even a poll with no new hop must not expose a truncated optional tape to the live cursor.
            check(end >= written && sampleCount == written)
            if (!terminal && !ready(end)) return false
            val clean = work ?: openWork()
            if (end > written) appendHop(processor, clean, end)
            if (!terminal || written < end) return false
            check(written > 0 && clean.sampleCount() == end)
            check(copies.directory.usableSpace > maxOf(end, phone.sampleCount) * 4 + LIVE_AUDIO_RESERVE)
            copies.publishRoom(checkActive, readMic = clean::read)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            synchronized(this) {
                source = original
                discardWork()
            }
            onFailure()
        }
        speech = null
        return terminal
    }

    private fun ready(end: Long): Boolean {
        val frameEnd = written + 2L * RoomSpeech.HOP
        if (end < frameEnd) return false
        // The two capture writes can straddle a poll. Allow up to 200 ms of skew, but never wait
        // for a missing phone stream or let a stalled stream hold the mic more than one second.
        val reference = phone.sampleCount
        return reference == 0L || reference >= frameEnd || end >= frameEnd + REFERENCE_GRACE
    }

    @Synchronized private fun openWork(): PcmTape = PcmTape(copies.temporaryMic()).also {
        work = it
        source = TapeAudioSource(it.file)
    }

    private fun appendHop(processor: RoomSpeech, clean: PcmTape, end: Long) {
        check(copies.directory.usableSpace > maxOf(end, phone.sampleCount) + LIVE_AUDIO_RESERVE)
        val count = minOf(end - written, RoomSpeech.HOP.toLong()).toInt()
        val block = processor.readPcm(written, count)
        check(block.size == count)
        checkActive()
        synchronized(this) {
            clean.append(block)
            written += count
        }
    }

    private fun discardWork() {
        work?.delete()
        work = null
    }

    @Synchronized override fun close() {
        speech = null
        source = null
        discardWork()
    }

    private companion object { const val REFERENCE_GRACE = 3_200 }
}
