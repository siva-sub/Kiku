package com.kiku.app.ui.live

import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.commitSpeech
import com.kiku.app.controller.previewSpeech
import com.kiku.app.controller.showProgress
import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import com.kiku.pipeline.asr.SpeechProgress
import com.kiku.pipeline.asr.SpeechStage
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveDraftsTest {
    private val mic = SpeechProgress("s/me/0", 0, "", SpeechStage.FINALIZING)
    private val other = SpeechProgress("s/them/1600", 100, "", SpeechStage.CHECKING)

    @Test fun liveRowsUseBothInputsInFixedOrderRatherThanMirroringTheFloatingPreview() {
        val playing = AppSnapshot(captureTier = CaptureTier.PLAYBACK)
            .previewSpeech(Stream.THEM, other.id, "Speaking on the phone")
            .previewSpeech(Stream.ME, mic.id, "In this room")
        val revised = playing.previewSpeech(Stream.THEM, other.id, "Still speaking on the phone")
        for (snapshot in listOf(playing, revised)) {
            assertEquals(listOf("Microphone", "System audio"), snapshot.liveDrafts().map { it.stream?.inputLabel })
            assertEquals("In this room", snapshot.liveDrafts().first().text)
        }
        val checking = revised.showProgress(mic)
        assertEquals("Still speaking on the phone", checking.liveDrafts().single().text)
        assertEquals("System audio", checking.liveDrafts().single().stream?.inputLabel)
        assertEquals("Microphone", checking.pendingSpeech.single().stream?.inputLabel)
    }

    @Test fun aReplayKeepsItsSourcesAsOneVoiceIsCheckedButAnImportedFileIsNotSystemAudio() {
        val file = AppSnapshot(importingAudio = true, captureTier = CaptureTier.PLAYBACK)
            .previewSpeech(Stream.THEM, other.id, "From the file")
        assertEquals(null, file.liveDrafts().single().stream)
        val staged = file.copy(reprocessing = true).showProgress(mic.copy(stream = Stream.ME))
        assertEquals(Stream.THEM, staged.liveDrafts().single().stream)
    }

    @Test fun pendingAudioWithNoWordsShowsOnlyProgressAndDoesNotInventLatency() {
        val waiting = AppSnapshot().showProgress(mic).showProgress(other)
        assertEquals(true, waiting.liveDrafts().isEmpty())
        assertEquals("2 drafts pending · Live text may lag", waiting.speechBacklog)
        assertEquals(null, AppSnapshot().speechBacklog)
        assertEquals("Already listening", AppSnapshot(provisional = "Already listening").liveDrafts().single().text)
    }

    @Test fun fileProgressCountsSealedSegmentsNotRevisionsOrTheNewDraft() {
        val initial = AppSnapshot(importingAudio = true, reprocessing = true, finalProgress = 0.8)
        val queue = initial.showProgress(other).showProgress(mic)
            .showProgress(other.copy(stage = SpeechStage.SEPARATING))
            .previewSpeech(Stream.ME, "s/me/10000", "Next words")
        assertEquals("New transcript · 80% · 2 drafts pending", queue.fileProgressLabel())
        val one = queue.commitSpeech(emptyList(), "${other.id}/source-1/them/1600")
        assertEquals("New transcript · 80% · 1 draft pending", one.fileProgressLabel())
        assertEquals("New transcript · 80%", one.commitSpeech(emptyList(), mic.id).fileProgressLabel())
    }
}
