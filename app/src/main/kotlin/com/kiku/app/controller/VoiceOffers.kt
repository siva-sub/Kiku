package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.speaker.EnrolmentPolicy

/** Only this non-biometric description reaches the UI. */
class VoiceHint(
    val sessionId: String, val speaker: SpeakerLabel, val count: Int, val speechMs: Long, val exampleId: String
)

/** Temporary evidence for the just-finished meeting only. No audio, profile or unapproved disk write. */
internal class VoiceOffers {
    private data class Sample(val start: Long, val end: Long, val take: EnrolmentPolicy.Sample)
    class Candidate(
        val modelId: String, val quality: EnrolmentPolicy.Outcome, val windows: Map<String, Pair<Long, Long>>
    )
    private val samples = linkedMapOf<SpeakerLabel, MutableList<Sample>>()
    private val offered = mutableMapOf<VoiceHint, Candidate>()
    private var session: String? = null
    private var space: String? = null

    @Synchronized fun begin(id: String) {
        clear()
        session = id
    }

    @Synchronized fun clear() {
        session = null
        space = null
        samples.clear()
        offered.clear()
    }

    @Synchronized fun discard(label: SpeakerLabel) {
        samples.remove(label)
        offered.keys.removeAll { it.speaker == label }
    }

    @Synchronized fun observe(
        label: SpeakerLabel, modelId: String, embedding: FloatArray, startMs: Long, endMs: Long, speechMs: Long
    ) {
        if (!accepts(label, modelId) || embedding.isEmpty() || speechMs < EnrolmentPolicy.MIN_WINDOW_MS) return
        space = modelId
        if (label !in samples && samples.size >= 16) return
        val track = samples.getOrPut(label) { mutableListOf() }
        if (track.size < 8 && endMs > startMs && startMs >= (track.lastOrNull()?.end ?: 0L)) {
            val ms = minOf(speechMs, endMs - startMs)
            track += Sample(startMs, endMs, EnrolmentPolicy.Sample(track.size, ms, embedding.copyOf()))
        }
    }

    private fun accepts(label: SpeakerLabel, modelId: String): Boolean {
        if (session == null || modelId.isBlank()) return false
        if (space != null && space != modelId) return false
        return label is SpeakerLabel.Local || label is SpeakerLabel.Remote
    }

    @Synchronized fun finish(id: String, turns: List<Utterance>): List<VoiceHint> {
        if (id != session) return emptyList()
        session = null
        for ((speaker, track) in samples) {
            val lines = turns.filter { it.eligible(id, speaker) }.associateBy { it.startMs to it.endMs }
            val pairs = track.mapNotNull { sample ->
                lines[sample.start to sample.end]?.let { sample.take to it.id }
            }
            val quality = EnrolmentPolicy.build(pairs.map { it.first })
            if (quality.centroid == null || quality.rejected.isNotEmpty()) continue
            val ids = pairs.mapTo(linkedSetOf()) { it.second }
            val hint = VoiceHint(id, speaker, ids.size, quality.accepted.sumOf { it.durationMs }, ids.first())
            val windows = lines.values.filter { it.id in ids }.associate { it.id to (it.startMs to it.endMs) }
            offered[hint] = Candidate(checkNotNull(space), quality, windows)
        }
        samples.clear()
        return offered.keys.sortedByDescending { it.speechMs }
    }

    @Synchronized fun take(hint: VoiceHint, turns: List<Utterance>): Candidate? {
        val candidate = offered.remove(hint) ?: return null
        val visible = turns.filter { it.eligible(hint.sessionId, hint.speaker) }
            .associate { it.id to (it.startMs to it.endMs) }
        return candidate.takeIf { visible.entries.containsAll(it.windows.entries) }
    }

    private fun Utterance.eligible(id: String, label: SpeakerLabel) = sessionId == id && speaker == label &&
        source == UtteranceSource.ASR && droppedReason == null && !hiddenByUser && displayText.isNotBlank()
}
