package com.kiku.pipeline.speaker

/** Owner recognition must compete with other enrolled voices, never with storage or speaking order. */
object LiveOwnerMatching {
    fun match(embedding: FloatArray, known: List<KnownSpeaker>): OwnerMatch {
        val owner = known.singleOrNull { it.profile.isOwner } ?: return OwnerMatch.Uncertain(0.0)
        val decision = VoiceprintOwnerAnchor(owner.print).match(embedding)
        val ownerScore = SpeakerMatching.cosine(embedding, owner.print.embedding)
        val competitor = known.asSequence()
            .filter { it.person != owner.person && it.print.modelId == owner.print.modelId }
            .map { SpeakerMatching.cosine(embedding, it.print.embedding) }
            .maxOrNull() ?: return decision
        val limits = SpeakerMatching.Thresholds()
        if (competitor >= limits.floor && competitor - ownerScore >= limits.minMargin) {
            return OwnerMatch.NotOwner(ownerScore)
        }
        if (decision is OwnerMatch.Owner && ownerScore - competitor < limits.minMargin) {
            return OwnerMatch.Uncertain(ownerScore)
        }
        return decision
    }
}
