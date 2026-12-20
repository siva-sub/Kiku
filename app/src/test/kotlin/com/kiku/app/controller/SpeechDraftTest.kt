package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.SpeechProgress
import com.kiku.pipeline.asr.SpeechStage
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechDraftTest {
    private val mic = SpeechProgress("s/me/0", 0, "", SpeechStage.FINALIZING)
    private val other = SpeechProgress("s/them/1600", 100, "", SpeechStage.CHECKING)

    @Test fun anExactReplayPrefixDoesNotHideWholeWordsWhileTheOtherChannelIsSpeaking() {
        val first = AppSnapshot().previewSpeech(Stream.ME, mic.id, "Will the shipment arrive on Friday")
            .previewSpeech(Stream.THEM, other.id, "I can check")
        val replay = first.previewSpeech(Stream.ME, mic.id, "Will the shipment")
        assertEquals(first.speechDrafts, replay.speechDrafts)
        assertEquals("I can check", replay.provisional)
        val changed = replay.previewSpeech(Stream.ME, mic.id, "Will it arrive today")
        assertEquals("Will it arrive today", changed.provisional)
        assertEquals("I can check", changed.speechDrafts[Stream.THEM]?.text)
    }

    @Test fun aSealedPrefixKeepsTheDraftTailThroughChecksUntilTheActualFinalReplacesIt() {
        val text = "发票明天能发给我吗"
        val step = mic.copy(text = "发票明天")
        val checking = AppSnapshot().previewSpeech(Stream.ME, mic.id, text)
            .showProgress(step).showProgress(step.copy(stage = SpeechStage.CHECKING))
        assertEquals(text, checking.pendingSpeech.single().text)
        assertEquals(SpeechStage.CHECKING, checking.pendingSpeech.single().stage)
        val final = Utterance(mic.id, "s", Stream.ME, SpeakerLabel.Unknown, "发票明天", startMs = 0, endMs = 900)
        val done = checking.commitSpeech(listOf(final), mic.id)
        assertEquals(emptyList<SpeechProgress>(), done.pendingSpeech)
        assertEquals(listOf(final), done.transcript)
    }

    @Test fun aLateProgressOrPreviewCannotReopenACommittedTurnOverTheNextDraft() {
        for (suffix in listOf("", "/source-1/me/0", "/turn-1")) {
            val final = Utterance(mic.id + suffix, "s", Stream.ME, SpeakerLabel.Unknown, "Earlier",
                startMs = 0, endMs = 800)
            val next = AppSnapshot().showProgress(mic).commitSpeech(listOf(final), final.id)
                .previewSpeech(Stream.ME, "s/me/16000", "Next caller")
                .previewSpeech(Stream.THEM, other.id, "Reply")
            assertEquals(next.speechDrafts, next.previewSpeech(Stream.ME, mic.id, "Earlier").speechDrafts)
            assertEquals(emptyList<SpeechProgress>(), next.showProgress(mic.copy(text = "Earlier")).pendingSpeech)
        }
    }

    @Test fun shorterWordCorrectionsAndDiscardsAreNotMistakenForAnEndpointReplay() {
        val speech = AppSnapshot().previewSpeech(Stream.ME, mic.id, "Take fourteen seats")
            .previewSpeech(Stream.ME, mic.id, "Take four")
        assertEquals("Take four", speech.provisional)
        val discarded = speech.previewSpeech(Stream.ME, mic.id, "")
        assertEquals("", discarded.provisional)
        assertEquals(emptyList<SpeechProgress>(), discarded.pendingSpeech)
    }

    @Test fun aSplitPublishesBothVoicesTogetherWithoutHidingPendingWordsOrDuplicatingTheFirstLine() {
        val staged = AppSnapshot().previewSpeech(Stream.ME, mic.id, "Can we go now wait for me")
            .showProgress(mic).previewSpeech(Stream.THEM, other.id, "On the phone")
            .previewSpeech(Stream.ME, "s/me/32000", "Next")
        val first = Utterance("${mic.id}/source-0/me/0", "s", Stream.ME, SpeakerLabel.Local(1),
            "Can we go now", startMs = 0, endMs = 950)
        val second = first.copy(id = "${mic.id}/source-1/me/8000", speaker = SpeakerLabel.Local(2),
            text = "Wait for me", startMs = 500, endMs = 1600)
        val assembling = staged.commitSpeech(listOf(first), first.id, lastForSpan = false)
        assertEquals(staged.pendingSpeech, assembling.pendingSpeech)
        assertEquals(emptyList<Utterance>(), assembling.transcript)
        val complete = assembling.commitSpeech(listOf(first, second), second.id)
        assertEquals(listOf(first, second), complete.transcript)
        assertEquals(emptyList<SpeechProgress>(), complete.pendingSpeech)
        assertEquals(staged.speechDrafts, complete.speechDrafts)
    }

    @Test fun aProviderTurnWithNoSeparateProgressKeepsItsDraftUntilTheLastTimedRow() {
        val staged = AppSnapshot().previewSpeech(Stream.THEM, other.id, "All done see you soon")
        val first = Utterance(other.id, "s", Stream.THEM, SpeakerLabel.Remote(1), "All done",
            startMs = 100, endMs = 700)
        val last = first.copy(id = "${other.id}/turn-1", speaker = SpeakerLabel.Remote(2),
            text = "See you soon", startMs = 700, endMs = 1300)
        val assembling = staged.commitSpeech(listOf(first), first.id, lastForSpan = false)
        assertEquals("All done see you soon", assembling.provisional)
        val complete = assembling.commitSpeech(listOf(first, last), last.id)
        assertEquals("", complete.provisional)
        assertEquals(listOf(first, last), complete.transcript)
    }

    @Test fun anEmptyPendingRowStillTracksTheSpanWhileItsFirstReadableResultCanAppear() {
        val staged = AppSnapshot().showProgress(mic).previewSpeech(Stream.THEM, other.id, "Reply")
        val first = Utterance("${mic.id}/turn-0", "s", Stream.ME, SpeakerLabel.Unknown, "Can we go?",
            startMs = 0, endMs = 600)
        val last = first.copy(id = "${mic.id}/turn-1", text = "Yes", startMs = 600, endMs = 1200)
        val partial = staged.commitSpeech(listOf(first), first.id, lastForSpan = false)
        assertEquals(listOf(first), partial.transcript)
        assertEquals(listOf(mic), partial.pendingSpeech)
        val complete = partial.commitSpeech(listOf(first, last), last.id)
        assertEquals(emptyList<SpeechProgress>(), complete.pendingSpeech)
        assertEquals("Reply", complete.provisional)
    }

    @Test fun pausingSpeechClearsOnlyDraftsEvenIfAFinalCheckWasInFlight() {
        val line = Utterance("kept", "s", Stream.ME, SpeakerLabel.Unknown, "Earlier", startMs = 0, endMs = 100)
        val active = AppSnapshot(liveSessionId = "s", transcript = listOf(line))
            .previewSpeech(Stream.ME, mic.id, "Room voice").showProgress(other)
        val paused = active.copy(speechQueued = true).reconcileSpeech("s")
        assertEquals("", paused.provisional)
        assertEquals(0, paused.speechDrafts.size)
        assertEquals(0, paused.pendingSpeech.size)
        assertEquals(listOf(line), paused.transcript)
        assertEquals(paused, paused.showProgress(other).reconcileSpeech("s"))
    }

    @Test fun theSourceFollowsItsOwnSealedWordsAcrossAnOverlapRetry() {
        val queued = AppSnapshot().previewSpeech(Stream.ME, mic.id, "This room")
            .previewSpeech(Stream.THEM, other.id, "On the phone")
            .showProgress(other).showProgress(mic).showProgress(other.copy(stage = SpeechStage.RETRYING))
        assertEquals(listOf(Stream.ME, Stream.THEM), queued.pendingSpeech.map { it.stream })
        assertEquals(listOf("This room", "On the phone"), queued.pendingSpeech.map { it.text })
        assertEquals("", queued.provisional)
    }

    @Test fun aLatePreviewCannotReopenASealedTurnOrOverwriteEitherNewVoice() {
        val first = AppSnapshot().previewSpeech(Stream.ME, mic.id, "First thought").showProgress(mic)
            .previewSpeech(Stream.ME, "s/me/16000", "Second thought")
            .previewSpeech(Stream.THEM, other.id, "An interruption")
        val late = first.previewSpeech(Stream.ME, mic.id, "First")
        assertEquals(first.speechDrafts, late.speechDrafts)
        assertEquals("An interruption", late.provisional)
        assertEquals("First thought", late.pendingSpeech.single().text)
    }

    @Test fun firstWordsForAnEmptySealedTurnStayWithItThroughOverlapChecks() {
        val active = AppSnapshot().showProgress(mic).previewSpeech(Stream.ME, "s/me/16000", "Next words")
        val checking = active.previewSpeech(Stream.ME, mic.id, "Earlier words")
            .showProgress(mic.copy(stage = SpeechStage.SEPARATING))
        assertEquals("Earlier words", checking.pendingSpeech.single().text)
        assertEquals(Stream.ME, checking.pendingSpeech.single().stream)
        assertEquals("Next words", checking.provisional)
        assertEquals(active.speechDrafts, checking.speechDrafts)
    }

    @Test fun committingASplitPairLeavesTheOtherQueueEntryAndTheNextDraftAlone() {
        val queued = AppSnapshot(liveSessionId = "s").showProgress(other).showProgress(mic)
            .previewSpeech(Stream.THEM, "s/them/32000", "On the phone")
        val pair = listOf(0, 1).map { index ->
            Utterance("${mic.id}/source-$index/me/0", "s", Stream.ME, SpeakerLabel.Local(index + 1),
                "Room voice $index", startMs = 0, endMs = 900)
        }
        val done = queued.commitSpeech(pair, pair.first().id).commitSpeech(pair, pair.last().id)
        assertEquals(listOf(other), done.pendingSpeech)
        assertEquals(pair, done.transcript)
        assertEquals("On the phone", done.provisional)
        val reset = done.copy(liveSessionId = "next").reconcileSpeech("s")
        assertEquals(emptyList<SpeechProgress>(), reset.pendingSpeech)
        assertEquals("", reset.provisional)
    }
}
