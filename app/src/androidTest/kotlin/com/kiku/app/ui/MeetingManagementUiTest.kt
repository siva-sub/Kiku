package com.kiku.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.core.TrashedMeeting
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MeetingManagementUiTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun newMeetingCreatesARealDocumentAndOpensIt() {
        val controller = FakeAppController(AppSnapshot(consentAccepted = true, setupComplete = true))
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("create-meeting").performClick()
        compose.onNodeWithTag("create-meeting-input").performTextInput("Notes sync")
        compose.onNodeWithTag("create-meeting-confirm").performClick()

        compose.waitUntil(5_000) { controller.state.value.document?.title == "Notes sync" }
        org.junit.Assert.assertTrue(controller.actions.contains("createMeeting:Notes sync"))
        compose.onNodeWithTag("session-transcript").assertIsDisplayed()
        compose.onNodeWithTag("transcript-add-turn").assertIsDisplayed()
        compose.onNodeWithText("No audio saved for playback.").assertIsDisplayed()
    }

    @Test
    fun newMeetingAfterRestoreOpensTheNewDocumentNotTheRestoredOne() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                trashedMeetings = listOf(trashed("t1", "Old planning"))
            )
        )
        controller.installDocument(TestData.document().copy(id = "t1", title = "Old planning"))
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("sessions-view-trash").performClick()
        compose.onNodeWithTag("trash-restore-t1").performClick()
        compose.onNodeWithTag("sessions-view-meetings").performClick()
        compose.onNodeWithTag("create-meeting").performClick()
        compose.onNodeWithTag("create-meeting-input").performTextInput("New sync")
        compose.onNodeWithTag("create-meeting-confirm").performClick()

        compose.waitUntil(5_000) { controller.state.value.document?.title == "New sync" }
        compose.onNodeWithText("New sync").assertIsDisplayed()
        compose.onNodeWithText("Old planning").assertDoesNotExist()
    }

    @Test
    fun trashRestoresAndPermanentlyDeletesOnlyAfterSeparateConfirmation() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                sessions = listOf(FakeAppController.summary("s1", "Standup")),
                trashedMeetings = listOf(
                    trashed("t1", "Old planning"),
                    trashed("t2", "Old retro")
                )
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("sessions-view-trash").performClick()
        compose.onNodeWithTag("trash-row-t1").assertIsDisplayed()
        compose.onNodeWithTag("trash-restore-t1").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("restoreTrashedSession:t1"))

        compose.onNodeWithTag("trash-delete-t2").performClick()
        compose.onNodeWithTag("permanent-delete-dialog").assertIsDisplayed()
        compose.onNodeWithText("This cannot be undone.", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("permanent-delete-confirm").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("permanentlyDeleteSession:t2"))
        compose.onNodeWithTag("move-to-trash-dialog").assertDoesNotExist()
    }

    @Test
    fun sessionActionsMoveToTrashAndExplainThatTheMeetingIsRestorable() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                sessions = listOf(FakeAppController.summary("s1", "Standup"))
            )
        )
        controller.installDocument(TestData.document())
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithContentDescription("Actions for Standup", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Move to Trash").performClick()
        compose.onNodeWithTag("move-to-trash-dialog").assertIsDisplayed()
        compose.onNodeWithText("Restore the complete meeting any time from Sessions → Trash.", substring = true)
            .assertIsDisplayed()
        compose.onNodeWithTag("move-to-trash-confirm").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("deleteSession:s1"))
        compose.onNodeWithTag("move-to-trash-dialog").assertDoesNotExist()
    }

    @Test
    fun participantsAddRenameLinkMergeAndRemoveThisMeetingOnly() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                sessions = listOf(FakeAppController.summary(TestData.SESSION_ID, "Acme renewal")),
                profiles = listOf(TestData.profile())
            )
        )
        controller.installDocument(TestData.documentWithRoster())
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("session-row-${TestData.SESSION_ID}").performClick()
        compose.onNodeWithTag("open-participants").performClick()
        compose.onNodeWithTag("participant-sheet").assertIsDisplayed()
        compose.onNodeWithText("These are meeting participants, not global contacts.", substring = true)
            .assertIsDisplayed()

        compose.onNodeWithTag("participant-add").performClick()
        compose.onNodeWithTag("participant-add-name").performTextInput("Cara")
        compose.onNodeWithTag("participant-add-confirm").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("addMeetingParticipant:${TestData.SESSION_ID}:Cara:"))

        compose.onNodeWithTag("participant-row-participant-1").performScrollTo()
        compose.onNodeWithTag("participant-rename-participant-1").performClick()
        compose.onNodeWithTag("participant-rename-input").performTextReplacement("Ana María")
        compose.onNodeWithTag("participant-rename-confirm").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("renameMeetingParticipant:${TestData.SESSION_ID}:participant-1:Ana María"))

        compose.onNodeWithTag("participant-link-participant-1").performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("participant-link-p1").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("participant-link-p1").performScrollTo().performClick()
        org.junit.Assert.assertTrue(controller.actions.contains(
            "linkMeetingParticipantProfile:${TestData.SESSION_ID}:participant-1:p1"
        ))

        compose.onNodeWithTag("participant-merge-participant-1").performClick()
        compose.onNodeWithTag("participant-merge-target-participant-3").performScrollTo().performClick()
        org.junit.Assert.assertTrue(controller.actions.contains(
            "mergeMeetingParticipants:${TestData.SESSION_ID}:participant-1:participant-3"
        ))

        compose.onNodeWithTag("participant-row-participant-2").performScrollTo()
        compose.onNodeWithTag("participant-remove-participant-2").performClick()
        compose.onNodeWithText("Their speech stays in the transcript and is labelled Unknown. The saved profile " +
            "and voiceprint are untouched, and no other meeting changes. Undo can restore the assignment.")
            .assertIsDisplayed()
        compose.onNodeWithTag("participant-remove-confirm").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("removeMeetingParticipant:${TestData.SESSION_ID}:participant-2"))
    }

    @Test
    fun staleNotesAreFlaggedAndOnlyExplicitRegenerateCallsTheModel() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                sessions = listOf(FakeAppController.summary(TestData.SESSION_ID, "Acme renewal"))
            )
        )
        controller.installDocument(TestData.documentWithRoster())
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("session-row-${TestData.SESSION_ID}").performClick()
        compose.onNodeWithTag("notes-review-banner").assertIsDisplayed()
        org.junit.Assert.assertTrue(controller.actions.none { it.startsWith("generateNotes") })

        compose.onNodeWithTag("notes-review-open").performClick()
        compose.onNodeWithTag("session-notes").assertIsDisplayed()
        org.junit.Assert.assertTrue(controller.actions.none { it.startsWith("generateNotes") })
        compose.onNodeWithTag("notes-review-regenerate").assertIsDisplayed().performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("generateNotes:${TestData.SESSION_ID}:customer-discovery"))
    }

    @Test
    fun aHiddenCitationKeepsItsTimestampAndExplainsWhatHappened() {
        val document = TestData.documentWithRoster().let { roster ->
            roster.copy(
                transcript = roster.transcript.filterNot { it.id == "u2" },
                hiddenUtteranceIds = setOf("u2"),
                audioFile = null
            )
        }
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                sessions = listOf(FakeAppController.summary(TestData.SESSION_ID, "Acme renewal"))
            )
        )
        controller.installDocument(document)
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("session-row-${TestData.SESSION_ID}").performClick()
        compose.onNodeWithTag("pane-notes").performClick()
        compose.onNodeWithTag("session-notes").performScrollToNode(hasTestTag("citation-u2"))
        compose.onNodeWithTag("citation-u2").performClick()
        compose.onNodeWithTag("citation-peek").assertIsDisplayed()
        compose.onNodeWithText("This cited line was removed from view. This meeting kept no audio. " +
            "The citation's ID and timestamp are still shown.").assertIsDisplayed()
        compose.onNodeWithTag("citation-play").assertDoesNotExist()

        compose.onNodeWithTag("citation-open-transcript").performClick()
        compose.onNodeWithTag("citation-notice").assertIsDisplayed()
        compose.onNodeWithTag("session-transcript").assertIsDisplayed()
        compose.onNodeWithText("This cited line was removed from view. This meeting kept no audio. " +
            "The citation's ID and timestamp are still shown.").assertIsDisplayed()
    }

    private fun trashed(id: String, title: String): TrashedMeeting = TrashedMeeting(
        sessionId = id,
        title = title,
        startedAtMs = 1_700_000_000_000,
        trashedAtMs = 1_700_000_100_000,
        utteranceCount = 4,
        participants = listOf("Ana", "Ben")
    )
}
