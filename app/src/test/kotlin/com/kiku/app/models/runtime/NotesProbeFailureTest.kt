package com.kiku.app.models.runtime

import com.kiku.pipeline.notes.NotesFailure
import com.kiku.pipeline.notes.NotesFailurePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A loaded Qwen that produces no usable output is an inference failure, not a pass. */
class NotesProbeFailureTest {

    @Test
    fun `empty output is an inference failure with its own code`() {
        val failure = notesProbeFailure(NotesFailure(NotesFailurePhase.EMPTY_OUTPUT, "empty_output"))

        assertEquals(ModelRuntimeCheckPhase.INFERENCE, failure.phase)
        assertEquals("empty_output", failure.code)
        assertNull(failure.safeCause)
    }

    @Test
    fun `load grammar and context failures keep their phase`() {
        assertEquals(
            ModelRuntimeCheckPhase.LOAD,
            notesProbeFailure(NotesFailure(NotesFailurePhase.LOAD, "MODEL_LOAD_FAILED")).phase
        )
        assertEquals(
            ModelRuntimeCheckPhase.GRAMMAR,
            notesProbeFailure(NotesFailure(NotesFailurePhase.GRAMMAR, "GRAMMAR_REJECTED")).phase
        )
        assertEquals(
            ModelRuntimeCheckPhase.CONTEXT,
            notesProbeFailure(NotesFailure(NotesFailurePhase.CONTEXT, "PROMPT_OVERFLOW")).phase
        )
    }

    @Test
    fun `a missing notes failure is a named generation fallback`() {
        val failure = notesProbeFailure(null)

        assertEquals(ModelRuntimeCheckPhase.INFERENCE, failure.phase)
        assertEquals("QWEN_NOTES_NOT_GENERATED", failure.code)
    }
}
