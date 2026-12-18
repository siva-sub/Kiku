package com.kiku.app.controller

/** A lifecycle boundary, separate from the UI action contract so test controllers need not own disk writes. */
interface PendingEditsFlusher {
    fun flushPendingEdits()
}
