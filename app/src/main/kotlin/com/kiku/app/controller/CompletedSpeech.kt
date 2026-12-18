package com.kiku.app.controller

import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.TitleSource
import com.kiku.pipeline.meeting.TitleDeriver
import com.kiku.pipeline.meeting.TitleTopicExtractor
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore

/** Save a usable local title and visible transcript before any optional, consent-gated notes call. */
internal class CompletedSpeech(private val store: SessionStore, private val original: SessionMeta, state: AppSnapshot) {
    val imported = state.importingAudio
    private val useLiveTopic = !imported && state.aiEnabled
    val transcript = store.transcript(original.id)
    val end = original.endedAtMs ?: original.startedAtMs + (transcript.maxOfOrNull { it.endMs } ?: 0L)
    val visible = transcript.filter { !it.hiddenByUser && it.droppedReason == null && it.displayText.isNotBlank() }

    fun save(finalModel: String?, calendarTitle: String?, liveTopic: () -> String?): SessionMeta {
        val names = visible.mapNotNull { line -> when (val speaker = line.speaker) {
            is SpeakerLabel.Named -> speaker.name
            is SpeakerLabel.LocalParticipant -> speaker.participant.displayName
            else -> null
        } }.distinct()
        val title = TitleDeriver.derive(TitleDeriver.Inputs(
            manualTitle = original.title?.takeIf { it.source == TitleSource.USER }?.text,
            calendarTitle = original.title?.takeIf { it.source == TitleSource.CALENDAR }?.text
                ?: calendarTitle.takeUnless { imported },
            currentTopic = if (useLiveTopic) liveTopic() else null,
            transcriptTopic = TitleTopicExtractor.from(visible, exclude = names.toSet()),
            participants = names
        ))
        val meta = original.copy(endedAtMs = end, phase = SessionPhase.DONE, title = title,
            finalModelId = finalModel, participants = visible.filter { it.speaker != SpeakerLabel.Overlap }
                .map { it.speaker.display }.distinct())
        store.writeMeeting(meta, title.text, null, transcript)
        return meta
    }

    /** Import approval covers transcription only. Check AI permission again after the file is durable. */
    fun shouldGenerateNotes(state: AppSnapshot, notes: NotesStore): Boolean =
        !imported && state.aiEnabled && state.notesProgress == null && visible.isNotEmpty() &&
            notes.read(original.id).current == null
}
