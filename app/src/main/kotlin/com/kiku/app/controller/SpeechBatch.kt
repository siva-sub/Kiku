package com.kiku.app.controller

import com.kiku.pipeline.asr.LiveSegment

/** The worker returns all siblings together. Persist each row, publish the grouped result on the last. */
internal suspend fun List<LiveSegment>.publishSpeech(commit: suspend (LiveSegment, Boolean) -> Unit) {
    if (isEmpty()) return
    if (size == 1) return commit(first(), true)
    val last = mutableMapOf<String, Int>()
    forEachIndexed { index, segment -> last[segment.span.id.speechSpanKey()] = index }
    forEachIndexed { index, segment -> commit(segment, last[segment.span.id.speechSpanKey()] == index) }
}
