package com.kiku.app.ui

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsVisibilityTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun masterSwitchHidesOnlyAiAndKeepsSpeechFilesAndPersonalNotesAvailable() {
        val controller = FakeAppController(AppSnapshot(
            consentAccepted = true, setupComplete = true,
            models = listOf(TestData.modelRow("speech", slot = SlotName.LIVE_ASR), TestData.modelRow("notes"))
        ))
        compose.setContent { KikuApp(controller) }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithTag("ai-enabled").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("Chat").assertDoesNotExist()
        compose.onNodeWithText("Notes").assertExists()
        compose.onNodeWithTag("settings-suggestions").assertDoesNotExist()

        openPage("providers")
        compose.onNodeWithTag("provider-configure-ASR").assertExists()
        compose.onNodeWithTag("provider-configure-NOTES").assertDoesNotExist()
        compose.onNodeWithTag("settings-back").performClick()

        openPage("models")
        compose.onNodeWithTag("model-role-live").assertExists()
        compose.onNodeWithTag("model-role-notes").assertDoesNotExist()
        compose.onNodeWithTag("settings-back").performClick()

        openPage("files")
        compose.onNodeWithTag("choose-knowledge-folder").assertDoesNotExist()
        compose.onNodeWithTag("choose-notes-folder").assertExists()
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("ai-enabled"))
        compose.onNodeWithTag("ai-enabled").performClick().assertIsOn()
        compose.onNodeWithText("Chat").assertExists()
        openPage("suggestions")
        compose.onNodeWithTag("verbosity-BALANCED").assertExists()
    }

    @Test
    fun floatingOptionsAreExplicitAndDoNotAdvertiseSuggestionsWithAiOff() {
        val controller = FakeAppController(AppSnapshot(
            consentAccepted = true, setupComplete = true, aiEnabled = false,
            liveSurface = LiveSurfaceState(floatingControlsEnabled = true)
        ))
        compose.setContent { KikuApp(controller) }
        compose.onNodeWithText("Settings").performClick()
        openPage("recording")
        compose.onNodeWithTag("floating-controls").assertIsOn()
        compose.onNodeWithText("Show transcript previews").assertExists()
        compose.onNodeWithText("Show transcript and suggestion previews").assertDoesNotExist()
        compose.onNodeWithTag("floating-preview").assertIsOff().performClick()
        assertTrue("floatingPreview:true" in controller.actions)
        assertTrue("requestOverlayAccess" !in controller.actions)
    }

    @Test
    fun staleAiConsentCannotBlockTheRecorderWhenAiIsOff() {
        val controller = FakeAppController(AppSnapshot(
            consentAccepted = true, setupComplete = true, aiEnabled = false, pendingEgressRole = Role.NOTES
        ))
        compose.setContent { KikuApp(controller) }
        compose.onNodeWithTag("egress-sheet").assertDoesNotExist()
        compose.onNodeWithTag("start-disc").assertExists()
    }

    private fun openPage(name: String) {
        val tag = "settings-$name"
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
    }
}
