package com.kiku.core.chat

/**
 * One piece of meeting evidence behind a chat answer, with the identity a reader can verify later (ADR-0029).
 *
 * Transcript evidence carries the stable utterance id and its real start time. Reader-note evidence has no
 * audio timestamp at all: a note was not spoken, so inventing a time would be a false provenance claim.
 * [sourceHash] is the digest of the source text the answer saw; it is how a later correction is detected
 * without exposing the old text.
 */
sealed interface ChatCitation {
    val citationId: String
    val meetingId: String
    val meetingTitle: String
    val excerpt: String
    val sourceHash: String

    data class Transcript(
        override val citationId: String,
        override val meetingId: String,
        override val meetingTitle: String,
        override val excerpt: String,
        override val sourceHash: String,
        val utteranceId: String,
        val timestampMs: Long,
        val speaker: String
    ) : ChatCitation {
        init {
            require(utteranceId.isNotBlank()) { "a transcript citation needs an utterance id" }
            require(timestampMs >= 0) { "a transcript timestamp is the utterance's real start" }
        }
    }

    data class ReaderNote(
        override val citationId: String,
        override val meetingId: String,
        override val meetingTitle: String,
        override val excerpt: String,
        override val sourceHash: String
    ) : ChatCitation
}

/** How a saved citation stands against the current meeting projection. */
enum class ChatCitationStatus {
    AVAILABLE,
    CHANGED,
    HIDDEN,
    UNAVAILABLE
}

/**
 * A citation checked against the current library. For [ChatCitationStatus.HIDDEN] and
 * [ChatCitationStatus.UNAVAILABLE] [currentExcerpt] must stay null: resolving a citation is not a way to read
 * text the reader removed or a meeting that no longer exists.
 */
data class ChatCitationResolution(
    val citation: ChatCitation,
    val status: ChatCitationStatus,
    val currentExcerpt: String? = null,
    val currentTimestampMs: Long? = null
) {
    init {
        require(status == ChatCitationStatus.AVAILABLE || status == ChatCitationStatus.CHANGED ||
            currentExcerpt == null) {
            "hidden or unavailable citations must not expose source text"
        }
    }
}
