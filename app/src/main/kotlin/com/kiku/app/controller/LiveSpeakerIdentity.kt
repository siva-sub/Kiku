package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.speaker.OwnerMatch
import com.kiku.pipeline.speaker.RoutedVoices

/**
 * Live identity for diarized clusters, keyed by stream because a local and a remote cluster both start at 0.
 *
 * Diarization gives a cluster number, not a person. We collect completed audio per `(stream, cluster)`; once
 * enough exists we try the owner voiceprint (microphone only) and then the enrolled WeSpeaker profiles. Until
 * then the honest label is `Remote(n)` / `Local(n)`. A Named/Maybe/You result is cached for this meeting.
 */
internal class LiveSpeakerIdentity(private val voices: VoiceAttribution) {

    private data class Key(val stream: Stream, val cluster: Long)

    private val samples = linkedMapOf<Key, MutableList<FloatArray>>()
    private val labels = linkedMapOf<Key, SpeakerLabel>()
    private val ordinals = linkedMapOf<Key, Int>()

    @Suppress("CyclomaticComplexMethod") // owner, identity and fallback in one small state machine
    suspend fun label(stream: Stream, cluster: Long, audio: FloatArray): SpeakerLabel {
        val key = Key(stream, cluster)
        val known = labels[key]
        if (known is SpeakerLabel.Named || known is SpeakerLabel.LocalParticipant || known == SpeakerLabel.You) {
            return known
        }
        val clusterAudio = samples.getOrPut(key) { mutableListOf() }
        clusterAudio += audio
        trim(clusterAudio)
        if (clusterAudio.size < MIN_SEGMENTS || clusterAudio.sumOf { it.size } < MIN_SAMPLES) {
            return known ?: fallback(stream, cluster)
        }
        if (stream == Stream.ME && voices.ownerEnrolled) {
            val owner = voices.owner(join(clusterAudio))
            when (owner.match) {
                is OwnerMatch.Owner -> {
                    labels[key] = SpeakerLabel.You
                    return SpeakerLabel.You
                }
                is OwnerMatch.NotOwner -> Unit
                else -> Unit
            }
        }
        val identified = runCatching {
            voices.identify(fallback(stream, cluster), clusterAudio.toList())
        }.getOrNull()
        if (identified is SpeakerLabel.Named || identified is SpeakerLabel.Maybe) labels[key] = identified
        return labels[key] ?: fallback(stream, cluster)
    }

    private fun fallback(stream: Stream, cluster: Long): SpeakerLabel {
        val key = Key(stream, cluster)
        val ordinal = ordinals.getOrPut(key) { ordinals.count { it.key.stream == stream } + 1 }
        return if (stream == Stream.THEM) SpeakerLabel.Remote(ordinal) else SpeakerLabel.Local(ordinal)
    }

    private fun join(parts: List<FloatArray>): FloatArray {
        val total = parts.sumOf { it.size }.coerceAtMost(MAX_SAMPLES)
        val out = FloatArray(total)
        var cursor = 0
        for (part in parts) {
            val copy = minOf(part.size, total - cursor)
            if (copy <= 0) break
            part.copyInto(out, cursor, 0, copy)
            cursor += copy
        }
        return out
    }

    private fun trim(list: MutableList<FloatArray>) {
        while (list.size > MAX_SEGMENTS) list.removeAt(0)
        var total = list.sumOf { it.size }
        while (total > MAX_SAMPLES && list.size > 1) total -= list.removeAt(0).size
    }

    private companion object {
        const val MIN_SEGMENTS = 2
        const val MIN_SAMPLES = 24_000
        const val MAX_SEGMENTS = 8
        const val MAX_SAMPLES = 24_000 * 10
    }
}

/**
 * Promote only the precise votes that earned this name, never every occurrence of a display label.
 * Check the live copy against the latest correction projection under the editor’s lock. Append only
 * a speaker change to the original ASR event so reader edits never become part of the raw record.
 */
internal fun reidentifyEarlier(
    store: SessionStore,
    heard: MutableMap<String, Utterance>,
    current: Utterance,
    decision: RoutedVoices.Decision
) {
    if (decision.earlier.isEmpty() || current.speaker != decision.label) return
    if (decision.label !is SpeakerLabel.Named && decision.label != SpeakerLabel.You) return
    synchronized(store) {
        val projected = store.transcript(current.sessionId).associateBy { it.id }
        for ((id, expected) in decision.earlier) {
            val prior = heard[id]
            if (prior == null || prior != projected[id] || !prior.canPromote(current, expected)) continue
            val promoted = prior.copy(speaker = decision.label)
            check(store.append(SessionEvent.Heard(promoted))) { "Could not persist the speaker decision" }
            heard[id] = promoted
        }
    }
}

/** Replay is a separate unedited version, but uses the same stream, chronology and exact-ID restrictions. */
internal fun MutableMap<String, Utterance>.promoteReplayVotes(current: Utterance, vote: RoutedVoices.Decision) {
    if (vote.label != current.speaker || vote.label !is SpeakerLabel.Named && vote.label != SpeakerLabel.You) return
    for ((id, expected) in vote.earlier) {
        val prior = get(id) ?: continue
        if (prior.canPromote(current, expected)) put(id, prior.copy(speaker = current.speaker))
    }
}

private fun Utterance.canPromote(current: Utterance, expected: SpeakerLabel): Boolean {
    if (sessionId != current.sessionId || stream != current.stream || endMs > current.startMs) return false
    if (source != UtteranceSource.ASR || droppedReason != null || hiddenByUser) return false
    if (speaker != expected) return false
    return when (expected) {
        is SpeakerLabel.Remote -> stream == Stream.THEM
        is SpeakerLabel.Local -> stream == Stream.ME
        is SpeakerLabel.Maybe -> current.speaker == SpeakerLabel.You ||
            (current.speaker as? SpeakerLabel.Named)?.person == expected.person
        else -> false
    }
}
