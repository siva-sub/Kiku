package com.kiku.app.controller

import com.kiku.core.IndexedRawWordTiming
import com.kiku.core.PartialRawWordTimings
import com.kiku.core.RawWordTiming
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.transcript.SentenceSegmenter
import com.kiku.pipeline.transcript.TimedTranscription
import com.kiku.pipeline.transcript.TimedWord

/**
 * Partitions raw timed text into sentences, with optional microphone splits at speaker changes.
 *
 * [windows] carry native half-open intervals on the session's 16 kHz sample clock. [overlaps] carry
 * explicit simultaneous speech on that clock as Kotlin ranges (`start until end`); this evidence is
 * independent of voice clustering, which may merge two simultaneous voices into one cluster.
 */
internal class TimedMeetingTurnSplitter(windows: List<SpeakerWindow>, overlaps: List<LongRange> = emptyList()) {
    data class SpeakerWindow(val startSample: Long, val endSample: Long, val speaker: SpeakerLabel)

    sealed interface Attribution {
        data class Speaker(val speaker: SpeakerLabel) : Attribution
        data object Unknown : Attribution
        data object Overlap : Attribution
    }

    /** [text] is an exact slice of the ASR result; [words] retain the original decode-relative times. */
    data class Turn(
        val attribution: Attribution,
        val text: String,
        val words: List<TimedWord>,
        val startMs: Long,
        val endMs: Long
    )

    /** Untrusted decoder observations may include invalid or incomplete intervals. */
    data class WordObservation(val text: String, val startMs: Long, val endMs: Long)

    sealed interface RecoveredFragment {
        data class Timed(val turn: Turn) : RecoveredFragment
        /** Exact raw text only. No sample interval or speaker is implied for these words. */
        data class Untimed(val text: String, val wordCount: Int) : RecoveredFragment
    }

    private val clock = DiarizationClock(windows, overlaps)

    /**
     * Diagnostic partial recovery for the word policy. The entire ordered lexical lane must prove
     * an exact partition of [rawText] first. Preserve valid clocks verbatim; invalid observations
     * break a timed run and yield explicit raw-only fragments, never an estimated clock or speaker.
     * Ambiguous lexical lanes and regressing valid clocks fail closed. Production callers still use
     * the existing all-or-nothing [split] and [splitSentences] contract.
     */
    fun recoverWords(
        rawText: String,
        observations: List<WordObservation>,
        windowStartSample: Long,
        windowSampleCount: Int
    ): List<RecoveredFragment>? {
        val (cuts, valid) = observedLane(
            rawText, observations.map(WordObservation::text), windowStartSample, windowSampleCount
        ) { i -> observations[i].let { it.startMs to it.endMs } } ?: return null
        return buildList {
            var first = 0
            while (first < observations.size) {
                var last = first + 1
                while (last < observations.size && valid[last] == valid[first]) last++
                if (valid[first]) {
                    val exactWords = observations.subList(first, last).map { TimedWord(it.text, it.startMs, it.endMs) }
                    val exactCuts = cuts.copyOfRange(first, last + 1)
                    for (turn in splitTrusted(rawText, exactWords, exactCuts, windowStartSample, Mode.MIC_WORDS)) {
                        add(RecoveredFragment.Timed(turn))
                    }
                } else {
                    add(RecoveredFragment.Untimed(rawText.substring(cuts[first], cuts[last]), last - first))
                }
                first = last
            }
        }
    }

    /** Sparse evidence for an otherwise raw-only window. Does not consult or infer speaker labels. */
    fun partialRawClock(
        transcription: TimedTranscription,
        windowStartSample: Long,
        windowSampleCount: Int
    ): PartialRawWordTimings? {
        val explicit = transcription.wordClockObservations
        val surface = explicit?.map { it.text } ?: transcription.words.map { it.text }
        val clocks = explicit?.map { it.time } ?: transcription.words
        val (_, valid) = observedLane(transcription.text, surface, windowStartSample, windowSampleCount) { i ->
            clocks[i]?.let { it.startMs to it.endMs }
        } ?: return null
        if (valid.all { it }) return null
        val words = clocks.mapIndexedNotNull { i, word ->
            if (!valid[i] || word == null) null else IndexedRawWordTiming(i, RawWordTiming(
                word.text, windowStartSample + word.startMs * SAMPLES_PER_MS,
                windowStartSample + word.endMs * SAMPLES_PER_MS
            ))
        }
        return PartialRawWordTimings(surface.size, words)
    }

    private data class ObservedLane(val cuts: IntArray, val valid: BooleanArray)

    private inline fun observedLane(
        text: String, words: List<String>, start: Long, count: Int, bounds: (Int) -> Pair<Long, Long>?
    ): ObservedLane? {
        if (!validWindow(start, count) || text.isBlank() || words.isEmpty()) return null
        val cuts = rawCuts(text, words) ?: return null
        val durationMs = count / SAMPLES_PER_MS
        val valid = BooleanArray(words.size)
        var previousStartMs = 0L
        for (i in words.indices) {
            val (lo, hi) = bounds(i) ?: continue
            if (lo < 0 || hi <= lo || hi > durationMs) continue
            if (lo < previousStartMs) return null
            previousStartMs = lo
            valid[i] = true
        }
        return if (valid.any { it }) ObservedLane(cuts, valid) else null
    }

    /**
     * Partitions one raw ASR decode, preserving every character and timed word in order. The returned turn
     * times are session milliseconds. Returns null if word offsets cannot safely describe the whole raw text;
     * callers must keep the raw fallback and must not invent word timings.
     */
    fun split(transcription: TimedTranscription, windowStartSample: Long, windowSampleCount: Int): List<Turn>? =
        split(transcription, windowStartSample, windowSampleCount, Mode.MIC_WORDS)

    /** Playback keeps sentence boundaries and attributes each complete sentence, not each word. */
    fun splitSentences(
        transcription: TimedTranscription,
        windowStartSample: Long,
        windowSampleCount: Int
    ): List<Turn>? = split(transcription, windowStartSample, windowSampleCount, Mode.SENTENCES)

    private enum class Mode(val minPercent: Int, val minSamples: Long) {
        MIC_WORDS(80, 0),
        SENTENCES(25, 300L * SAMPLES_PER_MS)
    }

    private fun split(
        transcription: TimedTranscription,
        windowStartSample: Long,
        windowSampleCount: Int,
        mode: Mode
    ): List<Turn>? {
        if (!validWindow(windowStartSample, windowSampleCount)) return null
        val words = transcription.words
        if (words.isEmpty() || !validOffsets(words, windowSampleCount / SAMPLES_PER_MS)) return null
        val cuts = rawCuts(transcription.text, words.map(TimedWord::text)) ?: return null
        return splitTrusted(transcription.text, words, cuts, windowStartSample, mode)
    }

    private fun validWindow(start: Long, count: Int): Boolean =
        start >= 0 && count > 0 && start <= Long.MAX_VALUE - count

    private fun splitTrusted(
        rawText: String,
        words: List<TimedWord>,
        cuts: IntArray,
        windowStartSample: Long,
        mode: Mode
    ): List<Turn> {
        val attributions = if (mode == Mode.MIC_WORDS) words.map { word ->
            clock.attribute(
                windowStartSample + word.startMs * SAMPLES_PER_MS,
                windowStartSample + word.endMs * SAMPLES_PER_MS,
                mode
            )
        } else emptyList()
        // Raw punctuation decides boundaries, but the model's unchanged words are the timing evidence.
        val boundaryWords = words.mapIndexed { index, word ->
            val literal = rawText.substring(cuts[index], cuts[index + 1])
            word.copy(text = literal.trimEnd { it.isWhitespace() || it.isClosingPunctuation() }.ifBlank { word.text })
        }
        val offsetMs = windowStartSample / SAMPLES_PER_MS
        return buildList {
            var runStart = 0
            for (runEnd in 1..words.size) {
                val wordAttribution = attributions.getOrNull(runStart)
                if (runEnd < words.size && attributions.getOrNull(runEnd) == wordAttribution) continue
                var wordIndex = runStart
                for (sentence in SentenceSegmenter.segment(boundaryWords.subList(runStart, runEnd))) {
                    val endIndex = wordIndex + sentence.wordCount
                    val originalWords = words.subList(wordIndex, endIndex).toList()
                    val endMs = originalWords.maxOf { it.endMs }
                    val attribution = wordAttribution ?: clock.attribute(
                        windowStartSample + sentence.startMs * SAMPLES_PER_MS,
                        windowStartSample + endMs * SAMPLES_PER_MS,
                        mode
                    )
                    add(Turn(attribution, rawText.substring(cuts[wordIndex], cuts[endIndex]),
                        originalWords, offsetMs + sentence.startMs, offsetMs + endMs))
                    wordIndex = endIndex
                }
                runStart = runEnd
            }
        }
    }

    private fun Char.isClosingPunctuation(): Boolean = this in "\"'" ||
        category == CharCategory.END_PUNCTUATION || category == CharCategory.FINAL_QUOTE_PUNCTUATION

    private fun validOffsets(words: List<TimedWord>, windowDurationMs: Int): Boolean {
        var previousStart = 0L
        for (word in words) {
            if (word.startMs < previousStart || word.endMs <= word.startMs || word.endMs > windowDurationMs) {
                return false
            }
            previousStart = word.startMs
        }
        return true
    }

    private fun rawCuts(text: String, words: List<String>): IntArray? {
        val cuts = IntArray(words.size + 1)
        var cursor = 0
        for ((index, word) in words.withIndex()) {
            val surface = word.trim()
            if (surface.isEmpty()) return null
            val previousEnd = cursor
            while (!text.startsWith(surface, cursor)) {
                if (cursor >= text.length || !text[cursor].isSeparator() || isWordConnector(text, cursor)) return null
                cursor++
            }
            if (index > 0) cuts[index] = cutBeforeWord(text, previousEnd, cursor)
            cursor += surface.length
        }
        if ((cursor until text.length).any { !text[it].isSeparator() }) return null
        cuts[words.size] = text.length
        return cuts
    }

    private fun isWordConnector(text: String, index: Int): Boolean {
        val left = text.getOrNull(index - 1) ?: return false
        val right = text.getOrNull(index + 1) ?: return false
        return left.isLetterOrDigit() && right.isLetterOrDigit() && text[index] in "'’‑-_/" ||
            left.isDigit() && right.isDigit() && text[index] in ".,:"
    }

    private fun Char.isSeparator(): Boolean = isWhitespace() || when (category) {
        CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION,
        CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
        CharCategory.OTHER_PUNCTUATION -> true
        else -> false
    }

    /** Keep closing punctuation with its word, and move opening punctuation to the next word. */
    private fun cutBeforeWord(text: String, from: Int, until: Int): Int {
        var index = from
        while (index < until) {
            val char = text[index]
            if (char.category == CharCategory.START_PUNCTUATION ||
                char.category == CharCategory.INITIAL_QUOTE_PUNCTUATION
            ) return index
            if (char.isWhitespace()) {
                while (index < until && text[index].isWhitespace()) index++
                return index
            }
            index++
        }
        return until
    }

    private class DiarizationClock(windows: List<SpeakerWindow>, overlaps: List<LongRange>) {
        private data class Edge(val sample: Long, val speaker: SpeakerLabel?, val change: Int)
        private data class Interval(val start: Long, val end: Long, val attribution: Attribution)
        private data class Active(val speaker: SpeakerLabel, val count: Int)

        private val ordered = intervals(windows, overlaps)

        fun attribute(start: Long, end: Long, mode: Mode): Attribution {
            var covered = 0L
            var speaker: Attribution.Speaker? = null
            var competed = false
            // Intervals are disjoint and sorted; the insertion point is the first possible intersection.
            val first = -1 - ordered.binarySearch { if (it.end <= start) -1 else 1 }
            for (index in first until ordered.size) {
                val interval = ordered[index]
                if (interval.start >= end) break
                when (val attribution = interval.attribution) {
                    Attribution.Overlap -> return Attribution.Overlap
                    Attribution.Unknown -> continue
                    is Attribution.Speaker -> {
                        if (speaker == null) speaker = attribution
                        else if (speaker.speaker.storageKey != attribution.speaker.storageKey) competed = true
                        covered += minOf(end, interval.end) - maxOf(start, interval.start)
                    }
                }
            }
            // Gaps and competing sequential voices cannot vote for a dominant speaker.
            return speaker?.takeIf {
                !competed && covered >= mode.minSamples && covered * 100 >= (end - start) * mode.minPercent
            } ?: Attribution.Unknown
        }

        private fun intervals(windows: List<SpeakerWindow>, overlaps: List<LongRange>): List<Interval> {
            val edges = edges(windows, overlaps)
            var start = edges.firstOrNull()?.sample ?: return emptyList()
            var overlapCount = 0
            val active = mutableMapOf<String, Active>()
            return buildList {
                for (edge in edges) {
                    if (edge.sample > start) {
                        val attribution = when {
                            overlapCount > 0 || active.size > 1 -> Attribution.Overlap
                            else -> active.values.singleOrNull()?.let { Attribution.Speaker(it.speaker) }
                        }
                        if (attribution != null) add(Interval(start, edge.sample, attribution))
                        start = edge.sample
                    }
                    val speaker = edge.speaker
                    if (speaker == null) {
                        overlapCount += edge.change
                    } else {
                        updateActive(active, speaker, edge.change)
                    }
                }
            }
        }

        private fun updateActive(active: MutableMap<String, Active>, speaker: SpeakerLabel, change: Int) {
            val key = speaker.storageKey
            val previous = active[key]
            val count = (previous?.count ?: 0) + change
            if (count == 0) active.remove(key) else active[key] = Active(previous?.speaker ?: speaker, count)
        }

        private fun edges(windows: List<SpeakerWindow>, overlaps: List<LongRange>): List<Edge> = buildList {
            for (window in windows) {
                if (window.startSample < 0 || window.endSample <= window.startSample || !window.speaker.isIdentity()) {
                    continue
                }
                add(Edge(window.startSample, window.speaker, 1))
                add(Edge(window.endSample, window.speaker, -1))
            }
            for (range in overlaps) {
                if (range.isEmpty() || range.first < 0 || range.last == Long.MAX_VALUE) continue
                add(Edge(range.first, null, 1))
                add(Edge(range.last + 1, null, -1))
            }
        }.sortedBy { it.sample }

        private fun SpeakerLabel.isIdentity(): Boolean = when (this) {
            SpeakerLabel.You, SpeakerLabel.Them, is SpeakerLabel.Remote, is SpeakerLabel.Local,
            is SpeakerLabel.Named, is SpeakerLabel.LocalParticipant -> true
            else -> false
        }
    }

    private companion object {
        const val SAMPLES_PER_MS = 16
    }
}
