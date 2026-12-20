package com.kiku.app.ui

import android.graphics.Bitmap
import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.core.SessionPhase
import java.io.File
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real inset listeners without relying on the installed IME or hardware keyboard. */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class KeyboardLayoutTest {
    @get:Rule val compose = createComposeRule()

    private fun show(live: Boolean = false, actualBars: Boolean = false, onInput: () -> Unit = {}) {
        val snapshot = AppSnapshot(
            setupComplete = true, consentAccepted = true,
            liveSessionId = if (live) "fixture" else null,
            phase = if (live) SessionPhase.RECORDING else SessionPhase.IDLE,
            profiles = listOf(TestData.profile()),
            archivedMeetings = listOf(FakeAppController.summary("archive-test", "Design review")),
            sessions = listOf(FakeAppController.summary(TestData.SESSION_ID, "Sprint review"))
        )
        val controller = FakeAppController(snapshot).apply { installDocument(TestData.document()) }
        compose.setContent {
            InterceptPlatformTextInput(interceptor = { _, _ -> onInput(); awaitCancellation() }) {
                KikuApp(controller, Modifier.testTag("input-fixture"))
            }
        }
        if (!actualBars) keyboard(0f)
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun bounds(tag: String) = node(tag).fetchSemanticsNode().boundsInRoot

    /** Dispatch to the owning Compose view: fullscreen notes live in a different window. */
    private fun keyboard(fraction: Float, tag: String = "tab-bar"): Float {
        val view = (node(tag).fetchSemanticsNode().root as ViewRootForTest).view
        return compose.runOnIdle {
            val height = (view.height * fraction).toInt()
            val insets = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, 48, 0, 0))
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 32))
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, height))
                .setVisible(WindowInsets.Type.ime(), height > 0)
                .build()
            view.dispatchApplyWindowInsets(insets)
            (view.height - height).toFloat()
        }
    }

    private fun photo(name: String, tag: String = "input-fixture") {
        if (InstrumentationRegistry.getArguments().getString("kiku.visual") != "1") return
        val bitmap = node(tag).captureToImage().asAndroidBitmap()
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        File(cache, "geometry-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun fieldGap(first: String, second: String) {
        val a = bounds(first)
        val b = bounds(second)
        val density = node(first).fetchSemanticsNode().layoutInfo.density.density
        assertEquals(a.left, b.left, 1f)
        assertEquals(a.right, b.right, 1f)
        assertEquals(12f, (b.top - a.bottom) / density, 0.6f)
    }

    @Test fun archiveAndReturnKeepTheHeaderInsideTheSafeWindow() {
        show(actualBars = true)
        compose.onNodeWithText("Sessions").performClick()
        val action = bounds("create-meeting")
        val title = compose.onAllNodesWithText("Sessions")[0]
        val before = title.fetchSemanticsNode().boundsInRoot.center.y
        assertTrue(action.top >= 48f)
        node("sessions-view-archive").performClick()
        node("sessions-view-archive").assertIsSelected()
        assertEquals(before, title.fetchSemanticsNode().boundsInRoot.center.y, 1f)
        node("create-meeting").assertDoesNotExist()
        node("session-row-archive-test").assertIsDisplayed()
        node("sessions-view-archive").fixturePhoto("archive")
        node("sessions-view-meetings").performClick()
        node("create-meeting").assertIsDisplayed()
    }

    @Test fun creatingAMeetingLeavesTheKeyboardAndActionsInOneViewport() {
        show(actualBars = true)
        compose.onNodeWithText("Sessions").performClick()
        val add = bounds("create-meeting")
        node("create-meeting").fixturePhoto("window-list")
        assertEquals(bounds("session-search").right, add.right, 1f)
        node("create-meeting").performClick()
        node("create-meeting-input").performClick().performTextReplacement("Product planning")
        val top = keyboard(0.42f, "create-meeting-input")
        node("create-meeting-input").assertIsFocused().assertIsDisplayed()
        node("create-meeting-confirm").performScrollTo().assertIsDisplayed()
        val field = bounds("create-meeting-input")
        val save = bounds("create-meeting-confirm")
        assertTrue(save.bottom <= top + 1f)
        assertEquals(bounds("create-meeting-cancel").left, field.left, 1f)
        assertEquals(save.right, field.right, 1f)
        photo("create-meeting", "create-meeting-dialog")
        node("create-meeting-input").fixturePhoto("window-create")
        node("create-meeting-confirm").performClick()
        compose.onNodeWithText("Product planning").assertIsDisplayed()
    }

    @Test fun sessionSearchCanLookInsideMeetingTextWithoutSendingAChat() {
        show()
        compose.onNodeWithText("Sessions").performClick()
        node("session-search").performTextReplacement("shipment")
        node("session-find").performClick()
        node("find-query").assertTextContains("shipment")
        node("find-chats").assertDoesNotExist()
        node("find-submit").assertIsDisplayed()
        photo("session-find")
    }

    @Test fun longPressEditsInPlaceAndAdvancesWithoutADialogOrLosingContext() {
        var inputRequests = 0
        show { inputRequests++ }
        compose.onNodeWithText("Sessions").performClick()
        node("session-row-${TestData.SESSION_ID}").performClick()
        val words = compose.onNodeWithText("Let us start with the pricing deck.", useUnmergedTree = true)
        val before = compose.runOnIdle { inputRequests }
        words.performTouchInput { click() }
        node("transcript-row-u1").assertIsSelected()
        compose.runOnIdle { assertEquals(before, inputRequests) }
        words.performTouchInput { longClick() }
        node("edit-turn-dialog").assertDoesNotExist()
        node("edit-turn-input").assertIsDisplayed().assertIsFocused()
        node("transcript-row-u2").assertIsDisplayed()
        node("edit-turn-save").assertIsNotEnabled()
        val top = keyboard(0.42f, "session-transcript")
        node("edit-turn-input").performTextReplacement("  ")
        node("edit-turn-save").assertIsNotEnabled()
        node("edit-turn-next").assertIsNotEnabled()
        node("edit-turn-input").performTextReplacement("Let’s open the revised pricing deck.")
        photo("inline-edit")
        assertEquals(top, bounds("edit-turn-bar").bottom, 1f)
        assertTrue(bounds("edit-turn-input").bottom <= bounds("edit-turn-bar").top)
        node("edit-turn-next").assertIsDisplayed().performClick()
        node("edit-turn-input").assertIsFocused().assertTextContains("The 40-seat tier is the floor.")
        node("edit-turn-input").performTextReplacement("This draft should not be saved.")
        photo("inline-next")
        node("edit-turn-cancel").performClick()
        node("edit-turn-keep").assertIsDisplayed().performClick()
        node("edit-turn-input").assertTextContains("This draft should not be saved.")
        node("edit-turn-cancel").performClick()
        node("edit-turn-discard").assertIsDisplayed().performClick()
        keyboard(0f, "session-transcript")
        node("edit-turn-input").assertDoesNotExist()
        compose.onNodeWithText("Let’s open the revised pricing deck.").assertIsDisplayed()
        compose.onNodeWithText("The 40-seat tier is the floor.").assertIsDisplayed()
        node("undo-meeting-edit").performClick()
        compose.onNodeWithText("Let us start with the pricing deck.").assertIsDisplayed()
    }

    @Test fun chatComposerFollowsKeyboardWithoutMovingTabsOrLeavingANavigationSizedGap() {
        show()
        compose.onNodeWithText("Chat").performClick()
        val tabs = bounds("tab-bar")
        node("chat-question").performClick().assertIsFocused()
        val top = keyboard(0.45f)
        photo("chat-input")
        val density = node("chat-question").fetchSemanticsNode().layoutInfo.density.density
        assertTrue(bounds("chat-question").right <= bounds("chat-send").left)
        assertTrue(bounds("chat-send").height >= 47f * density)
        assertTrue(bounds("chat-question").top < bounds("chat-send").bottom)
        assertTrue(bounds("chat-question").bottom > bounds("chat-send").top)
        assertEquals(tabs, bounds("tab-bar"))
        assertEquals(top, bounds("chat-screen").bottom, 1f)
        node("chat-question").performTextReplacement("A long question\n".repeat(20))
        node("chat-send").assertIsDisplayed()
        assertTrue(bounds("chat-send").bottom <= top)
        keyboard(0f)
        assertEquals(tabs.top, bounds("chat-screen").bottom, 1f)
    }

    private fun openSettings(vararg tags: String) {
        compose.onNodeWithText("Settings").performClick()
        for (tag in tags) {
            node("settings-list").performScrollToNode(hasTestTag(tag))
            node(tag).performScrollTo().performClick()
        }
    }

    @Test fun providerSheetScrollsAboveKeyboardWhileSettingsAndNavigationStayPut() {
        show()
        openSettings("settings-providers", "providers-expand", "provider-configure-NOTES")
        node("provider-class-NETWORK").performScrollTo().performClick()
        val tabs = bounds("tab-bar")
        val list = bounds("settings-list")
        val sheet = bounds("provider-editor")
        photo("provider-fields")
        val url = bounds("provider-endpoint")
        val hint = bounds("provider-endpoint-hint")
        assertEquals(url.left, hint.left, 1f)
        assertEquals(url.right, hint.right, 1f)
        assertTrue(hint.top > url.bottom)
        fieldGap("provider-endpoint-hint", "provider-model")
        node("provider-model").performScrollTo().performClick().assertIsFocused()
        val top = keyboard(0.42f)
        assertEquals(tabs, bounds("tab-bar"))
        assertEquals(list, bounds("settings-list"))
        assertEquals(sheet.top, bounds("provider-editor").top, 1f)
        assertEquals(top, bounds("provider-editor").bottom, 1f)
        node("provider-model").assertIsDisplayed()
        node("provider-save").assertIsDisplayed()
        assertTrue(bounds("provider-save").bottom <= top)
    }

    @Test fun speakerEditorDoesNotMoveTheSettingsListWhenTheKeyboardOpens() {
        show()
        openSettings("settings-speakers", "profile-edit-p1")
        val list = bounds("settings-list")
        node("speaker-profile-tags").performScrollTo().performClick().assertIsFocused()
        photo("speaker-fields")
        fieldGap("speaker-profile-name", "speaker-profile-tags")
        val top = keyboard(0.42f)
        assertEquals(list, bounds("settings-list"))
        node("speaker-profile-save").assertIsDisplayed()
        assertTrue(bounds("speaker-profile-save").bottom <= top)
    }

    @Test fun liveAskExpandsOnFocusBeforeTypingAndLeavesRecordingChromeInPlace() {
        show(live = true)
        compose.onNodeWithContentDescription("Ask about this meeting").performClick()
        val tabs = bounds("tab-bar")
        val dock = bounds("live-dock")
        node("ask-input").performScrollTo().performClick().assertIsFocused()
        val top = keyboard(0.45f)
        assertEquals(tabs, bounds("tab-bar"))
        assertEquals(dock, bounds("live-dock"))
        assertEquals(48f, bounds("suggestion-sheet").top, 1f)
        assertEquals(top, bounds("suggestion-sheet").bottom, 1f)
        node("ask-input").assertIsDisplayed()
        node("ask-send").assertIsDisplayed()
    }

    @Test fun noteToolbarMeetsKeyboardInBothTheDockedPaneAndFullscreenWindow() {
        show(live = true)
        compose.onNodeWithText("Notes").performClick()
        node("notes-session-${TestData.SESSION_ID}").performClick()
        val dock = bounds("live-dock")
        val header = bounds("pane-notes")
        node("my-notes-input").performClick().assertIsFocused()
        val top = keyboard(0.4f, "my-notes-input")
        assertEquals(dock, bounds("live-dock"))
        assertEquals(header, bounds("pane-notes"))
        assertEquals(top, bounds("my-notes-toolbar").bottom, 1f)
        node("my-notes-input").assertIsDisplayed()
        node("my-notes-expand").performScrollTo().performClick()
        node("my-notes-input").assertIsFocused()
        keyboard(0f, "my-notes-input")
        val panel = bounds("my-notes-fullscreen")
        val fullTop = keyboard(0.45f, "my-notes-input")
        assertEquals(panel, bounds("my-notes-fullscreen"))
        assertEquals(fullTop, bounds("my-notes-toolbar").bottom, 1f)
        node("my-notes-input").assertIsDisplayed()
    }
}
