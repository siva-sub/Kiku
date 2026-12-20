package com.kiku.app.ui

import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in real IME audit: no injected insets, no external providers, accounts or phone data. */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class PhoneKeyboardTest {
    @get:Rule val compose = createComposeRule()
    private val device = InstrumentationRegistry.getInstrumentation()
    private val ime = WindowInsets.Type.ime()
    private var editingWindow: View? = null

    @org.junit.After fun finishKeyboard() {
        val view = editingWindow ?: return
        val active = compose.runOnUiThread {
            if (!view.hasWindowFocus()) false else {
                view.windowInsetsController?.hide(ime)
                true
            }
        }
        if (active) waitKeyboard(view, false)
    }

    private fun show(tab: String, live: Boolean = false) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kiku.realIme") == "1")
        check(device.targetContext.packageName == "com.kiku.app.offline.speech")
        val snapshot = AppSnapshot(
            setupComplete = true, consentAccepted = true, profiles = listOf(TestData.profile()),
            liveSessionId = if (live) "fixture" else null,
            phase = if (live) SessionPhase.RECORDING else SessionPhase.IDLE,
            sessions = listOf(FakeAppController.summary(TestData.SESSION_ID, "Design review"))
        )
        val controller = FakeAppController(snapshot).apply { installDocument(TestData.document()) }
        compose.setContent {
            val activity = checkNotNull(LocalActivity.current)
            SideEffect { activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) }
            KikuApp(controller)
        }
        compose.onNodeWithText(tab).performClick()
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun owner(tag: String) = (node(tag).fetchSemanticsNode().root as ViewRootForTest).view

    private fun waitKeyboard(view: View, visible: Boolean) {
        compose.waitUntil(7_000) {
            compose.runOnUiThread {
                val insets = view.rootWindowInsets
                insets != null && insets.isVisible(ime) == visible && (insets.getInsets(ime).bottom > 0) == visible
            }
        }
        device.uiAutomation.waitForIdle(350, 5_000)
        compose.waitForIdle()
        if (!visible) {
            // The first insets callback can precede the last frame of the hide animation.
            compose.waitUntil(5_000) { compose.runOnUiThread {
                !view.isAttachedToWindow || (view.rootWindowInsets?.getInsets(ime)?.bottom == 0 &&
                    !view.isLayoutRequested)
            } }
            device.uiAutomation.waitForIdle(500, 5_000)
        }
    }

    private fun type(tag: String, text: String? = null) {
        val view = owner(tag)
        editingWindow = view
        try {
            compose.waitUntil(5_000) { compose.runOnUiThread { view.hasWindowFocus() } }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val current = device.uiAutomation.rootInActiveWindow?.packageName?.toString()
            val owner = when (current) {
                device.targetContext.packageName -> "fixture"
                "com.google.android.gms", "com.android.systemui", "android" -> "system dialog"
                else -> "other window"
            }
            throw AssertionError("$tag: $owner, attached=${view.isAttachedToWindow}", e)
        }
        node(tag).assertIsDisplayed().performTouchInput { click() }
        waitKeyboard(owner(tag), true)
        node(tag).assertIsFocused()
        if (text != null) node(tag).performTextReplacement(text)
    }

    private fun backFromKeyboard(tag: String) {
        val view = owner(tag)
        check(view.hasWindowFocus() && view.rootWindowInsets.isVisible(ime))
        check(device.uiAutomation.rootInActiveWindow?.packageName == device.targetContext.packageName)
        device.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitKeyboard(view, false)
        node(tag).assertIsDisplayed()
    }

    private fun verify(photo: String, field: String, vararg actions: String) {
        val view = owner(field)
        waitKeyboard(view, true)
        node(field).fixturePhoto("ime-$photo")
        val upper = view.rootWindowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val lower = view.rootView.height - view.rootWindowInsets.getInsets(ime).bottom
        val location = IntArray(2)
        compose.runOnIdle { view.getLocationOnScreen(location) }
        for (tag in listOf(field) + actions) {
            val entry = node(tag).assertIsDisplayed().fetchSemanticsNode()
            val y = location[1] + entry.positionInRoot.y
            val end = y + entry.size.height
            val clearance = if (tag == "provider-model") 8 * view.resources.displayMetrics.density else 0f
            assertTrue("$tag touches keyboard", end + clearance <= lower + 1)
            assertTrue("$tag off screen: $y..$end outside $upper..$lower", y >= upper - 1 && end <= lower + 1)
        }
    }

    @Test fun newMeetingAndBack() {
        show("Sessions")
        node("create-meeting").performClick()
        type("create-meeting-input")
        verify("new", "create-meeting-input", "create-meeting-dialog",
            "create-meeting-confirm", "create-meeting-cancel")
        node("create-meeting-input").performTextReplacement("Weekly review")
        backFromKeyboard("create-meeting-input")
        node("create-meeting-input").assertTextContains("Weekly review")
        node("create-meeting-input").assertIsNotFocused()
        type("create-meeting-input")
        verify("reopen", "create-meeting-input", "create-meeting-confirm", "create-meeting-cancel")
        node("create-meeting-confirm").performClick()
        compose.onNodeWithText("Weekly review").assertIsDisplayed()
    }

    @Test fun newNote() {
        show("Notes")
        node("create-note").performClick()
        type("create-meeting-input", "Notes")
        verify("note", "create-meeting-input", "create-meeting-confirm", "create-meeting-cancel")
    }

    @Test fun titleAndTags() {
        show("Sessions")
        node("session-row-${TestData.SESSION_ID}").performClick()
        compose.onNodeWithContentDescription("Meeting actions").performClick()
        compose.onNodeWithText("Edit title & tags").performScrollTo().performClick()
        type("meeting-title-input", "Sprint")
        verify("title", "meeting-title-input", "meeting-metadata-save")
        type("meeting-tags-input", "Roadmap, Product")
        verify("tags", "meeting-tags-input", "meeting-metadata-save")
    }

    @Test fun chat() {
        show("Chat")
        type("chat-question", "What changed?")
        verify("chat", "chat-question", "chat-send")
        val setup = compose.onNodeWithText("Open settings").assertIsDisplayed().fetchSemanticsNode()
        val bottom = setup.positionInRoot.y + setup.size.height
        assertTrue("Composer cropped setup action",
            bottom <= node("chat-history").fetchSemanticsNode().boundsInRoot.bottom)
        backFromKeyboard("chat-question")
        node("chat-question").assertTextContains("What changed?")
    }

    @Test fun search() {
        show("Sessions")
        type("session-search", "Review")
        verify("search", "session-search", "session-find")
        node("session-find").performClick()
        type("find-query")
        verify("find", "find-query", "find-submit")
    }

    @Test fun inlineEditing() {
        show("Sessions")
        node("session-row-${TestData.SESSION_ID}").performClick()
        compose.onNodeWithText("Let us start with the pricing deck.", useUnmergedTree = true)
            .performTouchInput { click() }
        node("edit-turn-input").assertDoesNotExist()
        waitKeyboard(owner("session-transcript"), false)
        node("turn-actions-u1").performClick()
        node("turn-action-edit").performClick()
        type("edit-turn-input", "Progress and timelines")
        verify("edit", "edit-turn-input", "edit-turn-next", "edit-turn-save", "edit-turn-cancel")
        node("edit-turn-next").performClick()
        verify("next", "edit-turn-input", "edit-turn-save")
    }

    @Test fun notes() {
        show("Notes")
        node("notes-session-${TestData.SESSION_ID}").performClick()
        type("my-notes-input")
        verify("notes", "my-notes-input", "my-notes-toolbar")
        node("my-notes-expand").performScrollTo().performClick()
        verify("fullscreen", "my-notes-input", "my-notes-toolbar")
    }

    @Test fun liveQuestion() {
        show("Now", live = true)
        compose.onNodeWithContentDescription("Ask about this meeting").performClick()
        node("ask-input").performScrollTo()
        type("ask-input", "Next step?")
        verify("ask", "ask-input", "ask-send")
    }

    private fun settings(vararg tags: String) {
        show("Settings")
        for (tag in tags) {
            node("settings-list").performScrollToNode(hasTestTag(tag))
            node(tag).performScrollTo().performClick()
        }
    }

    @Test fun speakerEditor() {
        settings("settings-speakers", "profile-edit-p1")
        node("speaker-profile-tags").performScrollTo()
        type("speaker-profile-tags")
        verify("speaker", "speaker-profile-tags")
        node("speaker-profile-save").assertIsDisplayed()
        verify("speaker-save", "speaker-profile-save")
    }

    @Test fun apiKeyUsesSecureKeyboardAndKeepsSaveVisible() {
        settings("settings-providers", "providers-expand", "provider-configure-NOTES")
        node("provider-class-NETWORK").performScrollTo().performClick()
        node("provider-deepseek").performScrollTo().performClick()
        node("provider-endpoint").assertTextContains("https://api.deepseek.com", substring = true)
        node("provider-key").performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        type("provider-key", "fake-input-only-".repeat(5))
        verify("key", "provider-key", "provider-save")
        node("provider-key").performImeAction()
        waitKeyboard(owner("provider-key"), false)
        node("provider-save").assertIsEnabled().assertIsDisplayed()
        type("provider-key", "dummy-again")
        verify("key-repeat", "provider-key", "provider-save")
        node("provider-key").performTextReplacement("")
    }

    @Test fun speechApiKeyStaysReachable() {
        settings("settings-providers", "providers-expand", "provider-configure-ASR")
        node("provider-class-DEEPGRAM").performScrollTo().performClick()
        node("provider-key").performScrollTo()
        type("provider-key", "dummy-input-only")
        verify("speech-key", "provider-key", "provider-save")
        backFromKeyboard("provider-key")
        node("provider-save").assertIsDisplayed()
        node("provider-key").performTextReplacement("")
    }

    @Test fun providerEditor() {
        settings("settings-providers", "providers-expand", "provider-configure-NOTES")
        node("provider-class-NETWORK").performScrollTo().performClick()
        node("provider-model").performScrollTo()
        type("provider-model")
        verify("provider", "provider-model")
        node("provider-save").assertIsDisplayed()
        verify("provider-save", "provider-save")
    }
}
