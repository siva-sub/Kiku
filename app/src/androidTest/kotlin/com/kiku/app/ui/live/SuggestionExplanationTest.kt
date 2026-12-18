package com.kiku.app.ui.live

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.settings.SuggestionsSection
import com.kiku.core.Evidence
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionDecision
import com.kiku.core.SuggestionFeedback
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SuggestionExplanationTest {
    @get:Rule
    val compose = createComposeRule()

    private val card = Suggestion(
        id = "id", kind = SuggestionKind.PUSHBACK, angle = "quantity", text = "Check the quantity.",
        evidence = listOf(Evidence("Order", "Items", "Two copies", 0.9)),
        decision = SuggestionDecision(true, 0.9, 0.9, 0.9, 0.9, "meets thresholds", TriggerKind.CLAIM),
        shownAtMs = 100
    )

    @Test
    fun whyIsSpecificToTheCardAndAnExplicitAskDoesNotShowAutomaticGateScores() {
        val selected = mutableStateOf(card)
        val feedback = mutableListOf<Pair<String, SuggestionFeedback>>()
        val read = mutableListOf<String>()
        compose.setContent {
            KikuTheme {
                SuggestionSheet(
                    suggestions = listOf(selected.value), queryMessage = null,
                    onRead = { read += it },
                    onFeedback = { id, kind -> feedback += id to kind }, onAsk = {}, onDismiss = {}
                )
            }
        }
        compose.onNodeWithText("A source may contradict a claim.").assertExists()
        compose.onNodeWithText("Why this appeared").performScrollTo().performClick()
        compose.onNodeWithText("Recorded reason: meets thresholds").assertExists()
        compose.runOnIdle { selected.value = card.copy(id = "answer", isAskResult = true) }
        compose.onNodeWithText("You asked about this meeting.").assertExists()
        compose.onNodeWithText("Why this appeared").performScrollTo().performClick()
        compose.onNodeWithText("Ask skips the automatic checks but still requires evidence.").assertExists()
        compose.onNodeWithText("Recorded reason: meets thresholds").assertDoesNotExist()
        compose.onNodeWithText("Two copies").assertExists()
        assertEquals(listOf("id", "answer"), read)
        compose.onNodeWithText("Dismiss").performScrollTo().performClick()
        assertEquals(listOf("answer" to SuggestionFeedback.DISMISSED), feedback)
    }

    @Test
    fun eachEarlierPromptCanRevealItsOwnSources() {
        val earlier = card.copy(
            id = "earlier", text = "Check shipping.",
            evidence = listOf(Evidence("Order", "Shipping", "Ship on Tuesday", 0.8))
        )
        compose.setContent {
            KikuTheme {
                SuggestionSheet(
                    suggestions = listOf(card, earlier), queryMessage = null,
                    onFeedback = { _, _ -> }, onAsk = {}, onDismiss = {}
                )
            }
        }
        compose.onNodeWithText("Ship on Tuesday").assertDoesNotExist()
        compose.onNodeWithText("Show sources").performScrollTo().performClick()
        compose.onNodeWithText("Ship on Tuesday").assertExists()
        compose.onNodeWithText("Hide sources").performScrollTo().performClick()
        compose.onNodeWithText("Ship on Tuesday").assertDoesNotExist()
    }

    @Test
    fun suggestionsExplainCuesAndLimitsOnlyWithAiOn() {
        val enabled = mutableStateOf(true)
        compose.setContent {
            KikuTheme { Column { SuggestionsSection(AppSnapshot(aiEnabled = enabled.value)) {} } }
        }
        compose.onNodeWithText("When prompts appear").assertExists()
        compose.onNodeWithText("A new topic can appear sooner.", substring = true).assertExists()
        compose.onNodeWithTag("verbosity-BALANCED").assertExists()
        compose.runOnIdle { enabled.value = false }
        compose.onNodeWithText("When prompts appear").assertDoesNotExist()
        compose.onNodeWithTag("verbosity-BALANCED").assertDoesNotExist()
    }
}
