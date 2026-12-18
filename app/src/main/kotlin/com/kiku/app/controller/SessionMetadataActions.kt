package com.kiku.app.controller

import com.kiku.pipeline.session.updateMetadata

/** Flush reader text before changing the filename and refresh only the document still on screen. */
internal fun AppEnvironment.updateSessionMetadata(
    id: String,
    title: String,
    tags: List<String>,
    sessions: SessionActions
) = work("update-session-metadata") {
    sessions.flushMyNotes(id)
    check(store.updateMetadata(id, title, tags) != null) { "This meeting no longer exists" }
    sessions.reloadIfOpen(id)
    sessions.refresh()
}
