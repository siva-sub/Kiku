package com.kiku.pipeline.notes

/** The stage a notes rung stopped in. A reader-facing reason may name the stage, never the prompt or output. */
enum class NotesFailurePhase {
    LOAD,
    GRAMMAR,
    CONTEXT,
    GENERATION,
    PARSE,
    EMPTY_OUTPUT
}

/**
 * A content-free reason a rung was abandoned.
 *
 * [code] is the runtime's stable failure identifier and [safeCause] is an optional code-like cause supplied by
 * that runtime. Neither may contain a prompt, transcript, model output or credential; the parser and native
 * boundaries are the only producers of a cause, and both reduce their errors to identifiers.
 */
data class NotesFailure(
    val phase: NotesFailurePhase,
    val code: String,
    val safeCause: String? = null
) {
    val reason: String
        get() = listOfNotNull(
            phase.name.lowercase(),
            code.takeIf { it.isNotBlank() },
            safeCause?.takeIf { it.isNotBlank() }
        ).joinToString(": ")
}
