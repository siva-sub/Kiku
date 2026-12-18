package com.kiku.pipeline.transcript

/** One decoder word surface, including words with no trustworthy interval. */
data class WordClockObservation(val text: String, val time: TimedWord?) {
    init {
        require(text.isNotBlank())
        require(time == null || (time.text == text && time.endMs > time.startMs))
    }
}

/** A finished transcription with model-provided word times, and the language it was decoded as. */
data class TimedTranscription(
    val text: String,
    val words: List<TimedWord>,
    val language: String? = null,
    /** Explicit original word order. A missing time is not a zero-length interval or an omitted word. */
    val wordClockObservations: List<WordClockObservation>? = null
) {
    init {
        require(wordClockObservations == null || words == completeWords(wordClockObservations))
    }

    companion object {
        fun fromObservations(text: String, observations: List<WordClockObservation>, language: String? = null) =
            TimedTranscription(text, completeWords(observations), language, observations.toList())

        private fun completeWords(observations: List<WordClockObservation>): List<TimedWord> =
            if (observations.any { it.time == null }) emptyList() else observations.map { checkNotNull(it.time) }
    }
}
