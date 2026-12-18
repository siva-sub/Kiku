package com.kiku.app.ui.settings

import com.kiku.core.SlotName

/**
 * The reader-facing grouping of the catalogue. Slots are an implementation detail; a reader chooses by goal
 * ("who is speaking", "accurate transcript") and sees one recommended entry per group plus other options.
 */
data class ModelGroup(
    val id: String,
    val title: String,
    val caption: String,
    val slots: List<SlotName>
)

data class ModelChoice(
    val id: String,
    val slot: SlotName,
    val experimental: Boolean,
    val selected: Boolean
)

/** Ids only, so grouping stays pure and unit-testable without Compose or a model pack. */
data class ModelSection(
    val group: ModelGroup,
    val primaryId: String?,
    val otherIds: List<String>
)

object ModelGroups {

    val ordered: List<ModelGroup> = listOf(
        ModelGroup(
            "notes", "Notes & chat",
            "How Kiku writes summaries and answers questions about a meeting. Bigger models write better " +
                "notes but take longer.",
            listOf(SlotName.NOTES)
        ),
        ModelGroup(
            "live", "Live speech",
            "Turns the microphone and the other side into text while the meeting runs.",
            listOf(SlotName.LIVE_ASR)
        ),
        ModelGroup(
            "final", "Accurate transcript",
            "Listens to the whole meeting again after it ends for the final transcript.",
            listOf(SlotName.FINAL_ASR)
        ),
        ModelGroup(
            "speakers", "Who is speaking",
            "The installed local diarization model labels voices after recording, including microphone-only meetings. " +
                "Live labels need a compatible live speech engine. " +
                "Speaker profiles are optional; anonymous labels do not require enrolment.",
            listOf(SlotName.DIARIZATION, SlotName.SPEAKER_EMBEDDING)
        ),
        ModelGroup(
            "cleanup", "Transcript cleanup",
            "Basic punctuation and capitalization run on completed lines. The optional model can refine " +
                "formatting, but cannot change recognized words. The raw transcript stays available.",
            listOf(SlotName.DICTATION)
        ),
        ModelGroup(
            "essentials", "Small essentials",
            "Voice activity and search. Usually left on the recommended entry.",
            listOf(SlotName.VAD, SlotName.EMBEDDING, SlotName.MULTILINGUAL_ASR)
        )
    )

    /** One recommended entry per group, alternatives behind an "Other options" disclosure. */
    fun sections(choices: List<ModelChoice>): List<ModelSection> {
        val bySlot = choices.groupBy { it.slot }
        return ordered.mapNotNull { group ->
            val rows = group.slots.flatMap { bySlot[it].orEmpty() }
            if (rows.isEmpty()) return@mapNotNull null
            val selected = rows.firstOrNull { it.selected }
            val safeDefault = rows.firstOrNull { !it.experimental }
            val primary = selected ?: safeDefault ?: rows.first()
            ModelSection(
                group = group,
                primaryId = primary.id,
                otherIds = rows.filterNot { it.id == primary.id }
                    .sortedWith(compareBy({ it.experimental }, { it.id }))
                    .map { it.id }
            )
        }
    }

    /** One short line under a model's name; the pack description carries the detail. */
    fun note(id: String, experimental: Boolean, selected: Boolean): String = when {
        selected -> "In use"
        experimental -> "Experimental"
        id.startsWith("notes-qwen") -> "Recommended balance"
        id.startsWith("notes-") -> "Best quality, slower"
        id.startsWith("final-parakeet-ultra") -> "Experimental accuracy"
        id.startsWith("final-parakeet") -> "Recommended accuracy"
        id.startsWith("cleanup") || id.startsWith("dictation") -> "Optional"
        id.startsWith("diarization") -> "Recommended voice separation"
        id.startsWith("speaker-embedding") -> "Names after enrolment"
        else -> "Alternative"
    }
}
