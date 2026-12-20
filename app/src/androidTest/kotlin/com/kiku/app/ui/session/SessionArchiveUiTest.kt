package com.kiku.app.ui.session

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.FixtureWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionArchiveUiTest {
    @get:Rule val compose = createComposeRule()
    private val document = TestData.document()
    private val summary = FakeAppController.summary(document.id, document.title)
    private val fake = FakeAppController(AppSnapshot(document = document, sessions = listOf(summary)))
    private val actions get() = compose.onNodeWithContentDescription("Meeting actions")
    private val header get() = compose.onNodeWithTag("meeting-header")

    private fun show(pane: SessionPane = SessionPane.TRANSCRIPT, controller: FakeAppController = fake) {
        controller.installDocument(document)
        compose.setContent {
            val snapshot = controller.state.collectAsState().value
            FixtureWindow {
                snapshot.document?.let { SessionDetailScreen(controller, snapshot, it, pane, controller::closeSession) }
            }
        }
    }

    @Test fun menuArchiveKeepsPersonalNotesAndHidesAiUntilRestored() {
        show(SessionPane.NOTES)
        compose.onNodeWithTag("my-notes-input").performTextReplacement("Remember this")
        actions.performClick()
        compose.onNodeWithText("Archive").performScrollTo().performClick()
        compose.onNodeWithText("Archived", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("generate-notes").assertDoesNotExist()
        actions.performClick()
        compose.onNodeWithText("Chat with this meeting").assertDoesNotExist()
        compose.onNodeWithText("Restore").performScrollTo().performClick()
        compose.onNodeWithTag("generate-notes").assertIsDisplayed()
        compose.runOnIdle { assertEquals("Remember this", fake.state.value.document?.myNotes) }
    }

    @Test fun swipeRightArchivesOrRestoresWhileLeftRequiresTrashConfirmation() {
        show()
        header.performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(listOf(summary), fake.state.value.archivedMeetings) }
        header.performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(listOf(summary), fake.state.value.sessions) }
        header.performTouchInput { swipeLeft() }
        compose.onNodeWithText("Keep meeting").performClick()
        compose.runOnIdle { assertTrue(fake.state.value.trashedMeetings.isEmpty()) }
        actions.performClick()
        compose.onNodeWithText("Move to Trash").performScrollTo().performClick()
        compose.onNodeWithTag("move-to-trash-confirm").performClick()
        compose.runOnIdle { assertEquals(document.id, fake.state.value.trashedMeetings.single().sessionId) }
    }

    @Test fun aRecordingInProgressCannotBeMovedFromTheHeaderOrMenu() {
        assertMoveBlocked(fake.state.value.copy(liveSessionId = document.id))
    }

    @Test fun generatingNotesBlocksBothGesturesAndMenuMoves() {
        assertMoveBlocked(fake.state.value.copy(notesProgress = "Generating"))
    }

    private fun assertMoveBlocked(snapshot: AppSnapshot) {
        val busy = FakeAppController(snapshot)
        show(controller = busy)
        header.performTouchInput { swipeRight() }
        header.performTouchInput { swipeLeft() }
        compose.onNodeWithTag("move-to-trash-dialog").assertDoesNotExist()
        actions.performClick()
        compose.onNodeWithText("Archive").assertDoesNotExist()
        compose.onNodeWithText("Move to Trash").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(summary), busy.state.value.sessions) }
    }

    @Test fun unfinishedMeetingsAreLabeledAndNotOfferedToAi() {
        val unfinished = summary.copy(unfinished = true)
        val draft = FakeAppController(fake.state.value.copy(sessions = listOf(unfinished)))
        show(SessionPane.NOTES, draft)
        compose.onNodeWithText("Draft", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("generate-notes").assertDoesNotExist()
        actions.performClick()
        compose.onNodeWithText("Chat with this meeting").assertDoesNotExist()
        compose.onNodeWithText("Edit title & tags").assertIsDisplayed()
        compose.onNodeWithText("Archive").performScrollTo().performClick()
        compose.onNodeWithTag("archive-draft-confirm").assertIsDisplayed()
        compose.runOnIdle { assertTrue(draft.state.value.archivedMeetings.isEmpty()) }
        compose.onNodeWithTag("archive-draft-confirm").performClick()
        compose.runOnIdle { assertEquals(listOf(unfinished), draft.state.value.archivedMeetings) }
    }

    @Test fun inPlaceEditsHaveNoSwipeOrActionsThatCanRemoveTheDocument() {
        show()
        compose.onNodeWithTag("turn-actions-u1").performClick()
        compose.onNodeWithTag("turn-action-edit").performClick()
        val draft = compose.onNodeWithTag("edit-turn-input")
        draft.performTextReplacement("Work in progress")
        header.assertDoesNotExist()
        actions.assertDoesNotExist()
        draft.assertTextContains("Work in progress")
    }
}
