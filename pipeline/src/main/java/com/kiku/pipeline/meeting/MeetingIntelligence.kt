package com.kiku.pipeline.meeting

import com.kiku.core.DerivedTitle
import com.kiku.core.NoteVersion
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.NoteTemplate
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesProgress
import com.kiku.pipeline.notes.NotesResult

/** Stage 3's result: a title that costs no model call and the cited notes themselves. */
data class MeetingIntelligenceResult(
    val templateId: String,
    val title: DerivedTitle,
    val notes: NotesResult
)

/**
 * Stage 3 composition (ADR-0010/0016/0027).
 *
 * It derives the title and runs the notes chain; it does not write the meeting file or touch the session store.
 * That boundary belongs to the caller, which can persist [NotesResult.version] and render `openoats/v1` with its
 * existing writer.
 */
class MeetingIntelligence(private val notes: NotesGenerator) {

    suspend fun generate(
        transcript: List<Utterance>,
        templateId: String = NoteTemplates.generic.id,
        myNotes: String = "",
        participants: List<String> = emptyList(),
        calendarTitle: String? = null,
        currentTopic: String? = null,
        manualTitle: String? = null,
        previous: NoteVersion? = null,
        onProgress: (NotesProgress) -> Unit = {},
        shouldCancel: () -> Boolean = { false }
    ): MeetingIntelligenceResult {
        val template: NoteTemplate = NoteTemplates.byId(templateId) ?: NoteTemplates.generic
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(
                manualTitle = manualTitle,
                calendarTitle = calendarTitle,
                currentTopic = currentTopic,
                transcriptTopic = TitleTopicExtractor.from(transcript, exclude = participants.toSet()),
                participants = participants
            )
        )
        val result = notes.generate(
            transcript = transcript,
            template = template,
            myNotes = myNotes,
            participants = participants,
            previous = previous,
            onProgress = onProgress,
            shouldCancel = shouldCancel
        )
        return MeetingIntelligenceResult(template.id, title, result)
    }
}
