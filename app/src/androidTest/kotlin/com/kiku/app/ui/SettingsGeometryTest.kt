package com.kiku.app.ui

import android.graphics.Bitmap
import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.core.SessionPhase
import com.kiku.core.SlotName
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Draw only a fake controller in the test activity, never the device screen or personal status icons. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalComposeUiApi::class)
class SettingsGeometryTest {
    @get:Rule val compose = createComposeRule()
    private val problem = "Cannot open the recording. " + "Check that the selected file is still available. ".repeat(12)
    private val status = "An earlier operation completed"
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun rect(tag: String) = node(tag).fetchSemanticsNode().boundsInRoot
    private var scale = 1f
    private fun show(error: Boolean = false, large: Boolean = false, settings: Boolean = true, live: Boolean = false) {
        val source = TestData.document()
        val cue = com.kiku.core.SpeechCue("whispering", 320, 930, "ElevenLabs")
        val meeting = source.copy(transcript = source.transcript.map {
            if (it.id == "u1") it.copy(speechCues = listOf(cue)) else it
        })
        val sessions = listOf(
            FakeAppController.summary(meeting.id, meeting.title),
            FakeAppController.summary("follow-up", "Design review and next steps"),
            FakeAppController.summary("week", "Weekly planning")
        )
        val snapshot = AppSnapshot(setupComplete = true, consentAccepted = true,
            sessions = sessions, liveSessionId = if (live) meeting.id else null,
            phase = if (live) SessionPhase.RECORDING else SessionPhase.IDLE,
            captureTier = if (live) com.kiku.core.CaptureTier.PLAYBACK else com.kiku.core.CaptureTier.MIC_ONLY,
            elapsedMs = if (live) 4_200_000L else 0L,
            transcript = if (live) meeting.transcript else emptyList(),
            profiles = listOf(TestData.profile()), error = problem.takeIf { error },
            status = if (error) status else "Ready",
            selectedModels = mapOf(SlotName.LIVE_ASR.name to "speech", SlotName.NOTES.name to "notes"),
            models = listOf(TestData.modelRow("speech", installed = true, slot = SlotName.LIVE_ASR),
                TestData.modelRow("notes", installed = true)))
        val controller = FakeAppController(snapshot).apply { installDocument(meeting) }
        compose.setContent {
            scale = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(scale, fontScale = if (large) 1.55f else 1f)) {
                InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) {
                    KikuApp(controller, Modifier.testTag("audit-root"))
                }
            }
        }
        if (settings) compose.onNodeWithText("Settings").performClick()
        val view = (node("audit-root").fetchSemanticsNode().root as ViewRootForTest).view
        compose.runOnIdle {
            view.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, (48 * scale).toInt(), 0, 0))
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, (24 * scale).toInt())).build())
        }
        compose.waitForIdle()
    }
    private fun photo(name: String) {
        if (InstrumentationRegistry.getArguments().getString("kiku.visual") != "1") return
        val target = if (name.startsWith("actions")) compose.onNode(isDialog()) else node("audit-root")
        val bitmap = target.captureToImage().asAndroidBitmap()
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        File(cache, "geometry-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun page(name: String) {
        val tag = "settings-$name"
        node("settings-list").performScrollToNode(hasTestTag(tag))
        node(tag).performClick()
        photo(name)
        node("settings-back").performClick()
    }
    @Test fun rowsRespectTheSafeAreaAndReturnToTheSameListPosition() {
        show()
        photo("index")
        val first = rect("ai-enabled")
        assertTrue(rect("tab-bar").bottom <= rect("audit-root").bottom - 24 * scale + 1)
        assertTrue(first.top >= 100 * scale)
        page("recording")
        assertEquals(first.top, rect("ai-enabled").top, 1f)
        page("files")
        page("providers")
        page("models")
        page("appearance")
        page("speakers")
        page("suggestions")
        page("lab")
        photo("lower")
    }
    @Test fun compactHeaderAndSectionLabelsLineUpWithCards() {
        show()
        val card = rect("settings-recording")
        val title = compose.onNode(hasText("Settings") and hasAnyAncestor(hasTestTag("settings-header")))
            .fetchSemanticsNode().boundsInRoot
        val section = compose.onNodeWithText("Meetings").fetchSemanticsNode().boundsInRoot
        assertTrue("Title should fit a compact line", title.height / scale <= 29f)
        assertEquals(16f, card.left / scale, 0.5f)
        assertEquals(card.left, title.left, 1f)
        assertEquals(title.left, section.left, 1f)
    }
    @Test fun landingCardsHaveMatchingGuttersAndSeparateHitAreas() {
        show()
        val recording = rect("settings-recording")
        val speakers = rect("settings-speakers")
        val files = rect("settings-files")
        for ((a, b) in listOf(recording to speakers, speakers to files)) {
            assertEquals(12f, (b.top - a.bottom) / scale, 0.8f)
            assertEquals(a.left, b.left, 1f)
            assertEquals(a.right, b.right, 1f)
        }
        assertTrue(rect("settings-appearance").top - files.bottom >= 48f * scale)
    }
    @Test fun transientStatusIconsDoNotMoveTheHeaderOrHideTopControls() {
        show()
        val top = rect("settings-header").top
        assertEquals(48f, top / scale, 1f)
        val view = (node("audit-root").fetchSemanticsNode().root as ViewRootForTest).view
        compose.runOnIdle {
            val bars = WindowInsets.Type.statusBars()
            view.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(bars, Insets.NONE).setVisible(bars, false)
                .setInsetsIgnoringVisibility(bars, Insets.of(0, (48 * scale).toInt(), 0, 0))
                .build())
        }
        assertEquals(top, rect("settings-header").top, 1f)
        assertTrue(rect("ai-enabled").top >= rect("settings-header").bottom + 7f * scale)
    }
    @Test fun systemGestureInsetContinuesTheBarWithoutCoveringTheLabels() {
        show()
        val bounds = rect("tab-bar")
        val png = node("audit-root").captureToImage().asAndroidBitmap()
        val x = (6 * scale).toInt()
        assertEquals(24f, (png.height - bounds.bottom) / scale, 1f)
        assertEquals(png.getPixel(x, bounds.bottom.toInt() - 2), png.getPixel(x, png.height - 2))
    }
    @Test fun dayThemeAndBackKeepTheSameCardGeometry() {
        show()
        val tag = "settings-appearance"
        node("settings-list").performScrollToNode(hasTestTag(tag))
        val before = rect(tag)
        node(tag).performClick()
        node("theme-mode-LIGHT").performScrollTo().performClick()
        node("settings-back").performClick()
        assertEquals(before, rect(tag))
        photo("light")
        node(tag).performClick()
        node("theme-mode-SYSTEM").performScrollTo().performClick()
        node("settings-back").performClick()
    }
    @Test fun errorDoesNotCrowdOutControlsOrRepeatAnOldSuccess() {
        show(error = true, large = true)
        photo("error")
        node("ai-enabled").assertIsDisplayed()
        compose.onNodeWithText(status).assertDoesNotExist()
        val notice = rect("app-notice")
        assertTrue(notice.top >= 48 * scale && notice.height < 114 * scale)
        node("app-notice-message").performClick()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        node("app-notice").assertDoesNotExist()
        node("ai-enabled").assertIsDisplayed()
        photo("large")
    }
    private fun meetingScreens(large: Boolean) {
        show(large = large, settings = false)
        val suffix = if (large) "-large" else ""
        photo("now$suffix")
        compose.onNodeWithText("Sessions").performClick()
        photo("sessions$suffix")
        val first = rect("session-row-${TestData.SESSION_ID}")
        val next = rect("session-row-follow-up")
        compose.onNodeWithText("Chat").performClick()
        photo("chat$suffix")
        assertTrue(rect("chat-question").top - rect("chat-model").bottom >= 252 * scale)
        compose.onNodeWithText("Notes").performClick()
        photo("notes$suffix")
        assertEquals(rect("notes-ALL").height, rect("notes-SUMMARIES").height, 1f)
        val note = rect("notes-session-${TestData.SESSION_ID}")
        val secondNote = rect("notes-session-follow-up")
        node("notes-session-${TestData.SESSION_ID}").performClick()
        photo("editor$suffix")
        node("pane-transcript").performClick()
        photo("transcript$suffix")
        node("redo-meeting-edit").assertIsDisplayed()
        assertTrue(rect("redo-meeting-edit").width >= 47 * scale)
        assertTrue(rect("undo-meeting-edit").width >= 47 * scale)
        assertTrue(rect("session-transcript").height >= 200 * scale)
        compose.onNodeWithContentDescription("Meeting actions").performClick()
        photo("actions$suffix")
        assertEquals(12f, (next.top - first.bottom) / scale, 0.8f)
        assertEquals(12f, (secondNote.top - note.bottom) / scale, 0.8f)
    }
    @Test fun libraryCardsMatchAtDefaultSize() = meetingScreens(large = false)
    @Test fun libraryCardsMatchWithEnlargedText() = meetingScreens(large = true)
    @Test fun recordingControlsStayAccessibleWithEnlargedText() {
        show(large = true, settings = false, live = true)
        photo("live-large")
        assertTrue(rect("meter-mic").width >= 24 * scale)
        assertTrue(rect("meter-system").width >= 24 * scale)
        node("live-dock").assertIsDisplayed()
        compose.onNodeWithContentDescription("Ask about this meeting").performClick()
        photo("ask-large")
        node("ask-input").assertIsDisplayed()
        assertTrue(rect("ask-input").bottom < rect("audit-root").bottom - 26 * scale)
    }
}
