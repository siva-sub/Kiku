package com.kiku.app.models

import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.ModelUiState
import com.kiku.app.controller.SpeechRuntimes
import com.kiku.app.controller.canInspectClips
import com.kiku.app.controller.meetingSpeechOptions
import com.kiku.app.controller.offersKroko
import com.kiku.app.controller.supportsRecognitionLanguage
import com.kiku.app.ui.session.transcriptRerun
import com.kiku.core.Licence
import com.kiku.core.SlotName
import com.kiku.ml.speech.SherpaStreamingAsr
import com.kiku.pipeline.model.CataloguePack
import com.kiku.pipeline.model.ChunkSink
import com.kiku.pipeline.model.FetchOutcome
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import com.kiku.pipeline.model.VoxNexusDownload
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PublicBundleTest {
    private val included: List<CataloguePack> = OfflineSpeech.packs(full = true, publicBundle = true)
    private val packs: List<ModelPack> = included.map { it.pack }
    private val live: ModelPack = packs.single { it.slot == SlotName.LIVE_ASR }

    @Test
    fun `public setup prepares one local default per included job with shared WeSpeaker weights`() {
        val expected = mapOf(
            SlotName.LIVE_ASR to "live-scicom-640ms-int8",
            SlotName.FINAL_ASR to KikuCatalogue.REGIONAL_FINAL,
            SlotName.VAD to "vad-silero-v5",
            SlotName.DIARIZATION to "diarization-wespeaker-pyannote",
            SlotName.SPEAKER_EMBEDDING to "speaker-embedding-wespeaker",
            SlotName.NOTES to "notes-qwen3.5-0.8b-q4",
            SlotName.EMBEDDING to "embedding-embeddinggemma-2-q4-k-m"
        )
        assertEquals(expected.size, packs.size)
        assertEquals(expected, packs.associate { it.slot to it.id })
        assertTrue(included.all { it.defaultForSlot })
        val diarization = packs.single { it.slot == SlotName.DIARIZATION }
        val speaker = packs.single { it.slot == SlotName.SPEAKER_EMBEDDING }
        assertEquals(ModelRuntime.LITERT_WESPEAKER, diarization.runtime)
        assertEquals(ModelRuntime.LITERT_WESPEAKER, speaker.runtime)
        assertTrue(speaker.artifacts.single() in diarization.artifacts)
        assertEquals(setOf("wespeaker-resnet34.tflite", "pyannote-segmentation.tflite"),
            diarization.artifacts.map { it.name }.toSet())
        val final = packs.single { it.slot == SlotName.FINAL_ASR }
        assertEquals(ModelRuntime.SHERPA_OFFLINE_TRANSDUCER, final.runtime)
        assertEquals(KikuCatalogue.pack(KikuCatalogue.REGIONAL_FINAL)?.artifacts, final.artifacts)
    }

    @Test
    fun `all public URLs open only the ten released APK digests and never a gated asset`() = runTest {
        val pins = mapOf(
            "4402a37175b5e3c3c0c0c043757a491dd20e67347c55d90d3d3e0dec9b7a842e" to 6_672_512L,
            "ff00dadbadbc3a7ad06ffb4110fb84c84e9986a9996453790d3719264e32af9a" to 38_973_506L,
            "10c7a3acb2af86c36d26c8d4d37318ef9c546bb8707db9c0e6e47943d68522fe" to 3_584_346L,
            "5e45859f93c2ee11bbc52cd8394a1c845814f7110fb25b25b68441187d585604" to 75_767L,
            "74b67d9650ab7f6d4452c2fde0a0a63637ca2fd3b66048f4c94a40dd39f8267c" to 39_551_017L,
            "a4a068cd6cf1ea8355b84327595838ca748ec29a25bc91fc82e6c299ccdc5808" to 2_243_022L,
            "7ac73bda7f3911a32406bb14ae4797a663c2029b2ed634fb58e1873d5be95d69" to 26_612_976L,
            "0232d4098c5069d012b92cb4b5d8cf148807777aa214203e4706a282e640f259" to 7_265_360L,
            "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517" to 532_517_120L,
            "b4cbc2f1035be555f2a98fdf93fe707d5cca75c8b94a30841199ca6de2f465bb" to 181_694_752L,
        )
        val files = packs.flatMap { it.artifacts }.map { it.deliverable }
        assertEquals(14, files.size)
        assertEquals(pins, files.associate { it.sha256 to it.downloadBytes })
        assertTrue(files.all { it.downloadBytes == pins[it.sha256] })
        assertEquals(setOf(Licence.APACHE_2, Licence.MIT, Licence.CC_BY_4), files.map { it.licence }.toSet())
        val opened = mutableSetOf<String>()
        val fetcher = BundledFetcher(files) { name ->
            opened += name
            byteArrayOf(1).inputStream()
        }
        suspend fun fetch(url: String) = fetcher.fetch(url, 0, ChunkSink { _, _ -> true }, { _, _ -> }, { true })
        val excluded = requireNotNull(KikuCatalogue.pack(VoxNexusDownload.PACK_ID))
        val gated = excluded.artifacts.first { it.name.startsWith("en-") }.deliverable
        assertTrue(fetch(gated.pinnedUrl) is FetchOutcome.HttpError)
        assertTrue(opened.isEmpty())
        files.forEach { assertTrue(fetch(it.pinnedUrl) is FetchOutcome.Completed) }
        assertEquals(pins.keys.map { "kiku/$it.bin" }.toSet(), opened)
    }

    @Test
    fun `generic live decoder sees Scicom components with original pins but no language router`() {
        val source = requireNotNull(KikuCatalogue.pack(VoxNexusDownload.PACK_ID))
        val parts = source.artifacts.filter { it.name.startsWith("sg-") }
        assertEquals(parts.map { it.deliverable }, live.artifacts.map { it.deliverable })
        assertEquals(ModelRuntime.SHERPA_STREAMING_TRANSDUCER, live.runtime)
        assertEquals(setOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"),
            live.artifacts.map { it.name }.toSet())
        val lease = ModelPackLease(live, live.artifacts.associate { it.name to File(it.name) }) {}
        val decoder = SpeechRuntimes.native(lease)
        try {
            assertTrue(decoder is SherpaStreamingAsr)
            assertTrue(decoder.capabilities.streaming)
            assertEquals(live.displayName, decoder.displayName)
        } finally {
            decoder.close()
        }
    }

    @Test
    fun `dictation recognizes each regional language without widening English only packs`() {
        val routed = requireNotNull(KikuCatalogue.pack(VoxNexusDownload.PACK_ID))
        val english = requireNotNull(KikuCatalogue.defaultFor(SlotName.LIVE_ASR))
        for (pack in listOf(live, routed)) {
            for (tag in listOf(null, "en", "zh-Hans", "MS-MY", "ta-SG")) {
                assertTrue(pack.supportsRecognitionLanguage(tag))
            }
            assertFalse(pack.supportsRecognitionLanguage("fr"))
        }
        assertTrue(english.supportsRecognitionLanguage("en-SG"))
        assertFalse(english.supportsRecognitionLanguage("zh"))
    }

    @Test
    fun `only editions with the actual refiners offer consent and playback checks`() {
        fun snapshot(publicBundle: Boolean): AppSnapshot {
            val selected = OfflineSpeech.packs(full = true, publicBundle = publicBundle).map { it.pack }
            return AppSnapshot(
                models = selected.map { ModelRow(it, ModelUiState.Installed(1L), installed = true) },
                selectedModels = selected.associate { it.slot.name to it.id }
            )
        }
        val public = snapshot(true)
        assertNull(meetingSpeechOptions(public, bundled = true))
        assertFalse(public.transcriptRerun(audioAvailable = true).canChooseLanguage)
        assertFalse(public.offersKroko)
        assertFalse(public.canInspectClips)
        val full = snapshot(false)
        assertTrue(full.transcriptRerun(audioAvailable = true).canChooseLanguage)
        assertTrue(full.offersKroko)
        assertTrue(full.canInspectClips)
        assertFalse(full.copy(models = emptyList()).canInspectClips)
    }
}
