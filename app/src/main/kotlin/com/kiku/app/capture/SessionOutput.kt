// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.pipeline.audio.PcmTape
import java.io.File

/**
 * Turns the two aligned tapes into the session's audio. On success the m4a is the only file kept; on failure
 * the PCM is retained and the reason is reported, because an encoder bug must not cost the reader the meeting.
 */
internal class SessionOutput(
    private val sessionId: String,
    private val tier: CaptureTier,
    private val directory: File,
    private val baseName: String,
    private val finalizer: AudioFinalizer,
    private val clock: SessionTimebase,
    private val diagnostics: CaptureDiagnostics,
    private val wallClockMs: () -> Long
) {

    fun finalize(meTape: AlignedPcmTape?, remoteTape: AlignedPcmTape?, startedAtEpochMs: Long): CaptureResult {
        meTape?.flush()
        meTape?.close()
        remoteTape?.flush()
        remoteTape?.close()
        val meFile = File(directory, CaptureSession.ME_PCM)
        val themFile = File(directory, CaptureSession.THEM_PCM)
        val meSamples = meTape?.sampleCount() ?: 0L
        val themSamples = remoteTape?.sampleCount() ?: 0L
        val outcome = when {
            meSamples <= 0L && themSamples <= 0L -> MuxOutcome(null, "no audio captured")
            else -> runFinalizer(meFile, themFile, themSamples)
        }
        if (outcome.file != null) {
            // ADR-0004's final pass re-decodes the original stream PCM at exact VAD spans, so both tapes stay
            // until the controller's retention policy decides otherwise. Only the partial container is deleted.
            diagnostics.info("mux=OK file=${outcome.file.name} elapsed=${clock.elapsedMs() / 1000}s")
        } else if (meSamples > 0L || themSamples > 0L) {
            diagnostics.info("mux=FAILED reason=${outcome.failureReason}")
        }
        return CaptureResult(
            sessionId = sessionId,
            tier = tier,
            startedAtEpochMs = startedAtEpochMs,
            endedAtEpochMs = wallClockMs(),
            durationMs = clock.elapsedMs(),
            micPcm = if (meSamples > 0L) meFile else null,
            remotePcm = if (themSamples > 0L) themFile else null,
            audioFile = outcome.file,
            failureReason = outcome.failureReason
        )
    }

    fun cancelled(startedAtEpochMs: Long): CaptureResult = CaptureResult(
        sessionId = sessionId,
        tier = tier,
        startedAtEpochMs = startedAtEpochMs,
        endedAtEpochMs = wallClockMs(),
        durationMs = clock.elapsedMs(),
        micPcm = null,
        remotePcm = null,
        audioFile = null,
        failureReason = "cancelled"
    )

    private fun runFinalizer(meFile: File, themFile: File, themSamples: Long): MuxOutcome {
        val themTape = if (themSamples > 0L) PcmTape(themFile) else null
        return try {
            finalizer.finalizeAudio(PcmTape(meFile), themTape, File(directory, "$baseName.m4a"))
        } catch (failure: Exception) {
            MuxOutcome(null, failure.message ?: failure.javaClass.simpleName)
        }
    }
}
