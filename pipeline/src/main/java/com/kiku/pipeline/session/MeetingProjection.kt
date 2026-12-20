package com.kiku.pipeline.session

import com.kiku.core.CleanupStatus
import com.kiku.core.MeetingParticipant
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.notes.TranscriptRevision

/**
 * The effective transcript and participant directory after replaying every active correction, plus the
 * undo/redo stacks the editor exposes. Raw Heard records are read, never rewritten.
 */
internal data class MeetingProjection(
    val participants: List<MeetingParticipant>,
    val utterances: List<Utterance>,
    val hasTranscriptData: Boolean,
    val isRerun: Boolean,
    val undoOperationIds: List<String>,
    val redoOperationIds: List<String>
) {
    val canUndo: Boolean get() = undoOperationIds.isNotEmpty()
    val canRedo: Boolean get() = redoOperationIds.isNotEmpty()
}

internal object MeetingProjector {

    private data class RawInputs(
        val raw: Map<String, Utterance>,
        val legacyNameEvents: List<SessionEvent.Named>
    )

    private class LegacyNameIndex(
        val byPerson: Map<String, SessionEvent.Named>,
        val byLabel: Map<String, SessionEvent.Named>,
        val identitiesByLabel: Map<String, Set<String>>
    ) {
        companion object {
            fun of(raw: Collection<Utterance>, events: List<SessionEvent.Named>): LegacyNameIndex {
                val byPerson = linkedMapOf<String, SessionEvent.Named>()
                val byLabel = linkedMapOf<String, SessionEvent.Named>()
                val identities = linkedMapOf<String, MutableSet<String>>()
                events.forEach { rename ->
                    byLabel[rename.label] = rename
                    val identity = rename.personId ?: rename.label
                    identities.getOrPut(rename.label) { linkedSetOf() }.add(identity)
                    val personId = rename.personId
                    if (personId != null) byPerson[personId] = rename
                }
                raw.forEach { line ->
                    val named = line.speaker as? SpeakerLabel.Named ?: return@forEach
                    identities.getOrPut(named.legacyStorageKey) { linkedSetOf() }.add(named.person.value)
                }
                return LegacyNameIndex(byPerson, byLabel, identities)
            }
        }
    }

    private data class Corrections(
        val assigned: Map<String, SpeakerLabel>,
        val corrected: Map<String, String>,
        val timing: Map<String, MeetingEditEvent>,
        val hidden: Map<String, Boolean>,
        val manual: List<MeetingEditEvent>
    )

    fun build(sessionId: String, events: List<SessionEvent>, includeHidden: Boolean): MeetingProjection =
        build(sessionId, TranscriptTimeline(sessionId, events), includeHidden)

    fun build(
        sessionId: String,
        timeline: TranscriptTimeline,
        includeHidden: Boolean,
        versionId: String = timeline.current
    ): MeetingProjection {
        val events = timeline.branches.getValue(versionId).events
        val edits = events.filterIsInstance<MeetingEditEvent>()
        val history = MeetingEditHistory(edits)
        val roster = if (timeline.branches.size == 1) history else MeetingEditHistory(timeline.roster)
        val directory = replayParticipants(sessionId, roster.operations)
        val participants = resolveMerges(directory, roster.operations)
        val corrections = replayCorrections(history.operations, participants)
        val inputs = collectInputs(sessionId, events)
        val legacy = LegacyNameIndex.of(inputs.raw.values, inputs.legacyNameEvents)
        val base = inputs.raw.values.map { applyLegacyName(it, legacy) }
        val manual = corrections.manual.mapNotNull { manualUtterance(sessionId, it, participants) }
        val projected = (base + manual)
            .map { projectLine(it, participants, corrections) }
            .sortedWith(compareBy<Utterance> { it.startMs }.thenBy { it.id })

        return MeetingProjection(
            participants = directory.values.toList(),
            utterances = if (includeHidden) projected else projected.filter { !it.hiddenByUser },
            isRerun = versionId != timeline.original,
            hasTranscriptData = timeline.branches.size > 1 || inputs.raw.isNotEmpty() ||
                edits.any { it.kind == MeetingEditKind.ADD_MANUAL_UTTERANCE },
            undoOperationIds = history.active.filterNot { it in timeline.frozenRoster },
            redoOperationIds = history.redo.filterNot { it in timeline.frozenRoster }
        )
    }

    /** A later roster merge also covers older versions whose turn IDs were not active at merge time. */
    private fun resolveMerges(
        directory: Map<String, MeetingParticipant>,
        operations: List<MeetingEditEvent>
    ): Map<String, MeetingParticipant> {
        val identities = directory.toMutableMap()
        for (operation in operations.asReversed()) {
            val source = operation.participantId
            if (operation.kind == MeetingEditKind.MERGE_PARTICIPANTS && source != null) {
                identities[operation.targetParticipantId]?.let { identities[source] = it }
            }
        }
        return identities
    }

    private fun replayParticipants(
        sessionId: String,
        operations: List<MeetingEditEvent>
    ): LinkedHashMap<String, MeetingParticipant> {
        val participants = linkedMapOf<String, MeetingParticipant>()
        operations.forEach { operation ->
            val id = operation.participantId
            when (operation.kind) {
                MeetingEditKind.ADD_PARTICIPANT, MeetingEditKind.ASSIGN_NEW_PARTICIPANT -> {
                    val name = operation.displayName
                    if (id != null && name != null) {
                        participants[id] = MeetingParticipant(
                            id = id,
                            sessionId = sessionId,
                            displayName = name,
                            profileId = operation.profileId?.let(::SpeakerId)
                        )
                    }
                }
                MeetingEditKind.RENAME_PARTICIPANT -> {
                    val current = id?.let(participants::get)
                    val name = operation.displayName
                    if (current != null && name != null) participants[current.id] = current.copy(displayName = name)
                }
                MeetingEditKind.LINK_PARTICIPANT_PROFILE -> {
                    val current = id?.let(participants::get) ?: return@forEach
                    participants[current.id] = current.copy(profileId = operation.profileId?.let(::SpeakerId))
                }
                MeetingEditKind.REMOVE_PARTICIPANT, MeetingEditKind.MERGE_PARTICIPANTS ->
                    if (id != null) participants.remove(id)
                else -> Unit
            }
        }
        return participants
    }

    private fun replayCorrections(
        operations: List<MeetingEditEvent>,
        participants: Map<String, MeetingParticipant>
    ): Corrections {
        val assigned = linkedMapOf<String, SpeakerLabel>()
        fun assign(ids: List<String>, target: String?) {
            val speaker = target?.let(participants::get)?.let(SpeakerLabel::LocalParticipant) ?: SpeakerLabel.Unassigned
            ids.forEach { assigned[it] = speaker }
        }
        val corrected = linkedMapOf<String, String>()
        val timing = mutableMapOf<String, MeetingEditEvent>()
        val hidden = linkedMapOf<String, Boolean>()
        val manual = mutableListOf<MeetingEditEvent>()
        operations.forEach { operation ->
            when (operation.kind) {
                MeetingEditKind.REASSIGN_SPEAKER, MeetingEditKind.MERGE_PARTICIPANTS ->
                    assign(operation.utteranceIds, operation.targetParticipantId)
                MeetingEditKind.ASSIGN_NEW_PARTICIPANT ->
                    assign(operation.utteranceIds, operation.participantId)
                MeetingEditKind.MOVE_SPEAKER -> operation.applySpeakerMove(assigned)
                MeetingEditKind.SWAP_SPEAKERS -> operation.swap?.applyTo(assigned)
                MeetingEditKind.EDIT_TRANSCRIPT -> applyEdit(operation, corrected)
                MeetingEditKind.RETIME_TRANSCRIPT -> {
                    timing[requireNotNull(operation.utteranceId)] = operation
                    applyEdit(operation, corrected)
                }
                MeetingEditKind.HIDE_UTTERANCE -> applyHide(operation, hidden)
                MeetingEditKind.ADD_MANUAL_UTTERANCE -> manual += operation
                else -> Unit
            }
        }
        return Corrections(assigned, corrected, timing, hidden, manual)
    }

    private fun applyEdit(operation: MeetingEditEvent, corrected: MutableMap<String, String>) {
        val id = operation.utteranceId ?: return
        val text = operation.text ?: return
        corrected[id] = text
    }

    private fun applyHide(operation: MeetingEditEvent, hidden: MutableMap<String, Boolean>) {
        val ids = operation.utteranceId?.let { listOf(it) } ?: operation.utteranceIds
        ids.forEach { hidden[it] = operation.hidden }
    }

    private fun collectInputs(sessionId: String, events: List<SessionEvent>): RawInputs {
        val raw = linkedMapOf<String, Utterance>()
        val legacyNameEvents = mutableListOf<SessionEvent.Named>()
        events.forEach { event ->
            when (event) {
                is SessionEvent.Heard -> if (event.utterance.sessionId == sessionId) {
                    raw[event.utterance.id] = event.utterance
                }
                is SessionEvent.Named -> legacyNameEvents += event
                else -> Unit
            }
        }
        return RawInputs(raw, legacyNameEvents)
    }

    private fun projectLine(
        line: Utterance,
        participants: Map<String, MeetingParticipant>,
        corrections: Corrections
    ): Utterance {
        val label = corrections.assigned[line.id] ?: line.speaker
        val speaker = if (label is SpeakerLabel.LocalParticipant) {
            participants[label.participant.id]?.let(SpeakerLabel::LocalParticipant) ?: SpeakerLabel.Unassigned
        } else label
        val timing = corrections.timing[line.id]
        return line.copy(
            speaker = speaker,
            startMs = timing?.startMs ?: line.startMs,
            endMs = timing?.endMs ?: line.endMs,
            correctedText = corrections.corrected[line.id] ?: line.correctedText,
            hiddenByUser = corrections.hidden[line.id] ?: line.hiddenByUser
        )
    }

    private fun applyLegacyName(line: Utterance, index: LegacyNameIndex): Utterance =
        when (val speaker = line.speaker) {
            is SpeakerLabel.Named -> applyLegacyNamed(line, speaker, index)
            SpeakerLabel.Overlap -> line // An entire activity category cannot be renamed into a person.
            else -> index.byLabel[speaker.storageKey]?.let { renamed(line, it) } ?: line
        }

    private fun applyLegacyNamed(
        line: Utterance,
        speaker: SpeakerLabel.Named,
        index: LegacyNameIndex
    ): Utterance {
        index.byPerson[speaker.person.value]?.let { return renamed(line, it) }
        val label = speaker.legacyStorageKey
        val identities = index.identitiesByLabel[label].orEmpty().filter { it != label }
        if (identities.size > 1) return line
        val rename = index.byLabel[label] ?: return line
        val renamePerson = rename.personId
        if (identities.size == 1 && renamePerson != null && renamePerson != identities.single()) return line
        if (speaker.person.value != label && renamePerson != null && renamePerson != speaker.person.value) return line
        return renamed(line, rename)
    }

    private fun renamed(line: Utterance, rename: SessionEvent.Named): Utterance {
        val name = rename.name ?: return line
        return line.copy(speaker = SpeakerLabel.Named(SpeakerId(rename.personId ?: rename.label), name))
    }

    private fun manualUtterance(
        sessionId: String,
        operation: MeetingEditEvent,
        participants: Map<String, MeetingParticipant>
    ): Utterance? {
        val id = operation.utteranceId ?: return null
        val text = operation.text ?: return null
        val startMs = operation.startMs ?: return null
        val endMs = operation.endMs ?: return null
        val participant = operation.targetParticipantId?.let(participants::get)
        return Utterance(
            id = id,
            sessionId = sessionId,
            stream = Stream.THEM,
            speaker = participant?.let(SpeakerLabel::LocalParticipant) ?: SpeakerLabel.Unassigned,
            text = text,
            cleanupStatus = CleanupStatus.SKIPPED,
            startMs = startMs,
            endMs = endMs,
            source = UtteranceSource.MANUAL
        )
    }

    /** Echo-dropped turns never reach notes, so they are not part of the notes revision either. */
    fun notesTranscript(projection: MeetingProjection): List<Utterance> =
        projection.utterances.filter { it.droppedReason == null }

    /** The names the notes prompt and grammar may use: meeting participants plus identified speakers. */
    fun canonicalParticipantNames(projection: MeetingProjection): List<String> =
        (projection.participants.map { it.displayName } + notesTranscript(projection)
            .mapNotNull { (it.speaker as? SpeakerLabel.Named)?.name })
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()

    fun revision(projection: MeetingProjection): String =
        TranscriptRevision.of(notesTranscript(projection), canonicalParticipantNames(projection))
}
