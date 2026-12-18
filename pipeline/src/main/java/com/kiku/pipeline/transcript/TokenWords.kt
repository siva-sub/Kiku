package com.kiku.pipeline.transcript

import kotlin.math.roundToLong

/**
 * Groups a recogniser's SentencePiece output without inventing times. A leading `▁` or its Sherpa-exported
 * ASCII space starts a word; an unmarked piece continues it. Space-only pieces mark a boundary but never
 * provide a word clock. Empty and marker-only SentencePiece pieces retain their legacy skip behavior.
 */
object TokenWords {

    private const val MARKER = '\u2581'

    /** Returns timed words only when every observed word has a trustworthy interval. */
    fun fromTokens(
        tokens: Array<String>,
        timestamps: FloatArray,
        durations: FloatArray
    ): List<TimedWord> = observeTokens(tokens, timestamps, durations).map { it.time ?: return emptyList() }

    /**
     * Preserves the decoder's word surfaces and order even when the native times (in seconds) are not usable.
     * A count mismatch makes every time unknown; otherwise only words with valid pieces and a positive interval
     * are timed. The interval ends at the maximum piece end, using separately rounded starts and durations.
     */
    fun observeTokens(
        tokens: Array<String>,
        timestamps: FloatArray,
        durations: FloatArray
    ): List<WordClockObservation> {
        val aligned = tokens.size == timestamps.size && tokens.size == durations.size
        val words = mutableListOf<MutableWord>()
        var pendingSpace = false
        for ((index, token) in tokens.withIndex()) {
            val marked = token.startsWith(MARKER)
            val spaced = token.startsWith(' ')
            val text = when {
                marked -> token.substring(1)
                spaced -> token.trimStart(' ')
                else -> token
            }
            if (text.isEmpty()) {
                if (spaced) pendingSpace = true
                continue
            }
            val startsWord = marked || spaced || pendingSpace
            pendingSpace = false
            val current = words.lastOrNull()
            val word = if (startsWord || current == null) MutableWord().also { words += it } else current
            word.text.append(text)
            if (aligned) word.addTiming(timestamps[index], durations[index])
        }
        return words.mapNotNull(MutableWord::observation)
    }

    private fun Float.roundedMilliseconds(): Long? {
        if (!isFinite() || this < 0f) return null
        val milliseconds = this * 1000.0
        // Long.MAX_VALUE as a Double is already 2^63; do not let roundToLong saturate to a fake endpoint.
        return if (milliseconds < Long.MAX_VALUE.toDouble()) milliseconds.roundToLong() else null
    }

    private class MutableWord {
        val text = StringBuilder()
        private var validClock = true
        private var previousStart = 0f
        private var startMs: Long? = null
        private var endMs = 0L

        fun addTiming(start: Float, duration: Float) {
            if (!validClock) return
            val pieceStart = start.roundedMilliseconds()
            val pieceDuration = duration.roundedMilliseconds()
            if (pieceStart == null || pieceDuration == null || start < previousStart ||
                pieceDuration > Long.MAX_VALUE - pieceStart
            ) {
                validClock = false
                return
            }
            previousStart = start
            if (startMs == null) startMs = pieceStart
            endMs = maxOf(endMs, pieceStart + pieceDuration)
        }

        fun observation(): WordClockObservation? {
            val surface = text.toString()
            if (surface.isBlank()) return null
            val start = startMs
            val time = if (validClock && start != null && endMs > start) TimedWord(surface, start, endMs) else null
            return WordClockObservation(surface, time)
        }
    }
}
