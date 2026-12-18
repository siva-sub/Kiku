// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import java.io.File

/** Callbacks from the stream layer to the session state machine. */
internal interface CaptureStreamEvents {
    fun onChunk(stream: Stream, samples: ShortArray, atSample: Long, peak: Float)
    fun onSilence(stream: Stream, silent: Boolean, platformSilenced: Boolean)
    fun onMicFailure(failure: Throwable)
    fun onRemoteFailure(failure: Throwable)
    fun onPlatformStop(reason: String)
    fun onDropped(stream: Stream, blocks: Long)
    fun onSinkFailure(stream: Stream, failure: Throwable)
}

/**
 * Owns the platform-facing half of a capture session: the two sources, their readers, the aligned tapes and the
 * bounded fanout. [CaptureSession] owns the state machine, which keeps both classes small and keeps the
 * Android-free half unit testable with fake sources.
 */
internal class CaptureStreams(
    private val directory: File,
    private val meSource: PcmSource,
    private val remoteFactory: (() -> PcmSource)?,
    private val clock: SessionTimebase,
    private val diagnostics: CaptureDiagnostics,
    private val sink: CaptureSink?,
    private val events: CaptureStreamEvents
) {

    var meTape: AlignedPcmTape? = null
        private set
    var remoteTape: AlignedPcmTape? = null
        private set

    private var meReader: PcmStreamReader? = null
    private var remoteReader: PcmStreamReader? = null
    private var remoteSource: PcmSource? = null
    private var dispatcher: SampleDispatcher? = null

    fun openMicrophone() {
        val tape = AlignedPcmTape(File(directory, CaptureSession.ME_PCM)).also { it.open() }
        meTape = tape
        val fanout = SampleDispatcher(
            onSamples = { stream, samples, start -> sink?.onSamples(stream, samples, start) },
            onDropped = events::onDropped,
            onFailure = events::onSinkFailure
        )
        dispatcher = fanout
        fanout.start()
        meSource.open()
        meReader = reader(meSource, tape).also { it.start() }
    }

    fun openRemote(tier: CaptureTier) {
        val factory = remoteFactory
            ?: throw CaptureSourceException(CaptureErrorCode.TIER_UNAVAILABLE, "${tier.name} needs a remote source")
        val source = factory()
        source.onPlatformStop = events::onPlatformStop
        val tape = AlignedPcmTape(File(directory, CaptureSession.THEM_PCM)).also { it.open() }
        try {
            source.open()
            remoteSource = source
            remoteTape = tape
            remoteReader = reader(source, tape).also { it.start() }
        } catch (failure: Exception) {
            runCatching { source.close() }
            runCatching { tape.close() }
            throw failure
        }
    }

    fun startMicrophone() {
        meReader?.start()
    }

    fun startRemote() {
        remoteReader?.start()
    }

    fun stopMicrophone() {
        meReader?.stop()
    }

    fun pauseRemote() {
        remoteReader?.stop()
    }

    fun stopRemote() {
        pauseRemote()
        remoteReader = null
        runCatching { remoteSource?.close() }
        remoteSource = null
    }

    fun stopAll() {
        stopMicrophone()
        stopRemote()
        dispatcher?.stop()
        dispatcher = null
        meReader = null
    }

    fun closeSources() {
        runCatching { meSource.close() }
        runCatching { remoteSource?.close() }
        remoteSource = null
    }

    fun closeTapes() {
        runCatching { meTape?.close() }
        runCatching { remoteTape?.close() }
    }

    fun delete() {
        directory.deleteRecursively()
    }

    /** Stops both readers and removes the stream resources; every abandoned-session path uses this order. */
    fun dispose() {
        stopAll()
        closeSources()
        closeTapes()
        delete()
    }

    private fun reader(source: PcmSource, tape: AlignedPcmTape): PcmStreamReader = PcmStreamReader(
        source = source,
        clock = clock,
        tape = tape,
        onChunk = { stream, samples, atSample, peak ->
            dispatcher?.offer(stream, samples, atSample)
            events.onChunk(stream, samples, atSample, peak)
        },
        onRms = diagnostics::rms,
        onSilence = events::onSilence,
        onFailure = { stream, failure ->
            if (stream == Stream.ME) events.onMicFailure(failure) else events.onRemoteFailure(failure)
        },
        onTiming = diagnostics::info
    )
}
