package com.kiku.pipeline.retrieval

/**
 * Heading-aware markdown chunker (ADR-0009).
 *
 * A heading is a citation boundary even below the target size: merging short sibling sections can
 * misattribute one account’s terms to another and make the first heading unsearchable. Large
 * sections are windowed at [MAX_WORDS] with [OVERLAP_WORDS] of overlap. The breadcrumb is the heading stack
 * `Pricing > Unit Economics`; it is prepended to the embedded text by [KnowledgeChunk.embeddingText] and is not
 * part of the displayed passage.
 *
 * Fenced code blocks are treated as text, not as heading scope: a `# comment` inside a shell snippet is not a
 * document heading, and silently losing it from the chunk would make code-heavy notes unsearchable.
 */
object MarkdownChunker {

    const val MAX_WORDS = 500
    const val OVERLAP_WORDS = MAX_WORDS / 5

    fun chunk(document: KnowledgeDocument): List<KnowledgeChunk> {
        val documentTitle = documentTitle(document)
        val parts = parseSections(document.content)
        return parts.mapIndexed { index, part ->
            KnowledgeChunk(
                id = "${document.relativePath}#$index",
                sourceFile = document.sourceFile,
                relativePath = document.relativePath,
                folderBreadcrumb = document.folderBreadcrumb,
                documentTitle = documentTitle,
                headerBreadcrumb = part.header,
                text = part.text
            )
        }
    }

    private data class Part(val text: String, val header: String)

    private fun parseSections(content: String): List<Part> {
        val sections = mutableListOf<Part>()
        val headers = arrayOfNulls<String>(6)
        var lines = mutableListOf<String>()
        val fence = Fence()

        fun flush() {
            val text = lines.joinToString("\n").trim()
            if (text.isNotEmpty()) {
                val header = headers.filterNotNull().joinToString(" > ")
                if (wordCount(text) > MAX_WORDS) sections += splitLarge(text, header)
                else sections += Part(text, header)
            }
            lines = mutableListOf()
        }

        fun consumeHeading(trimmed: String): Boolean {
            val heading = HEADING.matchEntire(trimmed) ?: return false
            flush()
            val level = heading.groupValues[1].length
            headers.fill(null, level)
            headers[level - 1] = heading.groupValues[2].trim()
            return true
        }

        for (line in content.lines()) {
            val trimmed = line.trimStart()
            if (fence.accept(trimmed)) {
                lines += line
            } else if (!consumeHeading(trimmed)) {
                lines += line
            }
        }
        flush()
        return sections
    }

    private fun splitLarge(text: String, header: String): List<Part> {
        val words = words(text)
        val parts = mutableListOf<Part>()
        var start = 0
        while (start < words.size) {
            val end = minOf(start + MAX_WORDS, words.size)
            parts += Part(words.subList(start, end).joinToString(" "), header)
            if (end == words.size) break
            start += MAX_WORDS - OVERLAP_WORDS
        }
        return parts
    }

    private fun documentTitle(document: KnowledgeDocument): String {
        val fence = Fence()
        for (line in document.content.lines()) {
            val trimmed = line.trimStart()
            if (!fence.accept(trimmed)) {
                val heading = HEADING.matchEntire(trimmed)
                if (heading != null && heading.groupValues[1].length == 1) {
                    return heading.groupValues[2].trim()
                }
            }
        }
        return document.sourceFile.substringBeforeLast('.')
    }

    /** Tracks a fenced code block so headings inside it are content. */
    private class Fence {
        private var marker: String? = null

        /** True when [line] belongs to a fence (including the fence lines themselves). */
        fun accept(line: String): Boolean {
            val found = when {
                line.startsWith("```") -> "```"
                line.startsWith("~~~") -> "~~~"
                else -> null
            }
            if (found == null) return marker != null
            if (marker == null) marker = found
            else if (marker == found) marker = null
            return true
        }
    }

    private fun wordCount(text: String): Int = words(text).size

    private fun words(text: String): List<String> =
        text.split(WHITESPACE).filter { it.isNotBlank() }

    private val HEADING = Regex("^(#{1,6})\\s+(.+)$")
    private val WHITESPACE = Regex("\\s+")
}
