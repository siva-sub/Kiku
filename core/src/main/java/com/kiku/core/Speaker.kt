package com.kiku.core

/**
 * A person Kiku knows about, independent of any meeting (ADR-0021).
 *
 * Identity is [id], never the name: two people can share a name, and a name can be corrected without
 * touching a single stored voiceprint.
 */
data class SpeakerProfile(
    val id: SpeakerId,
    val displayName: String,
    val nameSource: NameSource,
    /** `ContactsContract` row this person came from, when [nameSource] is [NameSource.CONTACT]. */
    val contactId: Long? = null,
    /** How many enrolled segments back the voiceprint today; 0 means "known by name only". */
    val enrolledSegments: Int = 0,
    val createdAtMs: Long,
    /** Explicit enrolment chooses the owner; a microphone stream is never an identity (ADR-0026). */
    val isOwner: Boolean = false,
    /** Reader-managed context, never inferred from the voice or used as biometric evidence. */
    val tags: Set<String> = emptySet()
) {
    /** Only a profile with an enrolled voiceprint can be matched from audio. */
    val canBeIdentifiedByVoice: Boolean get() = enrolledSegments >= 2
}

/**
 * Where a name came from, in the priority order ADR-0021 fixes. Persisted so the UI can show why a
 * transcript says a name at all.
 */
enum class NameSource {
    /** The reader typed it. Always wins. */
    TYPED,
    /** Matched from the meeting's `CalendarContract` attendees. */
    CALENDAR,
    /** Matched from `ContactsContract` (requires `READ_CONTACTS`, optional). */
    CONTACT,
    /** Matched from an enrolled voiceprint. */
    VOICEPRINT,
    /** Imported from an existing `openoats/v1` file's participant list. */
    IMPORTED
}

/**
 * One enrolled voice, stored encrypted at rest (ADR-0021). Never exported, never written to a meeting file,
 * never sent anywhere.
 *
 * [embedding] is a unit-normalised float vector from the `SPEAKER_EMBEDDING` deliverable. [spread] is the
 * mean cosine distance of the enrolled segments from their own mean, used to widen this person's acceptance
 * range relative to everyone else's.
 */
data class Voiceprint(
    val speakerId: SpeakerId,
    val embedding: FloatArray,
    val spread: Double,
    val segmentCount: Int,
    val modelId: String,
    val updatedAtMs: Long
) {
    // FloatArray in a data class needs explicit equality, or two identical voiceprints compare unequal.
    override fun equals(other: Any?): Boolean = this === other ||
        (other is Voiceprint && speakerId == other.speakerId && modelId == other.modelId &&
            spread == other.spread && segmentCount == other.segmentCount &&
            embedding.contentEquals(other.embedding))

    override fun hashCode(): Int =
        listOf(speakerId, modelId, spread, segmentCount).hashCode() * 31 + embedding.contentHashCode()
}

/**
 * A stable person identifier. Wraps a UUID string so it cannot be confused with a [SpeakerLabel] or a
 * storage key at a call site.
 */
@JvmInline
value class SpeakerId(val value: String) {
    init {
        require(value.isNotBlank()) { "SpeakerId must not be blank" }
    }

    override fun toString(): String = value
}
