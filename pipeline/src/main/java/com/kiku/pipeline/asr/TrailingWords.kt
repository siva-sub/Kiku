package com.kiku.pipeline.asr

/**
 * The five-word decoder context carried from one segment to the next (OpenOats' `contextWordCount`).
 *
 * This is intentionally a pure string operation: the contract is "the trailing words the previous segment
 * actually produced", and each backend decides whether it can use a prompt at all. A backend that cannot must
 * ignore it rather than approximate it with hotword biasing.
 */
object TrailingWords {

    const val DEFAULT_COUNT = 5

    fun last(text: String, count: Int = DEFAULT_COUNT): String {
        if (count <= 0) return ""
        val words = text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        return words.takeLast(count).joinToString(" ")
    }

    private val WHITESPACE = Regex("\\s+")
}
