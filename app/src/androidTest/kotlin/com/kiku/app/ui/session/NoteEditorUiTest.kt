package com.kiku.app.ui.session

import android.os.SystemClock
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.FixtureWindow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NoteEditorUiTest {
    @get:Rule val compose = createComposeRule()
    private val controller = FakeAppController(AppSnapshot(document = TestData.document(), aiEnabled = false))
    private val input get() = compose.onNodeWithTag("my-notes-input")

    private fun openEditor(): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val snapshot = controller.state.collectAsState().value
            FixtureWindow {
                SessionDetailScreen(controller, snapshot, requireNotNull(snapshot.document), SessionPane.TRANSCRIPT, {})
            }
        }
        compose.onNodeWithTag("pane-notes").performClick()
        return restoration
    }

    @Test
    fun toolbarAndHistoryFollowTheSelectionAcrossFullscreen() {
        fun assertDraft(expected: String) {
            // The visual transformation hides Markdown delimiters; verify the actual input buffer.
            assertEquals(expected, input.fetchSemanticsNode().config[SemanticsProperties.InputText].text)
            compose.runOnIdle { assertEquals(expected, controller.state.value.document?.myNotes) }
        }

        openEditor()
        input.performTextReplacement("Ask Ana")
        input.performTextInputSelection(TextRange(4, 7))
        compose.onNodeWithTag("my-notes-bold").performScrollTo().performClick()
        assertDraft("Ask **Ana**")
        compose.onNodeWithTag("my-notes-expand").performScrollTo().performClick()
        input.assertIsFocused()
        assertDraft("Ask **Ana**")
        // The new dialog can have focus while the IME is still moving the bottom toolbar.
        val undo = compose.onNodeWithTag("my-notes-undo").assertIsEnabled()
        var bounds = undo.fetchSemanticsNode().boundsInWindow
        var stableSince = SystemClock.uptimeMillis()
        compose.waitUntil(5_000) {
            val current = undo.fetchSemanticsNode().boundsInWindow
            if (current != bounds) {
                bounds = current
                stableSince = SystemClock.uptimeMillis()
            }
            SystemClock.uptimeMillis() - stableSince >= 200
        }
        undo.assertIsDisplayed().performClick()
        assertDraft("Ask Ana")
        compose.onNodeWithTag("my-notes-redo").assertIsEnabled().assertIsDisplayed().performClick()
        assertDraft("Ask **Ana**")
        compose.onNodeWithTag("my-notes-collapse").performClick()
        input.assertIsDisplayed()
        assertDraft("Ask **Ana**")
    }

    @Test
    fun recreationKeepsTheExpandedEditorSelectionAndAutosavedMarkdown() {
        val restoration = openEditor()
        compose.onNodeWithTag("my-notes-expand").performClick()
        input.performTextReplacement("first\nsecond\nlast")
        input.performTextInputSelection(TextRange(0, 12))
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("my-notes-collapse").assertIsDisplayed()
        compose.onNodeWithTag("my-notes-task").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("- [ ] first\n- [ ] second\nlast", controller.state.value.document?.myNotes)
        }
    }
}
