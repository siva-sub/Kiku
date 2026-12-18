package com.kiku.pipeline.retrieval

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** BM25 is the lexical floor (ADR-0009), so its ranking must be real rather than token-presence counting. */
class Bm25IndexTest {

    private fun chunk(id: String, text: String) = KnowledgeChunk(
        id = id,
        sourceFile = "$id.md",
        relativePath = "$id.md",
        folderBreadcrumb = "",
        documentTitle = id,
        headerBreadcrumb = "",
        text = text
    )

    @Test
    fun `a rare term outranks a common one`() {
        val index = Bm25Index()
        index.rebuild(
            listOf(
                chunk("rare", "zebra appears in this document"),
                chunk("common-a", "pricing appears here"),
                chunk("common-b", "pricing appears here too"),
                chunk("common-c", "pricing appears again")
            )
        )

        val hits = index.search("zebra")
        assertEquals("rare", hits.first().chunkId)
    }

    @Test
    fun `a shorter document with the same term frequency wins`() {
        val index = Bm25Index()
        index.rebuild(
            listOf(
                chunk("long", "pricing " + (1..80).joinToString(" ") { "filler$it" }),
                chunk("short", "pricing matters")
            )
        )

        val hits = index.search("pricing")
        assertEquals("short", hits.first().chunkId)
        assertTrue(hits.first().rawScore > hits.last().rawScore)
    }

    @Test
    fun `product codes and numbers are retrievable`() {
        val index = Bm25Index()
        index.rebuild(
            listOf(
                chunk("sku", "The enterprise tier is SKU-4417 for 40 seats."),
                chunk("other", "The onboarding checklist is long.")
            )
        )

        assertEquals("sku", index.search("SKU-4417").first().chunkId)
        assertEquals("sku", index.search("4417").first().chunkId)
    }

    @Test
    fun `a query with no overlapping term returns nothing`() {
        val index = Bm25Index()
        index.rebuild(listOf(chunk("a", "pricing and seats")))
        assertTrue(index.search("zebra").isEmpty())
    }

    @Test
    fun `the limit is honoured`() {
        val index = Bm25Index()
        index.rebuild((1..5).map { chunk("c$it", "pricing seats") })
        assertEquals(2, index.search("pricing", limit = 2).size)
    }
}
