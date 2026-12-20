package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.app.capture.CaptureState
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiscardRecordingTest {
    @get:Rule val folder = TemporaryFolder()
    private val store by lazy { SessionStore(folder.root) }
    private val current = SessionMeta("live", 100_000, phase = SessionPhase.RECORDING)
    private val saved = current.copy(phase = SessionPhase.DONE, endedAtMs = 103_000)

    @Test fun floatingDiscardOnlyAppliesToTheActiveSession() {
        val action = LiveSurfaceAction.Discard("live")
        val active = LiveSurfaceState(sessionId = "live", phase = SessionPhase.RECORDING)
        assertTrue(action.accepts(active))
        assertFalse(action.accepts(active.copy(sessionId = "next")))
        assertFalse(action.accepts(active.copy(phase = SessionPhase.STOPPING)))
    }

    @Test fun aConfirmationMustStillOwnTheRequestedLiveMicrophone() {
        val mic = CaptureState(sessionId = "live", phase = CapturePhase.RECORDING)
        val app = AppSnapshot(liveSessionId = "live", phase = SessionPhase.RECORDING)
        assertTrue(mayDiscardRecording("live", "live", app, mic))
        assertTrue(mayDiscardRecording("live", "live", app, mic.copy(phase = CapturePhase.PAUSED)))
        assertFalse(mayDiscardRecording("old", "live", app, mic))
        assertFalse(mayDiscardRecording("live", "other", app, mic))
        assertFalse(mayDiscardRecording("live", "live", app.copy(liveSessionId = "new"), mic))
        assertFalse(mayDiscardRecording("live", "live", app, mic.copy(sessionId = "other")))
        assertFalse(mayDiscardRecording("live", "live", app.copy(importingAudio = true), mic))
        assertFalse(mayDiscardRecording("live", "live", app.copy(phase = SessionPhase.STOPPING), mic))
        assertFalse(mayDiscardRecording("live", "live", app, mic.copy(phase = CapturePhase.FINISHED)))
    }

    @Test fun discardWaitsForLiveTeardownAndNeverReachesNotesOrQueue() = runBlocking {
        val turn = CaptureTurn(defer = false)
        val opened = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val worker = async {
            turn.process({
                try {
                    opened.complete(Unit)
                    awaitCancellation()
                } finally {
                    events += "close"
                }
            }, { events += if (turn.sealQueueForDiscard()) "trash" else "queued" })
        }
        opened.await()
        assertTrue(turn.discard())
        assertFalse(turn.discard())
        assertFalse(turn.defer())
        worker.await()
        assertEquals(listOf("close", "trash"), events)
    }

    @Test fun discardWhileWaitingForRecordOnlyAudioAlsoOverridesMidMeetingDeferral() = runBlocking {
        for (recordOnly in listOf(true, false)) {
            val turn = CaptureTurn(defer = recordOnly)
            if (!recordOnly) assertTrue(turn.defer())
            turn.process({ error("must not open speech") }, {
                assertTrue(turn.discard())
                assertTrue(turn.sealQueueForDiscard())
            })
            assertFalse(turn.discard())
        }
    }

    @Test fun aLateConfirmationCannotChangeEitherSavePath() = runBlocking {
        val live = CaptureTurn(defer = false)
        live.process({ live.seal(); assertFalse(live.discard()) }, { error("already saved") })
        val queued = CaptureTurn(defer = true)
        queued.process({ error("record only") }, { assertFalse(queued.sealQueueForDiscard()) })
        assertFalse(queued.discard())
    }

    @Test fun discardSurvivesRestartAndRestoreWithoutQueueingOrTouchingAnotherMeeting() {
        val other = saved.copy(id = "other")
        store.writeMeeting(other, "Meeting", null, emptyList())
        store.writeMeeting(current, "Meeting", null, emptyList())
        val line = Utterance("turn", current.id, Stream.ME, SpeakerLabel.You, "Ready", startMs = 0, endMs = 200)
        assertTrue(store.append(SessionEvent.Heard(line)))
        val tape = File(store.audioDirectory(current.id), "me.pcm")
        tape.parentFile?.mkdirs()
        val pcm = byteArrayOf(12, 9, 3, 4)
        tape.writeBytes(pcm)
        assertTrue(store.discardRecording(saved, current.id))
        val reopened = SessionStore(folder.root)
        assertTrue(recoverInterruptedMeetings(reopened) { false }.isEmpty())
        assertEquals(listOf(other.id), reopened.list().map { it.sessionId })
        assertFalse(tape.exists())
        assertFalse(reopened.jsonl(current.id).exists())
        val trash = SessionTrash(reopened)
        assertEquals(current.id, trash.list().single().sessionId)
        assertTrue(trash.restore(current.id))
        assertTrue(reopened.isActive(current.id))
        assertEquals(listOf(line), reopened.transcript(current.id))
        assertArrayEquals(pcm, tape.readBytes())
        assertFalse(DeferredSpeech(reopened.audioDirectory(current.id)).exists)
    }

    @Test fun wrongOwnerAndAlreadySavedMeetingsStayOutOfTrash() {
        store.writeMeeting(current, "Meeting", null, emptyList())
        assertFalse(store.discardRecording(saved, "new"))
        assertFalse(store.discardRecording(saved, null))
        store.writeMeeting(saved, "Meeting", null, emptyList())
        assertFalse(store.discardRecording(saved, current.id))
        assertTrue(store.isActive(current.id))
        assertTrue(SessionTrash(store).list().isEmpty())
    }
}
