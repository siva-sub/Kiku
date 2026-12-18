package com.kiku.app.ui

import android.Manifest
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KikuDetailAndSettingsTest {

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun grantMicrophone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        runCatching {
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName,
                Manifest.permission.RECORD_AUDIO
            )
        }
    }

    @Test
    fun notesEditsGenerateRestoreAndCitationPeek() {
        val controller = FakeAppController(
            initial = AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                sessions = listOf(FakeAppController.summary(TestData.SESSION_ID, "Acme renewal"))
            )
        )
        controller.installDocument(TestData.document())
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("session-row-${TestData.SESSION_ID}").performClick()
        compose.onNodeWithText("Acme renewal").assertExists()
        compose.onNodeWithTag("pane-notes").performClick()

        compose.onNodeWithTag("my-notes-input").performTextReplacement("ask about SSO timeline")
        compose.onNodeWithTag("my-notes-save").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("saveMyNotes:${TestData.SESSION_ID}"))

        compose.onNodeWithText("Generic").performScrollTo().performClick()
        compose.onNodeWithTag("generate-notes").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("generateNotes:${TestData.SESSION_ID}:generic"))

        compose.onNodeWithTag("session-notes").performScrollToNode(hasTestTag("version-0"))
        compose.onNodeWithTag("version-0").performClick()
        compose.onNodeWithTag("restore-version").performScrollTo().performClick()
        compose.runOnIdle {
            org.junit.Assert.assertTrue("Restore actions: ${controller.actions}",
                controller.actions.contains("restoreVersion:${TestData.SESSION_ID}:0"))
        }

        compose.onNodeWithTag("session-notes").performScrollToNode(hasTestTag("note-bullet-1"))
        compose.onNodeWithText("edited").assertExists()
        compose.onNodeWithTag("session-notes").performScrollToNode(hasTestTag("citation-u2"))
        compose.onNodeWithTag("citation-u2").performClick()
        compose.onNodeWithTag("citation-peek").assertExists()
        compose.onNodeWithTag("citation-open-transcript").performClick()
        compose.onNodeWithTag("session-transcript").assertExists()
    }

    @Test
    fun copyAsMarkdownIsARealClipboardAction() {
        val controller = FakeAppController(
            initial = AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                sessions = listOf(FakeAppController.summary(TestData.SESSION_ID, "Acme renewal"))
            )
        )
        controller.installDocument(TestData.document())
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithTag("session-row-${TestData.SESSION_ID}").performClick()
        compose.onNodeWithContentDescription("Meeting actions").performClick()
        compose.onNodeWithText("Copy as markdown").performClick()
        compose.onNodeWithText("Meeting markdown copied; private x_kiku fields are not included").assertExists()
    }

    @Test
    fun settingsModelsProvidersBiometricsAndAutomationDispatchControllerActions() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                models = listOf(
                    TestData.modelRow("m1", installed = false),
                    TestData.modelRow("m2", installed = true)
                )
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-models"))
        compose.onNodeWithTag("settings-models").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("model-m1"))
        compose.onNodeWithTag("model-install-m1").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("installModel:m1"))

        // Both fixtures share the Notes slot and are always visible now.
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("model-select-m2"))
        compose.onNodeWithTag("model-select-m2").performClick()
        compose.onNodeWithTag("model-verify-m2").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("selectModel:m2"))
        org.junit.Assert.assertTrue(controller.actions.contains("verifyModel:m2"))

        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-providers"))
        compose.onNodeWithTag("settings-providers").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("providers-expand"))
        compose.onNodeWithTag("providers-expand").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("provider-configure-NOTES"))
        compose.onNodeWithTag("provider-configure-NOTES").performClick()
        compose.onNodeWithText("Configure Notes").assertExists()
        compose.onNodeWithTag("provider-class-NETWORK").performScrollTo().performClick()
        compose.onNodeWithTag("provider-endpoint").performScrollTo()
        compose.onNodeWithTag("provider-endpoint").performTextInput("https://meeting.example/v1")
        compose.onNodeWithTag("provider-model").performScrollTo()
        compose.onNodeWithTag("provider-model").performTextInput("notes-model")
        compose.onNodeWithTag("provider-key").performScrollTo()
        compose.onNodeWithTag("provider-key").performTextInput("secret-key")
        compose.onNodeWithTag("provider-save").performClick()
        org.junit.Assert.assertTrue(
            controller.actions.any { it.startsWith("configureProvider:NOTES:NETWORK:secret-key") }
        )

        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-speakers"))
        compose.onNodeWithTag("settings-speakers").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("enrol-person"))
        compose.onNodeWithTag("enrol-person").performClick()
        compose.onNodeWithTag("enrol-name").performTextInput("Ana")
        compose.onNodeWithTag("enrol-confirm").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("enrolSpeaker:Ana:false"))

        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-lab"))
        compose.onNodeWithTag("settings-lab").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Meeting prompts"))
        compose.onNodeWithText("Meeting prompts").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("setMeetingDetectionEnabled:true"))
    }
}

@RunWith(AndroidJUnit4::class)
class SetupReviewUiTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun reviewSetupOpensWithoutChangingModels() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                models = listOf(TestData.modelRow("m1", installed = false))
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("settings-providers"))
        compose.onNodeWithTag("settings-providers").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("review-setup"))
        compose.onNodeWithTag("review-setup").performClick()
        compose.onNodeWithTag("review-setup-sheet").assertExists()
        compose.onNodeWithText("Close").performScrollTo().performClick()

        org.junit.Assert.assertTrue(
            controller.actions.none { it.startsWith("installModel") || it.startsWith("deleteModel") }
        )
    }
}
