package com.kiku.pipeline.session

import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance

/** Only identities and diarized clusters (including cluster zero, Them) support a meeting-wide edit. */
fun SpeakerLabel.isSpecificSpeaker(): Boolean = when (this) {
    SpeakerLabel.You, SpeakerLabel.Them, is SpeakerLabel.Named, is SpeakerLabel.LocalParticipant -> true
    is SpeakerLabel.Local -> n > 0
    is SpeakerLabel.Remote -> n > 0
    else -> false
}

/** The preview and the committed swap must count exactly the same set of visible turns. */
fun List<Utterance>.speakerGroups(): Map<String, List<Utterance>> =
    filter { !it.hiddenByUser && it.droppedReason == null && it.speaker.isSpecificSpeaker() }
        .groupBy { it.speaker.storageKey }

/** An explicit selection can correct even an unknown turn, but it must still be visible in its entirety. */
internal fun MeetingProjection.visibleSelection(ids: Set<String>): List<String> {
    if (ids.isEmpty() || ids.any { it.isBlank() }) return emptyList()
    val visible = utterances.filter { !it.hiddenByUser && it.droppedReason == null }.mapTo(HashSet()) { it.id }
    return if (visible.containsAll(ids)) ids.sorted() else emptyList()
}

internal fun MeetingProjection.scopeIds(scope: SpeakerCorrectionScope): List<String> {
    return when (scope) {
        is SpeakerCorrectionScope.Utterances -> visibleSelection(scope.utteranceIds)
        is SpeakerCorrectionScope.Speaker -> utterances.speakerGroups()[scope.storageKey].orEmpty()
            .map { it.id }.sorted()
    }
}

/** Freeze both directions together: later ASR can change the raw labels but never the chosen turn ids. */
internal data class MeetingSpeakerSwap(
    val first: SpeakerLabel,
    val firstIds: List<String>,
    val second: SpeakerLabel,
    val secondIds: List<String>
) {
    init {
        require(first.isSpecificSpeaker() && second.isSpecificSpeaker() && first.storageKey != second.storageKey)
        require(firstIds.isNotEmpty() && secondIds.isNotEmpty() && firstIds.intersect(secondIds.toSet()).isEmpty())
    }

    fun applyTo(assigned: MutableMap<String, SpeakerLabel>) {
        firstIds.forEach { assigned[it] = second }
        secondIds.forEach { assigned[it] = first }
    }

    companion object {
        fun capture(lines: List<Utterance>, firstKey: String, secondKey: String): MeetingSpeakerSwap? {
            if (firstKey == secondKey) return null
            val groups = lines.speakerGroups()
            val first = groups[firstKey] ?: return null
            val second = groups[secondKey] ?: return null
            return MeetingSpeakerSwap(first.first().speaker, first.map { it.id },
                second.first().speaker, second.map { it.id })
        }

        fun from(sessionId: String, raw: Map<String, String?>): MeetingSpeakerSwap? {
            return MeetingSpeakerSwap(
                raw.storedSpeaker(sessionId, "first") ?: return null, Json.list(raw["first_ids"]),
                raw.storedSpeaker(sessionId, "second") ?: return null, Json.list(raw["second_ids"])
            )
        }
    }
}
