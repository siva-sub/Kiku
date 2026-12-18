package com.kiku.app.ui.live

import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind

internal fun suggestionTitle(kind: SuggestionKind, isAskResult: Boolean): String = when {
    isAskResult -> "You asked"
    kind == SuggestionKind.PUSHBACK -> "Pushback"
    kind == SuggestionKind.RECALL -> "Recall"
    else -> "Talking point"
}

/** A content-free explanation shared with the floating window. Only the full sheet receives source text. */
internal fun suggestionReason(trigger: TriggerKind?, kind: SuggestionKind, isAskResult: Boolean): String = when {
    isAskResult -> "You asked about this meeting."
    trigger == TriggerKind.QUESTION -> "A question or choice came up."
    trigger == TriggerKind.CLAIM && kind == SuggestionKind.PUSHBACK -> "A source may contradict a claim."
    trigger == TriggerKind.CLAIM -> "Kiku picked up a claim."
    trigger == TriggerKind.TOPIC -> "A topic or decision came up."
    else -> "Open Kiku to check the sources."
}
