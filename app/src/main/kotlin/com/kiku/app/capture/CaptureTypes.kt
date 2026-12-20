package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.core.ResolvedCaptureScope
import com.kiku.core.Stream
import java.io.File

/** Immutable capture projection for the controller (ADR-0025's dock reads this, never the service). */
data class CaptureState(
    val phase: CapturePhase = CapturePhase.IDLE,
    val tier: CaptureTier = CaptureTier.MIC_ONLY,
    val sessionId: String? = null,
    val elapsedMs: Long = 0L,
    val paused: Boolean = false,
    val muted: Boolean = false,
    val micLevel: Float = 0f,
    val remoteLevel: Float = 0f,
    val micSilent: Boolean = false,
    val remoteSilent: Boolean = false,
    val micSilenced: Boolean = false,
    val remoteSilenced: Boolean = false,
    val notificationBlocked: Boolean = false,
    /** Total undelivered sink blocks across both streams, not missing audio on the PCM tapes. */
    val droppedBlocks: Long = 0L,
    val remoteStoppedReason: String? = null,
    /** Non-null when a remote stream ended on its own; the only recovery is stop and restart (ADR-0030). */
    val interruption: CaptureInterruption? = null,
    val error: CaptureError? = null,
    val notice: String? = null,
    val result: CaptureResult? = null
)

/** [STOPPING] is a flush, not a truncation: PCM is complete only after the muxer has run or failed. */
enum class CapturePhase { IDLE, PREPARED, RECORDING, PAUSED, STOPPING, FINISHED, FAILED }

/** Every failure names itself; the app never records silence because a tier quietly did not work (ADR-0003). */
enum class CaptureErrorCode {
    RECORD_AUDIO_PERMISSION,
    MIC_UNAVAILABLE,
    MIC_READ_FAILED,
    PROJECTION_REQUIRED,
    PROJECTION_DENIED,
    PROJECTION_ALREADY_USED,
    PROJECTION_STOPPED,
    CAPTURE_SCOPE_EMPTY,
    CAPTURE_SCOPE_UNAVAILABLE,
    CAPTURE_SCOPE_CHANGED,
    TIER_UNAVAILABLE,
    SHIZUKU_UNAVAILABLE,
    SHIZUKU_PERMISSION,
    SHIZUKU_DIED,
    OUTPUT_UNAVAILABLE,
    MUX_FAILED,
    SERVICE_UNAVAILABLE,
    INTERNAL
}

data class CaptureError(
    val code: CaptureErrorCode,
    val message: String,
    val stream: Stream? = null
)

/**
 * What the parent (controller/pipeline) receives from capture. The two streams are separate identities
 * (ADR-0002); [stream] says which one a chunk belongs to, and [startSample] is the common 16 kHz session index.
 *
 * Chunks arrive on named, bounded worker threads. ME and THEM may interleave, but each stream's chunks are in
 * order. The sink must not block for long — capture reports drops instead of growing without bound.
 */
interface CaptureSink {
    fun onSamples(stream: Stream, samples: FloatArray, startSample: Long)
    fun onEvent(event: CaptureEvent)
}

sealed interface CaptureEvent {
    data class Started(val sessionId: String, val tier: CaptureTier, val startedAtMs: Long) : CaptureEvent
    data object Paused : CaptureEvent
    data object Resumed : CaptureEvent
    data class Muted(val muted: Boolean) : CaptureEvent
    data class MicLost(val reason: String) : CaptureEvent
    data class RemoteStopped(val reason: String) : CaptureEvent
    data class StreamSilent(val stream: Stream, val silent: Boolean, val platformSilenced: Boolean) : CaptureEvent
    /** Cumulative dropped blocks for this stream's sink. Tape append precedes sink fanout. */
    data class Dropped(val stream: Stream, val blocks: Long) : CaptureEvent
    data class SinkFailed(val stream: Stream, val message: String) : CaptureEvent
    data class Finalized(val result: CaptureResult) : CaptureEvent
    data class Failed(val error: CaptureError) : CaptureEvent
}

/**
 * The capture outputs. Both PCM tapes are always kept: ADR-0004's final pass re-decodes the original per-stream
 * PCM at exact VAD spans after capture stops, and diarization reads the remote tape. [audioFile] is the AAC
 * container when the muxer succeeded; on failure [failureReason] is non-null and the tapes are the only audio.
 * `them` exists only for tiers with a remote stream.
 */
data class CaptureResult(
    val sessionId: String,
    val tier: CaptureTier,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long,
    val durationMs: Long,
    val micPcm: File?,
    val remotePcm: File?,
    val audioFile: File?,
    val failureReason: String?
)

/** One tap-down's request. [outputRoot] defaults are applied by the coordinator, never by the service. */
data class CaptureRequest(
    val sessionId: String,
    val tier: CaptureTier,
    val sink: CaptureSink? = null,
    val outputRoot: File? = null,
    val baseName: String = "meeting",
    /**
     * The packages and UIDs resolved by the visible activity at prepare (ADR-0030). The default keeps every
     * existing caller on the platform's all-eligible playback filter; a selected scope is frozen and verified
     * again before the playback source opens.
     */
    val captureScope: ResolvedCaptureScope = ResolvedCaptureScope.AllEligible,
    val microphoneInput: MicrophoneInput = MicrophoneInput.AUTOMATIC,
    val communicationEffects: Boolean = false,
    val noiseSuppression: Boolean = false,
    /** One prepare only. Never derive this from the input route, owner identity or saved preferences. */
    val personalMic: Boolean = false,
    val roomRecovery: Boolean = false,
    val deferSpeech: Boolean = false
)

sealed interface PrepareOutcome {
    /** The microphone is already open and writing pre-roll into the prepare directory. */
    data object Prepared : PrepareOutcome

    /** The service binder connected after the call; the request is queued and the state flow will follow. */
    data object Binding : PrepareOutcome

    data class Rejected(val error: CaptureError) : PrepareOutcome
}

sealed interface CommitOutcome {
    data object Committed : CommitOutcome
    data object Binding : CommitOutcome
    data class Rejected(val error: CaptureError) : CommitOutcome
}

data class TierAvailability(
    val tier: CaptureTier,
    val available: Boolean,
    val reason: String?
)

/** Builds the projection from the session's fields; kept out of the lifecycle class so that class stays small. */
internal fun captureState(
    phase: CapturePhase,
    tier: CaptureTier,
    sessionId: String,
    elapsedMs: Long,
    muted: Boolean,
    micLevel: Float,
    remoteLevel: Float,
    micSilent: Boolean,
    remoteSilent: Boolean,
    micSilenced: Boolean,
    remoteSilenced: Boolean,
    droppedBlocks: Long,
    remoteStoppedReason: String?,
    error: CaptureError?,
    result: CaptureResult?
): CaptureState = CaptureState(
    phase = phase,
    tier = tier,
    sessionId = sessionId,
    elapsedMs = elapsedMs,
    paused = phase == CapturePhase.PAUSED,
    muted = muted,
    micLevel = micLevel,
    remoteLevel = if (remoteStoppedReason == null) remoteLevel else 0f,
    micSilent = micSilent,
    remoteSilent = remoteSilent,
    micSilenced = micSilenced,
    remoteSilenced = remoteSilenced,
    droppedBlocks = droppedBlocks,
    remoteStoppedReason = remoteStoppedReason,
    interruption = CaptureInterruption.of(remoteStoppedReason),
    error = error,
    notice = remoteStoppedReason,
    result = result
)
