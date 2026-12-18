package com.kiku.app.ui.session

import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.FixtureWindow
import com.kiku.pipeline.session.TranscriptVersion
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class MeetingMetadataUiTest {
    @get:Rule val compose = createComposeRule()
    private val document = TestData.document().copy(tags = listOf("pricing", "tier"))
    private val controller = FakeAppController(AppSnapshot(document = document, aiEnabled = false))
    private val title get() = compose.onNodeWithTag("meeting-title-input")
    private val tags get() = compose.onNodeWithTag("meeting-tags-input")
    private val save get() = compose.onNodeWithTag("meeting-metadata-save")

    private fun show(): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val snapshot = controller.state.collectAsState().value
            InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) {
                FixtureWindow {
                    SessionDetailScreen(controller, snapshot, requireNotNull(snapshot.document), SessionPane.NOTES, {})
                }
            }
        }
        return restoration
    }

    @Test fun generatedTitleAndTagsCanBeCorrectedTogetherEvenWhenAiIsOff() {
        show()
        compose.onNodeWithContentDescription("Meeting actions").performClick()
        compose.onNodeWithText("Edit title & tags").performScrollTo().performClick()
        title.assertTextContains(document.title).performTextReplacement("   ")
        save.assertIsNotEnabled()
        title.performTextReplacement("  Next steps  ")
        tags.assertTextContains("pricing, tier").performTextReplacement("a".repeat(49))
        save.assertIsNotEnabled()
        tags.performTextReplacement(" #Roadmap, roadmap, ,東京, Follow   up ")
        save.performClick()
        compose.onNodeWithText("Next steps").assertIsDisplayed()
        compose.runOnIdle {
            val updated = requireNotNull(controller.state.value.document)
            assertEquals(listOf("Roadmap", "東京", "Follow up"), updated.tags)
            assertEquals(document.myNotes, updated.myNotes)
        }
        compose.onNodeWithText("Next steps").performClick()
        tags.performTextReplacement("")
        save.performClick()
        compose.runOnIdle { assertTrue(requireNotNull(controller.state.value.document).tags.isEmpty()) }
    }

    @Test fun cancelAfterRecreationOffersToKeepTheDraftOrExplicitlyDiscardIt() {
        val restoration = show()
        compose.onNodeWithText(document.title).performClick()
        title.performTextReplacement("Unfinished")
        tags.performTextReplacement("Planning, ")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Keep editing").performClick()
        title.assertTextContains("Unfinished")
        tags.assertTextContains("Planning, ")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Discard").performClick()
        save.assertDoesNotExist()
        compose.runOnIdle { assertEquals(document, controller.state.value.document) }
    }

    @Test fun aBackgroundVersionAndTitleChangeNeitherErasesTheDraftNorGetsSilentlyOverwritten() {
        show()
        compose.onNodeWithText(document.title).performClick()
        title.performTextReplacement("My edit")
        val version = TranscriptVersion("v2", "Local", 5, 3, "Preview", true)
        val refreshed = document.copy(title = "New title", transcriptVersions = listOf(version))
        compose.runOnIdle {
            controller.installDocument(refreshed)
            controller.openSession(document.id)
        }
        title.assertTextContains("My edit")
        save.performClick()
        compose.onNodeWithText("Keep editing").performClick()
        compose.runOnIdle { assertEquals(refreshed, controller.state.value.document) }
        save.performClick()
        compose.onNodeWithText("Replace").performClick()
        compose.runOnIdle { assertEquals("My edit", controller.state.value.document?.title) }
    }

    @Test fun tagsAndSaveStayReachableAboveTheKeyboard() {
        show()
        compose.onNodeWithText(document.title).performClick()
        tags.performScrollTo().performClick().performTextReplacement("Decisions")
        val view = (tags.fetchSemanticsNode().root as ViewRootForTest).view
        val top = compose.runOnIdle {
            val height = (view.height * .45f).toInt()
            val ime = WindowInsets.Type.ime()
            view.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(ime, Insets.of(0, 0, 0, height)).setVisible(ime, true).build())
            (view.height - height).toFloat()
        }
        tags.performScrollTo().assertIsFocused().assertIsDisplayed()
        val button = save.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(button.bottom <= top + 1f)
        assertTrue(tags.fetchSemanticsNode().boundsInRoot.bottom <= button.top)
    }
}
