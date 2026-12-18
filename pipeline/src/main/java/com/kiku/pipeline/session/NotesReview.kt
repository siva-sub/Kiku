package com.kiku.pipeline.session

import com.kiku.core.NoteVersion

/**
 * Compares the selected note version's source digest with the current notes input. A mismatch is shown as a
 * visible markdown section, because private `x_kiku_*` metadata may be stripped by a public export reader.
 */
internal object NotesReview {
    const val SECTION = "Notes Review"

    private const val MESSAGE =
        "The transcript or participant names changed after these notes were generated. The notes and their " +
            "owners were kept as written; review them and regenerate only when you choose."

    fun isStale(version: NoteVersion?, projection: MeetingProjection): Boolean {
        if (version == null) return false
        val stored = version.transcriptRevision ?: return projection.isRerun || projection.undoOperationIds.isNotEmpty()
        return stored != MeetingProjector.revision(projection)
    }

    fun sync(content: String, stale: Boolean): String =
        if (stale) MeetingPatch.section(content, SECTION, MESSAGE)
        else MeetingPatch.removeSection(content, SECTION)
}
