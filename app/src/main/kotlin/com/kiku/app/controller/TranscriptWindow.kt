package com.kiku.app.controller

import com.kiku.core.Utterance
import com.kiku.pipeline.query.TranscriptAccess
import java.util.concurrent.ConcurrentHashMap

/**
 * The transcript window a live query is allowed to read. It is fed from finished utterances only and bounded by
 * the caller's `recent(limit)`; a query never scans the session store from the capture thread.
 */
internal class TranscriptWindow {
    private val byId = ConcurrentHashMap<String, Utterance>()

    fun clear() = byId.clear()

    fun put(utterance: Utterance) {
        byId[utterance.id] = utterance
    }

    fun putAll(utterances: List<Utterance>) {
        utterances.forEach(::put)
    }

    /** Context stops at the actionable turn, even when consent allowed later speech to arrive. */
    fun through(turn: Utterance, limit: Int): List<String> {
        if (limit <= 0) return emptyList()
        return byId.values.asSequence().filter {
            it.sessionId == turn.sessionId && it.id != turn.id && it.startMs <= turn.startMs &&
                it.droppedReason == null && !it.hiddenByUser
        }.sortedBy { it.startMs }.map { it.id }.toList().takeLast(limit - 1) + turn.id
    }

    fun recent(limit: Int): List<String> = byId.values
        .sortedBy { it.startMs }
        .takeLast(limit.coerceAtLeast(0))
        .map { it.id }

    fun access(): TranscriptAccess = object : TranscriptAccess {
        override fun byIds(ids: List<String>): List<Utterance> = ids.mapNotNull { byId[it] }
    }
}
