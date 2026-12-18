package com.kiku.app.controller

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.gateway.AsrResult
import com.kiku.pipeline.gateway.AsrTurn
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.transcript.MeetingFormatting157

/** Provider indexes are transient. They are not voiceprints or evidence of which voice belongs to the reader. */
internal class ProviderTurns {
    private val labels = mutableMapOf<Pair<Stream, Int>, SpeakerLabel>()
    private var fileCounter = 0

    fun live(stream: Stream, index: Int?): SpeakerLabel {
        if (index == null || index < 0) return SpeakerLabel.Unknown
        return labels.getOrPut(stream to index) {
            val number = labels.keys.count { it.first == stream } + 1
            if (stream == Stream.ME) SpeakerLabel.Local(number) else SpeakerLabel.Remote(number)
        }
    }

    fun merge(stream: Stream, aliases: Map<Int, Int>): Map<SpeakerLabel, SpeakerLabel> {
        if (aliases.isEmpty()) return emptyMap()
        val changed = mutableMapOf<SpeakerLabel, SpeakerLabel>()
        for ((from, to) in aliases) {
            if (from < 0 || to < 0 || from == to) continue
            val prior = live(stream, from)
            val canonical = live(stream, to)
            if (prior == canonical) continue
            changed.replaceAll { _, value -> if (value == prior) canonical else value }
            changed[prior] = canonical
            labels.replaceAll { _, value -> if (value == prior) canonical else value }
        }
        return changed
    }

    fun reconcile(
        store: SessionStore, session: String, stream: Stream,
        aliases: Map<Int, Int>, heard: MutableMap<String, Utterance>
    ) {
        val changes = merge(stream, aliases)
        if (changes.isEmpty()) return
        synchronized(store) {
            val visible = store.transcript(session).associateBy { it.id }
            for ((id, line) in heard) {
                val label = changes[line.speaker]
                if (label == null || line.sessionId != session || line.stream != stream || line != visible[id] ||
                    line.hiddenByUser || line.source != UtteranceSource.ASR || line.droppedReason != null) continue
                val corrected = line.copy(speaker = label)
                check(store.append(SessionEvent.Heard(corrected))) { "Could not update the speaker" }
                heard[id] = corrected
            }
        }
    }

    /** New REST request = new set of anonymous labels, even for the next chunk of the same file. */
    fun file(id: String, fromMs: Long, endMs: Long, result: AsrResult): List<Utterance> {
        val duration = endMs - fromMs
        require(duration > 0)
        val names = mutableMapOf<Int, SpeakerLabel.Remote>()
        val turns = result.turns.ifEmpty { listOf(AsrTurn(0, duration, result.text, null)) }
        return turns.mapIndexedNotNull { index, turn ->
            val text = turn.text.trim().ifEmpty { return@mapIndexedNotNull null }
            val start = turn.startMs.coerceIn(0, duration - 1)
            val end = turn.endMs.coerceIn(start + 1, duration)
            val speaker = turn.speaker?.takeIf { it >= 0 }?.let {
                names.getOrPut(it) { SpeakerLabel.Remote(++fileCounter) }
            } ?: SpeakerLabel.Unknown
            // Nearby events can precede or follow the words, but never belong to the next request.
            val cues = turn.speechCues.filter { it.startMs < duration }.map { cue ->
                cue.copy(startMs = fromMs + cue.startMs, endMs = fromMs + minOf(cue.endMs, duration))
            }
            Utterance("$id/$fromMs/$index", id, Stream.THEM, speaker, text, MeetingFormatting157.format(text),
                CleanupStatus.COMPLETED, fromMs + start, fromMs + end, speechCues = cues)
        }
    }
}
