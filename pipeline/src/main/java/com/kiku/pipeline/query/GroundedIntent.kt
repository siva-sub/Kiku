package com.kiku.pipeline.query

import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind

/** The engine's internal mode. SURFACE is a proactive talking point, not a fourth reader-facing intent. */
enum class GroundedIntent { ASK, PUSHBACK, RECALL, SURFACE }

/** The external contract stays ADR-0023's three intents; proactive surface uses `SurfaceQueryEngine`. */
internal fun QueryIntent.toGrounded(): GroundedIntent = when (this) {
    QueryIntent.ASK -> GroundedIntent.ASK
    QueryIntent.PUSHBACK -> GroundedIntent.PUSHBACK
    QueryIntent.RECALL -> GroundedIntent.RECALL
}

internal fun GroundedIntent.toTrigger(): TriggerKind = when (this) {
    GroundedIntent.PUSHBACK -> TriggerKind.CLAIM
    GroundedIntent.SURFACE -> TriggerKind.TOPIC
    GroundedIntent.ASK, GroundedIntent.RECALL -> TriggerKind.QUESTION
}

internal fun GroundedIntent.toKind(): SuggestionKind = when (this) {
    GroundedIntent.ASK, GroundedIntent.SURFACE -> SuggestionKind.SURFACE
    GroundedIntent.PUSHBACK -> SuggestionKind.PUSHBACK
    GroundedIntent.RECALL -> SuggestionKind.RECALL
}
