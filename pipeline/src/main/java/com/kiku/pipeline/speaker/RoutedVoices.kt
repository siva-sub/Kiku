package com.kiku.pipeline.speaker

import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream

/**
 * Bounded to one meeting on the serial inference worker. Neither language nor separation output order
 * is evidence of identity. A track is not a person: every vote must independently clear the gallery.
 */
class RoutedVoices(private val modelId: String) {
    /** [earlier] contains only the original IDs and expected labels of the votes just confirmed. */
    data class Decision(
        val label: SpeakerLabel,
        val earlier: Map<String, SpeakerLabel> = emptyMap(),
        val offerEligible: Boolean = false
    )

    private class Track(val label: SpeakerLabel, val anchor: FloatArray, var endMs: Long) {
        var votes: Votes? = null
        var offerEligible = true
        val simultaneous = mutableSetOf<Track>()
        var confirmed: SpeakerId? = null
    }

    private inner class Votes(val speaker: KnownSpeaker, val owner: Boolean) {
        var speechMs = 0L
        var count = 0
        // At most three pending IDs: each vote adds >=1.5 s, and four reach the 6 s naming gate.
        val pending = linkedMapOf<String, SpeakerLabel>()
        private val references = mutableListOf<SpeakerCluster>()

        fun agrees(
            id: String?, current: KnownSpeaker, isOwner: Boolean, embedding: FloatArray, known: List<KnownSpeaker>
        ): Boolean {
            if (owner != isOwner || speaker.print != current.print) return false
            if (speaker.print.updatedAtMs != current.print.updatedAtMs || (id != null && id in pending)) return false
            // Two votes close to a common anchor can disagree. A newly enrolled competitor can also
            // invalidate an earlier vote, so check every pending vote against the current gallery.
            return references.all { prior ->
                val hit = SpeakerMatching.match(prior, known, limits) as? Identification.Matched
                hit?.person == current.person && SpeakerMatching.cosine(prior.embedding, embedding) >= limits.floor &&
                    (!owner || LiveOwnerMatching.match(prior.embedding, known) is OwnerMatch.Owner)
            }
        }

        fun add(id: String?, track: Track, cluster: SpeakerCluster, hit: KnownSpeaker): Decision {
            speechMs += cluster.speechMs
            count++
            val label = when (SpeakerEvidence.confidence(speechMs, count)) {
                SpeakerEvidence.Confidence.NAMING -> {
                    track.confirmed = hit.person
                    references.clear()
                    val confirmed = if (owner) SpeakerLabel.You else SpeakerLabel.Named(hit.person, hit.name)
                    return Decision(confirmed, pending.toMap()).also { pending.clear() }
                }
                SpeakerEvidence.Confidence.ASKING -> SpeakerLabel.Maybe(hit.person, hit.name)
                SpeakerEvidence.Confidence.INSUFFICIENT -> track.label
            }
            references += cluster.copy(embedding = cluster.embedding.copyOf())
            if (id != null) pending[id] = label
            return Decision(label)
        }
    }

    private val history = mutableMapOf<Stream, MutableList<Track>>()
    private val claimedUntil = mutableMapOf<SpeakerId, Long>()
    private val allocated = mutableMapOf<Stream, Int>()
    // Score one vote at a time, never relax the separate multi-turn SpeakerEvidence gate above.
    private val limits = SpeakerMatching.Thresholds(minSegments = 1)

    /** A short turn can still have a distinct label without treating its voice as matchable. */
    fun anonymous(stream: Stream): SpeakerLabel {
        val n = (allocated[stream] ?: 0) + 1
        allocated[stream] = n
        return if (stream == Stream.ME) SpeakerLabel.Local(n) else SpeakerLabel.Remote(n)
    }

    fun label(
        stream: Stream, embedding: FloatArray, speechMs: Long, startMs: Long, endMs: Long,
        gallery: List<KnownSpeaker>
    ): SpeakerLabel = route(null, stream, embedding, speechMs, startMs, endMs, gallery).label

    /** Link an isolated excerpt to an anonymous number, without consulting or changing naming votes. */
    fun anonymousExcerpt(
        stream: Stream, embedding: FloatArray, speechMs: Long, startMs: Long, endMs: Long
    ): Decision {
        val track = isolatedTrack(stream, embedding, speechMs, startMs, endMs)
        return Decision(track?.label ?: SpeakerLabel.Unknown)
    }

    private fun isolatedTrack(
        stream: Stream, embedding: FloatArray, speechMs: Long, startMs: Long, endMs: Long
    ): Track? {
        if (speechMs !in limits.minSpeechMs..(endMs - startMs)) return null
        if (embedding.none { it != 0f } || embedding.any { !it.isFinite() }) return null
        return track(stream, embedding, startMs, endMs)
    }

    /** Only an isolated voiced source may be routed. A short or invalid source cannot vote or enrol. */
    fun route(
        id: String?, stream: Stream, embedding: FloatArray, speechMs: Long, startMs: Long, endMs: Long,
        gallery: List<KnownSpeaker>
    ): Decision {
        val track = isolatedTrack(stream, embedding, speechMs, startMs, endMs) ?: return Decision(SpeakerLabel.Unknown)
        val cluster = SpeakerCluster(track.label.storageKey, embedding, speechMs, 1)
        val known = gallery.filter {
            it.print.modelId == modelId && it.profile.canBeIdentifiedByVoice && it.print.speakerId == it.person
        }
        val speaker = candidate(track, cluster, stream, startMs, known)
        if (speaker == null) {
            track.votes = null
            return Decision(track.label, offerEligible = track.offerEligible)
        }
        // Reserve even an anonymous first vote so another lane cannot later backfill an overlap.
        claimedUntil[speaker.person] = endMs
        val owner = stream == Stream.ME && speaker.profile.isOwner
        val votes = track.votes?.takeIf { it.agrees(id, speaker, owner, embedding, known) }
            ?: Votes(speaker, owner).also { track.votes = it }
        return votes.add(id, track, cluster, speaker)
    }

    private fun candidate(
        track: Track, cluster: SpeakerCluster, stream: Stream, startMs: Long, known: List<KnownSpeaker>
    ): KnownSpeaker? {
        val hit = SpeakerMatching.match(cluster, known, limits)
        if (hit !is Identification.Unknown) track.offerEligible = false
        if (hit !is Identification.Matched || (claimedUntil[hit.person] ?: 0) > startMs) return null
        if (track.confirmed != null && track.confirmed != hit.person) return null
        if (track.simultaneous.any { it.confirmed == hit.person }) return null
        val speaker = known.first { it.person == hit.person }
        val owner = stream == Stream.ME && speaker.profile.isOwner
        if (owner && LiveOwnerMatching.match(cluster.embedding, known) !is OwnerMatch.Owner) return null
        return speaker
    }

    /** A delayed playback reference can invalidate a pending microphone vote as echo. */
    fun discard(id: String) {
        for (track in history[Stream.ME].orEmpty()) {
            if (track.votes?.pending?.containsKey(id) == true) track.votes = null
        }
    }

    private fun track(stream: Stream, embedding: FloatArray, startMs: Long, endMs: Long): Track? {
        val tracks = history.getOrPut(stream) { mutableListOf() }
        val ranked = tracks.map { it to SpeakerMatching.cosine(it.anchor, embedding) }.sortedByDescending { it.second }
        val next = ranked.getOrNull(1)?.second ?: 0.0
        val best = ranked.firstOrNull()?.takeIf { (track, score) ->
            track.endMs <= startMs && score >= limits.floor && score - next >= limits.minMargin
        }?.first
        if (best == null && tracks.size >= MAX_TRACKS) return null
        val selected = best ?: Track(anonymous(stream), embedding.copyOf(), endMs)
        // Separation lanes that ever spoke simultaneously are distinct even on later solo turns.
        for (other in tracks.filter { it.endMs > startMs }) {
            other.simultaneous += selected
            selected.simultaneous += other
        }
        if (best == null) tracks += selected
        selected.endMs = endMs
        return selected
    }

    private companion object {
        const val MAX_TRACKS = 32
    }
}
