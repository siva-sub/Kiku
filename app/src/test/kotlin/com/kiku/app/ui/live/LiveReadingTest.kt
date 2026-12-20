package com.kiku.app.ui.live

import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.commitSpeech
import com.kiku.app.controller.previewSpeech
import com.kiku.app.controller.reconcileSpeech
import com.kiku.app.controller.showProgress
import com.kiku.pipeline.asr.SpeechProgress
import com.kiku.pipeline.asr.SpeechStage
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveReadingTest {
    @Test fun revisingOneSourceDoesNotChangeTheOtherOrAppendAnExtraDraft() {
        val active = AppSnapshot().previewSpeech(Stream.ME, "s/me/0", "One")
            .previewSpeech(Stream.THEM, "s/them/0", "Two")
            .previewSpeech(Stream.ME, "s/me/0", "Revised")
        assertEquals(mapOf(Stream.ME to "Revised", Stream.THEM to "Two"),
            active.speechDrafts.mapValues { it.value.text })
        assertEquals(emptyList<Utterance>(), active.transcript)
        val next = active.previewSpeech(Stream.ME, "s/me/1", "New")
            .previewSpeech(Stream.ME, "s/me/0", "")
            .commitSpeech(emptyList(), "s/me/0/source-0/me/0")
        assertEquals("New", next.speechDrafts.getValue(Stream.ME).text)
        assertEquals("Two", next.speechDrafts.getValue(Stream.THEM).text)
    }

    @Test fun changingSessionOrClearingProvisionalSpeechForgetsBothSources() {
        val active = AppSnapshot(liveSessionId = "s").previewSpeech(Stream.ME, "s/me/0", "One")
            .previewSpeech(Stream.THEM, "s/them/0", "Two")
        assertEquals(active, active.reconcileSpeech("s"))
        val reset = active.copy(provisional = "").reconcileSpeech("s")
        val next = active.copy(liveSessionId = "other").reconcileSpeech("s")
        for (snapshot in listOf(reset, next)) {
            assertEquals(0, snapshot.speechDrafts.size)
            assertEquals(null, snapshot.provisionalId)
            assertEquals("", snapshot.provisional)
        }
    }

    @Test fun finishingPlaybackRestoresTheStillSpeakingMicrophone() {
        val active = AppSnapshot().previewSpeech(Stream.ME, "s/me/0", "Local draft")
            .previewSpeech(Stream.THEM, "s/them/0", "Playback draft")
        val remote = line("s/them/0/turn-1", 0)
        val committed = active.commitSpeech(listOf(remote), remote.id)
        assertEquals("Local draft", committed.provisional)
        assertEquals("s/me/0", committed.provisionalId)
        assertEquals(listOf(remote), committed.transcript)
        assertEquals("Local draft", active.previewSpeech(Stream.THEM, "s/them/0", "").provisional)
    }

    @Test fun sealingTheOlderDraftRetainsItsOwnWordsAndLeavesTheOtherDraftVisible() {
        val active = AppSnapshot().previewSpeech(Stream.ME, "s/me/0", "Local draft")
            .previewSpeech(Stream.THEM, "s/them/0", "Playback draft")
        val checking = active.showProgress(SpeechProgress("s/me/0", 0, "", SpeechStage.CHECKING))
        assertEquals("Local draft", checking.pendingSpeech.single().text)
        assertEquals("Playback draft", checking.provisional)
        assertEquals("", checking.previewSpeech(Stream.THEM, "s/them/0", "").provisional)
    }

    @Test fun overlapProgressFollowsOneSegmentWithoutSwallowingTheNextDraft() {
        val step = SpeechProgress("s/1", 900, "Wait", SpeechStage.CHECKING)
        val a = AppSnapshot().previewSpeech(Stream.THEM, "s/1", "Wait").showProgress(step)
        assertEquals("", a.provisional)
        val b = a.previewSpeech(Stream.THEM, "s/2", "Then").showProgress(step.copy(stage = SpeechStage.RETRYING))
        assertEquals(SpeechStage.RETRYING, b.pendingSpeech.single().stage)
        val c = b.commitSpeech(listOf(line("s/1/source-0/1", 900)), "s/1/source-0/1")
        assertEquals(emptyList<SpeechProgress>(), c.pendingSpeech)
        assertEquals("Then", c.provisional)
        assertEquals(emptyList<SpeechProgress>(), a.commitSpeech(emptyList(), "s/1/turn-2").pendingSpeech)
    }

    @Test fun concurrentRowsStaySeparateFromAdjacentSpeakerParagraphs() {
        val a = line("a", 0)
        val b = line("b", 900).copy(endMs = 2200)
        val c = line("c", 1600, SpeakerLabel.Remote(2))
        val d = line("d", 2500, SpeakerLabel.Remote(2))
        val blocks = liveBlocks(listOf(c, a, b, d, line("hidden", 200).copy(hiddenByUser = true)))
        assertEquals(listOf(listOf(a), listOf(b, c), listOf(d)), blocks.map { it.lines })
        assertEquals(listOf(false, true, false), blocks.map { it.concurrent })
    }
    private fun line(id: String, start: Long, label: SpeakerLabel = SpeakerLabel.Remote(1)) =
        Utterance(id, "s", Stream.THEM, label, "words $id", startMs = start, endMs = start + 900)

    @Test fun groupsConfirmedNeighborsButNeverGuessesAtBoundaries() {
        val a = line("a", 0)
        val b = line("b", 1_100)
        assertEquals(1, readingGroups(listOf(a, b)).size)
        val boundaries = listOf(b.copy(stream = Stream.ME), b.copy(speaker = SpeakerLabel.Remote(2)),
            b.copy(startMs = 500), line("b", 3_000), b.copy(sessionId = "another"))
        boundaries.forEach { assertEquals(2, readingGroups(listOf(a, it)).size) }
        for (speaker in listOf(SpeakerLabel.UncertainYou, SpeakerLabel.Unknown, SpeakerLabel.Them,
            SpeakerLabel.MicrophoneOther, SpeakerLabel.Overlap)) {
            assertEquals(2, readingGroups(listOf(a.copy(speaker = speaker), b.copy(speaker = speaker))).size)
        }
        val hidden = line("middle", 950).copy(hiddenByUser = true)
        assertEquals(listOf(listOf(a), listOf(b)), readingGroups(listOf(a, hidden, b)))
        assertEquals(listOf(listOf(a), listOf(b)), readingGroups(listOf(a, hidden.copy(
            hiddenByUser = false, droppedReason = "echo"), b)))
    }

    @Test fun laterTextAndAttributionReplaceTheTurnRatherThanAppending() {
        val a = line("a", 0)
        val b = line("b", 1_200)
        val revision = b.copy(cleaned = "Revised", correctedText = "My edit", speaker = SpeakerLabel.Local(1))
        assertEquals(listOf(listOf(a), listOf(revision)), readingGroups(listOf(a, b, revision)))
        assertEquals(listOf(listOf(a)), readingGroups(listOf(a, b, b.copy(hiddenByUser = true))))
        assertEquals(listOf(4, 3), readingGroups((0..6).map { line("$it", it * 1_000L) }).map { it.size })
    }

    @Test fun confidenceCueDoesNotSplitAWordOrASurrogatePair() {
        assertEquals(4, stableBoundary("The four", "The forty sea"))
        assertEquals(0, stableBoundary("fifteen", "fifty"))
        assertEquals(0, stableBoundary("😊 later", "😅 soon"))
        assertEquals(2, stableBoundary("你好三", "你好四"))
        assertEquals(0, stableBoundary("", "Hello"))
    }

    @Test fun delayedTurnsAndBlankOtherStreamCannotEraseANewerDraft() {
        val state = AppSnapshot().previewSpeech(Stream.ME, "s/me/9", "fourteen")
            .previewSpeech(Stream.ME, "s/me/9", "four").previewSpeech(Stream.THEM, "s/them/10", "")
        assertEquals("four", state.provisional)
        val late = line("s/me/3", 0)
        val current = line("s/me/9/source-0", 1_000)
        val after = state.commitSpeech(listOf(late), late.id)
        assertEquals("four", after.provisional)
        assertEquals("", after.commitSpeech(listOf(late, current), current.id).provisional)
        assertEquals("", state.previewSpeech(Stream.ME, "s/me/9", "").provisional)
    }
}
