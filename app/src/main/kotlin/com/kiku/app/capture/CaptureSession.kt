// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import java.io.File

/**
 * Owns one capture session's lifecycle: prepare (microphone warm, writing pre-roll), commit (remote tier joins,
 * the session becomes visible), pause/resume, mute, stop (flush and finalize).
 *
 * No Android types live here on purpose: the platform sources, the AAC finalizer and the clock are injected, so
 * this orchestration — which is where "did we lose audio?" is decided — is unit tested on the JVM.
 */
class CaptureSession(
    private val sessionId: String,
    private val tier: CaptureTier,
    directory: File,
    baseName: String,
    meSource: PcmSource,
    remoteFactory: (() -> PcmSource)?,
    finalizer: AudioFinalizer,
    private val clock: SessionTimebase,
    private val diagnostics: CaptureDiagnostics,
    private val sink: CaptureSink?,
    private val onState: (CaptureState) -> Unit,
    private val wallClockMs: () -> Long
) : CaptureStreamEvents {

    private val lock = Any()
    private var phase = CapturePhase.IDLE
    private var error: CaptureError? = null
    private var muted = false
    private var result: CaptureResult? = null
    private var startedAtEpochMs = 0L
    private var remoteStoppedReason: String? = null
    private var micSilent = false
    private var remoteSilent = false
    private var micSilenced = false
    private var remoteSilenced = false
    private var micLevel = 0f
    private var remoteLevel = 0f
    private var lastLevelPublishMs = -1L
    private val sinkDrops = mutableMapOf<Stream, Long>()
    private val output = SessionOutput(sessionId, tier, directory, baseName, finalizer, clock, diagnostics, wallClockMs)
    private val streams = CaptureStreams(directory, meSource, remoteFactory, clock, diagnostics, sink, this)
    private val audio = CaptureAudioControl(streams, clock)
    fun state(): CaptureState = synchronized(lock) { snapshotLocked() }
    fun elapsedMs(): Long = clock.elapsedMs()

    /** Opens the microphone and starts writing pre-roll. Cancel deletes this directory; no session is visible. */
    fun open(): CaptureError? {
        synchronized(lock) { phase = CapturePhase.PREPARED }
        return try {
            clock.start()
            startedAtEpochMs = wallClockMs()
            streams.openMicrophone()
            diagnostics.info("session=PREPARED tier=${tier.name} id=$sessionId")
            diagnostics.info("mic=STARTED source=VOICE_COMMUNICATION aec=platform")
            publish()
            null
        } catch (failure: Exception) {
            failAndCleanUp(CaptureErrors.from(failure, Stream.ME))
        }
    }

    /**
     * Joins the remote tier requested by [tier]. A projection grant is consumed by the injected factory; a
     * failure here is returned, never hidden as a mic-only session.
     */
    fun commit(): CaptureError? {
        val current = phase()
        if (current != CapturePhase.PREPARED) return CaptureErrors.internal("commit in phase $current")
        if (tier != CaptureTier.MIC_ONLY) {
            try {
                streams.openRemote(tier)
                diagnostics.info("remote=STARTED tier=${tier.name}")
            } catch (failure: Exception) {
                return failAndCleanUp(CaptureErrors.from(failure, Stream.THEM))
            }
        }
        synchronized(lock) { phase = CapturePhase.RECORDING }
        event(CaptureEvent.Started(sessionId, tier, startedAtEpochMs))
        publish()
        return null
    }

    fun pause() {
        if (!setPhase(from = CapturePhase.RECORDING, to = CapturePhase.PAUSED)) return
        audio.pause()
        event(CaptureEvent.Paused)
        publish()
    }
    /** Resumes the microphone only; a platform-stopped remote stays interrupted and is never reattached. */
    fun resume() {
        if (!setPhase(from = CapturePhase.PAUSED, to = CapturePhase.RECORDING)) return
        clock.resume()
        val mutedNow = synchronized(lock) {
            error = null
            muted
        }
        audio.startMicrophone(mutedNow)?.let { failure ->
            onMicFailure(failure)
            return
        }
        if (remoteStoppedReason == null && tier != CaptureTier.MIC_ONLY) {
            try {
                streams.startRemote()
            } catch (failure: Exception) {
                onRemoteFailure(failure)
            }
        }
        event(CaptureEvent.Resumed)
        publish()
    }

    /** Mute stops the microphone itself, so a private remark is not written to the tape. THEM keeps recording. */
    fun setMuted(value: Boolean) {
        val phaseNow = synchronized(lock) {
            if (phase != CapturePhase.RECORDING && phase != CapturePhase.PAUSED) return
            if (muted == value) return
            muted = value
            phase
        }
        if (value) {
            audio.mute()
        } else if (phaseNow == CapturePhase.RECORDING) {
            audio.startMicrophone(muted = false)?.let { failure ->
                onMicFailure(failure)
                return
            }
        }
        event(CaptureEvent.Muted(value))
        publish()
    }

    /**
     * Flushes both streams and finalizes the audio. PCM is retained when the muxer fails; the result says so.
     * Returns null when there was nothing committed (stop on a prepared, cancelled session).
     */
    fun stop(): CaptureResult? {
        synchronized(lock) {
            when (phase) {
                CapturePhase.IDLE -> return null
                CapturePhase.PREPARED -> {
                    cancel()
                    return null
                }
                CapturePhase.STOPPING, CapturePhase.FINISHED, CapturePhase.FAILED -> return result
                else -> phase = CapturePhase.STOPPING
            }
        }
        streams.stopAll()
        clock.stop()
        streams.closeSources()
        val finished = output.finalize(streams.meTape, streams.remoteTape, startedAtEpochMs)
        synchronized(lock) {
            result = finished
            phase = if (error != null) CapturePhase.FAILED else CapturePhase.FINISHED
        }
        diagnostics.info("session=STOPPED id=$sessionId elapsed=${finished.durationMs / 1000}s")
        event(CaptureEvent.Finalized(finished))
        publish()
        return finished
    }
    /** Abandon: stop every source, remove the prepare directory, write nothing. A finished/failed result stays. */
    fun cancel() {
        val current = phase()
        if (current !in CANCELLABLE_PHASES) return
        if (!setPhase(from = current, to = CapturePhase.IDLE)) return
        clock.stop()
        streams.dispose()
        synchronized(lock) { result = null }
        publish()
    }

    override fun onChunk(stream: Stream, samples: ShortArray, atSample: Long, peak: Float) {
        val publishNow = synchronized(lock) {
            if (stream == Stream.ME) micLevel = peak else remoteLevel = peak
            val elapsed = clock.elapsedMs()
            if (elapsed - lastLevelPublishMs < LEVEL_INTERVAL_MS) return
            lastLevelPublishMs = elapsed
            true
        }
        if (publishNow) publish()
    }

    override fun onSilence(stream: Stream, silent: Boolean, platformSilenced: Boolean) {
        synchronized(lock) {
            if (stream == Stream.ME) {
                micSilent = silent
                micSilenced = platformSilenced
            } else {
                remoteSilent = silent
                remoteSilenced = platformSilenced
            }
        }
        diagnostics.silence(stream, silent, platformSilenced)
        event(CaptureEvent.StreamSilent(stream, silent, platformSilenced))
        publish()
    }

    override fun onMicFailure(failure: Throwable) {
        val mapped = CaptureErrors.from(failure, Stream.ME)
        val beforeCommit = synchronized(lock) {
            val target = when (phase) {
                CapturePhase.RECORDING -> CapturePhase.PAUSED
                CapturePhase.PREPARED -> CapturePhase.STOPPING
                else -> return
            }
            phase = target
            error = mapped
            target == CapturePhase.STOPPING
        }
        if (beforeCommit) {
            streams.stopMicrophone(); streams.stopRemote()
            clock.stop()
            streams.dispose()
            // open() may publish concurrently. FAILED is observable only after pre-roll has been removed.
            synchronized(lock) { phase = CapturePhase.FAILED }
        } else {
            // A recoverable read failure is a pause: a stopped clock cannot be restarted by resume().
            audio.failRecoverably()
        }
        diagnostics.error(mapped)
        event(CaptureEvent.MicLost(mapped.message))
        publish()
    }

    override fun onRemoteFailure(failure: Throwable) {
        stopRemote(CaptureErrors.from(failure, Stream.THEM).message)
    }

    override fun onPlatformStop(reason: String) {
        stopRemote(reason)
    }
    override fun onDropped(stream: Stream, blocks: Long) {
        synchronized(lock) {
            if (blocks <= (sinkDrops[stream] ?: 0L)) return
            sinkDrops[stream] = blocks
        }
        diagnostics.info("dropped=${stream.name} blocks=$blocks")
        event(CaptureEvent.Dropped(stream, blocks))
        publish()
    }

    override fun onSinkFailure(stream: Stream, failure: Throwable) {
        val message = failure.message ?: failure.javaClass.simpleName
        diagnostics.info("sink=FAILED stream=${stream.name} reason=$message")
        event(CaptureEvent.SinkFailed(stream, message))
    }

    private fun stopRemote(reason: String) {
        synchronized(lock) {
            if (remoteStoppedReason != null) return
            if (phase != CapturePhase.RECORDING && phase != CapturePhase.PAUSED) return
            remoteStoppedReason = reason
        }
        streams.stopRemote()
        diagnostics.remoteStopped(Stream.THEM, reason)
        event(CaptureEvent.RemoteStopped(reason))
        publish()
    }

    private fun failAndCleanUp(captureError: CaptureError): CaptureError {
        synchronized(lock) {
            error = captureError
            phase = CapturePhase.FAILED
        }
        streams.dispose()
        clock.stop()
        diagnostics.error(captureError)
        event(CaptureEvent.Failed(captureError))
        publish()
        return captureError
    }

    private fun phase(): CapturePhase = synchronized(lock) { phase }

    private fun setPhase(from: CapturePhase, to: CapturePhase): Boolean = synchronized(lock) {
        if (phase != from) return false
        phase = to
        true
    }

    private fun event(captureEvent: CaptureEvent) = runCatching { sink?.onEvent(captureEvent) }

    private fun publish() = onState(state())

    private fun snapshotLocked(): CaptureState = captureState(
        phase, tier, sessionId, clock.elapsedMs(), muted, micLevel, remoteLevel, micSilent, remoteSilent,
        micSilenced, remoteSilenced, sinkDrops.values.sum(), remoteStoppedReason, error, result
    )

    companion object {
        const val ME_PCM = "me.pcm"
        const val THEM_PCM = "them.pcm"
        private const val LEVEL_INTERVAL_MS = 100L
        private val CANCELLABLE_PHASES = setOf(CapturePhase.PREPARED, CapturePhase.RECORDING, CapturePhase.PAUSED)
    }
}
