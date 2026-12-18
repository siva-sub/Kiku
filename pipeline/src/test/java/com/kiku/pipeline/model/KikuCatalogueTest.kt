package com.kiku.pipeline.model

import com.kiku.core.Licence
import com.kiku.core.SlotName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The catalogue is evidence, not a wish list: every file is revision-pinned, every size is measured
 * from the registry, and the one experimental ASR export cannot become the silent default (ADR-0005,
 * ADR-0012). Default flags are also asserted so a later catalogue edit has to state its intent.
 */
class KikuCatalogueTest {

    private val packs = KikuCatalogue.packs

    @Test
    fun `selective verification reuses v6 assets without changing the regional default`() {
        val pack = requireNotNull(KikuCatalogue.pack("final-scicom-v6-ambernet"))
        val ordinary = requireNotNull(KikuCatalogue.pack(KikuCatalogue.REGIONAL_FINAL))
        assertEquals(ordinary.artifacts, pack.artifacts.take(4))
        assertEquals(166_781_234L, pack.downloadBytes)
        assertTrue(pack.experimental && KikuCatalogue.defaultFor(pack.slot)?.id != pack.id)
        assertEquals(setOf("ambernet.onnx", "ambernet.json"), pack.artifacts.drop(4).map { it.name }.toSet())
    }

    @Test
    fun `buffered regional replay is a separate opt in final model`() {
        val pack = requireNotNull(KikuCatalogue.pack("final-scicom-v6-int8"))
        assertEquals(SlotName.FINAL_ASR, pack.slot)
        assertEquals(49_883_642L, pack.downloadBytes)
        assertTrue(pack.experimental && KikuCatalogue.defaultFor(pack.slot)?.id != pack.id)
        assertEquals(ModelRuntime.SHERPA_OFFLINE_TRANSDUCER, pack.runtime)
        assertEquals(setOf("encoder", "decoder", "joiner", "tokens"),
            pack.artifacts.map { it.name.substringBefore('.') }.toSet())
    }

    @Test
    fun `language routing and bilingual voiceprints are opt in with distinct verified artifacts`() {
        val live = requireNotNull(KikuCatalogue.pack("live-voxnexus-en-zh-int8"))
        val speaker = requireNotNull(KikuCatalogue.pack("speaker-campplus-zh-en"))
        assertTrue(live.experimental && speaker.experimental)
        assertEquals(SlotName.LIVE_ASR, live.slot)
        assertEquals(SlotName.SPEAKER_EMBEDDING, speaker.slot)
        assertEquals(16, live.artifacts.size)
        assertEquals(8, live.artifacts.count { it.deliverable.licence.shown.contains("VoxNexus") })
        assertEquals(28_281_165L, speaker.downloadBytes)
        assertEquals("speaker-embedding-wespeaker", KikuCatalogue.defaultFor(speaker.slot)?.id)
    }

    @Test
    fun `every artifact is revision-pinned with a measured size and digest`() {
        packs.flatMap { it.pack.artifacts }.forEach { artifact ->
            val d = artifact.deliverable
            assertTrue("${d.id}: URL must pin a revision", d.pinnedUrl.contains(REVISION) ||
                d.pinnedUrl.contains("quantized_") || d.pinnedUrl.contains("diarization-community1"))
            assertFalse("${d.id}: /resolve/main/ is mutable", d.pinnedUrl.contains("/resolve/main/"))
            assertTrue("${d.id}: digest", d.sha256.matches(SHA))
            assertTrue("${d.id}: download size", d.downloadBytes > 0)
            assertTrue("${d.id}: resident size", d.residentBytes >= d.downloadBytes)
            assertTrue("${d.id}: licence checked on", d.licenceCheckedOn.matches(Regex("""\d{4}-\d{2}-\d{2}""")))
            assertTrue("${d.id}: evidence", d.evidence.startsWith("docs/research/model-catalogue-pins.md#"))
            assertTrue("${d.id}: credit", d.credit.isNotBlank())
        }
    }

    @Test
    fun `pack totals are the sum of their exact files`() {
        packs.forEach { cataloguePack ->
            val pack = cataloguePack.pack
            assertEquals(pack.id, pack.downloadBytes, pack.artifacts.sumOf { it.deliverable.downloadBytes })
            assertEquals(pack.id, pack.residentBytes, pack.artifacts.sumOf { it.deliverable.residentBytes })
            assertEquals("${pack.id}: artifact names must be unique",
                pack.artifacts.size, pack.artifacts.map { it.name }.toSet().size)
        }
    }

    @Test
    fun `each represented slot has exactly one default`() {
        packs.groupBy { it.pack.slot }.forEach { (slot, entries) ->
            assertEquals("$slot defaults", 1, entries.count { it.defaultForSlot })
            assertNotNull(KikuCatalogue.defaultFor(slot))
        }
    }

    @Test
    fun `live default is the supported CC-BY streaming CTC, not Nemotron and not Zipformer`() {
        val live = KikuCatalogue.defaultFor(SlotName.LIVE_ASR)
        assertNotNull(live)
        assertEquals("live-fastconformer-ctc-en-80ms-int8", live?.id)
        assertEquals(Licence.CC_BY_4, live?.artifacts?.first()?.deliverable?.licence)
        assertFalse("the live default must not be experimental", live?.experimental == true)
        assertFalse("no old Zipformer in the default slot", live?.id.orEmpty().contains("zipformer"))
        val nemotron = KikuCatalogue.pack("live-nemotron-3.5-asr-streaming-0.6b-int8")
        assertTrue(nemotron?.experimental == true)
        assertTrue(nemotron?.artifacts?.all { it.deliverable.licence == Licence.OPENMDW_1_1 } == true)
    }

    @Test
    fun `Ultra is catalogued but not promoted over the supported v3 export`() {
        val final = KikuCatalogue.defaultFor(SlotName.FINAL_ASR)
        assertEquals("final-parakeet-tdt-0.6b-v3-int8", final?.id)
        assertFalse(final?.experimental == true)
        val ultra = KikuCatalogue.pack("final-parakeet-ultra-int8")
        assertNotNull(ultra)
        assertTrue("community export stays experimental", ultra?.experimental == true)
        assertTrue(ultra?.artifacts?.all { it.deliverable.sha256.isNotEmpty() } == true)
    }

    @Test
    fun `the multilingual slot ships nothing and no rejected model is in the catalogue`() {
        assertNull(KikuCatalogue.defaultFor(SlotName.MULTILINGUAL_ASR))
        assertTrue(KikuCatalogue.forSlot(SlotName.MULTILINGUAL_ASR).isEmpty())
        val ids = packs.flatMap { pack -> pack.pack.artifacts.map { it.deliverable.id } }.joinToString(" ")
        // Qwen3-ASR is a final-pass ASR candidate; it must not appear in dictation/multilingual slots.
        val nonFinalIds = packs.filter { it.pack.slot != SlotName.FINAL_ASR }
            .flatMap { pack -> pack.pack.artifacts.map { it.deliverable.id } }
            .joinToString(" ")
        assertFalse("Qwen ASR is a final-pass model", nonFinalIds.contains("qwen3-asr", ignoreCase = true))
        assertFalse("TinyMOSS has no Android runtime (ADR-0014)", ids.contains("tinymoss", ignoreCase = true))
        assertFalse("MOSS is not a shipped deliverable", ids.contains("moss", ignoreCase = true))
    }

    @Test
    fun `notes resident figure is the one measured figure, and diarization shares WeSpeaker`() {
        val notes = KikuCatalogue.defaultFor(SlotName.NOTES)
        val qwen = notes?.artifacts?.single()?.deliverable
        assertEquals(1_109_000_000L, qwen?.residentBytes)
        assertTrue(KikuCatalogue.packs.first { it.pack.id == "notes-qwen3.5-0.8b-q4" }.residentBasis.contains("measured"))
        val diarization = KikuCatalogue.pack("diarization-wespeaker-pyannote")
        val embedding = KikuCatalogue.pack("speaker-embedding-wespeaker")
        val diarizationIds = diarization?.artifacts?.map { it.deliverable.id }.orEmpty()
        assertEquals(listOf("wespeaker-resnet34-fp32-litert"), embedding?.artifacts?.map { it.deliverable.id })
        assertTrue(diarizationIds.contains("wespeaker-resnet34-fp32-litert"))
        assertTrue(diarizationIds.contains("pyannote-segmentation-3.0-fp32-litert"))
    }

    private companion object {
        val REVISION = Regex("/resolve/[0-9a-f]{40}/")
        val SHA = Regex("[0-9a-f]{64}")
    }
}
