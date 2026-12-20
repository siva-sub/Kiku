package com.kiku.app.controller

import com.kiku.core.DerivedTitle
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.TitleSource
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.SessionTrash
import java.util.UUID

/** Reader-owned meeting edits, never mutations of the global voiceprint/profile store. */
internal class MeetingCrudActions(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val onVisibilityChange: (hiddenId: String?) -> Unit = {}
) {
    private val editor = MeetingEditor(env.store)
    private val trash = SessionTrash(env.store)

    fun restoreTranscript(id: String, version: String) = env.work("restore-transcript") {
        check(!RuntimeBudget.anyCaptureActive(env) && env.snapshot.value.notesProgress == null) {
            "Finish the active job before restoring a version"
        }
        sessions.flushMyNotes(id)
        com.kiku.pipeline.session.TranscriptHistory(env.store).restore(id, version)
        sessions.reloadIfOpen(id)
        sessions.refresh()
        env.update { it.copy(status = "Transcript restored · other versions kept") }
    }

    fun create(title: String) = env.work("create-meeting") {
        val clean = title.trim().ifBlank { "Meeting" }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val meta = SessionMeta(id, now, now, title = DerivedTitle(clean, TitleSource.USER), phase = SessionPhase.DONE)
        env.store.writeMeeting(meta, clean, null, emptyList())
        sessions.refresh(); sessions.load(id)
    }

    fun addParticipant(id: String, name: String, profileId: String?) = mutate(id, "add-participant") {
        editor.addParticipant(id, name, profile(profileId))
    }

    fun renameParticipant(id: String, participantId: String, name: String) = mutate(id, "rename-participant") {
        check(editor.renameParticipant(id, participantId, name)) { "That participant is no longer in this meeting" }
    }

    fun removeParticipant(id: String, participantId: String) = mutate(id, "remove-participant") {
        check(editor.removeParticipant(id, participantId)) { "That participant is no longer in this meeting" }
    }

    fun swap(id: String, first: String, second: String) = mutate(id, "swap-speakers") {
        check(editor.swapSpeakers(id, first, second)) { "Choose two different speakers in this meeting" }
    }

    fun moveSpeaker(id: String, sourceKey: String, targetKey: String?) = mutate(id, "move-speaker") {
        check(editor.moveSpeaker(id, sourceKey, targetKey)) { "The speaker list changed. Choose the voices again." }
    }

    fun reassign(id: String, scope: SpeakerCorrectionScope, participantId: String?) = mutate(id, "reassign-speaker") {
        check(editor.reassignSpeaker(id, scope, participantId)) { "The selected turns or participant no longer exist" }
    }

    fun merge(id: String, sourceId: String, targetId: String) = mutate(id, "merge-meeting-participants") {
        check(editor.mergeParticipants(id, sourceId, targetId)) { "Choose two different participants in this meeting" }
    }

    fun assignNew(id: String, name: String, scope: SpeakerCorrectionScope, profileId: String?) =
        mutate(id, "assign-new-participant") { editor.assignNewParticipant(id, name, scope, profile(profileId)) }

    fun linkProfile(id: String, participantId: String, profileId: String?) = mutate(id, "link-participant-profile") {
        check(editor.linkParticipantProfile(id, participantId, profile(profileId))) {
            "That participant is no longer in this meeting"
        }
    }

    fun renameLegacySpeaker(id: String, key: String, name: String) = mutate(id, "rename-speaker") {
        val participants = editor.participants(id)
        val existing = participants.firstOrNull { SpeakerLabel.LocalParticipant(it).storageKey == key }
        if (existing != null) {
            check(editor.renameParticipant(id, existing.id, name))
        } else {
            val target = participants.firstOrNull { it.displayName.equals(name.trim(), ignoreCase = true) }
            if (target == null) editor.assignNewParticipant(id, name, SpeakerCorrectionScope.Speaker(key))
            else check(editor.reassignSpeaker(id, SpeakerCorrectionScope.Speaker(key), target.id))
        }
    }

    fun addTurn(id: String, text: String, startMs: Long, endMs: Long, participantId: String?) =
        mutate(id, "add-transcript-turn") { editor.appendManualUtterance(id, text, startMs, endMs, participantId) }

    fun editTurn(id: String, utteranceId: String, text: String) = mutate(id, "edit-transcript-turn") {
        check(editor.editTranscript(id, utteranceId, text)) { "That transcript turn no longer exists" }
    }

    fun retimeTurn(id: String, utteranceId: String, startMs: Long, endMs: Long, corrected: String?) =
        mutate(id, "retime-transcript-turn") {
            check(editor.retimeTranscript(id, utteranceId, startMs, endMs, corrected)) {
                "That transcript turn no longer exists"
            }
        }

    fun removeTurns(id: String, ids: Set<String>) = mutate(id, "remove-transcript-turns") {
        check(editor.hideUtterances(id, ids)) { "The selected turns are no longer available. Select them again." }
    }

    fun undo(id: String) = mutate(id, "undo-meeting-edit") { check(editor.undo(id)) { "Nothing to undo" } }
    fun redo(id: String) = mutate(id, "redo-meeting-edit") { check(editor.redo(id)) { "Nothing to redo" } }

    fun archive(id: String) = hide(id, trashed = false)
    fun moveToTrash(id: String) = hide(id, trashed = true)

    private fun hide(id: String, trashed: Boolean) = env.work(if (trashed) "trash-meeting" else "archive-meeting") {
        sessions.flushMyNotes(id)
        synchronized(env.store) {
            check(env.snapshot.value.liveSessionId != id) { "Finish this recording or import before moving it" }
            val status = if (trashed) {
                check(trash.move(id)) { "The complete meeting could not be moved; its journal remains recoverable" }
                "Meeting moved to Trash; it can be restored"
            } else {
                check(env.store.archive(id)) { "This meeting could not be archived" }
                "Meeting archived"
            }
            env.snapshot.value.voiceHints.filter { it.sessionId == id }.forEach {
                env.voiceOffers.take(it, emptyList())
            }
            env.update { it.hideMeeting(id, trashed).copy(status = status) }
        }
        onVisibilityChange(id)
        sessions.refresh()
    }

    fun unarchive(id: String) = env.work("unarchive-meeting") {
        sessions.flushMyNotes(id)
        check(env.store.unarchive(id)) { "This meeting could not be unarchived" }
        onVisibilityChange(null)
        sessions.refresh()
        env.update { it.copy(status = "Meeting unarchived") }
    }

    fun restore(id: String) = env.work("restore-meeting") {
        check(trash.restore(id)) { "The meeting could not be restored without overwriting existing data" }
        onVisibilityChange(null)
        sessions.refresh().join(); sessions.load(id)
        env.update { it.copy(status = "Meeting restored, including audio and correction history") }
    }

    fun deletePermanently(id: String) = env.work("delete-trashed-meeting") {
        check(trash.deletePermanently(id)) { "Only a complete trashed meeting can be permanently deleted" }
        sessions.discardMyNotes(id)
        onVisibilityChange(id)
        sessions.refresh()
        env.update { it.copy(status = "Trashed meeting deleted permanently; saved speakers are unchanged") }
    }

    private fun profile(id: String?): SpeakerId? = id?.let { raw ->
        env.voices.load(SpeakerId(raw))?.profile?.id ?: error("That saved speaker no longer exists")
    }

    private fun mutate(id: String, action: String, operation: () -> Unit) = env.work(action) {
        sessions.flushMyNotes(id)
        operation()
        val transcript = env.store.transcript(id)
        env.update { current -> if (current.liveSessionId == id) current.copy(transcript = transcript) else current }
        sessions.reloadIfOpen(id)
        sessions.refresh()
        env.update { it.copy(status = if (it.aiEnabled && editor.notesNeedReview(id)) {
            "Meeting corrected · existing notes need review"
        } else "Meeting corrected · Undo is available") }
    }
}

/** Drop retained capture and navigation references at the same time as the row, before the next refresh. */
internal fun AppSnapshot.hideMeeting(id: String, trashed: Boolean): AppSnapshot {
    val retained = transcript.any { it.sessionId == id }
    val clearAnswers = retained || liveSessionId == null && document?.id == id
    val summary = sessions.firstOrNull { it.sessionId == id }
    val archived = when {
        trashed -> archivedMeetings.filterNot { it.sessionId == id }
        summary == null -> archivedMeetings
        else -> (archivedMeetings + summary).sortedByDescending { it.startedAtMs }
    }
    return copy(
        sessions = sessions.filterNot { it.sessionId == id },
        archivedMeetings = archived,
        recoverySessionIds = recoverySessionIds - id,
        document = document?.takeUnless { trashed && it.id == id },
        transcript = if (retained) transcript.filterNot { it.sessionId == id } else transcript,
        voiceHints = voiceHints.filterNot { it.sessionId == id },
        suggestions = if (clearAnswers) emptyList() else suggestions,
        queryMessage = queryMessage.takeUnless { clearAnswers },
        navigation = navigation?.takeUnless { it.sessionId == id },
        audioSeek = audioSeek?.takeUnless { it.sessionId == id },
        pendingExport = pendingExport?.takeUnless { trashed && it.sessionId == id }
    )
}
