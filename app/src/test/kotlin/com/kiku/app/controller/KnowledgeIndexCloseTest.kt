package com.kiku.app.controller

import com.kiku.pipeline.retrieval.KnowledgeDocument
import com.kiku.pipeline.retrieval.TextEmbedder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeIndexCloseTest {

    private class BlockingEmbedder : TextEmbedder, SessionAwareTextEmbedder {
        override val modelId: String = "blocking-embedding"
        val audits = mutableListOf<String>()
        private var session = "index"
        override fun useSession(sessionId: String) { session = sessionId }
        var closed = false
        var block = false
        var calls = 0
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun embed(texts: List<String>): List<FloatArray?> {
            calls++
            if (block) {
                started.complete(Unit)
                release.await()
            }
            audits += session
            return texts.map { text -> FloatArray(4) { (text.hashCode().toFloat() + it).coerceAtLeast(0.001f) } }
        }

        override fun close() {
            closed = true
        }
    }

    private class MemoryStore : KnowledgeCacheStore {
        private var documents = emptyList<com.kiku.pipeline.retrieval.CachedDocument>()
        override fun load() = documents
        override fun save(documents: List<com.kiku.pipeline.retrieval.CachedDocument>) {
            this.documents = documents
        }
    }

    @Test
    fun `close does not destroy the embedder under an in-flight search`() = runTest {
        val embedder = BlockingEmbedder()
        val index = KnowledgeIndex(MemoryStore())
        index.rebuild(listOf(document()), embedder)
        embedder.block = true
        val search = async { index.search("pricing") }
        embedder.started.await()
        index.close()
        assertFalse(embedder.closed)
        embedder.release.complete(Unit)
        assertTrue(search.await().isEmpty())
        assertTrue(embedder.closed)
    }

    @Test
    fun `the next search cannot retarget an ongoing embedding to another meeting`() = runTest {
        val embedder = BlockingEmbedder()
        val index = KnowledgeIndex(MemoryStore())
        index.rebuild(listOf(document()), embedder)
        embedder.block = true
        val first = async { index.search("pricing", sessionId = "first") }
        embedder.started.await()
        val second = async { index.search("pricing", sessionId = "second") }
        embedder.release.complete(Unit)
        first.await()
        second.await()
        assertEquals(listOf("index", "first", "second"), embedder.audits)
    }

    @Test
    fun `closing while indexing stops the next batch and cannot publish or cache the result`() = runTest {
        val embedder = BlockingEmbedder().apply { block = true }
        val store = MemoryStore()
        val index = KnowledgeIndex(store)
        val work = async {
            runCatching {
                index.rebuild((1..40).map { document().copy(relativePath = "$it.md") }, embedder)
            }.exceptionOrNull()
        }
        embedder.started.await()
        index.close()
        embedder.release.complete(Unit)
        assertTrue(work.await() is CancellationException)
        assertEquals(1, embedder.calls)
        assertTrue(store.load().isEmpty())
        assertTrue(index.search("pricing").isEmpty())
    }

    @Test
    fun `close while idle destroys the embedder immediately`() = runTest {
        val embedder = BlockingEmbedder()
        val index = KnowledgeIndex(MemoryStore())
        index.rebuild(listOf(document()), embedder)
        index.close()
        assertTrue(embedder.closed)
    }

    private fun document(): KnowledgeDocument {
        val body = (1..90).joinToString(" ") { "pricing word$it" }
        return KnowledgeDocument("pricing.md", "# Pricing\n\n$body")
    }
}
