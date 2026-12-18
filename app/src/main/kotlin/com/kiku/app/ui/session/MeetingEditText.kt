package com.kiku.app.ui.session

import com.kiku.app.ui.formatClock
import com.kiku.core.MeetingParticipant
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.session.isSpecificSpeaker
import com.kiku.pipeline.session.speakerGroups

/** What a transcript row must disclose about its text, so a correction never looks like raw ASR output. */
internal enum class TurnProvenance { NONE, EDITED, ADDED, IMPORTED }

internal fun turnProvenance(line: Utterance): TurnProvenance = when {
    line.source == UtteranceSource.MANUAL -> TurnProvenance.ADDED
    line.correctedText != null -> TurnProvenance.EDITED
    line.source == UtteranceSource.IMPORTED -> TurnProvenance.IMPORTED
    else -> TurnProvenance.NONE
}

internal fun provenanceLabel(provenance: TurnProvenance): String? = when (provenance) {
    TurnProvenance.EDITED -> "edited"
    TurnProvenance.ADDED -> "added"
    TurnProvenance.IMPORTED -> "imported"
    TurnProvenance.NONE -> null
}

/**
 * The two reassignment scopes offered for a selection. [scope] is null when the selection mixes speakers,
 * because "all turns from that speaker" would be ambiguous and Kiku never guesses a target.
 */
internal data class SpeakerScopeChoice(
    val label: String,
    val scope: SpeakerCorrectionScope?,
    val count: Int,
    val enabled: Boolean
)

internal fun speakerScopeChoices(
    selectedIds: Set<String>,
    transcript: List<Utterance>
): List<SpeakerScopeChoice> {
    val visible = transcript.filter { !it.hiddenByUser && it.droppedReason == null }
    val selected = visible.filter { it.id in selectedIds }
    if (selected.isEmpty() || selected.size != selectedIds.size) return emptyList()
    val keys = selected.map { it.speaker.storageKey }.distinct()
    val selectedChoice = SpeakerScopeChoice(
        label = "Selected turns (${selected.size})",
        scope = SpeakerCorrectionScope.Utterances(selected.mapTo(LinkedHashSet()) { it.id }),
        count = selected.size,
        enabled = true
    )
    if (keys.size > 1 || !selected.first().speaker.isSpecificSpeaker()) {
        return listOf(
            selectedChoice,
            SpeakerScopeChoice(
                label = "All turns from one speaker",
                scope = null,
                count = 0,
                enabled = false
            )
        )
    }
    val speaker = selected.first().speaker
    val count = visible.count { it.speaker.storageKey == speaker.storageKey }
    val allTurns = if (count == 1) "Every turn (1)" else "All $count turns"
    return listOf(
        selectedChoice,
        SpeakerScopeChoice(
            label = "$allTurns from ${speaker.display} in this meeting",
            scope = SpeakerCorrectionScope.Speaker(speaker.storageKey),
            count = count,
            enabled = count > 0
        )
    )
}

internal fun turnCount(count: Int): String = if (count == 1) "1 turn" else "$count turns"

internal data class SpeakerTrack(
    val speaker: SpeakerLabel, val label: String, val count: Int, val firstStamp: String?
) {
    val key: String get() = speaker.storageKey
}

/** A null target means remove only the label. Dismissing the dialog never submits a move. */
internal data class PendingSpeakerMove(val source: SpeakerTrack, val target: SpeakerTrack?)

/** Include unused roster entries for merges, but never count an assigned participant twice. */
internal fun speakerTracks(transcript: List<Utterance>, participants: List<MeetingParticipant>): List<SpeakerTrack> =
    speakerTracks(transcript.speakerGroups(), participants)

private fun speakerTracks(
    groups: Map<String, List<Utterance>>,
    participants: List<MeetingParticipant>
): List<SpeakerTrack> {
    val speakers = groups.mapValuesTo(linkedMapOf()) { it.value.first().speaker }
    participants.forEach { participant ->
        val label = SpeakerLabel.LocalParticipant(participant)
        speakers[label.storageKey] = label
    }
    val names = speakers.values.groupingBy { it.display }.eachCount()
    return speakers.values.mapIndexed { index, speaker ->
        val lines = groups[speaker.storageKey].orEmpty()
        val label = if (names[speaker.display] == 1) speaker.display else "${speaker.display} (voice ${index + 1})"
        SpeakerTrack(speaker, label, lines.size, lines.firstOrNull()?.stamp)
    }
}

internal data class SpeakerSwapOptions(val source: SpeakerTrack, val targets: List<SpeakerTrack>)

/** Offer only concrete voices, using turn order to distinguish people who share a display name. */
internal fun speakerSwapOptions(selectedIds: Set<String>, transcript: List<Utterance>): SpeakerSwapOptions? {
    val groups = transcript.speakerGroups()
    if (selectedIds.isEmpty() || groups.size < 2) return null
    val source = groups.entries.singleOrNull { (_, lines) -> lines.count { it.id in selectedIds } == selectedIds.size }
        ?: return null
    val speakers = speakerTracks(groups, emptyList())
    return SpeakerSwapOptions(speakers.first { it.key == source.key }, speakers.filterNot { it.key == source.key })
}

internal fun toggleSelection(selected: Set<String>, id: String): Set<String> =
    if (id in selected) selected - id else selected + id

/** Accepts `ss`, `mm:ss` and `h:mm:ss`; a bare number is seconds. Null means the reader typed no time. */
internal fun parseTimecode(raw: String): Long? {
    val parts = raw.trim().split(':')
    val valid = parts.isNotEmpty() && parts.size <= 3 &&
        parts.all { part -> part.isNotEmpty() && part.all(Char::isDigit) }
    if (!valid) return null
    val values = parts.map { it.toLongOrNull() }
    if (values.any { it == null || it < 0 }) return null
    val numbers = values.filterNotNull()
    val seconds = when (numbers.size) {
        1 -> numbers[0]
        2 -> if (numbers[1] < 60) numbers[0] * 60 + numbers[1] else null
        else -> if (numbers[1] < 60 && numbers[2] < 60) {
            numbers[0] * 3_600 + numbers[1] * 60 + numbers[2]
        } else {
            null
        }
    }
    return seconds?.times(1_000)
}

internal sealed interface ManualTurnCheck {
    data object Valid : ManualTurnCheck
    data class Invalid(val message: String) : ManualTurnCheck
}

/**
 * [recordedDurationMs] is the known finished-audio length, or null when this meeting kept no audio (or the
 * player has not reported a duration yet). A typed turn may never claim a span past known audio (ADR-0028).
 */
internal fun checkManualTurn(
    text: String,
    startMs: Long?,
    endMs: Long?,
    recordedDurationMs: Long?
): ManualTurnCheck = when {
    text.isBlank() -> ManualTurnCheck.Invalid("Write the text of the turn.")
    startMs == null -> ManualTurnCheck.Invalid("Start time must be seconds or mm:ss.")
    endMs == null -> ManualTurnCheck.Invalid("End time must be seconds or mm:ss.")
    startMs < 0 -> ManualTurnCheck.Invalid("Start time cannot be negative.")
    endMs <= startMs -> ManualTurnCheck.Invalid("End time must be after the start time.")
    recordedDurationMs != null && endMs > recordedDurationMs ->
        ManualTurnCheck.Invalid("End time is past the recorded audio (${formatClock(recordedDurationMs)}).")
    else -> ManualTurnCheck.Valid
}

internal enum class CitationSourceState { VISIBLE, NOT_VISIBLE }

internal fun citationSourceState(citationId: String, transcript: List<Utterance>): CitationSourceState =
    if (transcript.any { it.id == citationId }) CitationSourceState.VISIBLE else CitationSourceState.NOT_VISIBLE

/**
 * A hidden citation keeps its stable id and timestamp. The message separates "removed" (known tombstone) from
 * "not visible" (an id we cannot resolve) so the UI never claims a deletion it cannot prove.
 */
internal fun citationNotice(hidden: Boolean, hasAudio: Boolean, canUndo: Boolean): String {
    val subject = if (hidden) "This cited line was removed from view." else
        "This cited line is not visible in the transcript."
    return when {
        hasAudio && canUndo -> "$subject Audio jumps to its saved timestamp; Undo may restore it."
        hasAudio -> "$subject Audio jumps to its saved timestamp."
        else -> "$subject This meeting kept no audio. The citation's ID and timestamp are still shown."
    }
}

/** A label that keeps the participant scope explicit in every assignment affordance. */
internal fun participantScopeLabel(participant: String?): String = when {
    participant == null -> "Unknown (no participant)"
    else -> "$participant · this meeting"
}
