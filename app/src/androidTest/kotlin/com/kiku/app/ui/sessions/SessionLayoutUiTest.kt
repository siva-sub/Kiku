package com.kiku.app.ui.sessions

import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.ui.FixtureWindow
import com.kiku.app.ui.fixturePhoto
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class SessionLayoutUiTest {
    @get:Rule val compose = createComposeRule()
    private val controller = FakeAppController(AppSnapshot(
        aiEnabled = true, sessions = listOf(FakeAppController.summary("m1", "Kickoff"))
    ))
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun bounds(tag: String) = node(tag).fetchSemanticsNode().boundsInRoot

    private fun show(): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) {
                FixtureWindow {
                    SessionsScreen(controller, controller.state.collectAsState().value, {}, Modifier.width(320.dp))
                }
            }
        }
        return restoration
    }

    // Each Dialog has its own window. Resize the owner of the focused field, not the activity.
    private fun keyboard(tag: String): Float {
        val view = (node(tag).fetchSemanticsNode().root as ViewRootForTest).view
        return compose.runOnIdle {
            val height = (view.height * .6f).toInt()
            view.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, height))
                .setVisible(WindowInsets.Type.ime(), true).build())
            (view.height - height).toFloat()
        }
    }

    @Test fun headerClearsStatusIconsAndCanCreateWithTheSuggestedTitle() {
        show()
        val root = (node("sessions-list").fetchSemanticsNode().root as ViewRootForTest).view
        val inset = compose.runOnIdle {
            root.rootWindowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        }
        val action = bounds("create-meeting")
        assertTrue("Status icons overlap New meeting", action.top >= inset)
        val list = bounds("sessions-list")
        assertEquals("The narrow preview must be centered", root.width / 2f, list.center.x, 1f)
        assertEquals(bounds("session-search").right, action.right, 1f)
        node("create-meeting").fixturePhoto("narrow-list")
        node("create-meeting").performClick()
        node("create-meeting-input").assertIsFocused()
        node("create-meeting-input").fixturePhoto("narrow-create")
        node("create-meeting-confirm").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertTrue(controller.state.value.document?.title.orEmpty().startsWith("Meeting · "))
        }
    }

    @Test fun titleAndBothActionsHaveAlignedEdgesAndScrollAboveTheKeyboard() {
        show()
        node("create-meeting").performClick()
        node("create-meeting-confirm").assertIsEnabled()
        node("create-meeting-input").performClick().performTextReplacement("Draft")
        val top = keyboard("create-meeting-input")
        node("create-meeting-input").performScrollTo().assertIsDisplayed()
        val field = bounds("create-meeting-input")
        assertTrue(field.bottom <= top + 1f)
        val confirm = bounds("create-meeting-confirm")
        val cancel = bounds("create-meeting-cancel")
        assertEquals(field.left, cancel.left, 1f)
        assertEquals(field.right, confirm.right, 1f)
        assertTrue(cancel.right < confirm.left)
        assertEquals(cancel.center.y, confirm.center.y, 1f)
        assertTrue(confirm.bottom <= top + 1f && cancel.bottom <= top + 1f)
    }

    @Test fun overlongTitleDoesNotCreateAndAllowsCorrection() {
        show()
        node("create-meeting").performClick()
        node("create-meeting-input").performTextReplacement("a".repeat(121))
        node("create-meeting-confirm").assertIsNotEnabled()
        node("create-meeting-input").performImeAction()
        node("create-meeting-input").performTextReplacement("Short title")
        node("create-meeting-confirm").performClick()
        compose.runOnIdle { assertEquals("Short title", controller.state.value.document?.title) }
    }

    @Test fun cancellingANonemptyDraftRequiresExplicitDiscard() {
        show()
        node("create-meeting").performClick()
        node("create-meeting-input").performTextReplacement("Draft")
        node("create-meeting-cancel").performClick()
        compose.onNodeWithText("Keep editing").performClick()
        node("create-meeting-input").assertTextContains("Draft")
        node("create-meeting-cancel").performClick()
        compose.onNodeWithText("Discard").performClick()
        node("create-meeting-dialog").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, controller.state.value.sessions.size) }
    }

    @Test fun meetingDraftSurvivesRecreationAndDoneCreatesItExactlyOnce() {
        val restoration = show()
        node("create-meeting").performClick()
        node("create-meeting-input").performTextReplacement("Draft")
        restoration.emulateSavedInstanceStateRestore()
        node("create-meeting-input").assertTextContains("Draft").performClick().performImeAction()
        node("create-meeting-dialog").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, controller.state.value.sessions.count { it.title == "Draft" }) }
    }

    @Test fun narrowScreenKeepsTabsAndFiltersInBoundsAndCanScrollResultsAboveIme() {
        show()
        val field = bounds("session-search")
        val dates = bounds("session-dates")
        val sort = bounds("session-organize")
        assertEquals("Keep the filters together", dates.center.y, sort.center.y, 1f)
        assertEquals(field.left, dates.left, 1f)
        assertEquals(field.right, sort.right, 1f)
        for (control in listOf("sessions-view-meetings", "sessions-view-archive", "sessions-view-trash",
            "session-dates", "session-tags", "session-organize")) {
            node(control).assertIsDisplayed()
            val item = bounds(control)
            assertTrue(item.left >= field.left - 1f && item.right <= field.right + 1f)
        }
        node("session-search").performClick().performTextReplacement("Kickoff")
        val top = keyboard("session-search")
        node("session-search").performScrollTo().performImeAction()
        node("session-search").assertIsNotFocused()
        node("sessions-list").performScrollToNode(hasTestTag("session-row-m1"))
        node("session-row-m1").assertIsDisplayed()
        assertTrue(bounds("session-row-m1").bottom <= top + 1f)
    }
}
