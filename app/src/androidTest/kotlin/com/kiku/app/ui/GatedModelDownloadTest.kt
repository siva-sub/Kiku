package com.kiku.app.ui

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.core.SlotName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GatedModelDownloadTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cancellingClearsThePromptAndOnlyConfirmationRequestsAGatedInstall() {
        val id = "live-voxnexus-en-zh-int8"
        val controller = FakeAppController(AppSnapshot(
            consentAccepted = true,
            setupComplete = true,
            models = listOf(TestData.modelRow(id, slot = SlotName.LIVE_ASR))
        ))
        compose.setContent { KikuApp(controller) }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-models"))
        compose.onNodeWithTag("settings-models").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("model-install-$id"))
        val download = compose.onNodeWithTag("model-install-$id")
        download.performScrollTo().performClick()
        compose.onNodeWithTag("voxnexus-english").assertHasClickAction()
        compose.onNodeWithTag("voxnexus-chinese").assertHasClickAction()
        compose.onNodeWithTag("voxnexus-register").assertHasClickAction()
        compose.onNodeWithTag("voxnexus-create-token").assertHasClickAction()
        compose.onNodeWithText("Commercial use", substring = true).assertExists()
        val confirm = compose.onNodeWithTag("voxnexus-confirm")
        confirm.assertIsNotEnabled()
        compose.onNodeWithTag("voxnexus-token").performScrollTo().performTextInput("hf_fixture")
        compose.onNodeWithTag("voxnexus-cancel").performClick()
        assertTrue(controller.actions.none { it.startsWith("install") })
        download.performScrollTo().performClick()
        confirm.assertIsNotEnabled()
        compose.onNodeWithTag("voxnexus-token").performScrollTo().performTextInput("hf_fixture")
        confirm.performClick()
        compose.onNodeWithTag("voxnexus-token").assertDoesNotExist()
        assertEquals(listOf("installGatedModel:$id"), controller.actions.filter { it.startsWith("install") })
    }
}
