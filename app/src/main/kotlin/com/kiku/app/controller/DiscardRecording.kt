package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.app.capture.CaptureResult
import com.kiku.app.capture.CaptureState
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import java.io.IOException
import java.nio.file.Files

/** An old confirmation cannot stop a new microphone, an import, or a save already in progress. */
internal fun mayDiscardRecording(expected: String, request: String, app: AppSnapshot, capture: CaptureState): Boolean =
    expected.isNotBlank() && request == expected && !app.importingAudio &&
        mayStopCapture(expected, app.liveSessionId, app.phase) && capture.sessionId == expected &&
        (capture.phase == CapturePhase.RECORDING || capture.phase == CapturePhase.PAUSED)

/**
 * Called on the recording IO worker only after the service and speech workers have closed. Finish the
 * journal before moving it, so an explicit Restore is playable and never looks like an interrupted job.
 * Keep the store lock across both steps: neither search nor recovery should see a newly saved meeting.
 */
internal fun SessionStore.discardRecording(saved: SessionMeta, liveId: String?): Boolean = synchronized(this) {
    val id = saved.id
    if (id != liveId || saved.phase != SessionPhase.DONE || saved.endedAtMs == null) return@synchronized false
    if (metadata(id)?.phase != SessionPhase.RECORDING) return@synchronized false
    val directory = audioDirectory(id)
    if (directory.canonicalFile != directory.absoluteFile || Files.isSymbolicLink(jsonl(id).toPath())) {
        return@synchronized false
    }
    val lines = transcript(id)
    if (!append(SessionEvent.Phase(id, System.currentTimeMillis(), SessionPhase.DONE, "Recording stopped"))) {
        return@synchronized false
    }
    writeMeeting(saved, "Meeting", null, lines)
    SessionTrash(this).move(id)
}

/** Discard is a recoverable move, never a recursive deletion or a normal save with automatic notes. */
internal suspend fun AppEnvironment.finishDiscard(meta: SessionMeta, result: CaptureResult?, sessions: SessionActions) {
    val id = meta.id
    voiceOffers.clear()
    val moved = try {
        sessions.flushMyNotes(id)
        result != null && result.sessionId == id && store.discardRecording(meta.copy(
            startedAtMs = result.startedAtEpochMs, endedAtMs = result.endedAtEpochMs, phase = SessionPhase.DONE
        ), snapshot.value.liveSessionId)
    } catch (_: IOException) {
        false
    } catch (_: IllegalStateException) {
        false
    }
    update { current ->
        if (current.liveSessionId != id) return@update current
        val next = if (moved) current.hideMeeting(id, trashed = true) else current
        next.copy(liveSessionId = null, phase = if (moved) SessionPhase.IDLE else SessionPhase.FAILED,
            elapsedMs = 0, paused = false, muted = false, micLevel = 0f, remoteLevel = 0f,
            speechQueued = false, canQueueSpeech = false, finalProgress = null, transcript = emptyList(),
            provisional = "", suggestions = emptyList(), queryMessage = null, promptStatus = null, lastDecoder = null,
            status = if (moved) "Recording moved to Trash · restore it from Sessions" else "Recording stopped",
            error = if (moved) null else "Could not confirm the move to Trash. Check Sessions and Trash.",
            navigation = AppNavigation(System.nanoTime(), AppDestination.NOW))
    }
    sessions.refresh()
}
