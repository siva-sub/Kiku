package com.kiku.app.ui.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.notes.NotesScreen
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersonalNotesUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aNewNoteCanStartWithoutAnAiPromptOrRecording() {
        val controller = FakeAppController(AppSnapshot(aiEnabled = false))
        val opened = mutableListOf<String>()
        compose.setContent {
            KikuTheme {
                NotesScreen(
                    snapshot = controller.state.collectAsState().value,
                    controller = controller,
                    onOpenNotes = { opened += it },
                    onOpenSettings = { error("Unexpected settings prompt") }
                )
            }
        }
        compose.onNodeWithTag("notes-open-settings").assertDoesNotExist()
        compose.onNodeWithTag("create-note").performClick()
        compose.onNodeWithTag("create-meeting-input").performTextReplacement("Project kickoff")
        compose.onNodeWithTag("create-meeting-confirm").performClick()
        compose.runOnIdle {
            assertEquals(listOf(controller.state.value.document?.id), opened)
            assertEquals(listOf("createMeeting:Project kickoff"), controller.actions)
        }
    }

    @Test
    fun aManualThinkingLevelIsConsumedByOneNotesRun() {
        val document = TestData.document()
        val route = ProviderSetting(Role.NOTES, ProviderClass.NETWORK, "https://api.deepseek.com/v1")
        val snapshot = AppSnapshot(document = document, providers = listOf(route))
        val sent = mutableListOf<ThinkingLevel?>()
        val controller = object : AppController by FakeAppController(snapshot) {
            override fun generateNotes(sessionId: String, templateId: String) { sent += null }
            override fun generateNotesWithThinking(sessionId: String, templateId: String, thinking: ThinkingLevel?) {
                sent += thinking
            }
        }
        compose.setContent {
            KikuTheme { SessionDetailScreen(controller, snapshot, document, SessionPane.NOTES, onBack = {}) }
        }
        compose.onNodeWithTag("session-notes").performScrollToNode(hasTestTag("thinking-NOTES"))
        compose.onNodeWithTag("thinking-NOTES").performClick()
        compose.onNodeWithTag("thinking-NOTES-HIGH").performClick()
        repeat(2) { compose.onNodeWithTag("generate-notes").performClick() }
        compose.runOnIdle { assertEquals(listOf(ThinkingLevel.HIGH, null), sent) }
    }

    @Test
    fun disablingAiLeavesEditsAndCitationsButNoGenerationOrPrompts() {
        val document = TestData.documentWithRoster()
        val snapshot = AppSnapshot(aiEnabled = false, document = document, notesProgress = "Stale progress")
        val controller = FakeAppController(snapshot)
        compose.setContent {
            KikuTheme {
                SessionDetailScreen(controller, snapshot, document, SessionPane.NOTES, onBack = {})
            }
        }
        compose.onNodeWithTag("generate-notes").assertDoesNotExist()
        compose.onNodeWithTag("notes-review-regenerate").assertDoesNotExist()
        compose.onNodeWithText("Stale progress").assertDoesNotExist()
        compose.onNodeWithText("Generic").assertDoesNotExist()
        compose.onNodeWithTag("my-notes-input").performTextReplacement("Check budget")
        compose.onNodeWithTag("pane-transcript").performClick()
        compose.onNodeWithText("Generate notes").assertDoesNotExist()
        compose.runOnIdle { assertEquals("Check budget", controller.state.value.document?.myNotes) }
        compose.onNodeWithTag("pane-notes").performClick()
        compose.onNodeWithTag("session-notes").performScrollToNode(hasTestTag("citation-u2"))
        compose.onNodeWithTag("citation-u2").assertIsDisplayed()
    }
}
