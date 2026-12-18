package com.kiku.app.controller

import android.content.Intent
import android.net.Uri
import com.kiku.app.capture.CaptureEvent
import com.kiku.app.capture.CapturePhase
import com.kiku.app.capture.CaptureRequest
import com.kiku.app.capture.CaptureSink
import com.kiku.app.capture.CommitOutcome
import com.kiku.app.capture.PrepareOutcome
import com.kiku.app.capture.ProjectionGrant
import com.kiku.core.ResolvedCaptureScope
import com.kiku.core.SessionPhase
import com.kiku.core.Stream
import com.kiku.pipeline.session.SessionEvent
import kotlinx.coroutines.Job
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
    private var processing: Job? = null
    private var startedId: String? = null
    private val startedAt = AtomicLong()
    private val runtimes = SpeechRuntimes(env, providers)
    private val imports = AudioBatch(env, sessions, providers, assistance)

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
                if (capture.phase in setOf(CapturePhase.RECORDING, CapturePhase.PAUSED) &&
                    startedId != pending.sessionId) {
                    startedId = pending.sessionId
                    env.startVoiceReview(pending.sessionId)
                    env.capture.keepProcessing(pending.sessionId, true, "Refining the meeting")
                    env.update { it.copy(liveSessionId = pending.sessionId, phase = SessionPhase.RECORDING,
                        transcript = emptyList(), suggestions = emptyList(), document = null, error = null) }
                    processing = env.work("live-${pending.sessionId}") {
                        try {
                            LiveTranscriptionRun(env, sessions, providers, assistance)
                                .capture(pending, startedAt.get().takeIf { it > 0 } ?: System.currentTimeMillis())
                        } finally {
                            // Setup failures must stop a committed microphone even before the live loop exists.
                            if (env.capture.state.value.sessionId == pending.sessionId &&
                                env.capture.state.value.phase in setOf(CapturePhase.RECORDING, CapturePhase.PAUSED)) {
                                env.capture.stop()
                            }
                            env.capture.keepProcessing(pending.sessionId, false)
                            if (request?.sessionId == pending.sessionId) request = null
                            env.update { if (it.liveSessionId == pending.sessionId) it.copy(
                                liveSessionId = null, phase = SessionPhase.FAILED, provisional = "") else it }
                        }
                    }
                } else if (capture.phase == CapturePhase.FAILED && startedId != pending.sessionId) {
                    request = null
                    env.update { it.copy(phase = SessionPhase.IDLE, status = "Recording did not start") }
                }
            }
        }
    }

    fun prepare() {
        if (request != null || processing?.isActive == true) return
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
        val created = CaptureRequest(id, tier, sink = sink(id),
            outputRoot = env.store.audioDirectory(id).parentFile, captureScope = scope)
        request = created
        env.update { it.copy(status = "Preparing microphone", error = null) }
        when (val result = env.capture.prepare(created)) {
            is PrepareOutcome.Rejected -> { request = null; reject(result.error.message) }
            else -> Unit
        }
    }

    private fun prepareRefusal(): String? = when {
        env.snapshot.value.importingAudio -> "Wait for audio imports to finish before recording"
        env.enrolmentActive.get() -> "Finish speaker enrolment before starting a meeting"
        env.dictationActive.get() -> "Finish system dictation before starting a meeting"
        !env.snapshot.value.consentAccepted -> "Read and accept recording consent first"
        env.snapshot.value.notesProgress != null -> "Cancel or finish notes generation before recording"
        else -> runtimes.readiness()
    }

    fun commit(resultCode: Int, projectionData: Intent?) {
        if (request == null) prepare()
        if (request == null) return
        val grant = projectionData?.let { ProjectionGrant(resultCode, it) }
        when (val result = env.capture.commit(grant)) {
            is CommitOutcome.Rejected -> { env.capture.cancel(); request = null; reject(result.error.message) }
            else -> Unit
        }
    }

    fun cancel() {
        val pending = request ?: return
        if (startedId == pending.sessionId) { stop(); return }
        env.capture.cancel()
        request = null
        env.update { it.copy(status = "Ready", provisional = "") }
    }

    fun stop() {
        if (env.snapshot.value.importingAudio) {
            imports.cancel()
            return
        }
        if (request == null) return
        env.update { it.copy(phase = SessionPhase.STOPPING, status = "Finishing captured audio") }
        env.capture.stop()
    }

    fun pauseResume() {
        if (env.capture.state.value.paused) env.capture.resume() else env.capture.pause()
    }

    fun replay(id: String, language: MeetingLanguage?) {
        if (request != null || processing?.isCompleted == false) return reject("Finish the current recording first")
        imports.replay(id, language)
    }

    fun importAudio(files: List<Uri>, language: MeetingLanguage? = null) {
        if (request != null || processing?.isCompleted == false) return reject("Finish the current recording first")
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
