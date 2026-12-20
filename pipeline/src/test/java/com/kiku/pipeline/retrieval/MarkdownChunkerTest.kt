package com.kiku.pipeline.retrieval

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0009's chunker: heading breadcrumbs, 80–500 word chunks, and code fences that do not become headings. */
class MarkdownChunkerTest {

    @Test
    fun `skipped levels and short sections keep each fact under its actual heading`() {
        val doc = document("# Rollout\n### Atlas\nDue Friday.\n### Vega\nDue Monday.")
        val chunks = MarkdownChunker.chunk(doc)
        assertEquals(listOf("Rollout > Atlas", "Rollout > Vega"), chunks.map { it.headerBreadcrumb })
        assertEquals(listOf("Due Friday.", "Due Monday."), chunks.map { it.text })
    }

    @Test
    fun `headings become a breadcrumb and the document title comes from H1`() {
        val chunks = MarkdownChunker.chunk(
            document(
                """
                # Pricing

                ## Unit Economics

                ${words("enterprise", 90)}
                """.trimIndent()
            )
        )

        assertEquals(1, chunks.size)
        assertEquals("Pricing > Unit Economics", chunks.first().headerBreadcrumb)
        assertEquals("Pricing", chunks.first().documentTitle)
        assertFalse("breadcrumb belongs outside the displayed text", chunks.first().text.contains("Pricing >"))
    }

    @Test
    fun `small sibling sections never cite one account under another heading`() {
        val chunks = MarkdownChunker.chunk(
            document(
                """
                # Handbook

                ## One
                ${words("one", 40)}

                ## Two
                ${words("two", 40)}
                """.trimIndent()
            )
        )

        assertEquals(listOf("Handbook > One", "Handbook > Two"), chunks.map { it.headerBreadcrumb })
        assertEquals(listOf(words("one", 40), words("two", 40)), chunks.map { it.text })
    }

    @Test
    fun `a large section is split with overlap and never exceeds the maximum`() {
        val chunks = MarkdownChunker.chunk(
            document(
                """
                # Long

                ## Section
                ${words("word", 1_200)}
                """.trimIndent()
            )
        )

        assertTrue("expected several chunks, got ${chunks.size}", chunks.size >= 3)
        assertTrue(chunks.all { wordCount(it.text) <= MarkdownChunker.MAX_WORDS })
        val first = wordsOf(chunks[0].text)
        val second = wordsOf(chunks[1].text)
        assertTrue("overlap should repeat the tail", second.take(MarkdownChunker.OVERLAP_WORDS) == first.takeLast(MarkdownChunker.OVERLAP_WORDS))
    }

    @Test
    fun `a heading inside a fenced code block is content, not structure`() {
        val chunks = MarkdownChunker.chunk(
            document(
                """
                # Runbook

                ## Steps
                ```bash
                # this is a shell comment, not a heading
                echo hello
                ```
                ${words("detail", 90)}
                """.trimIndent()
            )
        )

        assertEquals(1, chunks.size)
        assertEquals("Runbook > Steps", chunks.first().headerBreadcrumb)
        assertTrue(chunks.first().text.contains("# this is a shell comment"))
    }

    @Test
    fun `an empty document produces no chunks`() {
        assertTrue(MarkdownChunker.chunk(KnowledgeDocument("docs/empty.md", "  \n\n ")).isEmpty())
    }

    private fun document(content: String) = KnowledgeDocument("sales/pricing.md", content)

    private fun words(word: String, count: Int) = (1..count).joinToString(" ") { "$word$it" }

    private fun wordCount(text: String) = text.split(Regex("\\s+")).count { it.isNotBlank() }

    private fun wordsOf(text: String) = text.split(Regex("\\s+")).filter { it.isNotBlank() }
}
