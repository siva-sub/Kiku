package com.kiku.app.controller

import com.kiku.pipeline.suggest.SuggestionOutcome

/** Projection only; identity epochs and generation ownership are checked by the live worker. */
internal fun AppSnapshot.withSuggestion(outcome: SuggestionOutcome): AppSnapshot = when (outcome) {
    is SuggestionOutcome.Answered -> copy(suggestions = (listOf(outcome.suggestion) + suggestions).take(3))
    SuggestionOutcome.NoTrigger, is SuggestionOutcome.Insufficient, is SuggestionOutcome.Suppressed -> this
    is SuggestionOutcome.TimedOut -> copy(status = "Suggestion missed its ${outcome.deadlineMs / 1_000}s deadline")
    is SuggestionOutcome.Unavailable -> copy(status = "Suggestions unavailable: ${outcome.reason}")
    is SuggestionOutcome.Failed -> copy(status = "Suggestion failed: ${outcome.primary}")
}
