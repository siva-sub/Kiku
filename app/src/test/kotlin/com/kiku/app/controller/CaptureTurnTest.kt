package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.core.SessionPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureTurnTest {
    @Test fun onlyTheCurrentMicrophoneCanStop() {
        assertTrue(mayStopCapture("a", "a", SessionPhase.RECORDING))
        assertFalse(mayStopCapture("a", "b", SessionPhase.RECORDING))
        assertFalse(mayStopCapture("a", null, SessionPhase.DONE))
        for (phase in SessionPhase.entries - SessionPhase.RECORDING) {
            assertFalse(mayStopCapture("a", "a", phase))
        }
    }

    @Test fun immediateStopBeforeFirstCollectorTickStillCommitsTheTapes() {
        assertTrue(needsWorker(CapturePhase.FINISHED, saved = true))
        assertTrue(needsWorker(CapturePhase.FAILED, saved = true))
        assertTrue(needsWorker(CapturePhase.PAUSED, saved = false))
        assertFalse(needsWorker(CapturePhase.FAILED, saved = false))
        assertFalse(needsWorker(CapturePhase.IDLE, saved = false))
        assertFalse(needsWorker(CapturePhase.PREPARED, saved = false))
    }

    @Test fun pausedBeforeStartSkipsEveryLiveModel() = runBlocking {
        val turn = CaptureTurn(defer = true)
        var saved = 0
        turn.process({ error("no live load") }, { saved++ })
        assertEquals(1, saved)
        assertFalse(turn.defer())
    }

    @Test fun pausingWaitsForDecoderCloseWithoutCancellingTheAudioOwner() = runBlocking {
        val turn = CaptureTurn(defer = false)
        val opened = CompletableDeferred<Unit>()
        val finishClose = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val work = async {
            turn.process({
                try {
                    opened.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { finishClose.await() }
                    order += "closed"
                }
            }, { order += "queued" })
        }
        opened.await()
        assertTrue(turn.defer())
        assertFalse(turn.defer())
        assertFalse(work.isCompleted)
        finishClose.complete(Unit)
        work.await()
        assertEquals(listOf("closed", "queued"), order)
    }

    @Test fun latePauseCannotRequeueAPublishedTranscript() = runBlocking {
        val turn = CaptureTurn(defer = false)
        turn.process({
            turn.seal()
            assertFalse(turn.defer())
        }, { error("already saved") })
        assertFalse(turn.defer())
    }
}
