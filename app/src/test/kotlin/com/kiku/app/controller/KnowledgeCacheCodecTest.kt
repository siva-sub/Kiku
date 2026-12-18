package com.kiku.app.controller

import com.kiku.pipeline.retrieval.CachedDocument
import com.kiku.pipeline.retrieval.KnowledgeChunk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class KnowledgeCacheCodecTest {

    @Test
    fun `round trips chunks and optional vectors`() {
        val document = CachedDocument(
            cacheKey = "1:pricing.md:abc",
            relativePath = "pricing.md",
            contentHash = "abc",
            chunks = listOf(chunk("pricing.md#0"), chunk("pricing.md#1")),
            embeddings = listOf(floatArrayOf(0.5f, -0.25f), null),
            embeddingModelId = "embeddinggemma-2"
        )

        val decoded = KnowledgeCacheCodec.decode(KnowledgeCacheCodec.encode(listOf(document)))

        assertEquals(1, decoded.size)
        assertEquals("1:pricing.md:abc", decoded.single().cacheKey)
        assertEquals("pricing.md#1", decoded.single().chunks[1].id)
        assertArrayEquals(floatArrayOf(0.5f, -0.25f), decoded.single().embeddings[0], 0.0f)
        assertNull(decoded.single().embeddings[1])
        assertEquals("embeddinggemma-2", decoded.single().embeddingModelId)
    }

    @Test
    fun `rejects a stream that is not a Kiku cache`() {
        assertThrows(IllegalArgumentException::class.java) {
            KnowledgeCacheCodec.decode("not a cache".toByteArray())
        }
    }


    @Test
    fun `file store survives a restart and discards a corrupt cache`() {
        val directory = Files.createTempDirectory("kiku-cache").toFile()
        try {
            val file = java.io.File(directory, "index-cache.bin")
            val store = FileKnowledgeCacheStore(file)
            val document = CachedDocument(
                cacheKey = "1:pricing.md:abc",
                relativePath = "pricing.md",
                contentHash = "abc",
                chunks = listOf(chunk("pricing.md#0")),
                embeddings = listOf(floatArrayOf(0.25f)),
                embeddingModelId = "embeddinggemma-2"
            )
            store.save(listOf(document))

            val reopened = FileKnowledgeCacheStore(file)
            assertEquals(document.chunks, reopened.load().single().chunks)
            assertArrayEquals(floatArrayOf(0.25f), reopened.load().single().embeddings.single(), 0.0f)

            file.writeText("truncated")
            assertEquals(emptyList<CachedDocument>(), reopened.load())
            assertTrue(!file.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun chunk(id: String) = KnowledgeChunk(
        id = id,
        sourceFile = "pricing.md",
        relativePath = "pricing.md",
        folderBreadcrumb = "",
        documentTitle = "Pricing",
        headerBreadcrumb = "Pricing",
        text = "The floor is 40 seats."
    )
}
