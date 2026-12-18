package com.kiku.app

import com.kiku.app.controller.RuntimeLedger
import com.kiku.app.models.BundledFetcher
import com.kiku.app.models.OfflineSpeech
import com.kiku.core.SlotName
import com.kiku.pipeline.model.ChunkSink
import com.kiku.pipeline.model.FetchOutcome
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.VoxNexusDownload
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class OfflineSpeechTest {
    @Test
    fun `both offline packs pin only the three playback files separately from ASR memory`() {
        val pinned = mapOf(
            "yamnet.tflite" to (4_126_810L to "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf"),
            "emotion2vec-dynamic.onnx" to (117_818_985L to
                "27387c435c0b73794b50821a9cd76bbf10dabf74da36a3325c2aa22a7cf4a245"),
            "emotion2vec_head.json" to (128_472L to
                "69666ff0d2873f016f5a8187b685e32a2c419130876bf97b069c981c44cfe02c"),
        )
        val public = KikuCatalogue.packs.flatMap { it.pack.artifacts }
        assertTrue(public.none { it.playbackOnly || it.name in pinned })
        for (full in listOf(false, true)) {
            val packs = OfflineSpeech.packs(full)
            val final = packs.single { it.pack.id == KikuCatalogue.VERIFIED_FINAL }
            val extras = packs.flatMap { it.pack.artifacts }.filter { it.playbackOnly }
            assertEquals(pinned.keys, extras.map { it.name }.toSet())
            assertEquals(3, extras.size)
            assertTrue(final.pack.artifacts.containsAll(extras))
            assertTrue(final.residentBasis.contains("playback", ignoreCase = true))
            val asr = final.pack.copy(artifacts = final.pack.artifacts - extras.toSet())
            assertEquals(asr.residentBytes, final.pack.residentBytes)
            assertEquals(asr.downloadBytes + 122_074_267L, final.pack.downloadBytes)
            for ((name, model) in extras) {
                assertEquals(pinned.getValue(name), model.downloadBytes to model.sha256)
                assertEquals("apk://kiku/resolve/${model.sha256}/$name", model.pinnedUrl)
                assertEquals(SlotName.FINAL_ASR, model.slot)
                assertTrue(public.none { it.deliverable.sha256 == model.sha256 })
                if (name == "yamnet.tflite") {
                    assertEquals("Apache-2.0", model.licence.shown)
                    assertTrue(model.credit.contains("Google MediaPipe YAMNet"))
                    assertTrue(model.credit.contains("yamnet/float32/1/yamnet.tflite"))
                } else {
                    assertEquals("FunASR Model License v1.1", model.licence.shown)
                    assertTrue(model.credit.contains("Ziyang Ma") && model.credit.contains("pankotaro"))
                    assertTrue(model.credit.contains("334d4376993c381f059cc36d2c6ed05cbfec5ca1"))
                    assertTrue(model.credit.contains("https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE"))
                }
            }
        }
    }

    @Test
    fun `offline set covers both decoders and fallback without downloading a cleanup model`() {
        val lean = OfflineSpeech.packs(false)
        assertEquals(setOf(SlotName.VAD, SlotName.LIVE_ASR, SlotName.FINAL_ASR, SlotName.SPEAKER_EMBEDDING),
            lean.map { it.pack.slot }.toSet())
        assertTrue(lean.all { it.defaultForSlot })
        val live = lean.single { it.pack.id == VoxNexusDownload.PACK_ID }.pack
        assertEquals(5_722_909L, live.artifacts.single { it.name == "compact.onnx" }.deliverable.downloadBytes)
        assertTrue(live.artifacts.any { it.name == "sepformer_int8.onnx" })
        val final = lean.single { it.pack.id == KikuCatalogue.VERIFIED_FINAL }.pack
        val english = final.artifacts.filter { it.name.startsWith("kroko-") }
        assertEquals(4, english.size)
        assertEquals(157_269_561L, english.sumOf { it.deliverable.downloadBytes })
        assertTrue(english.all { it.deliverable.pinnedUrl.contains("/ed4e1293ec57ee878b493420f63d92fca5d4d998/") })
        assertEquals(30_926_026L, final.artifacts.single { it.name == "ambernet.onnx" }.deliverable.downloadBytes)
        val extra = OfflineSpeech.packs(true).map { it.pack.slot }.toSet() - lean.map { it.pack.slot }.toSet()
        assertEquals(setOf(SlotName.NOTES, SlotName.EMBEDDING), extra)
    }

    @Test
    fun `only offline editions include the attributed non-commercial DiariZen conversion`() {
        val sha = "85ea7339fde270aa7ae736de4ff55cf64e81dccadef6bd588e57d85ede343fa7"
        for (full in listOf(false, true)) {
            val live = OfflineSpeech.packs(full).single { it.pack.id == VoxNexusDownload.PACK_ID }.pack
            val model = live.artifacts.single { it.name == "diarizen.onnx" }.deliverable
            assertEquals(SlotName.LIVE_ASR, model.slot)
            assertEquals(sha, model.sha256)
            assertEquals("apk://kiku/resolve/$sha/diarizen.onnx", model.pinnedUrl)
            assertEquals(109_386_067L, model.downloadBytes)
            assertEquals(1_150_000_000L, model.residentBytes)
            assertEquals("CC-BY-NC-4.0", model.licence.shown)
            assertTrue(live.description.contains("non-commercial", ignoreCase = true))
            assertTrue(model.displayName.contains("non-commercial", ignoreCase = true))
            assertTrue(model.credit.contains("BUT Speech@FIT"))
            assertTrue(model.credit.contains("Jiangyu Han"))
            assertTrue(model.credit.contains("Kiku to ONNX with dynamic INT8 projection weights"))
            assertTrue(model.credit.contains("027b3e221b9d81dce2be794084f1dbd3ba2da403"))
            assertTrue(model.credit.contains("https://creativecommons.org/licenses/by-nc/4.0/"))
        }
        assertTrue(KikuCatalogue.packs.flatMap { it.pack.artifacts }.none { it.deliverable.sha256 == sha })
    }

    @Test
    fun `both private editions add the pinned SenseVoiceSmall Mandarin final only to the verified pack`() {
        val prefix = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/" +
            "resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/"
        for (full in listOf(false, true)) {
            val packs = OfflineSpeech.packs(full).map { it.pack }
            val final = packs.single { it.id == KikuCatalogue.VERIFIED_FINAL }
            val model = final.artifacts.single { it.name == "sensevoice.int8.onnx" }.deliverable
            val tokens = final.artifacts.single { it.name == "sensevoice-tokens.txt" }.deliverable
            assertEquals(prefix + "model.int8.onnx", model.pinnedUrl)
            assertEquals(prefix + "tokens.txt", tokens.pinnedUrl)
            assertEquals("c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51", model.sha256)
            assertEquals("f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc", tokens.sha256)
            assertEquals(239_233_841L, model.downloadBytes)
            assertEquals(420_000_000L, model.residentBytes)
            assertEquals(315_894L, tokens.downloadBytes)
            assertEquals(315_894L, tokens.residentBytes)
            assertTrue(final.description.contains("Mandarin"))
            for (item in listOf(model, tokens)) {
                assertEquals(SlotName.FINAL_ASR, item.slot)
                assertEquals("FunASR Model License v1.1", item.licence.shown)
                assertTrue(item.credit.contains("FunAudioLLM") && item.credit.contains("Alibaba Group"))
                assertTrue(item.credit.contains("csukuangfj"))
                assertTrue(item.credit.contains("https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE"))
                assertTrue(item.credit.contains("4fc3c8672be577c524b60dc91b119a70f164ded1"))
                assertEquals(1, packs.flatMap { it.artifacts }.count { it.deliverable.sha256 == item.sha256 })
                assertTrue(KikuCatalogue.packs.flatMap { it.pack.artifacts }.none { it.deliverable.sha256 == item.sha256 })
            }
        }
    }

    @Test
    fun `capture fits 5 GB and refuses concurrent generation there without dropping speech models`() {
        val speech = OfflineSpeech.packs(false).associate { it.pack.id to it.pack.residentBytes }
        val notes = OfflineSpeech.packs(true).single { it.pack.slot == SlotName.NOTES }.pack
        val ledger = RuntimeLedger(5_000_000_000L)
        assertNull(ledger.admit("live", speech))
        assertEquals(2_008_707_954L, ledger.residentBytes())
        assertNotNull(ledger.admit("query", mapOf(notes.id to notes.residentBytes)))
        assertEquals(speech.values.sum(), ledger.residentBytes())
        ledger.release("live")
        assertNull(ledger.admit("query", mapOf(notes.id to notes.residentBytes)))
    }

    @Test
    fun `combined model budgets defer generation on 6 GB but permit concurrency on 8 GB`() {
        val speech = OfflineSpeech.packs(false).associate { it.pack.id to it.pack.residentBytes }
        val notes = OfflineSpeech.packs(true).single { it.pack.slot == SlotName.NOTES }.pack
        val small = RuntimeLedger(6_000_000_000L)
        assertNull(small.admit("live", speech))
        assertNotNull(small.admit("query", mapOf(notes.id to notes.residentBytes)))
        small.release("live")
        assertNull(small.admit("query", mapOf(notes.id to notes.residentBytes)))
        val ledger = RuntimeLedger(8_000_000_000L)
        assertNull(ledger.admit("live", speech))
        assertNull(ledger.admit("query", mapOf(notes.id to notes.residentBytes)))
    }

    @Test
    fun `packaged transfer supports a verified prefix without network or cross-model access`() = runTest {
        val artifact = OfflineSpeech.packs(false).first().pack.artifacts.first().deliverable
        val bytes = ByteArray(128_001) { it.toByte() }
        val opened = mutableListOf<String>()
        val source = BundledFetcher(listOf(artifact.copy(downloadBytes = bytes.size.toLong()))) { name ->
            opened += name
            bytes.inputStream()
        }
        val buffer = ByteArrayOutputStream()
        val sink = ChunkSink { chunk, count -> buffer.write(chunk, 0, count); true }
        suspend fun fetch(url: String, pos: Long, keep: Boolean) =
            source.fetch(url, pos, sink, { _, _ -> }, { keep })
        assertTrue(fetch("https://example.org/not-in-catalogue", 0, true) is FetchOutcome.HttpError)
        assertTrue(opened.isEmpty())
        assertEquals(FetchOutcome.Cancelled, fetch(artifact.pinnedUrl, 0, false))
        assertEquals(FetchOutcome.RestartRequired, fetch(artifact.pinnedUrl, bytes.size + 1L, true))
        assertTrue(fetch(artifact.pinnedUrl, 1500, true) is FetchOutcome.Completed)
        assertArrayEquals(bytes.copyOfRange(1500, bytes.size), buffer.toByteArray())
        assertEquals(setOf("kiku/${artifact.sha256}.bin"), opened.toSet())
    }
}
