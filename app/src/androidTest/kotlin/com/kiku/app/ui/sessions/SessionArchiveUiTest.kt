package com.kiku.app.ui.sessions

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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
import com.kiku.pipeline.session.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionArchiveUiTest {
    @get:Rule val compose = createComposeRule()
    private val meeting = FakeAppController.summary("m1", "Kickoff")
    private var opened: String? = null
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun menuItem(label: String) = compose.onNode(
        hasText(label) and hasAnyAncestor(hasTestTag("session-actions-dialog"))
    )
    private fun action(label: String) = menuItem(label).performScrollTo().performClick()

    private fun show(
        active: List<SessionSummary>, archived: List<SessionSummary> = emptyList(), liveId: String? = null
    ) {
        val controller = FakeAppController(AppSnapshot(
            aiEnabled = true, sessions = active, archivedMeetings = archived, liveSessionId = liveId
        ))
        (active + archived).forEach {
            controller.installDocument(TestData.document().copy(id = it.sessionId, title = it.title))
        }
        compose.setContent {
            FixtureWindow {
                SessionsScreen(controller, controller.state.collectAsState().value, onOpenSession = { opened = it })
            }
        }
    }

    @Test fun onlyUnfinishedMeetingsCarryTheAiExclusionBadge() {
        show(listOf(meeting.copy(unfinished = true), FakeAppController.summary("m2", "Wrap-up")))
        node("session-row-m1").assertTextContains("Draft · not in AI")
        compose.onNodeWithText("Draft · not in AI").assertIsDisplayed()
        node("session-row-m1").performClick()
        compose.runOnIdle { assertEquals("m1", opened) }
    }

    @Test fun unfinishedMeetingRequiresConfirmationForSwipeAndMenuArchive() {
        show(listOf(meeting.copy(unfinished = true)))
        node("session-row-m1").performTouchInput { swipeRight() }
        compose.onNodeWithText("Keep draft").performClick()
        node("session-row-m1").assertIsDisplayed()
        compose.onNodeWithContentDescription("Actions for Kickoff").performClick()
        action("Archive")
        node("archive-draft-confirm").performClick()
        node("session-row-m1").assertDoesNotExist()
        node("sessions-view-archive").performClick()
        node("session-row-m1").assertTextContains("Draft · not in AI")
    }

    @Test fun liveMeetingCannotBeMovedBySwipeOrMenu() {
        show(listOf(meeting), liveId = "m1")
        node("session-row-m1").performTouchInput { swipeLeft() }
        node("move-to-trash-dialog").assertDoesNotExist()
        node("session-row-m1").performTouchInput { swipeRight() }
        compose.onNodeWithContentDescription("Actions for Kickoff").performClick()
        menuItem("Archive").assertIsNotEnabled()
        menuItem("Move to Trash").assertIsNotEnabled()
    }

    @Test fun swipeRightArchivesOnlyThatMeetingAndRestoresItFromArchive() {
        show(listOf(meeting, FakeAppController.summary("m2", "Wrap-up")))
        node("session-row-m1").performTouchInput { swipeRight() }
        node("session-row-m1").assertDoesNotExist()
        node("session-row-m2").assertIsDisplayed()
        node("sessions-view-archive").performClick().assertIsSelected()
        node("session-row-m2").assertDoesNotExist()
        node("session-row-m1").performTouchInput { swipeRight() }
        compose.onNodeWithText("Archive is empty").assertIsDisplayed()
        node("sessions-view-meetings").performClick()
        node("session-row-m1").assertIsDisplayed()
        compose.runOnIdle { assertNull(opened) }
    }

    @Test fun shortDragAndCancelledTrashLeaveAnActiveMeetingOpenable() {
        show(listOf(meeting))
        node("session-row-m1").performTouchInput { swipeRight(startX = width * .3f, endX = width * .44f) }
        node("session-row-m1").assertIsDisplayed().performTouchInput { swipeLeft() }
        node("move-to-trash-dialog").assertIsDisplayed()
        compose.onNodeWithText("Keep meeting").performClick()
        node("session-row-m1").performClick()
        compose.runOnIdle { assertEquals("m1", opened) }
    }

    @Test fun leftSwipeCanBeCancelledAndOnlyConfirmationMovesArchiveToTrash() {
        show(emptyList(), listOf(meeting))
        node("sessions-view-archive").performClick()
        node("session-row-m1").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Keep meeting").performClick()
        node("session-row-m1").assertIsDisplayed().performTouchInput { swipeLeft() }
        node("move-to-trash-confirm").performClick()
        node("session-row-m1").assertDoesNotExist()
        node("sessions-view-trash").performClick()
        node("trash-row-m1").assertIsDisplayed()
        node("permanent-delete-dialog").assertDoesNotExist()
    }

    @Test fun meetingActionsAlsoArchiveRestoreAndEditWithoutSwiping() {
        show(listOf(meeting))
        compose.onNodeWithContentDescription("Actions for Kickoff").performClick()
        action("Archive")
        node("session-row-m1").assertDoesNotExist()
        node("sessions-view-archive").performClick()
        compose.onNodeWithContentDescription("Actions for Kickoff").performClick()
        action("Restore")
        node("sessions-view-meetings").performClick()
        compose.onNodeWithContentDescription("Actions for Kickoff").performClick()
        action("Edit title & tags")
        node("meeting-title-input").performTextReplacement("Plan")
        node("meeting-tags-input").performTextReplacement("work")
        node("meeting-metadata-save").performClick()
        node("session-row-m1").assertTextContains("Plan").assertTextContains("#work", substring = true)
    }

    @Test fun archiveHasItsOwnTagsAndSupportsLocalSearchDateAndGroupingButNotAiSearch() {
        val now = System.currentTimeMillis()
        val recent = meeting.copy(startedAtMs = now, tags = listOf("Plans"))
        val earlier = recent.copy(sessionId = "m2", startedAtMs = now - 10 * 86_400_000L)
        show(listOf(FakeAppController.summary("m3").copy(tags = listOf("Active"))), listOf(earlier, recent))
        node("sessions-view-archive").performClick()
        node("session-tags").performClick()
        compose.onNodeWithText("#Active").assertDoesNotExist()
        compose.onNode(hasText("#Plans") and hasAnyAncestor(hasTestTag("session-tag-list"))).performClick()
        node("session-organize").performScrollTo().performClick()
        node("session-group-TAG").performScrollTo().performClick()
        node("session-section-plans").assertIsDisplayed()
        node("session-dates").performClick()
        node("date-range-WEEK").performClick()
        node("session-row-m2").assertDoesNotExist()
        node("session-search").performTextReplacement("#missing")
        node("session-row-m1").assertDoesNotExist()
        node("session-search").performTextReplacement("#plans")
        node("session-find").assertDoesNotExist()
        node("session-row-m1").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("m1", opened) }
        node("sessions-view-meetings").performScrollTo().performClick()
        node("session-row-m3").assertIsDisplayed()
    }
}
