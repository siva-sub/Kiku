package com.kiku.app.ui.session

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.KikuTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpeakerCorrectionUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun oneTurnDefaultsToItselfAndOnlyAConfirmedSwapSendsBothSpeakerKeys() {
        val document = TestData.documentWithRoster()
        val snapshot = AppSnapshot(document = document)
        val swaps = mutableListOf<Triple<String, String, String>>()
        val controller = object : AppController by FakeAppController(snapshot) {
            override fun swapSpeakers(sessionId: String, firstKey: String, secondKey: String) {
                swaps += Triple(sessionId, firstKey, secondKey)
            }
        }
        compose.setContent {
            KikuTheme {
                SessionDetailScreen(controller, snapshot, document, SessionPane.TRANSCRIPT, onBack = {})
            }
        }
        compose.onNodeWithTag("turn-actions-u1", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("turn-action-change-speaker").performScrollTo().performClick()
        compose.onNodeWithTag("assign-scope-selected").assertIsSelected()
        compose.onNodeWithTag("assign-scope-speaker").assertIsEnabled()
        compose.onNodeWithText("All 2 turns from Ana in this meeting").assertExists()
        compose.onNodeWithTag("assign-scope-swap").performScrollTo().performClick()
        compose.onNodeWithTag("swap-target-participant:participant-1").assertDoesNotExist()
        val target = compose.onNodeWithTag("swap-target-participant:participant-2")
        target.performScrollTo().performClick()
        compose.onNodeWithText("Ana → Ben: 2 turns", substring = true).assertExists()
        compose.onNodeWithText("Ben → Ana: 1 turn", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(swaps.isEmpty()) }

        target.performScrollTo().performClick()
        compose.onNodeWithTag("swap-speakers-confirm").performClick()
        compose.runOnIdle {
            assertEquals(listOf(Triple(document.id, "participant:participant-1", "participant:participant-2")), swaps)
        }
        compose.onNodeWithTag("assign-speaker-sheet").assertDoesNotExist()
    }
}
