package com.kiku.pipeline.session

import com.kiku.core.MeetingParticipant
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.TranscriptRevision
import java.util.UUID

/**
 * The only writer of meeting corrections. Every mutation is one append-only JSONL operation; the meeting
 * file is then rebuilt from the projection, so raw Heard records and their timestamps are never edited
 * (ADR-0028).
 */
class MeetingEditor(private val store: SessionStore) {

    fun participants(sessionId: String): List<MeetingParticipant> = synchronized(store) {
        projection(sessionId).participants
    }

    /** The exact notes input plus its digest, read atomically with the session store. */
    fun snapshot(sessionId: String): MeetingTranscriptSnapshot = synchronized(store) {
        check(store.isActive(sessionId)) { "Notes require an active meeting" }
        val visible = visibleProjection(sessionId)
        val transcript = MeetingProjector.notesTranscript(visible)
        val participants = MeetingProjector.canonicalParticipantNames(visible)
        MeetingTranscriptSnapshot(transcript, participants, TranscriptRevision.of(transcript, participants))
    }

    fun revision(sessionId: String): String = snapshot(sessionId).revision

    /** True when the selected note version was generated from a different transcript or roster. */
    fun notesNeedReview(sessionId: String): Boolean = synchronized(store) {
        val file = store.fileFor(sessionId) ?: return@synchronized false
        val parsed = runCatching { MeetingFile.parse(file.readText()) }.getOrNull() ?: return@synchronized false
        val version = NoteStateCodec.decode(parsed.frontmatter["x_kiku_note_versions"]).current
        NotesReview.isStale(version, visibleProjection(sessionId))
    }

    fun addParticipant(sessionId: String, name: String, profileId: SpeakerId? = null): MeetingParticipant =
        synchronized(store) {
            requireMeeting(sessionId)
            val clean = name.trim()
            val participant = MeetingParticipant(
                id = "participant-${UUID.randomUUID()}",
                sessionId = sessionId,
                displayName = clean,
                profileId = profileId
            )
            requireUnique(projection(sessionId).participants, clean)
            check(store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.ADD_PARTICIPANT,
                participantId = participant.id, displayName = participant.displayName,
                profileId = profileId?.value))) { "could not save the participant" }
            project(sessionId)
            participant
        }

    fun renameParticipant(sessionId: String, participantId: String, name: String): Boolean =
        synchronized(store) {
            requireMeeting(sessionId)
            val current = projection(sessionId)
            val participant = current.participants.firstOrNull { it.id == participantId }
                ?: return@synchronized false
            val clean = name.trim()
            MeetingParticipant(participant.id, participant.sessionId, clean, participant.profileId)
            if (clean == participant.displayName) return@synchronized true
            requireUnique(current.participants, clean, excluding = participantId)
            if (!store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.RENAME_PARTICIPANT,
                    participantId = participantId, displayName = clean))) return@synchronized false
            project(sessionId)
            true
        }

    fun removeParticipant(sessionId: String, participantId: String): Boolean = synchronized(store) {
        requireMeeting(sessionId)
        val current = projection(sessionId)
        if (current.participants.none { it.id == participantId }) return@synchronized false
        if (!store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.REMOVE_PARTICIPANT,
                participantId = participantId))) return@synchronized false
        project(sessionId)
        true
    }

    fun reassignSpeaker(
        sessionId: String,
        scope: SpeakerCorrectionScope,
        participantId: String?
    ): Boolean = synchronized(store) {
        requireMeeting(sessionId)
        val current = projection(sessionId)
        if (participantId != null && current.participants.none { it.id == participantId }) {
            return@synchronized false
        }
        val ids = current.scopeIds(scope)
        if (ids.isEmpty()) return@synchronized false
        val scopeKey = (scope as? SpeakerCorrectionScope.Speaker)?.storageKey
        if (!store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.REASSIGN_SPEAKER,
                scopeKey = scopeKey, utteranceIds = ids,
                targetParticipantId = participantId))) return@synchronized false
        project(sessionId)
        true
    }

    /** Exchange two current speakers on visible turns of this meeting as one undoable operation. */
    fun swapSpeakers(sessionId: String, firstKey: String, secondKey: String): Boolean = editVisible(sessionId) {
        MeetingSpeakerSwap.capture(it.utterances, firstKey, secondKey)?.let { swap ->
            MeetingEditEvent.operation(sessionId, MeetingEditKind.SWAP_SPEAKERS, swap = swap)
        }
    }

    /** Move one raw voice to another speaker, or clear its label with a null target. */
    fun moveSpeaker(sessionId: String, sourceKey: String, targetKey: String?): Boolean = editVisible(sessionId) {
        it.captureSpeakerMove(sessionId, sourceKey, targetKey)
    }

    private fun editVisible(id: String, capture: (MeetingProjection) -> MeetingEditEvent?) = synchronized(store) {
        if (store.isTrashed(id) || store.fileFor(id) == null) return@synchronized false
        val edit = capture(visibleProjection(id)) ?: return@synchronized false
        if (!store.append(edit)) return@synchronized false
        project(id)
        true
    }

    fun mergeParticipants(
        sessionId: String,
        sourceParticipantId: String,
        targetParticipantId: String
    ): Boolean = synchronized(store) {
        requireMeeting(sessionId)
        if (sourceParticipantId == targetParticipantId) return@synchronized false
        val current = projection(sessionId)
        if (current.participants.none { it.id == sourceParticipantId } ||
            current.participants.none { it.id == targetParticipantId }) {
            return@synchronized false
        }
        val ids = current.utterances.filter { line ->
            (line.speaker as? SpeakerLabel.LocalParticipant)?.participant?.id == sourceParticipantId
        }.map { it.id }
        if (!store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.MERGE_PARTICIPANTS,
                participantId = sourceParticipantId, targetParticipantId = targetParticipantId,
                utteranceIds = ids.sorted()))) return@synchronized false
        project(sessionId)
        true
    }

    /** Changes only this meeting's association with an opaque profile id; null unlinks it. */
    fun linkParticipantProfile(
        sessionId: String,
        participantId: String,
        profileId: SpeakerId?
    ): Boolean = synchronized(store) {
        requireMeeting(sessionId)
        val participant = projection(sessionId).participants.firstOrNull { it.id == participantId }
            ?: return@synchronized false
        if (participant.profileId == profileId) return@synchronized true
        if (!store.append(MeetingEditEvent.operation(sessionId,
                MeetingEditKind.LINK_PARTICIPANT_PROFILE, participantId = participantId,
                profileId = profileId?.value))) return@synchronized false
        project(sessionId)
        true
    }

    fun assignNewParticipant(
        sessionId: String,
        name: String,
        scope: SpeakerCorrectionScope,
        profileId: SpeakerId? = null
    ): MeetingParticipant = synchronized(store) {
        requireMeeting(sessionId)
        val clean = name.trim()
        val participant = MeetingParticipant(
            id = "participant-${UUID.randomUUID()}",
            sessionId = sessionId,
            displayName = clean,
            profileId = profileId
        )
        val current = projection(sessionId)
        requireUnique(current.participants, clean)
        val ids = current.scopeIds(scope)
        require(ids.isNotEmpty()) { "the selected turns must be visible in this meeting" }
        val scopeKey = (scope as? SpeakerCorrectionScope.Speaker)?.storageKey
        check(store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.ASSIGN_NEW_PARTICIPANT,
            participantId = participant.id, displayName = participant.displayName,
            profileId = profileId?.value, scopeKey = scopeKey,
            utteranceIds = ids))) { "could not save the participant assignment" }
        project(sessionId)
        participant
    }

    fun editTranscript(sessionId: String, utteranceId: String, text: String): Boolean =
        editTurn(sessionId, utteranceId) { line ->
            val clean = text.trim()
            require(clean.isNotEmpty()) { "a transcript correction cannot be blank" }
            if (line.correctedText == clean) return@editTurn null
            MeetingEditEvent.operation(sessionId, MeetingEditKind.EDIT_TRANSCRIPT, utteranceId = line.id, text = clean)
        }

    fun hideUtterance(sessionId: String, utteranceId: String, hidden: Boolean = true): Boolean =
        editTurn(sessionId, utteranceId) { it.visibilityEdit(hidden) }

    /** Hide exactly these visible turns as one undoable edit, or none if any selection is stale. */
    fun hideUtterances(sessionId: String, ids: Set<String>): Boolean =
        editVisible(sessionId) { it.hideSelection(sessionId, ids) }

    /** A single undo restores both fields; a timing-only edit never pins the ASR wording. */
    fun retimeTranscript(
        sessionId: String, utteranceId: String, startMs: Long, endMs: Long, corrected: String? = null
    ): Boolean = editTurn(sessionId, utteranceId) { line ->
        if (line.hiddenByUser || line.droppedReason != null) return false
        store.requireTurnRange(sessionId, startMs, endMs)
        line.timingEdit(startMs, endMs, corrected)
    }

    private inline fun editTurn(id: String, turnId: String, change: (Utterance) -> MeetingEditEvent?): Boolean =
        synchronized(store) {
            requireMeeting(id)
            val line = projection(id).utterances.firstOrNull { it.id == turnId } ?: return@synchronized false
            val edit = change(line) ?: return@synchronized true
            if (!store.append(edit)) return@synchronized false
            project(id)
            true
        }

    fun appendManualUtterance(
        sessionId: String,
        text: String,
        startMs: Long,
        endMs: Long,
        participantId: String? = null
    ): Utterance = synchronized(store) {
        requireMeeting(sessionId)
        val clean = text.trim()
        require(clean.isNotEmpty()) { "a manual utterance cannot be blank" }
        store.requireTurnRange(sessionId, startMs, endMs)
        val current = projection(sessionId)
        if (participantId != null) {
            require(current.participants.any { it.id == participantId }) {
                "the participant does not belong to this meeting"
            }
        }
        val id = "$sessionId-manual-${UUID.randomUUID()}"
        check(store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.ADD_MANUAL_UTTERANCE,
            utteranceId = id, text = clean, startMs = startMs, endMs = endMs,
            targetParticipantId = participantId))) { "could not save the manual utterance" }
        project(sessionId)
        projection(sessionId).utterances.firstOrNull { it.id == id }
            ?: error("the manual utterance did not project")
    }

    fun undo(sessionId: String): Boolean = synchronized(store) {
        requireMeeting(sessionId)
        val target = projection(sessionId).undoOperationIds.lastOrNull() ?: return@synchronized false
        if (!store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.UNDO, targetOpId = target))) {
            return@synchronized false
        }
        project(sessionId)
        true
    }

    fun redo(sessionId: String): Boolean = synchronized(store) {
        requireMeeting(sessionId)
        val target = projection(sessionId).redoOperationIds.lastOrNull() ?: return@synchronized false
        if (!store.append(MeetingEditEvent.operation(sessionId, MeetingEditKind.REDO, targetOpId = target))) {
            return@synchronized false
        }
        project(sessionId)
        true
    }

    fun canUndo(sessionId: String): Boolean = synchronized(store) { projection(sessionId).canUndo }

    fun canRedo(sessionId: String): Boolean = synchronized(store) { projection(sessionId).canRedo }

    private fun projection(sessionId: String): MeetingProjection =
        MeetingProjector.build(sessionId, store.events(sessionId), includeHidden = true)

    private fun visibleProjection(sessionId: String): MeetingProjection =
        MeetingProjector.build(sessionId, store.events(sessionId), includeHidden = false)

    private fun project(sessionId: String) {
        val current = projection(sessionId)
        store.rewriteProjection(sessionId, current.participants.map { it.displayName })
    }

    private fun requireMeeting(sessionId: String) {
        require(store.fileFor(sessionId) != null || store.events(sessionId).isNotEmpty()) {
            "meeting does not exist"
        }
    }

    private fun requireUnique(
        participants: List<MeetingParticipant>, name: String, excluding: String? = null
    ) {
        val key = name.trim().lowercase()
        require(participants.none { it.id != excluding && it.displayName.trim().lowercase() == key }) {
            "the participant name '$name' is already used in this meeting"
        }
    }
}
