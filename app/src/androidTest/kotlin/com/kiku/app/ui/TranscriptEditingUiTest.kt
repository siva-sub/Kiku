package com.kiku.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.pipeline.audio.Mixdown
import com.kiku.pipeline.audio.PcmTape
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranscriptEditingUiTest {
    @Test fun selectionStartsAtChosenLineAndRangeRemovalIsOneUndo() {
        openRosterMeeting(TestData.documentWithRoster())
        compose.onNodeWithTag("turn-actions-u1", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("turn-action-select").performScrollTo().performClick()
        compose.onNodeWithTag("transcript-row-u1").assertIsSelected()
        compose.onNodeWithTag("transcript-row-u3").performClick()
        compose.onNodeWithTag("transcript-select-range").performClick()
        compose.onNodeWithTag("transcript-selected-count").assertTextContains("3 selected")
        compose.onNodeWithTag("transcript-batch-remove").performClick()
        compose.onNodeWithTag("remove-turn-confirm").performClick()
        compose.onNodeWithTag("transcript-row-u2").assertDoesNotExist()
        compose.onNodeWithTag("undo-meeting-edit").performClick()
        compose.onNodeWithTag("transcript-row-u2").assertExists()
    }

    @Test fun selectAllClearsAndFindDoesNotEditWords() {
        val document = TestData.documentWithRoster()
        openRosterMeeting(document)
        compose.onNodeWithTag("transcript-select-mode").performClick()
        compose.onNodeWithTag("transcript-select-all").performClick()
        compose.onNodeWithTag("transcript-row-u2").assertIsSelected()
        compose.onNodeWithTag("transcript-select-all").performClick()
        compose.onNodeWithTag("transcript-selected-count").assertTextContains("0 selected")
        compose.onNodeWithTag("transcript-cancel-selection").performClick()
        compose.onNodeWithTag("transcript-find").performClick()
        compose.onNodeWithTag("transcript-find-query").performTextInput(document.transcript[1].displayText)
        compose.onNodeWithTag("transcript-row-u2").assertIsSelected()
        compose.onNodeWithTag("edit-turn-input").assertDoesNotExist()
    }

    @Test
    fun tappingAnOverlapOpensOnlyTheChosenRowAndShowsTheOtherVoice() {
        val document = TestData.documentWithRoster()
        val lines = document.transcript.map { if (it.id == "u2") it.copy(startMs = 1600) else it }
        openRosterMeeting(document.copy(transcript = lines))
        compose.onNodeWithTag("turn-overlap-u2", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("edit-turn-input").assertExists()
        compose.onNodeWithTag("overlap-lane-u1").assertExists()
        compose.onNodeWithTag("timing-overlap").assertExists()
        compose.onNodeWithTag("edit-turn-cancel").performClick()
        compose.onNodeWithTag("turn-overlap-u2", useUnmergedTree = true).assertExists()
    }


    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tappingWordsSeeksToTheTurnStartWithoutPlayingOrEditing() {
        val audio = eightSecondRecording()
        try {
            val document = TestData.documentWithRoster().copy(audioFile = audio)
            openRosterMeeting(document)
            val turn = document.transcript[1]
            compose.onNodeWithText(turn.displayText, useUnmergedTree = true)
                .performScrollTo().performTouchInput { click() }

            compose.onNodeWithTag("edit-turn-input").assertDoesNotExist()
            compose.onNodeWithTag("turn-actions-sheet").assertDoesNotExist()
            compose.onNodeWithTag("session-play-pause").assertTextContains("Play")
            val row = compose.onNodeWithTag("transcript-row-${turn.id}").assertIsSelected().fetchSemanticsNode()
            assertEquals("Seek to this turn", row.config[SemanticsActions.OnClick].label)
            assertEquals("Edit text", row.config[SemanticsActions.OnLongClick].label)
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
                .assertRangeInfoEquals(ProgressBarRangeInfo(turn.startMs / 8_000f, 0f..1f))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun tappingOneOfTwoSimultaneousTurnsKeepsThatTurnSelectedUntilPlaybackMovesOn() {
        val audio = eightSecondRecording()
        try {
            val document = TestData.documentWithRoster()
            val turns = document.transcript.map {
                if (it.id == "u1") it.copy(startMs = 3_000, endMs = 5_000) else it
            }
            openRosterMeeting(document.copy(audioFile = audio, transcript = turns))
            compose.onNodeWithTag("transcript-row-u1").performClick().assertIsSelected()
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
                .performSemanticsAction(SemanticsActions.SetProgress) { it(0.8f) }
            compose.onNodeWithTag("session-transcript").performScrollToIndex(0)
            compose.onNodeWithTag("transcript-row-u1").assertIsNotSelected()
        } finally {
            audio.delete()
        }
    }

    @Test
    fun jumpingBackToTheCurrentTurnAfterScrollingDoesNotRewindAudio() {
        val audio = eightSecondRecording()
        try {
            val turns = List(16) { i ->
                TestData.line("u$i", "Turn $i", i * 500L).copy(endMs = (i + 1) * 500L)
            }
            openRosterMeeting(TestData.document().copy(audioFile = audio, transcript = turns))
            val scrubber = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            val midwayThroughTurn = 4_250f / 8_000f
            scrubber.performSemanticsAction(SemanticsActions.SetProgress) { it(midwayThroughTurn) }
            compose.onNodeWithTag("session-transcript").performTouchInput { swipeUp() }
            compose.onNodeWithTag("session-jump-to-line").assertIsDisplayed().performClick()
            compose.onNodeWithTag("transcript-row-u8").assertIsDisplayed()
            scrubber.assertRangeInfoEquals(ProgressBarRangeInfo(midwayThroughTurn, 0f..1f))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun activatingATurnWithoutAudioSelectsItWithoutEditing() {
        openRosterMeeting()
        compose.onNodeWithTag("transcript-row-u2").performSemanticsAction(SemanticsActions.OnClick).assertIsSelected()
        compose.onNodeWithTag("edit-turn-input").assertDoesNotExist()
        compose.onNodeWithTag("session-play-pause").assertDoesNotExist()
        compose.onNodeWithText("No audio saved for playback.").assertIsDisplayed()
    }

    @Test
    fun editOriginalChangeSpeakerRemoveAndUndoRedoUseTheRealCallbacks() {
        val controller = openRosterMeeting()
        compose.onNodeWithTag("turn-actions-u1", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("turn-action-edit").performClick()
        compose.onNodeWithTag("edit-turn-input").performTextReplacement("Corrected pricing intro")
        compose.onNodeWithTag("edit-turn-save").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("editTranscriptTurn:${TestData.SESSION_ID}:u1:Corrected pricing intro"))
        compose.onNodeWithText("edited").assertExists()

        compose.onNodeWithTag("turn-actions-u1", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("turn-action-original").performClick()
        compose.onNodeWithText("Let us start with the pricing deck.").assertExists()
        compose.onNodeWithText("Close").performClick()

        compose.onNodeWithTag("turn-actions-u1", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("turn-action-change-speaker").performClick()
        compose.onNodeWithTag("assign-target-participant-2").performScrollTo().performClick()
        org.junit.Assert.assertTrue(controller.actions.contains(
            "reassignMeetingSpeaker:${TestData.SESSION_ID}:selected:u1:participant-2"
        ))

        compose.onNodeWithTag("turn-actions-u1", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("turn-action-remove").performClick()
        compose.onNodeWithTag("remove-turn-dialog").assertIsDisplayed()
        compose.onNodeWithTag("remove-turn-confirm").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("removeTranscriptTurn:${TestData.SESSION_ID}:u1"))
        compose.onNodeWithTag("transcript-row-u1").assertDoesNotExist()

        compose.onNodeWithTag("undo-meeting-edit").assertIsDisplayed().performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("undoMeetingEdit:${TestData.SESSION_ID}"))
        compose.onNodeWithTag("transcript-row-u1").assertIsDisplayed()
        compose.onNodeWithTag("redo-meeting-edit").assertIsDisplayed().performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("redoMeetingEdit:${TestData.SESSION_ID}"))
        compose.onNodeWithTag("transcript-row-u1").assertDoesNotExist()
    }

    @Test
    fun batchAssignOffersSelectedAndWholeSpeakerScopesAndUnknownTarget() {
        val controller = openRosterMeeting()
        compose.onNodeWithTag("transcript-select-mode").performClick()
        compose.onNodeWithTag("transcript-row-u1").performClick()
        compose.onNodeWithTag("transcript-row-u3").performClick()
        compose.onNodeWithText("2 selected").assertExists()
        compose.onNodeWithTag("transcript-batch-assign").performClick()

        compose.onNodeWithText("Selected turns (2)").assertExists()
        compose.onNodeWithText("All 2 turns from Ana in this meeting").assertExists()
        compose.onNodeWithTag("assign-scope-speaker").performScrollTo().performClick()
        compose.onNodeWithTag("assign-target-participant-2").performScrollTo().performClick()
        org.junit.Assert.assertTrue(controller.actions.any { it.startsWith(
            "reassignMeetingSpeaker:${TestData.SESSION_ID}:speaker:participant:participant-1:participant-2"
        ) })
        compose.onNodeWithTag("transcript-select-mode").assertIsDisplayed()

        compose.onNodeWithTag("transcript-select-mode").performClick()
        compose.onNodeWithTag("transcript-row-u2").performClick()
        compose.onNodeWithTag("transcript-batch-assign").performClick()
        compose.onNodeWithTag("assign-target-unknown").performScrollTo().performClick()
        org.junit.Assert.assertTrue(controller.actions.any { it.startsWith(
            "reassignMeetingSpeaker:${TestData.SESSION_ID}:selected:u2:"
        ) })
    }

    @Test
    fun assignNewParticipantCreatesAndAssignsTheScopeInOneAction() {
        val controller = openRosterMeeting()
        compose.onNodeWithTag("transcript-select-mode").performClick()
        compose.onNodeWithTag("transcript-row-u1").performClick()
        compose.onNodeWithTag("transcript-batch-assign").performClick()
        compose.onNodeWithTag("assign-create-participant").performScrollTo().performClick()
        compose.onNodeWithTag("assign-new-name").performTextInput("Cara")
        compose.onNodeWithTag("assign-new-confirm").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains(
            "assignNewMeetingParticipant:${TestData.SESSION_ID}:Cara:selected:u1:"
        ))
    }

    private fun eightSecondRecording(): File {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val audio = File.createTempFile("transcript-", ".wav", cache)
        val samples = ShortArray(8 * PcmTape.SAMPLE_RATE_HZ) { ((it % 80 - 40) * 100).toShort() }
        Mixdown.writeWav(audio, samples, channels = 1)
        return audio
    }

    @Test
    fun manualTurnRejectsTimesPastKnownAudioAndMarksTheTurnAdded() {
        val audio = eightSecondRecording()
        try {
            val controller = openRosterMeeting(TestData.documentWithRoster().copy(audioFile = audio))
            compose.onNodeWithTag("transcript-add-turn").performClick()
            compose.onNodeWithTag("waveform-track").assertIsDisplayed()
            compose.onNodeWithTag("manual-turn-confirm").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithTag("manual-turn-text").performScrollTo().performTextInput("A missed point")
            compose.onNodeWithTag("manual-turn-end").performScrollTo().performSemanticsAction(
                SemanticsActions.SetProgress) { it(99_000f) }
            compose.onNodeWithText("0:08.0").assertExists()
            compose.onNodeWithTag("manual-turn-start").performSemanticsAction(
                SemanticsActions.SetProgress) { it(5_000f) }
            compose.onNodeWithTag("manual-turn-end").performSemanticsAction(
                SemanticsActions.SetProgress) { it(6_000f) }
            compose.onNodeWithTag("manual-turn-confirm").performScrollTo().performClick()
            org.junit.Assert.assertTrue(controller.actions.contains(
                "addTranscriptTurn:${TestData.SESSION_ID}:A missed point:5000:6000:"
            ))
            compose.onNodeWithText("A missed point").assertExists()
            compose.onNodeWithText("added").assertExists()
            compose.onNodeWithText("manual").assertExists()
        } finally {
            audio.delete()
        }
    }

    @Test
    fun adjustingAnExistingTurnShowsNeighborsAndOnlyChangesTimingAfterSave() {
        val controller = openRosterMeeting()
        compose.onNodeWithTag("transcript-row-u2").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithTag("edit-turn-input").performTextReplacement("The floor is forty seats.")
        compose.onNodeWithTag("edit-turn-timing").performClick()
        compose.onNodeWithTag("turn-actions-sheet").assertDoesNotExist()
        compose.onNodeWithTag("edit-turn-input").assertExists()
        compose.onNodeWithTag("timing-previous").assertExists()
        compose.onNodeWithTag("timing-next").assertExists()
        compose.onNodeWithTag("edit-turn-save").assertIsDisplayed()
        compose.onNodeWithTag("waveform-track").performScrollTo().performTouchInput {
            swipeLeft(startX = width * .31f, endX = width * .10f)
        }
        compose.onNodeWithTag("timing-overlap").assertExists()
        compose.onNodeWithTag("manual-turn-start").performSemanticsAction(SemanticsActions.SetProgress) { it(1800f) }
        compose.onNodeWithTag("end-later").performScrollTo().performClick()
        org.junit.Assert.assertTrue(controller.actions.none { it.startsWith("retimeTranscriptTurn:") })
        compose.onNodeWithTag("edit-turn-save").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains(
            "retimeTranscriptTurn:${TestData.SESSION_ID}:u2:1800:5100"
        ))
        compose.onNodeWithTag("edit-turn-input").assertDoesNotExist()
        compose.onNodeWithText("The floor is forty seats.").assertExists()
        compose.onNodeWithTag("undo-meeting-edit").performClick()
    }

    @Test
    fun waveformIsLocalAndCancellable() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val audio = File.createTempFile("edit-turn-", ".wav", cache)
        try {
            val samples = ShortArray(8 * PcmTape.SAMPLE_RATE_HZ) { i ->
                val seconds = i.toDouble() / PcmTape.SAMPLE_RATE_HZ
                val burst = (1 + kotlin.math.sin(5.2 * seconds)) * (1 + kotlin.math.cos(21.0 * seconds))
                (kotlin.math.sin(i * 0.14) * (500 + 7000 * burst)).toInt().toShort()
            }
            Mixdown.writeWav(audio, samples, channels = 1)
            val controller = openRosterMeeting(TestData.documentWithRoster().copy(audioFile = audio))
            compose.onNodeWithTag("turn-actions-u2", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("turn-action-timing").performClick()
            compose.waitUntil(6_000) {
                compose.onAllNodesWithTag("timing-waveform-ready", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("end-later").performClick()
            if (InstrumentationRegistry.getArguments().getString("kiku.visual") == "1") {
                val bitmap = compose.onNodeWithTag("session-transcript").captureToImage().asAndroidBitmap()
                File(cache, "geometry-timing.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            compose.onNodeWithTag("edit-turn-cancel").performClick()
            compose.onNodeWithTag("edit-turn-discard").assertExists().performClick()
            compose.onNodeWithTag("edit-turn-input").assertDoesNotExist()
            org.junit.Assert.assertTrue(controller.actions.none { it.startsWith("retimeTranscriptTurn:") })
        } finally {
            audio.delete()
        }
    }

    @Test
    fun manualTurnAcceptsChosenTimesWhenThisMeetingKeptNoAudio() {
        val controller = openRosterMeeting(TestData.documentWithRoster().copy(audioFile = null))
        compose.onNodeWithTag("transcript-add-turn").performClick()
        compose.onNodeWithText("No recording · timeline only").assertExists()
        compose.onNodeWithTag("timing-play").assertDoesNotExist()
        compose.onNodeWithTag("manual-turn-text").performTextInput("Typed from my paper notes")
        compose.onNodeWithTag("manual-turn-end").performSemanticsAction(SemanticsActions.SetProgress) { it(541000f) }
        compose.onNodeWithTag("manual-turn-start").performSemanticsAction(SemanticsActions.SetProgress) { it(540000f) }
        compose.onNodeWithTag("manual-turn-confirm").performScrollTo().performClick()
        org.junit.Assert.assertTrue(controller.actions.contains(
            "addTranscriptTurn:${TestData.SESSION_ID}:Typed from my paper notes:540000:541000:"
        ))
    }

    @Test
    fun batchAssignShowsAMixedSelectionAsAnExplicitDisabledScope() {
        openRosterMeeting()
        compose.onNodeWithTag("transcript-select-mode").performClick()
        compose.onNodeWithTag("transcript-row-u1").performClick()
        compose.onNodeWithTag("transcript-row-u2").performClick()
        compose.onNodeWithTag("transcript-batch-assign").performClick()
        compose.onNodeWithText("Selected turns (2)").assertExists()
        compose.onNodeWithTag("assign-scope-speaker").assertIsNotEnabled()
    }

    private fun openRosterMeeting(document: com.kiku.app.controller.SessionDocument = TestData.documentWithRoster()):
        FakeAppController {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                sessions = listOf(FakeAppController.summary(TestData.SESSION_ID, "Acme renewal")),
                profiles = listOf(TestData.profile())
            )
        )
        controller.installDocument(document)
        compose.setContent { KikuApp(controller) }
        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("session-row-${TestData.SESSION_ID}").performClick()
        return controller
    }
}
