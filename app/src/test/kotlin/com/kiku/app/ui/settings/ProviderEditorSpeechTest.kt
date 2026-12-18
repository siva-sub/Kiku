package com.kiku.app.ui.settings

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.ModelUiState
import com.kiku.app.controller.ProviderConnectionCheck
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.ui.cloudSpeechDetails
import com.kiku.app.ui.components.keyboardOptions
import com.kiku.app.ui.live.fileProgressLabel
import com.kiku.app.ui.providerClassCaution
import com.kiku.app.ui.providerClassLabel
import com.kiku.app.ui.setup.requiredModelRows
import com.kiku.app.ui.speechModelLabel
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderClassPolicy
import com.kiku.pipeline.gateway.ProviderConfiguration
import com.kiku.pipeline.gateway.ProviderConnectionResult
import com.kiku.pipeline.gateway.ProviderId
import com.kiku.pipeline.gateway.ProviderProbeOutcome
import com.kiku.pipeline.gateway.ProviderProfileConfig
import com.kiku.pipeline.gateway.ProviderReadiness
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.KikuCatalogue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderEditorSpeechTest {
    private val local = ProviderSetting(Role.ASR)
    private val deepgram = ProviderClass.DEEPGRAM
    private val elevenLabs = ProviderClass.ELEVENLABS

    @Test
    fun fileSettingsNeverPromiseLocalProcessingForCloudSpeechOrOfferUnsupportedRoutes() {
        assertTrue(local.providerClass.importSpeechNotice().contains("on this device"))
        for (service in listOf(deepgram, elevenLabs)) {
            val notice = service.importSpeechNotice()
            assertTrue(notice.contains(providerClassLabel(service)))
            assertTrue(notice.contains("consent"))
            assertFalse(notice.contains("on this device"))
        }
        assertTrue(ProviderClass.LOCAL_SERVER.importSpeechNotice().contains("Choose"))
    }

    @Test
    fun progressDistinguishesCreatingAnotherTranscriptFromQueuedFileImports() {
        val current = AppSnapshot(importingAudio = true, importPosition = 1, importRemaining = 2, finalProgress = 0.4)
        assertEquals("File 1 of 3 · 40%", current.fileProgressLabel())
        assertEquals("New transcript · 40%", current.copy(reprocessing = true).fileProgressLabel())
    }

    @Test
    fun maskedKeyFieldsRequestAPasswordKeyboardWithoutAutocorrect() {
        val options = PasswordVisualTransformation().keyboardOptions()
        assertEquals(KeyboardType.Password, options.keyboardType)
        assertEquals(false, options.autoCorrectEnabled)
        assertEquals(KeyboardOptions.Default, VisualTransformation.None.keyboardOptions())
    }

    @Test
    fun reviewShowsTheEffectiveModelsAndSpeakerChoiceRatherThanOnlyTheFileModel() {
        val service = providerEditorState(local, elevenLabs).copy(diarize = true).setting(local)
        assertEquals("Live: scribe_v3_live\nFiles: scribe_v2\nSpeaker labels: on\nhttps://api.elevenlabs.io",
            service.cloudSpeechDetails())
        assertEquals("Live and files: nova-3\nSpeaker labels: off\nhttps://api.deepgram.com",
            providerEditorState(local, deepgram).setting(local).cloudSpeechDetails())
        assertNull(local.cloudSpeechDetails())
    }

    @Test
    fun diarizationSelectsTheMatchingLiveModelWithoutChangingTheFileModel() {
        assertEquals("Live: scribe_v2_realtime\nFiles: scribe_v2", speechModelLabel(elevenLabs, "scribe_v2", false))
        assertEquals("Live: scribe_v3_live\nFiles: scribe_v2", speechModelLabel(elevenLabs, "scribe_v2", true))
        assertEquals("Live and files: nova-3", speechModelLabel(deepgram, "nova-3", true))
    }

    @Test
    fun malformedModelsAndKeysBlockSavingButAnAbsentKeyCanBeAddedLater() {
        val draft = providerEditorState(local, deepgram)
        assertNull(draft.speechFieldError())
        assertTrue(draft.copy(model = "invalid?model").speechFieldError() != null)
        val malformed = draft.copy(key = "invalid fixture")
        assertFalse(requireNotNull(malformed.speechFieldError()).contains(malformed.key))
        assertNull(draft.copy(model = "nova-2", key = "  fixture  ").speechFieldError())
    }

    @Test
    fun draftNeverIncludesASecretInItsStringRepresentation() {
        val draft = providerEditorState(local, deepgram).copy(key = "sensitive-fixture")
        assertFalse(draft.toString().contains(draft.key))
    }

    @Test
    fun savedElevenLabsProfileCannotBePinnedToASocketOnlyModel() {
        val stale = ProviderSetting(Role.ASR, elevenLabs, "https://api.elevenlabs.io", "scribe_v3_live",
            hasKey = true, diarize = true)
        val draft = providerEditorState(stale)
        assertEquals(stale.copy(model = "scribe_v2"), draft.setting(stale))
    }

    @Test
    fun aSpeechConnectionCheckNeverPromisesInferenceOrSendsTestAudio() {
        val running = ProviderConnectionCheck.Running(Role.ASR, deepgram)
        assertTrue(providerCheckLabel(running).contains("without audio"))
        val reached = ProviderConnectionResult(Role.ASR, deepgram, "https://api.deepgram.com", "nova-3",
            ProviderProbeOutcome.Verified, ProviderProbeOutcome.NotRun, null, 10L, null)
        val completed = ProviderConnectionCheck.Completed(reached)
        assertTrue(providerCheckLabel(completed).contains("transcription not tested"))
    }

    @Test
    fun liveOnlineRecognitionRequiresVoiceActivityButNotTheLocalSpeechPack() {
        val localSpeech = ModelRow(requireNotNull(KikuCatalogue.defaultFor(SlotName.LIVE_ASR)),
            ModelUiState.NotDownloaded)
        val vad = ModelRow(requireNotNull(KikuCatalogue.defaultFor(SlotName.VAD)), ModelUiState.NotDownloaded)
        val setup = AppSnapshot(models = listOf(localSpeech, vad))
        assertEquals(listOf(localSpeech, vad), requiredModelRows(setup))
        val cloud = setup.copy(providers = listOf(local.copy(providerClass = deepgram)))
        assertEquals(listOf(vad), requiredModelRows(cloud))
    }

    @Test
    fun localRemainsDefaultAndEachOnlineSpeechChoiceOpensReadyForItsOwnKey() {
        assertEquals(ProviderEditorState(ProviderClass.ON_DEVICE), providerEditorState(local))
        assertEquals(ProviderEditorState(deepgram, "https://api.deepgram.com", "nova-3"),
            providerEditorState(local, deepgram))
        assertEquals(ProviderEditorState(elevenLabs, "https://api.elevenlabs.io", "scribe_v2"),
            providerEditorState(local, elevenLabs))
    }

    @Test
    fun elevenLabsKeepsTheFileModelAndSpeakerOptInWithoutBorrowingDeepgramsKey() {
        val old = ProviderSetting(Role.ASR, deepgram, "https://api.deepgram.com", "nova-3",
            hasKey = true, diarize = true)
        val switched = providerEditorState(old, elevenLabs)
        assertFalse(switched.diarize)
        assertNull(switched.keyChange())
        val saved = switched.copy(diarize = true).setting(old)
        assertEquals(ProviderSetting(Role.ASR, elevenLabs, "https://api.elevenlabs.io", "scribe_v2",
            diarize = true), saved)
        assertEquals(saved, providerEditorState(saved).setting(saved))
        assertEquals(local, providerEditorState(saved, ProviderClass.ON_DEVICE).setting(saved))
    }

    @Test
    fun deepgramRestoresItsOwnModelAndSpeakerPreferenceButNoOtherProvidersKey() {
        val config = ProviderConfiguration(Role.ASR, elevenLabs, ProviderId("elevenlabs"),
            "https://api.elevenlabs.io", "scribe_v2", false, false, true, ProviderReadiness.Ready,
            ProviderClassPolicy.supportedClasses(Role.ASR), mapOf(
                deepgram to ProviderProfileConfig("https://api.deepgram.com", "nova-2", diarize = true)
            ))
        val current = ProviderSetting(Role.ASR, elevenLabs, config.endpoint, config.model,
            hasKey = true, configuration = config)
        val restored = providerEditorState(current, deepgram)
        assertEquals(ProviderEditorState(deepgram, "https://api.deepgram.com", "nova-2", diarize = true), restored)
        assertFalse(restored.setting(current).hasKey)
    }

    @Test
    fun legacyCustomOriginsCannotSilentlyCarryCredentialsIntoDirectSpeechPresets() {
        val legacy = ProviderSetting(Role.ASR, deepgram, "https://proxy.example.test", "proxy-model",
            hasKey = true, diarize = true)
        val draft = providerEditorState(legacy)
        assertEquals(ProviderEditorState(deepgram, "https://api.deepgram.com", "nova-3"), draft)
        assertFalse(draft.setting(legacy).hasKey)
        assertNull(draft.keyChange())
    }

    @Test
    fun bothSpeechOptionsNameTheProviderAndDiscloseLiveAndImportedAudioBeforeConsent() {
        for ((provider, name) in mapOf(deepgram to "Deepgram", elevenLabs to "ElevenLabs")) {
            assertTrue(providerClassLabel(provider).contains(name))
            val notice = requireNotNull(providerClassCaution(provider))
            for (part in listOf(name, "audio", "while you record", "import", "consent", "each meeting")) {
                assertTrue("Missing $part in: $notice", notice.contains(part, ignoreCase = true))
            }
        }
        assertNull(providerClassCaution(ProviderClass.ON_DEVICE))
    }
}
