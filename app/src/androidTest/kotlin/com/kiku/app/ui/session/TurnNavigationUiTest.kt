package com.kiku.app.ui.session

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.FixtureWindow
import com.kiku.pipeline.audio.Mixdown
import com.kiku.pipeline.audio.PcmTape
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TurnNavigationUiTest {
    @get:Rule val compose = createComposeRule()
    private val document = TestData.documentWithRoster()
    private val controller = FakeAppController(AppSnapshot(document = document))
    private fun node(tag: String) = compose.onNodeWithTag(tag)

    @Test fun playingTheLineKeepsTheFocusedDraftAndStopsWhenChangingTurns() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val audio = File.createTempFile("turn-preview-", ".wav", cache)
        try {
            val samples = ShortArray(8 * PcmTape.SAMPLE_RATE_HZ) { ((it % 80 - 40) * 10).toShort() }
            Mixdown.writeWav(audio, samples, channels = 1)
            val fixture = document.copy(audioFile = audio)
            val snapshot = AppSnapshot(document = fixture)
            compose.setContent {
                FixtureWindow { SessionDetailScreen(controller, snapshot, fixture, SessionPane.TRANSCRIPT, {}) }
            }
            node("transcript-row-u1").performSemanticsAction(SemanticsActions.OnLongClick)
            val input = node("edit-turn-input")
            input.performTextReplacement("A revision")
            input.performTextInputSelection(TextRange(3))
            node("edit-turn-play").assertIsDisplayed().performClick().assertContentDescriptionEquals("Stop")
            input.assertIsFocused().assertTextContains("A revision")
            assertEquals(TextRange(3), input.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
            node("edit-turn-next").performClick()
            node("edit-turn-play").assertContentDescriptionEquals("Play this line")
            node("edit-turn-input").assertIsFocused().assertTextContains(document.transcript[1].displayText)
        } finally {
            audio.delete()
        }
    }

    private fun openTiming(): StateRestorationTester {
        controller.installDocument(document)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val snapshot = controller.state.collectAsState().value
            FixtureWindow {
                SessionDetailScreen(controller, snapshot, requireNotNull(snapshot.document), SessionPane.TRANSCRIPT, {})
            }
        }
        node("session-transcript").performScrollToIndex(1)
        compose.onNodeWithTag("turn-actions-u2", useUnmergedTree = true).performClick()
        node("turn-action-timing").performClick()
        return restoration
    }

    private fun assertTiming(turn: Int, end: String) {
        node("edit-turn-input").assertIsNotFocused().assertTextContains(document.transcript[turn - 1].displayText)
        node("waveform-track").assertIsDisplayed()
        node("manual-turn-end").assertTextContains(end)
    }

    @Test fun nextKeepsTimingOpenWithoutSavingAnUnchangedTurnOrOpeningTheKeyboard() {
        openTiming()
        listOf("start-earlier", "start-later", "end-earlier", "end-later", "edit-turn-next",
            "edit-turn-previous", "edit-turn-timing", "edit-turn-save", "edit-turn-cancel").forEach { tag ->
            node(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        node("edit-turn-next").assertIsDisplayed().performClick()
        assertTiming(3, "0:08.0")
        node("edit-turn-previous").performClick()
        assertTiming(2, "0:05.0")
        compose.runOnIdle { assertEquals(emptyList<String>(), edits()) }
    }

    @Test fun saveAndPreviousKeepsTimingAndRestoresTheNewDraftWithoutLeakingItAcrossTurns() {
        val restoration = openTiming()
        node("end-later").performScrollTo().performClick()
        node("edit-turn-previous").assertContentDescriptionEquals("Save & previous").assertIsDisplayed().performClick()
        assertTiming(1, "0:02.0")
        node("edit-turn-previous").assertIsNotEnabled()
        node("edit-turn-save").assertIsNotEnabled()
        node("end-earlier").performScrollTo().performClick()
        restoration.emulateSavedInstanceStateRestore()
        assertTiming(1, "0:01.9")
        compose.runOnIdle { assertEquals(listOf("retimeTranscriptTurn:${document.id}:u2:3000:5100"), edits()) }
        node("edit-turn-next").assertContentDescriptionEquals("Save & next").performClick()
        assertTiming(2, "0:05.1")
        node("edit-turn-save").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(listOf("retimeTranscriptTurn:${document.id}:u2:3000:5100",
                "retimeTranscriptTurn:${document.id}:u1:0:1900"), edits())
        }
    }

    private fun edits() = controller.actions.filter {
        it.startsWith("editTranscriptTurn:") || it.startsWith("retimeTranscriptTurn:")
    }
}
