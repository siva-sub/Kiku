package com.kiku.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.live.LiveVoyageConsent
import com.kiku.app.ui.settings.FilesSection
import com.kiku.core.SessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** No provider, folder or real key. Only observe which permissions the reader offered. */
@RunWith(AndroidJUnit4::class)
class VoyageConsentTest {
    @get:Rule val compose = createComposeRule()
    private val live = AppSnapshot(liveSessionId = "a", phase = SessionPhase.RECORDING, knowledgeLinked = true)
    private val state = mutableStateOf(live)
    private val actions = mutableListOf<String>()

    private fun showLive() {
        compose.setContent {
            FixtureWindow {
                LiveVoyageConsent(state.value) { id, key, rerank ->
                    actions += if (key == null) "revoke:$id" else "grant:$id:$rerank"
                }
            }
        }
    }

    private fun enterFixture() {
        compose.onNodeWithTag("voyage-key").performScrollTo().performTextReplacement("fixture-only")
    }

    @Test fun noIndexRequiresExplicitExcerptConsentAndCancelForgetsTheKey() {
        showLive()
        compose.onNodeWithTag("live-voyage").performClick()
        compose.onNodeWithText("claim, decision", substring = true).assertExists()
        compose.onNodeWithText("/v1/embeddings", substring = true).assertDoesNotExist()
        compose.onNodeWithText("/v1/rerank", substring = true).assertExists()
        enterFixture()
        compose.onNodeWithTag("voyage-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("voyage-rerank").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithTag("voyage-cancel").performClick()
        assertTrue(actions.isEmpty())
        compose.onNodeWithTag("live-voyage").performClick()
        compose.onNodeWithTag("voyage-rerank").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithTag("voyage-confirm").assertIsNotEnabled()
        enterFixture()
        compose.onNodeWithTag("voyage-confirm").performClick()
        assertEquals(listOf("grant:a:true"), actions)
    }

    @Test fun queryOnlyConsentIsSessionBoundAndCanBeRevokedWithoutAKey() {
        val ready = live.copy(voyageReady = true)
        state.value = ready
        showLive()
        compose.onNodeWithTag("live-voyage").performClick()
        compose.onNodeWithText("/v1/embeddings", substring = true).assertExists()
        enterFixture()
        compose.runOnIdle { state.value = ready.copy(liveSessionId = "b") }
        compose.onNodeWithTag("voyage-confirm").assertDoesNotExist()
        compose.onNodeWithTag("live-voyage").performClick()
        compose.onNodeWithTag("voyage-confirm").assertIsNotEnabled()
        enterFixture()
        compose.onNodeWithTag("voyage-confirm").performClick()
        compose.runOnIdle { state.value = state.value.copy(voyageActive = true) }
        compose.onNodeWithTag("live-voyage").performClick()
        assertEquals(listOf("grant:b:false", "revoke:b"), actions)
    }

    @Test fun neverOfferMeetingConsentOutsideEligibleLiveSpeech() {
        showLive()
        for (blocked in listOf(live.copy(aiEnabled = false), live.copy(knowledgeLinked = false),
            live.copy(paused = true), live.copy(muted = true), live.copy(speechQueued = true),
            live.copy(phase = SessionPhase.STOPPING), live.copy(importingAudio = true))) {
            compose.runOnIdle { state.value = blocked }
            compose.onNodeWithTag("live-voyage").assertDoesNotExist()
        }
        assertTrue(actions.isEmpty())
    }

    @Test fun localRefreshAndOneTimeIndexingAreIndependentAndBlockedWhileRecording() {
        state.value = AppSnapshot()
        compose.setContent {
            FixtureWindow {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FilesSection(state.value, onChooseKnowledgeFolder = {}, onChooseNotesFolder = {},
                        onImportMeeting = {}, onExport = {}, onRefreshKnowledge = { actions += "local" },
                        onIndexWithVoyage = { actions += if (it == null) "cancel" else "index" })
                }
            }
        }
        compose.onNodeWithTag("voyage-index").assertDoesNotExist()
        compose.runOnIdle { state.value = live }
        compose.onNodeWithTag("voyage-index").assertIsNotEnabled()
        compose.onNodeWithTag("refresh-knowledge").assertIsNotEnabled()
        compose.runOnIdle { state.value = AppSnapshot(knowledgeLinked = true) }
        compose.onNodeWithTag("refresh-knowledge").performScrollTo().performClick()
        compose.onNodeWithTag("voyage-index").performScrollTo().performClick()
        compose.onNodeWithTag("voyage-rerank").assertDoesNotExist()
        compose.onNodeWithText("voyage-4-lite", substring = true).assertExists()
        assertEquals(listOf("local"), actions)
        enterFixture()
        compose.onNodeWithTag("voyage-confirm").performClick()
        compose.runOnIdle { state.value = state.value.copy(voyageIndexing = true) }
        compose.onNodeWithTag("voyage-index").performScrollTo().performClick()
        assertEquals(listOf("local", "index", "cancel"), actions)
    }
}
