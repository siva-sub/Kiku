package com.kiku.core

/** A provider-observed sound on the containing transcript clock, not a word or a speaker claim. */
data class SpeechCue(val label: String, val startMs: Long, val endMs: Long, val source: String) {
    init { require(label.isNotBlank() && startMs >= 0 && endMs > startMs && source.isNotBlank()) }

    companion object {
        /** Canonical descriptions of audible events; never include identities or inferred emotions. */
        val labels: Set<String> = setOf(
            "whispering", "laughter", "sighing", "coughing", "sneezing", "throat clearing",
            "gasping", "breathing", "shouting", "applause", "music", "footsteps",
        )
    }
}
