package com.kiku.app.ui.session

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.audio.AudioVersion
import com.kiku.app.audio.AudioVersions
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.MeetingLanguage
import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.ModelUiState
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.fake.FakeAppController
import com.kiku.app.fake.TestData
import com.kiku.app.ui.FixtureWindow
import com.kiku.app.ui.formatDate
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.VoxNexusDownload
import com.kiku.pipeline.session.TranscriptVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TranscriptVersionsUiTest {
    @get:Rule val compose = createComposeRule()
    private val versions = (1..12).map { n ->
        TranscriptVersion("id-$n", "Model $n", 1_700_000_000_000L + n * 60_000, n, "Preview $n", n == 3)
    }
    private val document = TestData.document().copy(transcriptVersions = versions)
    private val runs = mutableListOf<MeetingLanguage?>()
    private val audioRuns = mutableListOf<AudioVersion>()

    @Test fun restoreWithoutAudioReachesOldestVersionAndKeepsPersonalDraft() {
        val fake = FakeAppController(AppSnapshot(document = document, aiEnabled = false))
        val restored = mutableListOf<Pair<String, String>>()
        val controller = object : AppController by fake {
            override fun restoreTranscript(sessionId: String, versionId: String) {
                restored += sessionId to versionId
            }
        }
        compose.setContent {
            val state by controller.state.collectAsState()
            FixtureWindow {
                SessionDetailScreen(controller, state, requireNotNull(state.document), SessionPane.NOTES, onBack = {})
            }
        }
        val notes = compose.onNodeWithTag("my-notes-input")
        notes.performClick().performTextReplacement("Keep this draft")
        openVersions()
        notes.assertIsNotFocused()
        compose.onNodeWithText("Run again from audio").assertDoesNotExist()
        compose.onNodeWithText("Version 3 · Current").assertExists()
        compose.onNodeWithText("Restore version 3").assertDoesNotExist()
        compose.onNodeWithText("Model 12").assertExists()
        compose.onNodeWithText("12 lines", substring = true).assertExists()
        compose.onNodeWithText(formatDate(versions.first().createdAtMs), substring = true).assertExists()
        compose.onNodeWithText("Preview 1").assertExists()
        click("Restore version 1")
        compose.onNodeWithText("Restore version 1?").assertExists()
        compose.onNodeWithText("including your edits", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(restored.isEmpty()) }
        click("Restore version 1")
        compose.onNodeWithText("Restore").performClick()
        compose.onNodeWithText("Transcript versions").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(document.id to "id-1"), restored)
            assertEquals("Keep this draft", fake.state.value.document?.myNotes)
        }
    }

    @Test fun anImportClosesPendingRestoreAndHidesTheEntry() {
        var state by mutableStateOf(AppSnapshot(document = document))
        val controller = FakeAppController(state)
        compose.setContent {
            FixtureWindow { SessionDetailScreen(controller, state, document, SessionPane.TRANSCRIPT, onBack = {}) }
        }
        openVersions()
        click("Restore version 12")
        compose.runOnIdle { state = state.copy(importingAudio = true) }
        compose.onNodeWithText("Restore version 12?").assertDoesNotExist()
        compose.onNodeWithContentDescription("Meeting actions").performClick()
        compose.onNodeWithText("Transcript versions").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.runOnIdle { state = state.copy(importingAudio = false) }
        compose.onNodeWithText("Transcript versions").assertDoesNotExist()
    }

    @Test fun switchingVersionsDropsTheOldTurnSelection() {
        var current by mutableStateOf(document)
        val controller = FakeAppController()
        compose.setContent {
            FixtureWindow {
                SessionDetailScreen(controller, AppSnapshot(document = current), current, SessionPane.TRANSCRIPT, {})
            }
        }
        compose.onNodeWithTag("transcript-select-mode").performClick()
        compose.onNodeWithTag("transcript-selected-count").assertExists()
        compose.runOnIdle {
            current = current.copy(transcriptVersions = versions.map { it.copy(current = it.id == "id-12") })
        }
        compose.onNodeWithTag("transcript-select-mode").assertExists()
    }

    @Test fun localLanguageIsExplicitAndResetsToAutoForEveryRun() {
        showHistory(ProviderClass.ON_DEVICE)
        click("Run again from audio")
        compose.onNodeWithText("Auto").assertIsSelected()
        compose.onNodeWithText("text corrections", substring = true).assertExists()
        compose.onNodeWithText("timing", substring = true).assertExists()
        click("Mandarin only")
        compose.onNodeWithText("Create version").performClick()
        click("Run again from audio")
        compose.onNodeWithText("Auto").assertIsSelected()
        compose.onNodeWithText("Create version").performClick()
        click("Run again from audio")
        click("English only")
        compose.onNodeWithText("Create version").performClick()
        compose.runOnIdle { assertEquals(listOf(MeetingLanguage.MANDARIN, null, MeetingLanguage.ENGLISH), runs) }
    }

    @Test fun localRunCanOverridePlaybackWithoutChangingTheNextRun() {
        showHistory(ProviderClass.ON_DEVICE, withCopies = true)
        click("Run again from audio")
        compose.onNodeWithText("Enhanced").assertIsSelected()
        click("Original")
        compose.onNodeWithText("Create version").performClick()
        click("Run again from audio")
        compose.onNodeWithText("Enhanced").assertIsSelected()
        click("Cleaned")
        compose.onNodeWithText("Create version").performClick()
        click("Run again from audio")
        compose.onNodeWithText("Create version").performClick()
        compose.runOnIdle { assertEquals(listOf(AudioVersion.ORIGINAL, AudioVersion.CLEANED,
            AudioVersion.ENHANCED), audioRuns) }
    }

    @Test fun deepgramRequiresASeparateSharingDecision() = checkCloud(ProviderClass.DEEPGRAM, "Deepgram")

    @Test fun elevenLabsRequiresASeparateSharingDecision() = checkCloud(ProviderClass.ELEVENLABS, "ElevenLabs")

    @Test fun unsupportedRecognizerNeverOffersAnAudioRun() {
        showHistory(ProviderClass.SYSTEM_RECOGNIZER)
        compose.onNodeWithText("Run again from audio").assertDoesNotExist()
        compose.onNodeWithText("Settings", substring = true).assertExists()
        compose.onNodeWithText("Restore version 1").assertExists()
    }

    private fun checkCloud(provider: ProviderClass, name: String) {
        showHistory(provider, withCopies = true)
        compose.onNodeWithText(name, substring = true).assertExists()
        click("Run again from audio")
        compose.onNodeWithText("Enhanced").assertDoesNotExist()
        compose.onNodeWithText("Cleaned").assertDoesNotExist()
        compose.onNodeWithText("English only").assertDoesNotExist()
        compose.onNodeWithText("No voiceprints", substring = true).assertExists()
        compose.onNodeWithText("separate approval", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(runs.isEmpty()) }
        click("Run again from audio")
        compose.onNodeWithText("Review sharing").performClick()
        compose.runOnIdle { assertEquals(listOf(null), runs) }
        compose.runOnIdle { assertEquals(listOf(AudioVersion.ORIGINAL), audioRuns) }
    }

    private fun showHistory(provider: ProviderClass, withCopies: Boolean = false) {
        val copies = if (withCopies) AudioVersions(File("raw"), File("clean"), enhanced = File("enhanced")) else null
        val routed = requireNotNull(KikuCatalogue.pack(VoxNexusDownload.PACK_ID))
        val state = AppSnapshot(
            models = listOf(ModelRow(routed, ModelUiState.Installed(1L), installed = true)),
            selectedModels = mapOf(routed.slot.name to routed.id),
            providers = listOf(ProviderSetting(Role.ASR, provider, model = "test-model", hasKey = true)),
            meetingLanguages = setOf(MeetingLanguage.ENGLISH)
        )
        compose.setContent {
            FixtureWindow {
                TranscriptVersionsSheet(
                    versions, state.transcriptRerun(true, copies, AudioVersion.ENHANCED),
                    onRestore = { error("Unexpected restore") },
                    onRun = { language, audio -> runs += language; audioRuns += audio }, onDismiss = {}
                )
            }
        }
    }

    private fun openVersions() {
        compose.onNodeWithContentDescription("Meeting actions").performClick()
        click("Transcript versions")
    }

    private fun click(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }
}
