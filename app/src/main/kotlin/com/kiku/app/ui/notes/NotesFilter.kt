package com.kiku.app.ui.notes

import com.kiku.pipeline.session.SessionSummary

internal enum class NotesFilter(val label: String) {
    ALL("All"), MINE("My notes"), SUMMARIES("Summaries");

    fun includes(session: SessionSummary): Boolean = when (this) {
        ALL -> true
        MINE -> session.hasMyNotes
        SUMMARIES -> session.hasNotes
    }
}
