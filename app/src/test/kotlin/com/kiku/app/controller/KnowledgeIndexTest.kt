package com.kiku.app.controller

import com.kiku.pipeline.retrieval.CachedDocument
import com.kiku.pipeline.retrieval.KnowledgeDocument
import com.kiku.pipeline.retrieval.TextEmbedder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeIndexTest {

    private class MemoryStore : KnowledgeCacheStore {
        private var documents: List<CachedDocument> = emptyList()
        override fun load(): List<CachedDocument> = documents
        override fun save(documents: List<CachedDocument>) {
            this.documents = documents
        }
    }

    private class CountingEmbedder : TextEmbedder {
        override val modelId: String = "fake-embedding-v1"
        val calls = mutableListOf<String>()

        override suspend fun embed(texts: List<String>): List<FloatArray?> {
            calls += texts
            return texts.map { text ->
                FloatArray(4) { index -> (text.hashCode().toFloat() + index).coerceAtLeast(0.001f) }
            }
        }
    }

    @Test
    fun `reuses cached chunks and re-embeds only the changed document`() = runTest {
        val store = MemoryStore()
        val index = KnowledgeIndex(store)
        val embedder = CountingEmbedder()
        val first = document("pricing.md", "pricing model for the renewal")
        val second = document("security.md", "security review and sso")
        val initial = index.rebuild(listOf(first, second), embedder)

        assertEquals(2, initial.fileCount)
        assertEquals(initial.chunkCount, embedder.calls.size)
        assertEquals(0, initial.reusedFileCount)

        val callsAfterFirst = embedder.calls.size
        val unchanged = index.rebuild(listOf(first, second), embedder)
        assertEquals(2, unchanged.reusedFileCount)
        assertEquals(callsAfterFirst, embedder.calls.size)

        val changed = document("pricing.md", "pricing model with a new 40 seat floor")
        val incremental = index.rebuild(listOf(changed, second), embedder)
        assertEquals(1, incremental.reusedFileCount)
        assertTrue(embedder.calls.size > callsAfterFirst)
        assertTrue(index.search("pricing").isNotEmpty())
    }

    @Test
    fun `indexes lexically when no embedder is available`() = runTest {
        val index = KnowledgeIndex(MemoryStore())
        val report = index.rebuild(listOf(document("pricing.md", "pricing model for the renewal")), null)

        assertEquals(0, report.embeddedChunkCount)
        assertTrue(report.chunkCount > 0)
        assertTrue(index.search("pricing").isNotEmpty())
        assertTrue(index.retriever().retrieve("pricing", 5, 0.0).isNotEmpty())
    }

    private fun document(path: String, words: String): KnowledgeDocument {
        val body = (1..90).joinToString(" ") { "$words word$it" }
        return KnowledgeDocument(path, "# ${path.substringBefore('.')}\n\n$body")
    }
}
