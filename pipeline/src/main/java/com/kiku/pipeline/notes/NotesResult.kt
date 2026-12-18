package com.kiku.pipeline.notes

import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.MeetingNotes
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion

/** ADR-0010's chain outcome. Transcript-only is a real, complete outcome, never a set of fabricated notes. */
sealed interface NotesOutcome {
    data class Generated(val engineId: String) : NotesOutcome
    data class TranscriptOnly(val reason: String) : NotesOutcome
    data object Cancelled : NotesOutcome
}

data class NotesAttempt(
    val engineId: String,
    val chunks: Int,
    val success: Boolean,
    val reason: String? = null,
    val failure: NotesFailure? = null
)

data class NotesStats(
    val totalChunks: Int,
    val completedChunks: Int,
    val modelCalls: Int,
    val tokensGenerated: Int,
    val durationMs: Long,
    val attempts: List<NotesAttempt>
)

data class NotesProgress(
    val totalChunks: Int,
    val completedChunks: Int,
    val engineId: String
)

/** Only the successful rung contributes labels. Repeated subjects rank first, then first mention. */
data class NotesMetadata(val title: String? = null, val tags: List<String> = emptyList()) {
    internal companion object {
        const val MAX_TAGS = 4

        fun merge(chunks: List<NotesMetadata>): NotesMetadata {
            fun ranked(labels: List<String>) = labels.groupBy { it.lowercase() }.values
                .sortedByDescending { it.size }.map { it.first() }
            return NotesMetadata(
                ranked(chunks.mapNotNull { it.title }).firstOrNull(),
                ranked(chunks.flatMap { it.tags }).take(MAX_TAGS)
            )
        }
    }
}

/**
 * Everything the notes screen and the meeting writer need from one generation run (ADR-0010/0027).
 *
 * [myNotes] is the reader's layer, returned byte-for-byte; [version] is the persisted, cited generation; and
 * [meetingNotes]/[actionItems] are the mapping onto `openoats/v1`'s required sections. Persistence belongs to
 * the caller, so this module never writes a file.
 */
data class NotesResult(
    val outcome: NotesOutcome,
    val version: NoteVersion?,
    val sections: List<NoteSectionResult>,
    val myNotes: String,
    val markdown: String,
    val stats: NotesStats,
    val actionItems: List<ActionItem> = emptyList(),
    val meetingNotes: MeetingNotes? = null,
    val metadata: NotesMetadata = NotesMetadata()
) {
    val engine: String
        get() = when (val result = outcome) {
            is NotesOutcome.Generated -> result.engineId
            is NotesOutcome.TranscriptOnly -> "transcript-only"
            NotesOutcome.Cancelled -> "cancelled"
        }
}

/**
 * Preserves bullets the reader edited (ADR-0027). Regeneration may replace model text, but never the reader's
 * words: an edited bullet with the same text is kept, and an edited bullet the model dropped is re-attached to
 * the first section of its kind rather than silently deleted.
 */
object NoteVersionMerger {

    /** An edited action owns its original metadata, even when the model proposes the same task again. */
    internal fun mergeActions(
        previous: NoteVersion?,
        stored: List<ActionItem>,
        fresh: List<ActionItem>
    ): List<ActionItem> {
        val edited = previous?.bullets.orEmpty().filter { it.edited && it.kind == BulletKind.ACTION }
            .map { normalise(it.text) }.toSet()
        val preserved = (previous?.actionItems.orEmpty() + stored).filter { normalise(it.task) in edited }
            .distinctBy { normalise(it.task) }
        return fresh.filterNot { normalise(it.task) in edited }.distinct() + preserved
    }

    fun merge(previous: NoteVersion?, fresh: NoteVersion): NoteVersion {
        if (previous == null) return fresh
        val remaining = previous.bullets.filter { it.edited }.toMutableList()
        if (remaining.isEmpty()) return fresh
        val merged = fresh.bullets.map { bullet ->
            val match = remaining.indexOfFirst { sameText(it, bullet) }
            if (match >= 0) remaining.removeAt(match) else bullet
        }
        return fresh.copy(bullets = merged + remaining)
    }

    fun mergeSections(previous: NoteVersion?, fresh: List<NoteSectionResult>): List<NoteSectionResult> {
        val edited = previous?.bullets?.filter { it.edited }.orEmpty()
        if (edited.isEmpty()) return fresh
        val remaining = edited.toMutableList()
        val sections = fresh.map { section ->
            section.copy(bullets = section.bullets.map { bullet ->
                val match = remaining.indexOfFirst { sameText(it, bullet) }
                if (match < 0) bullet else remaining.removeAt(match)
            })
        }.toMutableList()
        // Match all sections before placing leftovers: Incident has several FACT sections.
        for ((kind, missing) in remaining.groupBy { it.kind }) {
            val index = sections.indexOfFirst { it.kind == kind }
            if (index >= 0) {
                val section = sections[index]
                sections[index] = section.copy(bullets = section.bullets + missing)
            } else {
                val heading = NoteTemplates.all.flatMap { it.sections }.firstOrNull { it.kind == kind }?.heading
                sections += NoteSectionResult(heading ?: "Edited notes", kind, missing)
            }
        }
        return sections
    }

    private fun sameText(first: com.kiku.core.NoteBullet, second: com.kiku.core.NoteBullet): Boolean =
        first.kind == second.kind && normalise(first.text) == normalise(second.text)

    private fun normalise(text: String): String =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.joinToString(" ")
}
