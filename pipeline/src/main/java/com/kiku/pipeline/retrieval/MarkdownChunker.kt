package com.kiku.pipeline.retrieval

/**
 * Heading-aware markdown chunker (ADR-0009).
 *
 * Sections are split on markdown headings, small sections are merged until they reach [MIN_WORDS], and large
 * sections are windowed at [MAX_WORDS] with [OVERLAP_WORDS] of overlap. The breadcrumb is the heading stack
 * `Pricing > Unit Economics`; it is prepended to the embedded text by [KnowledgeChunk.embeddingText] and is not
 * part of the displayed passage.
 *
 * Fenced code blocks are treated as text, not as heading scope: a `# comment` inside a shell snippet is not a
 * document heading, and silently losing it from the chunk would make code-heavy notes unsearchable.
 */
object MarkdownChunker {

    const val MIN_WORDS = 80
    const val MAX_WORDS = 500
    const val OVERLAP_WORDS = MAX_WORDS / 5

    fun chunk(document: KnowledgeDocument): List<KnowledgeChunk> {
        val documentTitle = documentTitle(document)
        val sections = parseSections(document.content)
        val parts = if (sections.isEmpty()) {
            splitPlainText(document.content)
        } else {
            mergeSections(sections)
        }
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

    private data class Section(val headers: List<String>, val lines: List<String>)
    private data class Part(val text: String, val header: String)

    private fun parseSections(content: String): List<Section> {
        val sections = mutableListOf<Section>()
        var headers = emptyList<String>()
        var lines = mutableListOf<String>()
        val fence = Fence()

        fun flush() {
            if (lines.any { it.isNotBlank() }) sections += Section(headers, lines.toList())
            lines = mutableListOf()
        }

        fun consumeHeading(trimmed: String): Boolean {
            val heading = HEADING.matchEntire(trimmed) ?: return false
            flush()
            val level = heading.groupValues[1].length
            val title = heading.groupValues[2].trim()
            headers = (if (level <= headers.size) headers.take(level - 1) else headers) + title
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

    private fun mergeSections(sections: List<Section>): List<Part> {
        val result = mutableListOf<Part>()
        var pending = ""
        var pendingHeader = ""

        fun flushPending() {
            if (pending.isNotBlank()) result += Part(pending.trim(), pendingHeader)
            pending = ""
            pendingHeader = ""
        }

        for (section in sections) {
            val text = section.lines.joinToString("\n").trim()
            if (text.isBlank()) continue
            val breadcrumb = section.headers.joinToString(" > ")
            val words = wordCount(text)

            when {
                words < MIN_WORDS -> {
                    pending = if (pending.isBlank()) text else "$pending\n\n$text"
                    if (breadcrumb.isNotBlank()) pendingHeader = breadcrumb
                    if (wordCount(pending) >= MIN_WORDS) flushPending()
                }
                words > MAX_WORDS -> {
                    flushPending()
                    splitLarge(text, breadcrumb).forEach { result += it }
                }
                else -> {
                    flushPending()
                    result += Part(text, breadcrumb)
                }
            }
        }
        flushPending()
        return result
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

    private fun splitPlainText(content: String): List<Part> {
        val text = content.trim()
        if (text.isBlank()) return emptyList()
        if (wordCount(text) <= MAX_WORDS) return listOf(Part(text, ""))
        return splitLarge(text, "")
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
