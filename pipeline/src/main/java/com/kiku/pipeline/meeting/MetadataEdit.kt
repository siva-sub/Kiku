package com.kiku.pipeline.meeting

/** A single validation contract for the meeting and conversation editors and their stores. */
class MetadataEdit(title: String, tags: List<String>) {
    val title = title.singleLine()
    val tags = tags.map { it.singleLine().trimStart('#').trimStart() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }

    val error: String? = when {
        this.title.isBlank() -> "Enter a title"
        this.title.length > MAX_TITLE -> "Use at most $MAX_TITLE characters for the title"
        this.tags.size > MAX_TAGS -> "Use at most $MAX_TAGS tags"
        this.tags.any { it.length > MAX_TAG } -> "Use at most $MAX_TAG characters per tag"
        this.title.any(Char::isISOControl) || this.tags.any { it.any(Char::isISOControl) } ->
            "Remove control characters from the title and tags"
        else -> null
    }

    private fun String.singleLine() = replace(WHITESPACE, " ").trim()

    private companion object {
        const val MAX_TITLE = 120
        const val MAX_TAGS = 10
        const val MAX_TAG = 48
        val WHITESPACE = Regex("[\\s\\p{Z}]+")
    }
}
