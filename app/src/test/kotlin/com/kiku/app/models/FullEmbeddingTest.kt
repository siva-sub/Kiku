package com.kiku.app.models

import com.kiku.core.Licence
import com.kiku.core.SlotName
import com.kiku.pipeline.model.ChunkSink
import com.kiku.pipeline.model.FetchOutcome
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelRuntime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FullEmbeddingTest {
    private val full = OfflineSpeech.packs(true).single { it.pack.slot == SlotName.EMBEDDING }
    private val old = requireNotNull(KikuCatalogue.defaultFor(SlotName.EMBEDDING))
    private val q4 = full.pack.artifacts.single().deliverable
    private val q8 = old.artifacts.single().deliverable

    @Test
    fun `only Full defaults to Q4 and cannot reuse a previous Q8 installation or vector cache`() {
        assertTrue(OfflineSpeech.packs(false).none { it.pack.slot == SlotName.EMBEDDING })
        assertEquals("embedding-embeddinggemma-2-q8", old.id)
        assertEquals("embeddinggemma-2-text-q8-0-gguf", q8.id)
        assertNotEquals(old.id, full.pack.id)
        assertNotEquals(q8.id, q4.id)
        assertTrue(full.defaultForSlot)
        assertTrue(KikuCatalogue.packs.none { it.pack.id == full.pack.id })
        assertEquals(ModelRuntime.LLAMA_GGUF, full.pack.runtime)
        assertEquals(SlotName.EMBEDDING, q4.slot)
        assertEquals("embeddinggemma-2.Q4_K_M.gguf", full.pack.artifacts.single().name)
        assertEquals("https://huggingface.co/prithivMLmods/EmbeddingGemma-2-GGUF/resolve/" +
            "ca17235333e975cb5044987c18316b83258b57e4/embeddinggemma-2.Q4_K_M.gguf", q4.pinnedUrl)
        assertEquals("b4cbc2f1035be555f2a98fdf93fe707d5cca75c8b94a30841199ca6de2f465bb", q4.sha256)
        assertEquals(181_694_752L, full.pack.downloadBytes)
        assertTrue(full.pack.residentBytes >= 400_000_000L)
        assertEquals(Licence.APACHE_2, q4.licence)
        assertEquals("docs/adr/0038-full-embedding.md", q4.evidence)
    }

    @Test
    fun `Full resolves its pinned URL only from the Q4 asset and refuses the old URL`() = runTest {
        val opened = mutableListOf<String>()
        val fetcher = BundledFetcher(listOf(q4)) { name ->
            opened += name
            byteArrayOf(1).inputStream()
        }
        suspend fun fetch(url: String) =
            fetcher.fetch(url, 0, ChunkSink { _, _ -> true }, { _, _ -> }, { true })
        assertTrue(fetch(q8.pinnedUrl) is FetchOutcome.HttpError)
        assertTrue(fetch(q4.pinnedUrl) is FetchOutcome.Completed)
        assertEquals(listOf("kiku/${q4.sha256}.bin"), opened)
    }
}
