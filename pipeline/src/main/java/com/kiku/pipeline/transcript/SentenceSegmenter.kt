package com.kiku.pipeline.transcript

/** One sentence of a finished transcription: the unit the transcript shows and the notes prompt reads. */
data class TranscriptSentence(
    val index: Int,
    val words: List<TimedWord>,
    val startMs: Long,
    val endMs: Long
) {
    val text: String get() = words.joinToString(" ") { it.text }

    val wordCount: Int get() = words.size
}

/**
 * Builds sentences from a final recogniser's timed words.
 *
 * The live path uses VAD spans as utterances, which is right while recording: a partial must arrive on time.
 * It is wrong for a finished meeting, because a span is a decoder artefact, not a sentence — it can hold two
 * sentences, a sentence can cross a pause, and the 12 s forced cut can split a thought. A final pass has the
 * whole stream, so punctuation and pauses decide the boundary instead (ADR-0031).
 *
 * Rules, in priority order: a break after terminal punctuation; a pause of [Rules.gapMs] or more; a run of
 * [Rules.maxWords] words; a span longer than [Rules.maxMs]. A one-word fragment between pauses is a
 * backchannel, not a sentence, and is folded into the sentence before it.
 */
object SentenceSegmenter {

    data class Rules(
        val maxWords: Int = 40,
        val maxMs: Long = 15_000,
        val gapMs: Long = 700,
        val minWords: Int = 2,
        val terminal: String = ".!?…"
    )

    fun segment(words: List<TimedWord>, rules: Rules = Rules()): List<TranscriptSentence> {
        val clean = words.filter { it.text.isNotBlank() }
        if (clean.isEmpty()) return emptyList()
        val built = mutableListOf<TranscriptSentence>()
        var current = mutableListOf<TimedWord>()
        for (word in clean) {
            val previous = current.lastOrNull()
            if (previous != null && startsNewSentence(previous, word, current, rules)) {
                built += sentence(built.size, current)
                current = mutableListOf()
            }
            current += word
        }
        if (current.isNotEmpty()) built += sentence(built.size, current)
        return mergeShort(built, rules)
    }

    private fun startsNewSentence(
        previous: TimedWord,
        next: TimedWord,
        current: List<TimedWord>,
        rules: Rules
    ): Boolean {
        val gap = next.startMs - previous.endMs
        val span = next.endMs - current.first().startMs
        return gap >= rules.gapMs || endsSentence(previous.text, rules.terminal) ||
            current.size >= rules.maxWords || span > rules.maxMs
    }

    private fun sentence(index: Int, words: List<TimedWord>): TranscriptSentence =
        TranscriptSentence(index, words.toList(), words.first().startMs, words.last().endMs)

    private fun endsSentence(text: String, terminal: String): Boolean {
        val last = text.trimEnd().lastOrNull() ?: return false
        return terminal.contains(last)
    }

    /** Fold a sub-minimum fragment into its predecessor when the pause is short enough to be one thought. */
    private fun mergeShort(sentences: List<TranscriptSentence>, rules: Rules): List<TranscriptSentence> {
        if (sentences.size < 2) return sentences
        val merged = mutableListOf<TranscriptSentence>()
        for (item in sentences) {
            val previous = merged.lastOrNull()
            val close = previous != null && item.startMs - previous.endMs < rules.gapMs * 2
            val foldable = close && !endsSentence(previous.text, rules.terminal) &&
                previous.wordCount >= rules.minWords
            if (item.wordCount < rules.minWords && foldable) {
                merged[merged.lastIndex] = TranscriptSentence(
                    index = previous.index,
                    words = previous.words + item.words,
                    startMs = previous.startMs,
                    endMs = item.endMs
                )
            } else {
                merged += item
            }
        }
        return merged.mapIndexed { index, item -> item.copy(index = index) }
    }
}
