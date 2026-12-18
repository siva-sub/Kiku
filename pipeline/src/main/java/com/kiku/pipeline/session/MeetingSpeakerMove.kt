package com.kiku.pipeline.session

import com.kiku.core.SpeakerLabel

/** Capture projected source IDs, never a live rule that would relabel future ASR or hidden turns. */
internal fun MeetingProjection.captureSpeakerMove(
    sessionId: String,
    sourceKey: String,
    targetKey: String?
): MeetingEditEvent? {
    if (sourceKey == targetKey) return null
    val groups = utterances.speakerGroups()
    val source = groups[sourceKey] ?: return null
    if (source.first().speaker is SpeakerLabel.LocalParticipant) return null
    val target = if (targetKey == null) SpeakerLabel.Unassigned else {
        groups[targetKey]?.first()?.speaker ?: participants.asSequence()
            .map(SpeakerLabel::LocalParticipant).firstOrNull { it.storageKey == targetKey } ?: return null
    }
    return MeetingEditEvent.operation(sessionId, MeetingEditKind.MOVE_SPEAKER, scopeKey = sourceKey,
        utteranceIds = source.map { it.id }, targetSpeaker = target)
}

internal fun MeetingEditEvent.applySpeakerMove(assigned: MutableMap<String, SpeakerLabel>) {
    val target = requireNotNull(targetSpeaker)
    utteranceIds.forEach { assigned[it] = target }
}

/** Unknown/malformed keys must not fall back to an invented named speaker during journal replay. */
internal fun Map<String, String?>.storedSpeaker(sessionId: String, prefix: String): SpeakerLabel? {
    val key = get("${prefix}_key") ?: return null
    val display = get("${prefix}_display") ?: return null
    return SessionEvent.speakerLabel(sessionId, key, display, null, null, null).takeIf { it.storageKey == key }
}
