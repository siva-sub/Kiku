package com.kiku.app.ui.settings

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.QUICK_LOCAL_PAUSE
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.core.Verbosity

/**
 * Keep these examples aligned with TriggerDetector and RegionalCues, not model capabilities. A completed
 * turn can be a question or choice, a decision, a claim, or a keyword topic (in that order).
 * LiveSuggestionEngine uses speaker perspective to select recall, a talking point or an evidence-backed
 * pushback; Verbosity changes both the gate threshold and the cooldown for that perspective and idea.
 */
@Composable
internal fun SuggestionsSection(snapshot: AppSnapshot, onVerbosity: (Verbosity) -> Unit) {
    if (!snapshot.aiEnabled) return
    SettingsHeading(
        "Frequency", top = 4.dp,
        caption = "The wait applies to the same idea from the same perspective. A new topic can appear sooner."
    )
    SettingsCard(Modifier.selectableGroup()) {
        Verbosity.entries.forEach { verbosity ->
            QuietRadioOption(
                label = verbosity.name.lowercase().replaceFirstChar { it.uppercase() },
                detail = verbosity.repeatDetail(),
                selected = snapshot.verbosity == verbosity,
                onSelect = { onVerbosity(verbosity) },
                modifier = Modifier.testTag("verbosity-${verbosity.name}")
            )
        }
    }
    SettingsHeading(
        "When prompts appear",
        caption = "While you record, Kiku checks finished speech for questions, decisions, claims and topics " +
            "like pricing. It also recognises some questions and decisions in Mandarin, Malay and Tamil."
    )
    SettingsHeading(
        "Why some turns stay quiet", top = 12.dp,
        caption = "A prompt needs evidence from the meeting or your notes. Kiku checks relevance, usefulness, " +
            "timing and novelty. Ask skips those checks but still needs evidence. Imports never trigger prompts."
    )
    SettingsHeading(
        "Outside Kiku", top = 12.dp,
        caption = "Turn on floating controls in Recording. Tap the prompt count to read in Kiku, or the timer " +
            "to dismiss or ask. With previews on, tapping the count shows an excerpt over other apps."
    )
    SettingsHeading(
        "Sharing", top = 12.dp,
        caption = "If you choose a cloud provider for live suggestions, Kiku asks for permission for each meeting."
    )
}

internal fun Verbosity.repeatDetail(): String {
    val checks = when (this) {
        Verbosity.QUIET -> "Stricter checks"
        Verbosity.BALANCED -> "Standard checks"
        Verbosity.EAGER -> "More suggestions"
    }
    return "$checks · ${cooldownMs / 1_000} seconds before repeats"
}

/** Transcript endpointing belongs with recording, even when the reader has turned AI off. */
@Composable
internal fun SilenceSection(timeout: Int, onSilenceTimeout: (Int) -> Unit) {
    SettingsHeading("Pause length", caption = "How long to wait before ending a transcript segment.")
    SettingsCard(Modifier.selectableGroup()) {
        SILENCE_OPTIONS.forEach { seconds ->
            QuietRadioOption(
                label = when (seconds) {
                    QUICK_LOCAL_PAUSE -> "Quick · 0.5 s for offline specialists, 5 s otherwise"
                    0 -> "Off"
                    1 -> "1 second"
                    else -> "$seconds seconds"
                },
                selected = timeout == seconds,
                onSelect = { onSilenceTimeout(seconds) },
                modifier = Modifier.testTag("silence-$seconds")
            )
        }
    }
}

private val SILENCE_OPTIONS = listOf(QUICK_LOCAL_PAUSE, 0, 1, 2, 3, 5, 10)
