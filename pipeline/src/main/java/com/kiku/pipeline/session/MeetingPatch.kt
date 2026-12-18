package com.kiku.pipeline.session

import com.kiku.core.TitleSource

/** Surgical edits preserve reader-owned/unknown sections and the transcript byte-for-byte. */
object MeetingPatch {
    fun metadata(content: String, changes: Map<String, String>): String {
        val lines = content.lines().toMutableList()
        val first = lines.indexOfFirst { it.isNotBlank() }
        if (first < 0 || lines[first] != "---") {
            return listOf("---", *changes.map { (k, v) -> "$k: ${MeetingYaml.quote(v)}" }.toTypedArray(),
                "---", "", content).joinToString("\n")
        }
        var close = (first + 1 until lines.size).firstOrNull { lines[it] == "---" }
            ?: error("Unclosed meeting frontmatter")
        for ((key, value) in changes) {
            require(key.matches(Regex("[a-zA-Z0-9_]+"))) { "invalid metadata key" }
            val existing = (first + 1 until close).firstOrNull { lines[it].startsWith("$key:") }
            val replacement = "$key: ${MeetingYaml.quote(value)}"
            if (existing != null) {
                lines[existing] = replacement
            } else {
                lines.add(close, replacement)
                close++
            }
        }
        check(close - first + 1 <= 40) { "frontmatter exceeds the 40-line budget" }
        return lines.joinToString("\n")
    }

    fun title(
        content: String,
        newTitle: String,
        source: TitleSource = TitleSource.USER,
        tags: List<String>? = null
    ): String {
        val title = newTitle.replace(Regex("\\s+"), " ").trim()
        require(title.isNotEmpty()) { "title cannot be blank" }
        val changes = mutableMapOf("title" to title, "x_kiku_title_source" to source.name)
        if (tags != null) changes[USER_TAGS] = tags.joinToString(",", "[", "]", transform = MeetingYaml::quote)
        val patched = metadata(content, changes)
        var replaced = false
        return patched.lines().joinToString("\n") { line ->
            if (!replaced && line.startsWith("# ")) {
                replaced = true
                "# $title"
            } else line
        }
    }

    /** Replace one named section without passing any other section through a renderer. */
    fun section(content: String, name: String, body: String): String {
        require('\n' !in name && name != "Transcript") { "notes cannot rewrite transcript" }
        val lines = content.lines()
        val start = lines.indexOfFirst { it == "## $name" }
        if (start >= 0) {
            val end = (start + 1 until lines.size).firstOrNull { lines[it].startsWith("## ") } ?: lines.size
            return (lines.take(start + 1) + listOf("", body.trim(), "") + lines.drop(end))
                .joinToString("\n").trimEnd() + "\n"
        }
        val transcript = lines.indexOfFirst { it == "## Transcript" }.takeIf { it >= 0 } ?: lines.size
        val insertion = if (name == "My notes") {
            lines.indexOfFirst { it in setOf("## Summary", "## Action Items", "## Decisions") }
                .takeIf { it >= 0 } ?: transcript
        } else transcript
        return (lines.take(insertion) + listOf("## $name", "", body.trim(), "") + lines.drop(insertion))
            .joinToString("\n").trimEnd() + "\n"
    }

    /** Remove one named section; the transcript is never a removable section. */
    fun removeSection(content: String, name: String): String {
        require('\n' !in name && name != "Transcript") { "notes cannot rewrite transcript" }
        val lines = content.lines()
        val start = lines.indexOfFirst { it == "## $name" }
        if (start < 0) return content
        val end = (start + 1 until lines.size).firstOrNull { lines[it].startsWith("## ") } ?: lines.size
        return (lines.take(start) + lines.drop(end)).joinToString("\n").trimEnd() + "\n"
    }
}
