package com.kiku.pipeline.retrieval

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0009 end to end: cache by content hash, BM25 floor, optional dense RRF, and honest degradation. */
class KnowledgeBaseTest {

    private val embedder = FakeEmbedder()

    @Test
    fun `a linked meeting export never indexes private notes or version metadata`() = runTest {
        val kb = KnowledgeBase(embedder)
        val meeting = listOf(
            "---", "schema: \"openoats/v1\"", "x_kiku_note_versions: privateversion", "---",
            "# Review", "## My notes", "privatememo", "### My tasks", "personalreminder",
            "## Transcript", "[00:00:01] **You:** We confirmed the pilot."
        ).joinToString("\n")
        kb.index(listOf(document("review.md", meeting)))

        val evidence = kb.search("pilot").single().chunk.text
        assertTrue(evidence.contains("confirmed the pilot"))
        for (sensitive in listOf("privateversion", "privatememo", "personalreminder")) {
            assertFalse(evidence.contains(sensitive))
            assertTrue(embedder.texts.none { it.contains(sensitive) })
            assertFalse(kb.cacheSnapshot().toString().contains(sensitive))
        }
    }

    @Test
    fun `a long unbroken knowledge file yields a bounded excerpt near the actual match`() = runTest {
        val kb = KnowledgeBase()
        val text = "z".repeat(8_000) + " SKU-4417 is approved. " + "界".repeat(8_000)
        kb.index(listOf(document("guide.md", text)))
        val evidence = kb.retriever().retrieve("Is SKU-4417 approved?", 1, 0.0).single()
        assertTrue(evidence.text.length <= 2_000)
        assertTrue(evidence.text.contains("SKU-4417 is approved."))
        assertEquals("guide.md#0", evidence.chunkId)
    }

    @Test
    fun `matching only common question words cannot pull unrelated documents into evidence`() = runTest {
        val kb = KnowledgeBase()
        kb.index(listOf(
            document("unrelated.md", "The team is in the kitchen."),
            document("pilot.md", "# Atlas pilot\n\nApproved for launch.")
        ))
        val hits = kb.search("What is the Atlas pilot?")
        assertEquals(listOf("pilot.md"), hits.map { it.chunk.sourceFile })
        assertTrue(kb.search("What is the agreement?").isEmpty())
    }

    @Test
    fun `BM25 alone is a supported configuration`() = runTest {
        val kb = KnowledgeBase()
        kb.index(listOf(document("sales/pricing.md", "# Pricing\n\nEnterprise is SKU-4417 for 40 seats.")))

        val hits = kb.search("SKU-4417")
        assertEquals(1, hits.size)
        assertEquals("sales/pricing.md", hits.first().chunk.relativePath)
        assertEquals(1.0, hits.first().score, 0.0001)
        assertEquals("sales/pricing.md", hits.first().chunk.toEvidence(1.0).sourceFile)
    }

    @Test
    fun `the breadcrumb is embedded but not displayed`() = runTest {
        val kb = KnowledgeBase(embedder)
        kb.index(
            listOf(
                document(
                    "sales/pricing.md",
                    "# Pricing\n\n## Unit Economics\n\nEnterprise starts at 40 seats and renews annually. " +
                        words(80)
                )
            )
        )

        assertTrue(embedder.texts.any { it.contains("sales/pricing.md > Pricing > Unit Economics") })
        assertFalse(kb.search("enterprise").first().chunk.text.contains("Pricing > Unit Economics"))
    }

    @Test
    fun `unchanged files reuse cached chunks and vectors`() = runTest {
        val kb = KnowledgeBase(embedder)
        val docs = listOf(
            document("a.md", "# A\n\npricing seats " + words(80)),
            document("b.md", "# B\n\nhiring plan " + words(80))
        )
        kb.index(docs)
        val firstCalls = embedder.embedCalls
        val report = kb.index(docs)

        assertEquals("re-index should not embed unchanged files", firstCalls, embedder.embedCalls)
        assertEquals(2, report.reusedFileCount)
        assertEquals(2, kb.cacheSnapshot().size)
    }

    @Test
    fun `a changed file is re-embedded and stale files are pruned`() = runTest {
        val kb = KnowledgeBase(embedder)
        kb.index(
            listOf(
                document("a.md", "# A\n\npricing seats " + words(80)),
                document("b.md", "# B\n\nhiring plan " + words(80))
            )
        )
        val before = embedder.embedCalls
        val report = kb.index(listOf(document("a.md", "# A\n\npricing seats changed " + words(80))))

        assertTrue("the changed file should be re-embedded", embedder.embedCalls > before)
        assertEquals(0, report.reusedFileCount)
        assertEquals(1, kb.cacheSnapshot().size)
    }

    @Test
    fun `indexing reports real progress counts`() = runTest {
        val kb = KnowledgeBase(embedder, embeddingBatchSize = 2)
        val statuses = mutableListOf<KnowledgeIndexStatus>()
        val docs = (1..5).map { document("doc$it.md", "# Doc $it\n\n" + words(80)) }
        val report = kb.index(docs) { statuses += it }

        assertEquals(5, report.fileCount)
        assertEquals(5, report.chunkCount)
        assertTrue(statuses.first() is KnowledgeIndexStatus.Scanning)
        val embedding = statuses.filterIsInstance<KnowledgeIndexStatus.Embedding>()
        assertTrue(embedding.isNotEmpty())
        assertEquals(5, embedding.last().completed)
        assertEquals(5, embedding.last().total)
        assertTrue(statuses.last() is KnowledgeIndexStatus.Completed)
    }

    @Test
    fun `embedding failure degrades to BM25 and names the reason`() = runTest {
        val broken = object : TextEmbedder {
            override val modelId = "broken"
            override suspend fun embed(texts: List<String>): List<FloatArray?> =
                throw IllegalStateException("model not loaded")
        }
        val kb = KnowledgeBase(broken)
        val report = kb.index(listOf(document("a.md", "# A\n\npricing seats " + words(80))))

        assertNotNull(report.degradedReason)
        assertTrue(report.degradedReason!!.contains("model not loaded"))
        assertEquals(1, kb.search("pricing").size)
    }

    @Test
    fun `dense cosine can find a paraphrase that BM25 misses`() = runTest {
        val kb = KnowledgeBase(embedder, bm25Floor = 100.0)
        kb.index(
            listOf(
                document("pricing.md", "# Pricing\n\nOur enterprise plan starts at 40 seats. " + words(80)),
                document("hiring.md", "# Hiring\n\nWe need two engineers. " + words(80))
            )
        )

        val hits = kb.search("how do we price it")
        assertEquals("pricing.md", hits.first().chunk.relativePath)
        assertTrue(hits.first().bm25Score == 0.0)
        assertTrue(hits.first().denseScore > 0.0)
    }

    @Test
    fun `RRF fuses both lists and exposes a score in the gate's range`() = runTest {
        val kb = KnowledgeBase(embedder)
        kb.index(
            listOf(
                document("pricing.md", "# Pricing\n\nEnterprise pricing starts at 40 seats. " + words(80)),
                document("hiring.md", "# Hiring\n\nHiring plan for two engineers. " + words(80))
            )
        )

        val hits = kb.search("pricing")
        assertTrue(hits.isNotEmpty())
        assertTrue(hits.all { it.score in 0.0..1.0 })
        assertTrue(hits.first().rrfScore > 0.0)
        assertTrue(hits.first().score >= hits.last().score)
    }

    @Test
    fun `a minimum score filters weak results`() = runTest {
        val kb = KnowledgeBase()
        kb.index(listOf(document("a.md", "# A\n\npricing seats " + words(80))))
        assertTrue(kb.search("pricing", minScore = 1.1).isEmpty())
    }

    @Test
    fun `a partially embedded file is retried instead of cached forever`() = runTest {
        var failFirst = true
        val flaky = object : TextEmbedder {
            override val modelId = "flaky"
            var calls = 0
            override suspend fun embed(texts: List<String>): List<FloatArray?> {
                calls++
                if (failFirst) {
                    failFirst = false
                    return texts.map { null }
                }
                return texts.map { floatArrayOf(1f, 0f, 0f) }
            }
        }
        val docs = listOf(document("a.md", "# A\n\npricing seats " + words(80)))
        val kb = KnowledgeBase(flaky)
        kb.index(docs)
        assertEquals(0, kb.denseChunkCount)
        kb.index(docs)
        assertEquals(1, kb.denseChunkCount)
        assertEquals(2, flaky.calls)
    }

    @Test
    fun `restored cache avoids re-embedding after a process restart`() = runTest {
        val first = KnowledgeBase(embedder)
        val docs = listOf(document("a.md", "# A\n\npricing seats " + words(80)))
        first.index(docs)

        val second = KnowledgeBase(embedder)
        second.restoreCache(first.cacheSnapshot())
        val before = embedder.embedCalls
        val report = second.index(docs)

        assertEquals(before, embedder.embedCalls)
        assertEquals(1, report.reusedFileCount)
        assertEquals(1, second.search("pricing").size)
    }

    @Test
    fun `the retriever adapter carries the chunk id into evidence`() = runTest {
        val kb = KnowledgeBase()
        kb.index(listOf(document("sales/pricing.md", "# Pricing\n\nEnterprise is SKU-4417.")))
        val evidence = kb.retriever(defaultLimit = 2).retrieve("SKU-4417", 2, 0.0)
        assertEquals(1, evidence.size)
        assertEquals("sales/pricing.md#0", evidence.first().chunkId)
    }

    @Test
    fun `an empty index returns an empty result rather than throwing`() = runTest {
        val kb = KnowledgeBase()
        assertTrue(kb.search("anything").isEmpty())
        assertNull(kb.degradedReason)
    }

    private fun document(path: String, content: String) = KnowledgeDocument(path, content)

    private fun words(count: Int) = (1..count).joinToString(" ") { "detail$it" }

    /** Deterministic keyword vectors: one axis per group, so cosine means "shares a concept", not a hash. */
    private class FakeEmbedder : TextEmbedder {
        override val modelId = "fake-embedding-1"
        val texts = mutableListOf<String>()
        var embedCalls = 0

        override suspend fun embed(texts: List<String>): List<FloatArray?> {
            embedCalls++
            this.texts += texts
            return texts.map { text ->
                val lower = text.lowercase()
                floatArrayOf(
                    axis(lower, listOf("pricing", "price", "seat", "enterprise")),
                    axis(lower, listOf("hiring", "engineer", "candidate")),
                    axis(lower, listOf("incident", "outage", "cause"))
                )
            }
        }

        private fun axis(text: String, words: List<String>): Float =
            words.count { text.contains(it) }.toFloat()
    }
}
