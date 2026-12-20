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

        // A close acoustic neighbour must not steal another enrolled voice’s pending or proven votes.
        fun compatible(person: SpeakerId?): Boolean {
            val reserved = confirmed ?: votes?.speaker?.person
            return person == null || reserved == null || reserved == person
        }
    }

    private inner class Votes(val speaker: KnownSpeaker, val owner: Boolean) {
        private var speechMs = 0L
        private var confirmed = false
        // At most three pending IDs: each vote adds >=1.5 s, and four reach the 6 s naming gate.
        private val pending = linkedMapOf<String, SpeakerLabel>()
        // Freeze the proof at confirmation (at most four votes). A later turn must still agree with
        // every vote and each of those votes must still win in the current gallery.
        private val references = mutableListOf<SpeakerCluster>()

        fun contains(id: String) = references.any { it.label == id }

        fun retained(stream: Stream, known: List<KnownSpeaker>): Boolean = confirmed && known.any {
            samePrint(it, stream == Stream.ME && it.profile.isOwner)
        }

        private fun samePrint(current: KnownSpeaker, isOwner: Boolean) = owner == isOwner &&
            speaker.print == current.print && speaker.print.updatedAtMs == current.print.updatedAtMs

        fun agrees(
            id: String?, current: KnownSpeaker, isOwner: Boolean, embedding: FloatArray, known: List<KnownSpeaker>
        ): Boolean {
            if (!samePrint(current, isOwner) || (id != null && id in pending)) return false
            // Two votes close to a common anchor can disagree. A newly enrolled competitor can also
            // invalidate an earlier vote, even after the first confirmation.
            return references.all { prior ->
                val hit = SpeakerMatching.match(prior, known, limits) as? Identification.Matched
                hit?.person == current.person && SpeakerMatching.cosine(prior.embedding, embedding) >= limits.floor &&
                    (!owner || LiveOwnerMatching.match(prior.embedding, known) is OwnerMatch.Owner)
            }
        }

        fun add(id: String?, track: Track, cluster: SpeakerCluster, hit: KnownSpeaker): Decision {
            if (confirmed) return Decision(name(hit))
            speechMs += cluster.speechMs
            references += cluster.copy(embedding = cluster.embedding.copyOf())
            val label = when (SpeakerEvidence.confidence(speechMs, references.size)) {
                SpeakerEvidence.Confidence.NAMING -> {
                    track.confirmed = hit.person
                    confirmed = true
                    return Decision(name(hit), pending.toMap()).also { pending.clear() }
                }
                SpeakerEvidence.Confidence.ASKING -> SpeakerLabel.Maybe(hit.person, hit.name)
                SpeakerEvidence.Confidence.INSUFFICIENT -> track.label
            }
            if (id != null) pending[id] = label
            return Decision(label)
        }

        private fun name(hit: KnownSpeaker) = if (owner) SpeakerLabel.You else SpeakerLabel.Named(hit.person, hit.name)
    }

    private val history = mutableMapOf<Stream, MutableList<Track>>()
    private val claimedUntil = mutableMapOf<SpeakerId, Long>()
    private val allocated = mutableMapOf<Stream, Int>()
    // Score one vote at a time, never relax the separate multi-turn SpeakerEvidence gate above.
    private val limits = SpeakerMatching.Thresholds(minSegments = 1)

    /** Allocate a distinct label for a separated source whose output forbids voice matching. */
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
        if (!usable(embedding, speechMs, endMs - startMs)) return Decision(SpeakerLabel.Unknown)
        val track = track(stream, embedding, startMs, endMs, person = null)
        return Decision(track?.label ?: SpeakerLabel.Unknown)
    }

    private fun usable(embedding: FloatArray, speechMs: Long, durationMs: Long) =
        speechMs in limits.minSpeechMs..durationMs && embedding.any { it != 0f } && embedding.all { it.isFinite() }

    /** Only an isolated voiced source may be routed. A short or invalid source cannot vote or enrol. */
    fun route(
        id: String?, stream: Stream, embedding: FloatArray, speechMs: Long, startMs: Long, endMs: Long,
        gallery: List<KnownSpeaker>
    ): Decision {
        if (!usable(embedding, speechMs, endMs - startMs)) return Decision(SpeakerLabel.Unknown)
        // Score each turn before assigning a track. Its own ID lets late echo decisions revoke this evidence.
        val cluster = SpeakerCluster(id.orEmpty(), embedding, speechMs, 1)
        val known = gallery.filter {
            it.print.modelId == modelId && it.profile.canBeIdentifiedByVoice && it.print.speakerId == it.person
        }
        val hit = SpeakerMatching.match(cluster, known, limits)
        val speaker = candidate(hit, embedding, stream, startMs, known)
        val track = track(stream, embedding, startMs, endMs, speaker?.person) ?: return Decision(SpeakerLabel.Unknown)
        if (hit !is Identification.Unknown) track.offerEligible = false
        if (speaker == null || track.simultaneous.any { it.confirmed == speaker.person }) {
            // An uncertain turn breaks a pending run, but cannot erase an independently proven one.
            track.votes = track.votes?.takeIf { it.retained(stream, known) }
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
        hit: Identification, embedding: FloatArray, stream: Stream, startMs: Long, known: List<KnownSpeaker>
    ): KnownSpeaker? {
        if (hit !is Identification.Matched || (claimedUntil[hit.person] ?: 0) > startMs) return null
        val speaker = known.first { it.person == hit.person }
        val owner = stream == Stream.ME && speaker.profile.isOwner
        if (owner && LiveOwnerMatching.match(embedding, known) !is OwnerMatch.Owner) return null
        return speaker
    }

    /** A delayed playback reference invalidates future reliance on a microphone vote, even after naming. */
    fun discard(id: String) {
        for (track in history[Stream.ME].orEmpty()) {
            if (track.votes?.contains(id) == true) track.votes = null
        }
    }

    private fun track(stream: Stream, embedding: FloatArray, startMs: Long, endMs: Long, person: SpeakerId?): Track? {
        val tracks = history.getOrPut(stream) { mutableListOf() }
        val ranked = tracks.map { it to SpeakerMatching.cosine(it.anchor, embedding) }.sortedByDescending { it.second }
        val match = ranked.firstOrNull()?.takeIf { it.second >= limits.floor }
        val next = ranked.getOrNull(1)?.second ?: 0.0
        // Repeated near-ties are not evidence of new people. Adding each as a new anchor poisons future votes.
        if (match != null && match.second - next < limits.minMargin) return null
        val best = match?.first?.takeIf { it.endMs <= startMs && it.compatible(person) }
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
