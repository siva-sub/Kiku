package com.kiku.app.overlay

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.LiveSurfaceAction
import com.kiku.app.controller.QuickAsk
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.controller.SurfaceAccess
import com.kiku.app.controller.SurfaceModelHealth
import com.kiku.app.controller.SurfaceSuggestion
import com.kiku.app.controller.SurfaceTranscriptLine
import com.kiku.app.ui.KikuTheme
import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Synthetic-state preview. It deliberately uses no AppController, no capture service, no microphone,
 * permission request, provider or network: the fixture below is the whole world this window sees.
 */
@RunWith(AndroidJUnit4::class)
class LiveSurfacePreviewTest {
    @get:Rule
    val compose = createComposeRule()

    private val actions = mutableListOf<LiveSurfaceAction>()
    private val fixture = LiveSurfaceState(
        sessionId = "fixture-session",
        phase = SessionPhase.RECORDING,
        elapsedMs = 65_000,
        micLevel = 0.4f,
        systemLevel = 0.7f,
        captureTier = CaptureTier.PLAYBACK,
        modelHealth = SurfaceModelHealth.READY,
        suggestion = SurfaceSuggestion(
            id = "fixture-suggestion",
            kind = SuggestionKind.PUSHBACK,
            evidenceCount = 2,
            previewLine = "The 40-seat floor is the sticking point.",
            isAskResult = false,
            trigger = TriggerKind.CLAIM,
            unreadCount = 2
        ),
        transcriptLines = listOf(
            SurfaceTranscriptLine("fixture-final", "Ana", "We can offer the 40-seat floor.", false),
            SurfaceTranscriptLine("fixture-provisional", "You", "That should work for the pilot.", true)
        ),
        previewEnabled = true,
        floatingControlsEnabled = true,
        overlayAccess = SurfaceAccess.GRANTED,
        notificationAvailable = true
    )

    private fun show(state: LiveSurfaceState) {
        compose.setContent {
            KikuTheme {
                LiveSurfacePanel(
                    state = state,
                    onAction = { action -> actions += action },
                    drag = LiveSurfaceDragCallbacks()
                )
            }
        }
    }

    @Test
    fun compactControlsShowTruthfulStateAndDispatchSessionBoundActions() {
        show(fixture)
        compose.onNodeWithTag("live-surface-bubble").assertExists()
        compose.onNodeWithTag("live-surface-bubble").performClick()

        compose.onNodeWithTag("live-surface-controls").assertExists()
        compose.onNodeWithText("01:05").assertExists()
        compose.onNodeWithText("Mic + app audio").assertExists()
        compose.onNodeWithText("Models: ready").assertExists()
        compose.onNodeWithText("Show prompt").assertExists()
        compose.onNodeWithText("The 40-seat floor is the sticking point.").assertDoesNotExist()

        compose.onNodeWithTag("live-surface-pause").performClick()
        compose.onNodeWithTag("live-surface-mute").performClick()
        compose.onNodeWithTag("live-surface-open-kiku").performClick()
        compose.onNodeWithTag("live-surface-stop").performClick()

        assertEquals(
            listOf(
                LiveSurfaceAction.TogglePause("fixture-session"),
                LiveSurfaceAction.ToggleMute("fixture-session"),
                LiveSurfaceAction.OpenKiku,
                LiveSurfaceAction.Stop("fixture-session")
            ),
            actions
        )
    }

    @Test
    fun theBadgeRequiresAnExplicitTapAndOpensOnlyTheLatestPromptNotTheTranscript() {
        show(fixture)
        compose.onNodeWithText("2 new prompts").assertExists()
        compose.onNodeWithText("Pushback").assertDoesNotExist()
        compose.onNodeWithText("The 40-seat floor is the sticking point.").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-prompt-badge").performClick()
        compose.onNodeWithText("The 40-seat floor is the sticking point.").assertExists()
        compose.onNodeWithText("A source may contradict a claim.").assertExists()
        compose.onNodeWithTag("live-surface-transcript-0").assertDoesNotExist()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithTag("live-surface-citations").performClick()
        compose.onNodeWithTag("live-surface-ask").performClick()
        compose.onNodeWithTag("live-surface-dismiss-prompt").performClick()
        assertEquals(
            listOf(
                LiveSurfaceAction.ReadPrompt("fixture-session", "fixture-suggestion"),
                LiveSurfaceAction.OpenCitations("fixture-session", "fixture-suggestion"),
                LiveSurfaceAction.OpenAsk("fixture-session", "fixture-suggestion"),
                LiveSurfaceAction.DismissPrompt("fixture-session", "fixture-suggestion")
            ),
            actions
        )
    }

    @Test
    fun aNewArrivalNeverInheritsPermissionToRevealThePreviousCard() {
        val state = mutableStateOf(fixture)
        compose.setContent { KikuTheme { LiveSurfacePanel(state.value, { actions += it }) } }
        compose.onNodeWithTag("live-surface-bubble").performClick()
        compose.onNodeWithTag("live-surface-suggestion").performClick()
        compose.onNodeWithText("The 40-seat floor is the sticking point.").assertExists()
        compose.runOnIdle {
            state.value = fixture.copy(suggestion = fixture.suggestion?.copy(id = "next", previewLine = "New topic"))
        }
        compose.onNodeWithText("New topic").assertDoesNotExist()
        compose.onNodeWithText("The 40-seat floor is the sticking point.").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-dismiss-prompt").performClick()
        assertEquals(LiveSurfaceAction.DismissPrompt("fixture-session", "next"), actions.last())
    }

    @Test
    fun expandedShowsBoundedLinesAndAskHasNoOverlayInput() {
        show(fixture)
        compose.onNodeWithTag("live-surface-bubble").performClick()
        compose.onNodeWithTag("live-surface-expand").performClick()

        compose.onNodeWithTag("live-surface-expanded").assertExists()
        compose.onNodeWithTag("live-surface-transcript-0").assertExists()
        compose.onNodeWithTag("live-surface-provisional").assertExists()
        compose.onNodeWithText("Provisional").assertExists()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)

        compose.onNodeWithTag("live-surface-quick-decisions").performScrollTo().performClick()
        compose.onNodeWithTag("live-surface-citations").performScrollTo().performClick()
        compose.onNodeWithTag("live-surface-ask").performScrollTo().performClick()
        assertEquals(
            listOf(
                LiveSurfaceAction.AskQuick("fixture-session", QuickAsk.DECISIONS),
                LiveSurfaceAction.OpenCitations("fixture-session", "fixture-suggestion"),
                LiveSurfaceAction.OpenAsk("fixture-session", "fixture-suggestion")
            ),
            actions
        )
    }

    @Test
    fun disabledPreviewKeepsSuggestionTextOutOfTheWindow() {
        val noPreview = fixture.copy(
            previewEnabled = false,
            suggestion = fixture.suggestion?.copy(previewLine = null)
        )
        show(noPreview)
        compose.onNodeWithTag("live-surface-prompt-badge").performClick()
        assertEquals(LiveSurfaceAction.OpenCitations("fixture-session", "fixture-suggestion"), actions.single())
        compose.onNodeWithTag("live-surface-bubble").performClick()
        compose.onNodeWithTag("live-surface-suggestion").assertExists()
        compose.onNodeWithText("Read in Kiku").assertExists()
        compose.onNodeWithText("The 40-seat floor is the sticking point.").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-suggestion").performClick()
        assertEquals(2, actions.size)
        assertEquals(actions.first(), actions.last())
        compose.onNodeWithTag("live-surface-expand").performClick()
        compose.onNodeWithTag("live-surface-transcript-0").assertDoesNotExist()
        compose.onNodeWithText("We can offer the 40-seat floor.").assertDoesNotExist()
        compose.onNodeWithText("The 40-seat floor is the sticking point.").assertDoesNotExist()
    }

    @Test
    fun recordingOptionsAreAvailableWithNoSuggestionAndNoAiActionsWhenOff() {
        show(fixture.copy(aiEnabled = false))
        compose.onNodeWithTag("live-surface-prompt-badge").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-bubble").performClick()
        compose.onNodeWithTag("live-surface-suggestion").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-dismiss-prompt").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-ask").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-expand").performClick()
        compose.onNodeWithTag("live-surface-transcript-0").assertExists()
        compose.onNodeWithTag("live-surface-ask").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-quick-decisions").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-citations").assertDoesNotExist()
        compose.onNodeWithTag("live-surface-dismiss").performClick()
        compose.onNodeWithTag("live-surface-bubble").assertExists()
        assertEquals(emptyList<LiveSurfaceAction>(), actions)
    }

    @Test
    fun optionsShowQuickActionsBeforeAnySuggestionArrives() {
        show(fixture.copy(suggestion = null))
        compose.onNodeWithTag("live-surface-bubble").performClick()
        compose.onNodeWithTag("live-surface-expand").performClick()
        compose.onNodeWithTag("live-surface-quick-summary").performScrollTo().performClick()
        assertEquals(listOf(LiveSurfaceAction.AskQuick("fixture-session", QuickAsk.SUMMARY)), actions)
    }

    @Test
    fun notificationsOffIsStatedWithoutRequestingPermission() {
        show(fixture.copy(notificationAvailable = false))
        compose.onNodeWithTag("live-surface-bubble").performClick()
        compose.onNodeWithText(
            "Notifications are off. Some apps hide overlays; keep Kiku reachable for controls."
        ).assertExists()
        compose.onNodeWithText("Settings").performClick()
        assertEquals(listOf(LiveSurfaceAction.OpenNotificationSettings), actions)
    }
}
