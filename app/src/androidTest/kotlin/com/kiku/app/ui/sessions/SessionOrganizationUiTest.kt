package com.kiku.app.ui.sessions

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.ui.FixtureWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionOrganizationUiTest {
    @get:Rule val compose = createComposeRule()
    private var opened: String? = null
    private val displayed = mutableStateOf(true)
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun top(id: String) = node("session-row-$id").fetchSemanticsNode().boundsInRoot.top

    private fun show(): StateRestorationTester {
        val now = System.currentTimeMillis()
        val snapshot = AppSnapshot(aiEnabled = false, sessions = listOf(
            FakeAppController.summary("new", "Zinc").copy(startedAtMs = now, tags = listOf("Design", "Q4 budget")),
            FakeAppController.summary("old", "Audio").copy(startedAtMs = now - 10 * 86_400_000L,
                tags = listOf("Q4 budget"), utteranceCount = 43),
            FakeAppController.summary("note", "Note").copy(startedAtMs = now - 11 * 86_400_000L)
        ))
        val controller = FakeAppController(snapshot)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            if (displayed.value) {
                FixtureWindow { SessionsScreen(controller, snapshot, onOpenSession = { opened = it }) }
            }
        }
        return restoration
    }

    private fun choose(tag: String) {
        node("session-organize").performScrollTo().performClick()
        node(tag).performScrollTo().performClick()
    }

    private fun chooseTag(label: String) {
        node("session-tags").performClick()
        compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("session-tag-list"))).performClick()
    }

    @Test fun sortAndExactTagSurviveRecreationAndOpenTheRightMeeting() {
        val restoration = show()
        assertTrue(top("new") < top("old"))
        choose("session-sort-TITLE")
        chooseTag("#Q4 budget")
        restoration.emulateSavedInstanceStateRestore()
        assertTrue(top("old") < top("new"))
        node("session-row-note").assertDoesNotExist()
        node("session-row-old").performClick()
        compose.runOnIdle { assertEquals("old", opened) }
        compose.runOnIdle { displayed.value = false }
        node("session-search").assertDoesNotExist()
        compose.runOnIdle { displayed.value = true }
        assertTrue(top("old") < top("new"))
        node("session-row-note").assertDoesNotExist()
    }

    @Test fun groupingShowsOneSectionPerPrimaryTagAndCombinesWithSearchAndDate() {
        show()
        choose("session-group-TAG")
        node("session-section-design").assertIsDisplayed()
        chooseTag("#Q4 budget")
        node("session-section-design").assertDoesNotExist()
        node("session-section-q4 budget").assertIsDisplayed()
        node("session-dates").performClick()
        node("date-range-WEEK").performClick()
        node("session-row-old").assertDoesNotExist()
        node("session-search").performTextReplacement("Zinc")
        node("session-row-new").assertIsDisplayed()
        node("session-search").performTextReplacement("Audio")
        compose.onNodeWithText("Clear filters").performScrollTo().performClick()
        node("session-section-design").assertIsDisplayed()
        node("session-dates").assertTextContains("All dates")
        node("session-organize").performClick()
        node("session-group-TAG").assertIsSelected()
    }

    @Test fun dateGroupingRespectsOldestFirstAndCanReturnToFlatList() {
        show()
        choose("session-group-DATE")
        choose("session-sort-OLDEST")
        assertTrue(top("note") < top("old"))
        choose("session-group-NONE")
        assertTrue(top("note") < top("old"))
        choose("session-sort-NEWEST")
        assertTrue(top("new") < top("old"))
    }

    @Test fun untaggedAndSortControlsStayOutOfTrash() {
        show()
        choose("session-sort-MOST_LINES")
        node("session-row-old").assertTextContains("43 lines", substring = true)
        chooseTag("Untagged")
        node("session-row-note").assertIsDisplayed()
        node("session-row-new").assertDoesNotExist()
        node("sessions-view-trash").performClick()
        node("session-organize").assertDoesNotExist()
        node("sessions-view-meetings").performClick()
        node("session-row-note").assertIsDisplayed()
        node("session-row-old").assertDoesNotExist()
    }
}
