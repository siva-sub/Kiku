package com.kiku.core

/**
 * Whose claim a live suggestion is about (ADR-0026).
 *
 * This exists because `Speaker.you`/`Speaker.them` is a stream, not a person, and because pushback is only
 * welcome when it is aimed at the right side of the table: a correction to *their* assertion is the feature; a
 * correction to *yours* is a nag unless it is framed differently and passes a higher bar.
 */
enum class Perspective {
    /** Someone else asserted something. Pushback is welcome. */
    THEIR_CLAIM,

    /** The owner asserted something. Correction only, at a raised threshold, phrased as a correction to me. */
    MY_CLAIM,

    /** A question or request aimed at the owner. The most helpful thing to answer. */
    ADDRESSED_TO_ME,

    /** Topic, decision or logistics with no clear claim owner. Surface and recall only. */
    AMBIENT
}

/**
 * What a trigger is about, decided **before** the surfacing gate (ADR-0026).
 *
 * [subjectUtteranceId] is the sentence being responded to, quoted by id rather than by text so a later cleanup
 * edit cannot make the card point at something that no longer exists.
 */
data class ClaimContext(
    val perspective: Perspective,
    val subjectUtteranceId: String? = null,
    val subjectSpeaker: SpeakerLabel? = null,
    val addressedToOwner: Boolean = false
) {
    init {
        require(perspective != Perspective.ADDRESSED_TO_ME || addressedToOwner) {
            "ADDRESSED_TO_ME requires addressedToOwner"
        }
    }
}
