package com.kiku.app.controller

import com.kiku.app.models.OfflineSpeech
import com.kiku.core.SlotName
import com.kiku.pipeline.asr.SpeechRoute
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MeetingSpeechSettingsTest {
    @Test fun `disabling overlap takes precedence over either fast or quality model`() {
        val settings = AppSnapshot(fastOverlap = true, overlapEnabled = false)
        assertNull(settings.fastSeparator(mapOf("compact.onnx" to File("a"))))
    }

    @Test
    fun `fresh offline recording settings shorten the pause without changing generic hosts`() {
        val quick = defaultSpeechPause(bundled = true)
        assertEquals(512, speechPauseMs(quick, routed = true))
        assertEquals(5_000, speechPauseMs(quick, routed = false))
        assertEquals(5, defaultSpeechPause(bundled = false))
        for (seconds in listOf(0, 1, 2, 3, 5, 10, 120)) {
            assertEquals(seconds * 1000, speechPauseMs(seconds, routed = true))
        }
    }

    @Test
    fun `offline default uses the compact licensed speaker path without overriding a saved opt out`() {
        assertTrue(defaultFastOverlap(bundled = true))
        assertFalse(defaultFastOverlap(bundled = false))
        assertNull(AppSnapshot(fastOverlap = false).fastSeparator(mapOf("compact.onnx" to File("a"))))
    }

    @Test
    fun `AmberNet is on by default only offered with its on-device final and independent of separation`() {
        val packs = OfflineSpeech.packs(false).map { it.pack }
        val snapshot = AppSnapshot(
            models = packs.map { ModelRow(it, ModelUiState.Installed(1L), installed = true) },
            selectedModels = packs.associate { it.slot.name to it.id }
        )
        assertEquals(true, meetingSpeechOptions(snapshot, bundled = true)?.amberNet)
        val optedOut = snapshot.copy(amberNetEnabled = false, fastOverlap = true)
        val options = requireNotNull(meetingSpeechOptions(optedOut, bundled = true))
        assertEquals(false, options.amberNet)
        assertEquals(true, options.fastOverlap)
        assertNull(meetingSpeechOptions(snapshot.copy(
            selectedModels = snapshot.selectedModels - SlotName.FINAL_ASR.name), bundled = true)?.amberNet)
    }

    @Test
    fun `Auto keeps recognizers lazy for new installs and unknown saved languages`() {
        val defaults = AppSnapshot()
        assertTrue(defaults.meetingLanguages.isEmpty())
        assertTrue(defaults.meetingLanguages.preloadRoutes().isEmpty())
        assertEquals("Auto", languageSummary(defaults.meetingLanguages))
        assertEquals(defaults.meetingLanguages, MeetingLanguage.fromCodes(null))
        assertEquals(defaults.meetingLanguages, MeetingLanguage.fromCodes(setOf("unrecognized")))
        assertFalse(defaults.fastOverlap)
    }

    @Test
    fun `saved choices round trip as stable language codes and do not request unselected models`() {
        val picked = setOf(MeetingLanguage.MANDARIN, MeetingLanguage.ENGLISH)
        assertEquals(setOf("en", "zh"), picked.languageCodes())
        val restored = MeetingLanguage.fromCodes(picked.languageCodes() + "unknown")
        assertEquals(picked, restored)
        assertEquals("English, Mandarin", languageSummary(restored))
        assertEquals(setOf(SpeechRoute.ENGLISH, SpeechRoute.MANDARIN), restored.preloadRoutes())
        assertTrue(MeetingLanguage.fromCodes(emptySet()).isEmpty())
    }

    @Test
    fun `Malay and Tamil are distinct choices that share one regional recognizer`() {
        val both = MeetingLanguage.fromCodes(setOf("ms", "ta"))
        assertEquals(setOf(MeetingLanguage.MALAY, MeetingLanguage.TAMIL), both)
        assertEquals("Malay, Tamil", languageSummary(both))
        assertEquals(setOf(SpeechRoute.REGIONAL), both.preloadRoutes())
        assertEquals(setOf(SpeechRoute.MANDARIN, SpeechRoute.REGIONAL),
            (both + MeetingLanguage.MANDARIN).preloadRoutes())
    }

    @Test
    fun `only the selected on-device specialist pack offers preloading`() {
        val pack = KikuCatalogue.forSlot(SlotName.LIVE_ASR).single {
            it.runtime == ModelRuntime.SHERPA_ROUTED_TRANSDUCER
        }
        val snapshot = AppSnapshot(
            models = listOf(ModelRow(pack, ModelUiState.Installed(1L), installed = true)),
            selectedModels = mapOf(SlotName.LIVE_ASR.name to pack.id)
        )
        val settings = requireNotNull(meetingSpeechOptions(snapshot, bundled = true))
        assertTrue(settings.languages.isEmpty())
        assertNull(settings.fastOverlap)
        assertNull(meetingSpeechOptions(snapshot.copy(selectedModels = emptyMap())))
        val online = snapshot.copy(providers = listOf(ProviderSetting(Role.ASR, ProviderClass.NETWORK)))
        assertNull(meetingSpeechOptions(online))
    }

    @Test
    fun `only a bundled pack with the compact model shows the saved fast switch state`() {
        val pack = OfflineSpeech.packs(false).single { it.pack.slot == SlotName.LIVE_ASR }.pack
        val snapshot = AppSnapshot(
            models = listOf(ModelRow(pack, ModelUiState.Installed(1L), installed = true)),
            selectedModels = mapOf(SlotName.LIVE_ASR.name to pack.id),
            meetingLanguages = setOf(MeetingLanguage.TAMIL)
        )
        assertNull(requireNotNull(meetingSpeechOptions(snapshot, bundled = false)).fastOverlap)
        val settings = requireNotNull(meetingSpeechOptions(snapshot, bundled = true))
        assertEquals(false, settings.fastOverlap)
        assertEquals(setOf(MeetingLanguage.TAMIL), settings.languages)
        assertEquals(true, meetingSpeechOptions(snapshot.copy(fastOverlap = true), bundled = true)?.fastOverlap)
    }

    @Test
    fun `bundled speech setup never prompts a network download`() {
        val local = missingSpeechPack("Silero", bundled = true)
        assertTrue(local.contains("Silero"))
        assertFalse(local.contains("download", ignoreCase = true))
        assertTrue(missingSpeechPack("Silero", bundled = false).contains("Download Silero"))
    }

    @Test
    fun `the optional fast separator uses only the verified lease and only when enabled`() {
        val compact = File("verified-model")
        val files = mapOf("compact.onnx" to compact)
        assertNull(AppSnapshot().fastSeparator(files))
        val enabled = AppSnapshot(fastOverlap = true)
        assertEquals(compact, enabled.fastSeparator(files))
        assertNull(enabled.fastSeparator(emptyMap()))
    }
}
