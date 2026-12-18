// The model port may throw platform/provider/native exceptions; every one must keep the rules text.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.pipeline.transcript

import kotlinx.coroutines.CancellationException

/**
 * The two-stage cleanup the meeting file is written through (ADR-0031): deterministic rules first, an optional
 * bounded model on the residual, and the guard on the model's answer.
 *
 * Rules always run. The model sees only rules-cleaned text, and when it fails, times out, returns nothing or
 * fails the guard, the rules text is what the meeting keeps — the model can improve a sentence, never endanger
 * the transcript.
 */
class TranscriptCleanupPipeline(
    private val model: TranscriptCleanup? = null,
    private val rules: CleanupRules.Config = CleanupRules.Config(),
    private val guard: CleanupGuard.Rules = CleanupGuard.Rules()
) {

    enum class Stage { RULES, MODEL, GUARDED }

    data class Outcome(val text: String, val stage: Stage, val reason: String? = null)

    suspend fun clean(text: String): Outcome {
        val ruled = CleanupRules.clean(text, rules)
        if (model == null || ruled.isBlank()) return Outcome(ruled, Stage.RULES)
        val candidate = try {
            model.clean(ruled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return Outcome(ruled, Stage.RULES, "model failed: ${failure.message ?: "runtime error"}")
        }
        val verdict = CleanupGuard.check(ruled, candidate, guard)
        return if (verdict.accepted) {
            Outcome(verdict.text, Stage.MODEL)
        } else {
            Outcome(ruled, Stage.GUARDED, verdict.reason)
        }
    }
}
