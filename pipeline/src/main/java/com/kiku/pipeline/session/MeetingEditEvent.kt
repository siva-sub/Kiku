package com.kiku.pipeline.session

import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import java.util.UUID

/**
 * One append-only meeting correction. A single line carries a whole logical operation, so either it is
 * durable after the fsync or it never happened; a later [UNDO]/[REDO] line refers to [opId] rather than
 * rewriting the record it reverses.
 */
internal enum class MeetingEditKind {
    ADD_PARTICIPANT,
    RENAME_PARTICIPANT,
    REMOVE_PARTICIPANT,
    ASSIGN_NEW_PARTICIPANT,
    LINK_PARTICIPANT_PROFILE,
    MERGE_PARTICIPANTS,
    REASSIGN_SPEAKER,
    MOVE_SPEAKER,
    SWAP_SPEAKERS,
    EDIT_TRANSCRIPT,
    RETIME_TRANSCRIPT,
    HIDE_UTTERANCE,
    ADD_MANUAL_UTTERANCE,
    UNDO,
    REDO
}

internal data class MeetingEditEvent(
    override val sessionId: String,
    override val atMs: Long,
    val opId: String,
    val kind: MeetingEditKind,
    val participantId: String? = null,
    val displayName: String? = null,
    val profileId: String? = null,
    val scopeKey: String? = null,
    val utteranceIds: List<String> = emptyList(),
    val targetParticipantId: String? = null,
    val utteranceId: String? = null,
    val text: String? = null,
    val hidden: Boolean = false,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val targetOpId: String? = null,
    val targetSpeaker: SpeakerLabel? = null,
    val swap: MeetingSpeakerSwap? = null
) : SessionEvent {
    init {
        require(opId.isNotBlank()) { "an edit operation needs a stable id" }
        require((kind == MeetingEditKind.SWAP_SPEAKERS) == (swap != null))
        require((kind == MeetingEditKind.MOVE_SPEAKER) == (targetSpeaker != null))
        if (kind == MeetingEditKind.RETIME_TRANSCRIPT) {
            require(!utteranceId.isNullOrBlank() && startMs != null && endMs != null)
            require(startMs >= 0 && endMs > startMs)
            require(text == null || text.isNotBlank())
        }
        if (targetSpeaker != null) {
            require(targetSpeaker.isSpecificSpeaker() || targetSpeaker == SpeakerLabel.Unassigned)
            require(utteranceIds.isNotEmpty() && scopeKey != null && scopeKey != targetSpeaker.storageKey)
        }
    }

    override val type: String get() = TYPE

    override fun fields(): Map<String, Any?> = mapOf(
        "session" to sessionId,
        "at" to atMs,
        "op" to opId,
        "edit" to kind.name,
        "participant" to participantId,
        "name" to displayName,
        "profile" to profileId,
        "scope_key" to scopeKey,
        "utterance_ids" to utteranceIds,
        "target_participant" to targetParticipantId,
        "utterance" to utteranceId,
        "text" to text,
        "hidden" to hidden,
        "start" to startMs,
        "end" to endMs,
        "target_op" to targetOpId
    ) + swap?.let {
        mapOf(
            "first_key" to it.first.storageKey, "first_display" to it.first.display, "first_ids" to it.firstIds,
            "second_key" to it.second.storageKey, "second_display" to it.second.display, "second_ids" to it.secondIds
        )
    }.orEmpty() + targetSpeaker?.let {
        mapOf("target_key" to it.storageKey, "target_display" to it.display)
    }.orEmpty()

    companion object {
        const val TYPE = "edit"

        fun operation(
            sessionId: String,
            kind: MeetingEditKind,
            participantId: String? = null,
            displayName: String? = null,
            profileId: String? = null,
            scopeKey: String? = null,
            utteranceIds: List<String> = emptyList(),
            targetParticipantId: String? = null,
            utteranceId: String? = null,
            text: String? = null,
            hidden: Boolean = false,
            startMs: Long? = null,
            endMs: Long? = null,
            targetOpId: String? = null,
            targetSpeaker: SpeakerLabel? = null,
            swap: MeetingSpeakerSwap? = null
        ) = MeetingEditEvent(
            sessionId = sessionId,
            atMs = System.currentTimeMillis(),
            opId = "$sessionId-op-${UUID.randomUUID()}",
            kind = kind,
            participantId = participantId,
            displayName = displayName,
            profileId = profileId,
            scopeKey = scopeKey,
            utteranceIds = utteranceIds,
            targetParticipantId = targetParticipantId,
            utteranceId = utteranceId,
            text = text,
            hidden = hidden,
            startMs = startMs,
            endMs = endMs,
            targetOpId = targetOpId,
            targetSpeaker = targetSpeaker,
            swap = swap
        )

        fun from(sessionId: String, atMs: Long, raw: Map<String, String?>): MeetingEditEvent? {
            val opId = raw["op"] ?: return null
            val kind = raw["edit"]?.let { name ->
                runCatching { MeetingEditKind.valueOf(name) }.getOrNull()
            } ?: return null
            return MeetingEditEvent(
                sessionId = sessionId,
                atMs = atMs,
                opId = opId,
                kind = kind,
                participantId = raw["participant"],
                displayName = raw["name"],
                profileId = raw["profile"],
                scopeKey = raw["scope_key"],
                utteranceIds = Json.list(raw["utterance_ids"]),
                targetParticipantId = raw["target_participant"],
                utteranceId = raw["utterance"],
                text = raw["text"],
                hidden = raw["hidden"]?.toBoolean() ?: false,
                startMs = raw["start"]?.toLongOrNull(),
                endMs = raw["end"]?.toLongOrNull(),
                targetOpId = raw["target_op"],
                targetSpeaker = if (kind == MeetingEditKind.MOVE_SPEAKER) {
                    raw.storedSpeaker(sessionId, "target") ?: return null
                } else null,
                swap = if (kind == MeetingEditKind.SWAP_SPEAKERS) {
                    MeetingSpeakerSwap.from(sessionId, raw) ?: return null
                } else null
            )
        }
    }
}

internal fun Utterance.visibilityEdit(hidden: Boolean): MeetingEditEvent? {
    if (hiddenByUser == hidden) return null
    return MeetingEditEvent.operation(sessionId, MeetingEditKind.HIDE_UTTERANCE, utteranceId = id, hidden = hidden)
}

internal fun MeetingProjection.hideSelection(sessionId: String, ids: Set<String>): MeetingEditEvent? {
    val selected = visibleSelection(ids)
    if (selected.isEmpty()) return null
    // Keep single-turn corrections readable by earlier versions of Kiku.
    return MeetingEditEvent.operation(sessionId, MeetingEditKind.HIDE_UTTERANCE, hidden = true,
        utteranceId = selected.singleOrNull(), utteranceIds = if (selected.size > 1) selected else emptyList())
}

internal fun Utterance.timingEdit(start: Long, end: Long, corrected: String?): MeetingEditEvent? {
    val clean = corrected?.trim()
    require(clean == null || clean.isNotEmpty()) { "a transcript correction cannot be blank" }
    val change = clean?.takeUnless { it == displayText }
    if (startMs == start && endMs == end && change == null) return null
    return MeetingEditEvent.operation(sessionId, MeetingEditKind.RETIME_TRANSCRIPT,
        utteranceId = id, startMs = start, endMs = end, text = change)
}

/** A typed meeting has no audio clock. Only cap edits when a recording duration is known. */
internal fun SessionStore.requireTurnRange(sessionId: String, startMs: Long, endMs: Long) {
    require(startMs >= 0 && endMs > startMs) { "Transcript timing must start at or after zero and end later" }
    val duration = metadata(sessionId)?.durationMs ?: 0
    require(duration == 0L || endMs <= duration) { "Transcript timing exceeds the recorded audio" }
}
