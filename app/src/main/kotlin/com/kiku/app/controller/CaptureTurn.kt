package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.core.SessionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope

/** A late notification, release or drag must not send the previous result back to STOPPING. */
internal fun mayStopCapture(request: String, current: String?, phase: SessionPhase): Boolean =
    current == request && phase == SessionPhase.RECORDING

/** StateFlow may conflate RECORDING with FINISHED on a rapid notification stop. */
internal fun needsWorker(phase: CapturePhase, saved: Boolean): Boolean =
    phase == CapturePhase.RECORDING || phase == CapturePhase.PAUSED || saved

/**
 * Own the decoder separately from the microphone. A pause cancels only inference; keep capture
 * and the service hold alive through close, durable save and queue registration. Once the result
 * commits, a late pause must never replace it or remove its notes.
 */
internal class CaptureTurn(defer: Boolean) {
    @Volatile var deferred = defer
        private set
    @Volatile var discarded = false
        private set
    private var sealed = false
    private var decoder: Job? = null

    @Synchronized fun defer(): Boolean {
        if (sealed || deferred) return false
        deferred = true
        decoder?.cancel()
        return true
    }

    /** Drain through the same audio-only path, even if Pause AI already cancelled the decoder. */
    @Synchronized fun discard(): Boolean {
        if (sealed || discarded) return false
        discarded = true
        deferred = true
        decoder?.cancel()
        return true
    }

    /** Freeze the choice only once the service has closed the audio files. */
    @Synchronized fun sealQueueForDiscard(): Boolean {
        check(deferred && !sealed)
        sealed = true
        return discarded
    }

    @Synchronized fun seal() {
        if (deferred) throw CancellationException("Speech queued")
        sealed = true
    }

    suspend fun process(live: suspend () -> Unit, queued: suspend () -> Unit) = supervisorScope {
        val child = async(start = CoroutineStart.LAZY) { live() }
        synchronized(this@CaptureTurn) {
            if (deferred) child.cancel() else decoder = child
        }
        try {
            child.await()
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!deferred) throw cancelled
        } finally {
            synchronized(this@CaptureTurn) {
                if (!deferred) sealed = true
                decoder = null
            }
        }
        if (deferred) queued()
    }
}
