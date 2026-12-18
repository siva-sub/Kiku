package com.kiku.core

/**
 * One participant in one meeting. [id] survives renames; [profileId] is only an optional reference to a saved
 * person, not permission to rename that person, edit other meetings, or create/update any voiceprint.
 */
data class MeetingParticipant(
    val id: String,
    val sessionId: String,
    val displayName: String,
    val profileId: SpeakerId? = null
) {
    init {
        require(id.isNotBlank() && sessionId.isNotBlank()) { "participant and meeting ids cannot be blank" }
        require(displayName.isNotBlank() && displayName.none { it in "*:\u005b\u005d\r\n" }) {
            "participant names must be nonblank and contain no *, :, [, ], or newlines"
        }
    }
}

/** A correction targets stable turns, or a speaker in THIS meeting; it never targets a global person. */
sealed interface SpeakerCorrectionScope {
    data class Utterances(val utteranceIds: Set<String>) : SpeakerCorrectionScope {
        init { require(utteranceIds.isNotEmpty() && utteranceIds.all { it.isNotBlank() }) }
    }
    data class Speaker(val storageKey: String) : SpeakerCorrectionScope {
        init { require(storageKey.isNotBlank()) }
    }
}

/** Trash is a restorable complete meeting, not deletion of a saved person or any biometric data. */
data class TrashedMeeting(
    val sessionId: String,
    val title: String,
    val startedAtMs: Long,
    val trashedAtMs: Long,
    val utteranceCount: Int,
    val participants: List<String> = emptyList()
)
