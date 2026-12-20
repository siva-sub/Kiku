package com.kiku.app.ui

import android.Manifest
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.down
import androidx.compose.ui.test.up
import androidx.compose.ui.test.center
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.core.Evidence
import com.kiku.core.Perspective
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionDecision
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import com.kiku.pipeline.gateway.Role
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KikuAppTest {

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
    fun consentThenPermissionsThenTabs() {
        val controller = FakeAppController(AppSnapshot(consentAccepted = false))
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithTag("consent-card").assertExists()
        compose.onNodeWithTag("consent-agree").assertIsNotEnabled()
        compose.onNodeWithText("I understand and accept these obligations").performScrollTo().performClick()
        compose.onNodeWithTag("consent-agree").performScrollTo().performClick()

        compose.onNodeWithTag("permissions-card").assertExists()
        compose.onNodeWithTag("onboarding-continue").performScrollTo().performClick()
        compose.onNodeWithText("Step 3 of 4 · Models and providers").assertExists()
        compose.onNodeWithTag("onboarding-continue").performScrollTo().performClick()
        compose.onNodeWithText("Step 4 of 4 · First meeting").assertExists()
        compose.onNodeWithTag("setup-finish").performScrollTo().performClick()
        compose.onNodeWithTag("tab-bar").assertExists()
        org.junit.Assert.assertTrue(controller.actions.contains("acknowledgeRecordingConsent"))
        org.junit.Assert.assertTrue(controller.actions.contains("completeSetup"))
    }

    @Test
    fun setupNamesTheDownloadAndDoesNotStartItUntilTapped() {
        val models = listOf(
            TestData.modelRow("live", slot = com.kiku.core.SlotName.LIVE_ASR),
            TestData.modelRow("vad", slot = com.kiku.core.SlotName.VAD),
            TestData.modelRow("notes", slot = com.kiku.core.SlotName.NOTES)
        )
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = false,
                models = models,
                selectedModels = mapOf(
                    com.kiku.core.SlotName.LIVE_ASR.name to "live",
                    com.kiku.core.SlotName.VAD.name to "vad",
                    com.kiku.core.SlotName.NOTES.name to "notes"
                )
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithTag("onboarding-continue").performScrollTo().performClick()
        compose.onNodeWithTag("setup-download-required").performScrollTo().assertExists()
        org.junit.Assert.assertTrue(controller.actions.none { it.startsWith("installModel") })
        compose.onNodeWithTag("setup-download-required").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("installModel:live"))
        org.junit.Assert.assertTrue(controller.actions.contains("installModel:vad"))
        org.junit.Assert.assertTrue(controller.actions.contains("installModel:notes"))
        compose.onNodeWithTag("onboarding-continue").performScrollTo().performClick()
        compose.onNodeWithTag("setup-finish").performScrollTo().performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("completeSetup"))
    }

    @Test
    fun startDiscPreparesOnDownAndCommitsOnUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(
            "microphone permission is required for the start-disc gesture",
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        )
        val controller = FakeAppController(AppSnapshot(consentAccepted = true, setupComplete = true))
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithTag("start-disc").performTouchInput {
            down(center)
            up()
        }

        compose.onNodeWithTag("live-dock").assertExists()
        org.junit.Assert.assertTrue(controller.actions.contains("prepareStart"))
        org.junit.Assert.assertTrue(controller.actions.any { it.startsWith("commitStart") })
    }

    @Test
    fun liveDockActionsAndProvisionalIsNotInteractive() {
        val transcript = TestData.transcript()
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                liveSessionId = "live",
                phase = com.kiku.core.SessionPhase.RECORDING,
                elapsedMs = 65_000,
                transcript = transcript,
                provisional = "and the next item is",
                captureTier = com.kiku.core.CaptureTier.PLAYBACK,
                micLevel = 0.4f,
                remoteLevel = 0.7f
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithTag("live-dock").assertExists()
        compose.onNodeWithTag("meter-mic").assertExists()
        compose.onNodeWithTag("meter-system").assertExists()
        compose.onNodeWithTag("provisional-line").assertExists().assertHasNoClickAction()
        compose.onNodeWithText("1:05").assertExists()

        compose.onNodeWithContentDescription("Pause recording").performClick()
        compose.onNodeWithContentDescription("Mute microphone").performClick()
        compose.onNodeWithText("Stop & save").performClick()

        org.junit.Assert.assertTrue(controller.actions.contains("pauseResume"))
        org.junit.Assert.assertTrue(controller.actions.contains("toggleMute"))
        org.junit.Assert.assertTrue(controller.actions.contains("stop"))
    }

    @Test
    fun discardRequiresExplicitConfirmationAndCancelKeepsRecording() {
        val controller = FakeAppController(AppSnapshot(
            consentAccepted = true, setupComplete = true, liveSessionId = "live",
            phase = com.kiku.core.SessionPhase.RECORDING, speechQueued = true
        ))
        compose.setContent { KikuApp(controller) }
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Stop & save").assertExists()
        org.junit.Assert.assertFalse(controller.actions.any { it == "stop" || it.startsWith("discard:") })
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText("Move to Trash").performClick()
        org.junit.Assert.assertEquals(1, controller.actions.count { it == "discard:live" })
        org.junit.Assert.assertFalse(controller.actions.contains("stop"))
    }

    @Test
    fun destinationsStayReachableWhileRecordingAndTheDockIsShared() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                liveSessionId = "live",
                phase = com.kiku.core.SessionPhase.RECORDING,
                transcript = TestData.transcript()
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithTag("live-dock").assertExists()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithTag("settings-list").assertExists()
        compose.onNodeWithTag("live-dock").assertExists()
        compose.onNodeWithTag("tab-bar").assertExists()
        org.junit.Assert.assertTrue(!controller.actions.contains("stop"))
    }

    @Test
    fun suggestionPeekOpensSheetAndSendsFeedbackAndAsk() {
        val suggestion = Suggestion(
            id = "sug",
            kind = SuggestionKind.PUSHBACK,
            angle = "seat floor",
            text = "Their finance team may push back on the 40-seat floor.",
            evidence = listOf(Evidence("pricing.md", "Pricing > Floors", "The floor is 40 seats.", 0.82)),
            decision = SuggestionDecision(true, 0.9, 0.8, 0.7, 0.6, "above all thresholds", TriggerKind.CLAIM),
            shownAtMs = 2_000,
            perspective = Perspective.THEIR_CLAIM,
            subjectUtteranceId = "u2"
        )
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                liveSessionId = "live",
                phase = com.kiku.core.SessionPhase.RECORDING,
                transcript = TestData.transcript(),
                suggestions = listOf(suggestion)
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithTag("suggestion-peek").performClick()
        compose.onNodeWithTag("suggestion-sheet").assertExists()
        compose.onNodeWithText("Why this appeared").performClick()
        compose.onNodeWithText("Recorded reason: above all thresholds").assertExists()
        compose.onNodeWithText("Helpful").performScrollTo().performClick()
        compose.onNodeWithTag("ask-input").performScrollTo().performTextInput("What did they decide?")
        compose.onNodeWithTag("ask-send").performScrollTo().performClick()

        org.junit.Assert.assertTrue(controller.actions.contains("feedback:sug:HELPFUL"))
        org.junit.Assert.assertTrue(controller.actions.contains("ask:What did they decide?"))
    }

    @Test
    fun askIsReachableWhenNoSuggestionWasSurfaced() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                liveSessionId = "live",
                phase = com.kiku.core.SessionPhase.RECORDING,
                transcript = TestData.transcript(),
                suggestions = emptyList()
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithTag("suggestion-peek").assertDoesNotExist()
        compose.onNodeWithContentDescription("Ask about this meeting").performClick()
        compose.onNodeWithTag("suggestion-sheet").assertExists()
        compose.onNodeWithText("No suggestion yet").assertExists()
        compose.onNodeWithTag("ask-input").performScrollTo().performTextInput("What is still open?")
        compose.onNodeWithTag("ask-send").performScrollTo().performClick()

        org.junit.Assert.assertTrue(controller.actions.contains("ask:What is still open?"))
    }

    @Test
    fun egressConsentIsPerMeetingAndCallsTheController() {
        val controller = FakeAppController(
            AppSnapshot(
                consentAccepted = true,
                setupComplete = true,
                liveSessionId = "live",
                phase = com.kiku.core.SessionPhase.RECORDING,
                transcript = TestData.transcript(),
                pendingEgressRole = Role.NOTES,
                egressDescription = "Notes role: about 2 kB of transcript text to the configured host."
            )
        )
        compose.setContent { KikuApp(controller) }

        compose.onNodeWithTag("egress-sheet").assertExists()
        compose.onNodeWithTag("egress-allow").performClick()
        org.junit.Assert.assertTrue(controller.actions.contains("grantEgress:NOTES"))
    }
}
