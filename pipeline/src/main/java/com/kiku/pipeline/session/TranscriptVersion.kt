package com.kiku.pipeline.session

/** One restorable transcript, including the reader’s latest corrections to that version. */
data class TranscriptVersion(
    val id: String,
    val model: String,
    val createdAtMs: Long,
    val lineCount: Int,
    val preview: String,
    val current: Boolean
)
