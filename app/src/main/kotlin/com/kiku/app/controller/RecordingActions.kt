package com.kiku.app.controller

import android.content.Intent
import android.net.Uri
import com.kiku.app.audio.AudioVersion
import com.kiku.app.capture.CaptureEvent
import com.kiku.app.capture.CapturePhase
import com.kiku.app.capture.CaptureRequest
import com.kiku.app.capture.CaptureSink
import com.kiku.app.capture.CommitOutcome
import com.kiku.app.capture.MicrophoneInput
import com.kiku.app.capture.PrepareOutcome
import com.kiku.app.capture.ProjectionGrant
import com.kiku.core.CaptureTier
import com.kiku.core.ResolvedCaptureScope
import com.kiku.core.SessionPhase
import com.kiku.core.Stream
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** The visible activity's recording actions; no constructor or background detector can acquire the microphone. */
internal class RecordingActions(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val providers: ProviderActions,
    private val assistance: IntelligenceActions,
    private val captureSettings: CaptureSettingsActions
) {
    @Volatile private var request: CaptureRequest? = null
    private var committedId: String? = null
    private var turn: CaptureTurn? = null
    private var startedId: String? = null
    private val startedAt = AtomicLong()
    private val runtimes = SpeechRuntimes(env, providers)
    private val imports = AudioBatch(env, sessions, providers, assistance)

    val pendingTier: CaptureTier?
        get() = uncommitted?.tier
    private val uncommitted: CaptureRequest?
        get() = request?.takeUnless { it.sessionId == startedId || it.sessionId == committedId }
    val pendingId: String? get() = uncommitted?.sessionId

    init {
        env.scope.launch {
            env.capture.state.collect { capture ->
                if (env.enrolmentActive.get()) return@collect
                val pending = request ?: return@collect
                if (capture.sessionId != pending.sessionId) return@collect
                env.update { current -> current.copy(elapsedMs = capture.elapsedMs, paused = capture.paused,
                    muted = capture.muted, micLevel = capture.micLevel, remoteLevel = capture.remoteLevel,
                    error = capture.error?.message ?: current.error,
                    status = capture.notice ?: current.status) }
                if (startedId == pending.sessionId) {
                    if (capture.phase == CapturePhase.STOPPING || capture.result != null) stopping(pending.sessionId)
                } else if (needsWorker(capture.phase, capture.result != null)) {
                    begin(pending, stopped = capture.result != null)
                } else if (capture.phase == CapturePhase.FAILED || capture.phase == CapturePhase.FINISHED) {
                    request = null
                    env.update { it.copy(phase = SessionPhase.IDLE, status = "Recording did not start") }
                }
            }
        }
    }

    private fun begin(pending: CaptureRequest, stopped: Boolean) {
        val id = pending.sessionId
        startedId = id
        val local = env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE
        val work = CaptureTurn(pending.deferSpeech)
        turn = work
        val start = startedAt.get().takeIf { it > 0 } ?: System.currentTimeMillis()
        env.startVoiceReview(id)
        env.capture.keepProcessing(id, true, "Finishing the meeting")
        env.update { it.copy(liveSessionId = id, transcript = emptyList(), suggestions = emptyList(),
            phase = if (stopped) SessionPhase.STOPPING else SessionPhase.RECORDING,
            lastDecoder = null, promptStatus = null,
            document = null, error = null, finalProgress = null, speechQueued = work.deferred,
            canQueueSpeech = local && !work.deferred) }
        env.work("live-$id") {
            try {
                work.process(
                    live = { LiveTranscriptionRun(env, sessions, providers, assistance, work).capture(pending, start) },
                    queued = { env.saveQueuedRecording(pending, start, sessions, work) }
                )
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) { release(id) }
            }
        }
    }

    private fun release(id: String) {
        val capture = env.capture.state.value
        if (capture.sessionId == id && capture.phase in setOf(CapturePhase.RECORDING, CapturePhase.PAUSED)) {
            env.capture.stop()
        }
        env.capture.keepProcessing(id, false)
        if (request?.sessionId == id) request = null
        env.update { if (it.liveSessionId == id) it.copy(liveSessionId = null, phase = SessionPhase.FAILED,
            provisional = "", canQueueSpeech = false, speechQueued = false) else it }
    }

    fun queueSpeech() {
        val state = env.snapshot.value
        if (!state.canQueueSpeech || startedId != state.liveSessionId || turn?.defer() != true) return
        state.liveSessionId?.let { env.gateway.revokeSearch(it) }
        env.update { if (it.liveSessionId == state.liveSessionId) it.copy(canQueueSpeech = false,
            speechQueued = true, status = "Pausing speech processing") else it }
    }

    fun prepare(personalMic: Boolean) {
        if (occupied()) return reject("A recording is already starting or finishing")
        val state = env.snapshot.value
        prepareRefusal()?.let { return reject(it) }
        val tier = env.snapshot.value.captureTier
        val availability = env.capture.availability(tier)
        if (!availability.available) return reject(availability.reason ?: "This capture tier is unavailable")
        val id = UUID.randomUUID().toString()
        startedAt.set(0L)
        val scope = when (val decision = captureSettings.frozenScope(tier)) {
            is CaptureScopeDecision.Use -> decision.scope
            is CaptureScopeDecision.Rejected -> return reject(decision.error.message)
            CaptureScopeDecision.NotApplicable -> ResolvedCaptureScope.AllEligible
        }
        val settings = captureSettings.state.value
        val created = CaptureRequest(id, tier, sink = sink(id),
            outputRoot = env.store.audioDirectory(id).parentFile, captureScope = scope,
            microphoneInput = MicrophoneInput.load(env.preferences), personalMic = personalMic,
            noiseSuppression = settings.noiseSuppression, communicationEffects = settings.communicationEffects)
            .forMeeting(env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE,
                state.roomRecovery, state.recordOnly)
        request = created
        env.update { it.copy(status = "Preparing microphone", error = null) }
        when (val result = env.capture.prepare(created)) {
            is PrepareOutcome.Rejected -> { request = null; reject(result.error.message) }
            else -> assistance.yieldAutoNotes()
        }
    }

    // A durable result may still be awaiting optional notes. Its old hold is session-scoped.
    private fun occupied(): Boolean {
        val previous = request ?: return false
        val state = env.snapshot.value
        return previous.sessionId != startedId || state.liveSessionId != null || state.phase != SessionPhase.DONE
    }

    private fun prepareRefusal(): String? = when {
        env.snapshot.value.importingAudio -> "Wait for audio imports to finish before recording"
        env.enrolmentActive.get() -> "Finish speaker enrolment before starting a meeting"
        env.dictationActive.get() -> "Finish system dictation before starting a meeting"
        !env.snapshot.value.consentAccepted -> "Read and accept recording consent first"
        env.snapshot.value.recordOnly -> null
        env.snapshot.value.notesProgress != null && !assistance.autoNotesRunning ->
            "Pause notes on Now or select Record only"
        else -> runtimes.readiness()
    }

    fun commit(resultCode: Int, projectionData: Intent?) {
        // A late consent result must not prepare a new session after a refusal, failure or cancellation.
        val pending = uncommitted ?: return
        if (env.snapshot.value.modelChecks.runningPackId != null) {
            cancel()
            return reject("Finish the model check before recording")
        }
        committedId = pending.sessionId
        val grant = projectionData?.let { ProjectionGrant(resultCode, it) }
        when (val result = env.capture.commit(grant)) {
            is CommitOutcome.Rejected -> { env.capture.cancel(); request = null; reject(result.error.message) }
            else -> Unit
        }
    }

    fun cancel() {
        if (uncommitted == null) return
        env.capture.cancel()
        request = null
        env.update { it.copy(status = "Ready", provisional = "") }
    }

    fun stop() {
        if (env.snapshot.value.importingAudio) {
            imports.cancel()
            return
        }
        val id = request?.sessionId ?: return
        if (stopping(id)) env.capture.stop()
    }

    fun discard(expectedId: String) {
        val id = request?.sessionId ?: return
        if (!mayDiscardRecording(expectedId, id, env.snapshot.value, env.capture.state.value)) return
        if (turn?.discard() != true) return
        stopping(id)
        env.capture.stop()
        providers.revoke(id)
    }

    private fun stopping(id: String): Boolean {
        val state = env.snapshot.value
        if (!mayStopCapture(id, state.liveSessionId, state.phase)) return false
        env.gateway.revokeSearch(id)
        env.gateway.revokeVoyage(id)
        val message = if (turn?.discarded == true) "Moving recording to Trash" else "Finishing captured audio"
        env.update { if (mayStopCapture(id, it.liveSessionId, it.phase)) it.copy(
            phase = SessionPhase.STOPPING, canQueueSpeech = it.canQueueSpeech && turn?.discarded != true,
            status = message) else it }
        return true
    }

    fun pauseResume() {
        if (env.capture.state.value.paused) env.capture.resume() else env.capture.pause()
    }

    fun processQueued(id: String) {
        if (occupied()) return reject("Finish the current recording first")
        if (id !in env.snapshot.value.queuedMeetings) return reject("This meeting is not queued")
        assistance.yieldAutoNotes()
        imports.replay(id, null, null, queued = true)
    }

    fun removeQueued(id: String) {
        if (id !in env.snapshot.value.queuedMeetings || env.snapshot.value.liveSessionId != null) return
        env.work("remove-queued") {
            synchronized(env.store) {
                if (env.store.isActive(id)) DeferredSpeech(env.store.audioDirectory(id)).clear()
            }
            sessions.refresh()
        }
    }

    fun replay(id: String, language: MeetingLanguage?, audio: AudioVersion?) {
        if (occupied()) return reject("Finish the current recording first")
        imports.replay(id, language, audio)
    }

    fun importAudio(files: List<Uri>, language: MeetingLanguage? = null) {
        if (occupied()) return reject("Finish the current recording first")
        imports.offer(files, language)
    }

    private fun sink(id: String): CaptureSink = object : CaptureSink {
        // The tape is canonical. No PCM is queued again in the controller or on the Compose thread.
        override fun onSamples(stream: Stream, samples: FloatArray, startSample: Long) = Unit
        override fun onEvent(event: CaptureEvent) {
            if (event is CaptureEvent.Started) startedAt.set(event.startedAtMs)
            val detail = when (event) {
                is CaptureEvent.MicLost -> "Microphone lost: ${event.reason}"
                is CaptureEvent.RemoteStopped -> "Remote audio stopped: ${event.reason}"
                is CaptureEvent.Dropped -> "${event.stream} live sink missed ${event.blocks} blocks after tape write"
                is CaptureEvent.SinkFailed -> "${event.stream} capture sink failed: ${event.message}"
                else -> null
            }
            if (detail != null) env.work("capture-event") {
                env.store.append(SessionEvent.Phase(id, System.currentTimeMillis(), SessionPhase.RECORDING, detail))
                env.update { it.copy(error = detail) }
            }
        }
    }

    private fun reject(message: String) { env.update { it.copy(error = message, status = "Not recording") } }
}
