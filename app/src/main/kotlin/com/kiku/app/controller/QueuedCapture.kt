package com.kiku.app.controller

import com.kiku.app.audio.AudioCopies
import com.kiku.app.audio.AudioVersion
import com.kiku.app.audio.cleanSavedAudio
import com.kiku.app.capture.CaptureRequest
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.pipeline.session.SessionEvent
import java.io.File
import java.io.IOException

/** Always finish the same microphone session, independent of whether speech was ever loaded. */
internal suspend fun AppEnvironment.saveQueuedRecording(
    request: CaptureRequest, started: Long, sessions: SessionActions, turn: CaptureTurn
) {
    val id = request.sessionId
    val directory = store.audioDirectory(id)
    val meta = SessionMeta(id, started, captureTier = request.tier, phase = SessionPhase.RECORDING)
    if (store.metadata(id) == null) store.writeMeeting(meta, "Meeting", null, emptyList())
    if (request.deferSpeech) try {
        AudioCopies(File(directory, "${request.baseName}.m4a")).recordSettings(request.communicationEffects, false)
    } catch (_: IOException) {
        update { it.copy(error = "Could not save microphone processing settings") }
    }
    update { if (turn.discarded) it else it.copy(speechQueued = true, canQueueSpeech = false,
        finalProgress = null, status = "AI paused · process this recording later from Now") }
    val result = capture.awaitFinished()?.takeIf { it.sessionId == id }
    if (turn.sealQueueForDiscard()) {
        finishDiscard(meta, result, sessions)
        return
    }
    val done = result != null && (result.micPcm != null || result.remotePcm != null)
    val phase = if (done) SessionPhase.DONE else SessionPhase.FAILED
    val message = if (done) "Recording saved · queued for on-device transcription" else "No complete audio saved"
    val lines = store.transcript(id)
    if (done) DeferredSpeech(directory).queue(request.roomRecovery && result?.remotePcm != null)
    val saved = meta.copy(phase = phase, startedAtMs = result?.startedAtEpochMs ?: started,
        endedAtMs = result?.endedAtEpochMs ?: System.currentTimeMillis())
    check(store.append(SessionEvent.Phase(id, System.currentTimeMillis(), phase, message)))
    store.writeMeeting(saved, "Meeting", null, lines)
    voiceOffers.clear()
    update { it.copy(phase = phase, liveSessionId = null, transcript = lines, paused = false, muted = false,
        speechQueued = false, micLevel = 0f, remoteLevel = 0f, status = message,
        navigation = AppNavigation(System.nanoTime(), AppDestination.NOW)) }
    sessions.refresh()
}

/** Revalidate on IO; play the original tapes unless this meeting explicitly requested recovery. */
internal suspend fun AppEnvironment.queuedAudio(id: String, playback: File): AudioVersion {
    check(store.isActive(id)) { "This meeting is no longer active" }
    val selected = DeferredSpeech(store.audioDirectory(id)).requested()
    if (selected == AudioVersion.ROOM) {
        withModelStage(ModelStage.AUDIO) {
            cleanSavedAudio(context, playback, selected) { percent ->
                update { it.copy(status = "Recovering room speech · $percent%") }
            }
        }
    }
    return selected
}
