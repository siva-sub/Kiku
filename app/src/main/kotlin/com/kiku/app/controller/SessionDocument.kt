package com.kiku.app.controller

import com.kiku.core.MeetingParticipant
import com.kiku.core.NoteVersion
import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import java.io.File

data class SessionDocument(
    val id: String,
    val title: String,
    val transcript: List<Utterance>,
    val audioFile: File?,
    val myNotes: String = "",
    val versions: List<NoteVersion> = emptyList(),
    val selectedVersion: Int = 0,
    val markdown: String = "",
    val titleSource: String = "fallback",
    val participants: List<MeetingParticipant> = emptyList(),
    /** Distinct diarized voices actually present in the saved transcript (clusters are already normalized). */
    val detectedSpeakers: List<SpeakerLabel> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val notesNeedReview: Boolean = false,
    val hiddenUtteranceIds: Set<String> = emptySet(),
    val tags: List<String> = emptyList(),
    val transcriptVersions: List<com.kiku.pipeline.session.TranscriptVersion> = emptyList(),
    val dualRecording: Boolean = false
)
