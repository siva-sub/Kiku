package com.kiku.app.ui.settings

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.fake.FakeAppController
import com.kiku.app.ui.FixtureWindow
import com.kiku.app.ui.live.LiveDock
import com.kiku.app.ui.live.LiveTranscriptPane
import com.kiku.app.ui.now.SpeechBadge
import com.kiku.core.SessionPhase
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProviderEditorSpeechUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun choosingElevenLabsClearsTypedAndSavedKeyStateAndShowsWhichLiveModelTheSwitchUses() {
        val original = ProviderSetting(Role.ASR, ProviderClass.DEEPGRAM, "https://api.deepgram.com",
            "nova-3", hasKey = true, diarize = true)
        var saved: ProviderSetting? = null
        compose.setContent {
            FixtureWindow {
                ProviderEditor(original, onSave = { setting, key ->
                    saved = setting
                    assertNull(key)
                }, onDismiss = {})
            }
        }
        compose.onNodeWithTag("provider-deepgram-diarize").assertIsOn()
        compose.onNodeWithTag("provider-key").performScrollTo().performTextReplacement("fixture")
        click("provider-class-ELEVENLABS")
        compose.onNodeWithText("Remove stored key on Save").assertDoesNotExist()
        compose.onNodeWithTag("provider-endpoint").assertTextContains("https://api.elevenlabs.io")
        compose.onNodeWithText("consent for each meeting", substring = true).assertExists()
        compose.onNodeWithTag("provider-elevenlabs-diarize").assertIsOff()
        compose.onNodeWithTag("provider-model").assertTextContains("Live: scribe_v2_realtime", substring = true)
        click("provider-elevenlabs-diarize")
        compose.onNodeWithTag("provider-model").assertTextContains("Live: scribe_v3_live", substring = true)
            .assertTextContains("Files: scribe_v2", substring = true)
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithTag("provider-save").performClick()
        compose.runOnIdle {
            assertEquals(ProviderSetting(Role.ASR, ProviderClass.ELEVENLABS, "https://api.elevenlabs.io",
                "scribe_v2", diarize = true), saved)
        }
    }

    @Test
    fun deepgramDefaultsToNova3AndLetsYouRequestSpeakerLabelsAndUseAnotherModel() {
        var saved: ProviderSetting? = null
        compose.setContent {
            FixtureWindow {
                ProviderEditor(ProviderSetting(Role.ASR), onSave = { setting, _ -> saved = setting }, onDismiss = {})
            }
        }
        click("provider-class-DEEPGRAM")
        compose.onNodeWithTag("provider-endpoint").assertTextContains("https://api.deepgram.com")
        compose.onNodeWithTag("provider-model").assertTextContains("nova-3").performScrollTo()
            .performTextReplacement("invalid?query")
        compose.onNodeWithTag("provider-save").assertIsNotEnabled()
        compose.onNodeWithTag("provider-model").performScrollTo().performTextReplacement("nova-2")
        compose.onNodeWithTag("provider-key").performScrollTo().performTextReplacement("invalid key")
        compose.onNodeWithTag("provider-save").assertIsNotEnabled()
        compose.onNodeWithTag("provider-key").performScrollTo().performTextReplacement("")
        compose.onNodeWithTag("provider-save").assertIsEnabled()
        compose.onNodeWithTag("provider-deepgram-diarize").assertIsOff()
        click("provider-deepgram-diarize")
        compose.onNodeWithTag("provider-save").performClick()
        compose.runOnIdle {
            assertEquals(ProviderSetting(Role.ASR, ProviderClass.DEEPGRAM, "https://api.deepgram.com",
                "nova-2", diarize = true), saved)
        }
    }

    @Test
    fun dedicatedSpeechServicesAreNotTextOrEmbeddingProviders() {
        val setting = mutableStateOf(ProviderSetting(Role.NOTES))
        compose.setContent {
            FixtureWindow { ProviderEditor(setting.value, onSave = { _, _ -> }, onDismiss = {}) }
        }
        for (role in Role.entries.filterNot { it == Role.ASR }) {
            compose.runOnIdle { setting.value = ProviderSetting(role) }
            compose.onNodeWithTag("provider-class-DEEPGRAM").assertDoesNotExist()
            compose.onNodeWithTag("provider-class-ELEVENLABS").assertDoesNotExist()
        }
    }

    @Test
    fun providerCardShowsBothScribeModelsAndSpeakerChoiceWithoutAiAssistance() {
        val service = ProviderSetting(Role.ASR, ProviderClass.ELEVENLABS, "https://api.elevenlabs.io",
            "scribe_v2", hasKey = true, diarize = true)
        val snapshot = AppSnapshot(aiEnabled = false, providers = listOf(service))
        compose.setContent { FixtureWindow { ProvidersSection(snapshot, onEdit = {}, onCheck = {}) } }
        compose.onNodeWithText("Live: scribe_v3_live", substring = true)
            .assertTextContains("Files: scribe_v2", substring = true)
            .assertTextContains("Speaker labels: on", substring = true)
    }

    @Test
    fun recorderNamesTheCloudSpeechServiceEvenWithAiOff() {
        val service = mutableStateOf(ProviderClass.ON_DEVICE)
        compose.setContent {
            FixtureWindow {
                val setting = ProviderSetting(Role.ASR, service.value)
                SpeechBadge(AppSnapshot(aiEnabled = false, providers = listOf(setting)))
            }
        }
        compose.onNodeWithText("On-device speech").assertExists()
        compose.runOnIdle { service.value = ProviderClass.DEEPGRAM }
        compose.onNodeWithText("Deepgram · cloud speech").assertExists()
        compose.runOnIdle { service.value = ProviderClass.ELEVENLABS }
        compose.onNodeWithText("ElevenLabs · cloud speech").assertExists()
        compose.onNodeWithText("On-device speech").assertDoesNotExist()
    }

    @Test
    fun newTranscriptIsNotPresentedAsAnAudioImport() {
        val replay = AppSnapshot(liveSessionId = "meeting", phase = SessionPhase.TRANSCRIBING,
            importingAudio = true, reprocessing = true)
        val controller = FakeAppController(replay)
        compose.setContent {
            FixtureWindow { LiveTranscriptPane(controller, replay, onRequestLeave = {}, onOpenAsk = {}) }
        }
        compose.onNodeWithText("New transcript").assertIsDisplayed()
        compose.onNodeWithText("Audio import").assertDoesNotExist()
    }

    @Test
    fun dockIdentifiesCloudSpeechDuringRecordingsAndImportsButNeverForLocalWork() {
        val recording = AppSnapshot(liveSessionId = "live", phase = SessionPhase.RECORDING)
        val session = mutableStateOf(recording)
        compose.setContent {
            FixtureWindow { LiveDock(session.value, onPauseResume = {}, onToggleMute = {}, onStop = {}) }
        }
        compose.onNodeWithTag("cloud-speech-status").assertDoesNotExist()
        compose.runOnIdle {
            session.value = recording.copy(providers = listOf(ProviderSetting(Role.ASR, ProviderClass.DEEPGRAM)))
        }
        compose.onNodeWithTag("cloud-speech-status").assertIsDisplayed().assertTextContains("Deepgram · cloud speech")
        compose.runOnIdle {
            val setting = ProviderSetting(Role.ASR, ProviderClass.ELEVENLABS)
            session.value = recording.copy(importingAudio = true, importPosition = 1,
                phase = SessionPhase.TRANSCRIBING, providers = listOf(setting))
        }
        compose.onNodeWithTag("cloud-speech-status").assertIsDisplayed().assertTextContains("ElevenLabs · cloud speech")
        compose.onNodeWithText("Microphone off", substring = true).assertExists()
        compose.onNodeWithText("Add files").assertExists()
        compose.runOnIdle { session.value = session.value.copy(reprocessing = true) }
        compose.onNodeWithText("New transcript · 0%").assertIsDisplayed()
        compose.onNodeWithText("Add files").assertDoesNotExist()
        compose.onNodeWithText("Cancel").assertIsEnabled()
    }

    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }
}
