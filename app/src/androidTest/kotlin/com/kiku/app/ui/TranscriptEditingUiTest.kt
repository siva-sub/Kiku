package com.kiku.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.pipeline.audio.Mixdown
import com.kiku.pipeline.audio.PcmTape
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranscriptEditingUiTest {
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

    @Test
    fun manualTurnRejectsTimesPastKnownAudioAndMarksTheTurnAdded() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val audio = File.createTempFile("manual-turn-", ".wav", cache)
        try {
            val samples = ShortArray(8 * PcmTape.SAMPLE_RATE_HZ) { ((it % 80 - 40) * 100).toShort() }
            Mixdown.writeWav(audio, samples, channels = 1)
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
        compose.onNodeWithTag("transcript-row-u2").performClick()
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
