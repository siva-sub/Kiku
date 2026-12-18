package com.kiku.core.chat

/**
 * What a library conversation is allowed to read (ADR-0029).
 *
 * The scope is explicit rather than inferred from whatever happens to be on screen: [AllActive] means every
 * live meeting at the moment a turn is prepared, and [Selected] names an exact set. Trashed meetings are never
 * in either set; a selected id that is unavailable is reported by [ChatScopeSnapshot] rather than silently
 * treated as empty.
 */
sealed interface ChatScope {
    data object AllActive : ChatScope

    data class Selected(val meetingIds: List<String>) : ChatScope {
        init {
            require(meetingIds.isNotEmpty()) { "a selected chat scope needs at least one meeting" }
            require(meetingIds.all { it.isNotBlank() }) { "meeting ids must not be blank" }
        }
    }
}

/**
 * The frozen result of resolving a [ChatScope] against the library. [revision] is an opaque digest of the
 * requested set and the live meeting identities, so a new meeting entering [ChatScope.AllActive] or a selected
 * meeting being trashed changes the revision and invalidates a prior scope grant.
 */
data class ChatScopeSnapshot(
    val scope: ChatScope,
    val meetingIds: List<String>,
    val excludedMeetingIds: List<String>,
    val revision: String
) {
    init {
        require(meetingIds.none { it.isBlank() }) { "resolved meeting ids must not be blank" }
        require(revision.isNotBlank()) { "a scope revision is required" }
    }
}
