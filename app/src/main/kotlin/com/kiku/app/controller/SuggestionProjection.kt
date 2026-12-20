package com.kiku.app.controller

import com.kiku.pipeline.suggest.SuggestionOutcome

/** Projection only; identity epochs and generation ownership are checked by the live worker. */
internal fun AppSnapshot.withSuggestion(outcome: SuggestionOutcome): AppSnapshot = when (outcome) {
    is SuggestionOutcome.Answered -> copy(suggestions = (listOf(outcome.suggestion) + suggestions).take(3),
        promptStatus = "Suggestion ready")
    SuggestionOutcome.NoTrigger -> this
    is SuggestionOutcome.Insufficient -> copy(promptStatus = "Listening · not enough evidence yet")
    is SuggestionOutcome.Suppressed -> copy(promptStatus = if (outcome.decision.reason == "gate scoring failed")
        gateProblem(null) else "Listening · no new prompt for this turn")
    is SuggestionOutcome.TimedOut -> copy(promptStatus = "Prompt timed out after ${outcome.deadlineMs / 1_000}s")
    is SuggestionOutcome.Unavailable -> copy(promptStatus = outcome.reason)
    is SuggestionOutcome.Failed -> copy(promptStatus = "Live prompt unavailable. Check Live assistance.")
}
