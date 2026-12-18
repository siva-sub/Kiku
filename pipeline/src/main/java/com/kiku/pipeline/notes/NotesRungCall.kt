package com.kiku.pipeline.notes

import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextFailureReport
import com.kiku.pipeline.text.TextFailureStage
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CancellationException

/**
 * One rung's call, with every provider exception reduced to a content-free [NotesFailure].
 *
 * A provider may throw any runtime exception, and its message may contain a prompt, a transcript excerpt or a
 * credential. Only a [TextFailureReport]'s explicit stage/code/safeCause crosses this boundary; anything else
 * is reduced to its exception type. Cancellation is the one exception that still propagates.
 */
internal sealed interface NotesRungCall {
    data class Generated(val text: GeneratedText) : NotesRungCall
    data class Failed(val failure: NotesFailure) : NotesRungCall

    companion object {
        // Provider implementations are third-party code; their exceptions are the contract this maps.
        @Suppress("TooGenericExceptionCaught")
        suspend fun run(generator: TextGenerator, request: GenerationRequest): NotesRungCall =
            try {
                Generated(generator.generate(request))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Failed(failureOf(error))
            }

        fun outputFailure(generated: GeneratedText): NotesFailure? = when {
            generated.text.isBlank() -> NotesFailure(NotesFailurePhase.EMPTY_OUTPUT, "empty_output")
            !generated.complete -> NotesFailure(
                NotesFailurePhase.GENERATION,
                "incomplete_output",
                "tokens_${generated.tokenCount}_chars_${generated.text.length}" +
                    "_lines_${generated.text.count { it == '\n' }}_tabs_${generated.text.count { it == '\t' }}"
            )
            else -> null
        }

        private fun failureOf(error: Exception): NotesFailure {
            val report = error as? TextFailureReport
            return if (report == null) {
                NotesFailure(NotesFailurePhase.GENERATION, error::class.simpleName ?: "generation_failed")
            } else {
                NotesFailure(
                    phase = when (report.stage) {
                        TextFailureStage.LOAD -> NotesFailurePhase.LOAD
                        TextFailureStage.GRAMMAR -> NotesFailurePhase.GRAMMAR
                        TextFailureStage.CONTEXT -> NotesFailurePhase.CONTEXT
                        TextFailureStage.GENERATION -> NotesFailurePhase.GENERATION
                    },
                    code = report.code,
                    safeCause = report.safeCause
                )
            }
        }
    }
}
