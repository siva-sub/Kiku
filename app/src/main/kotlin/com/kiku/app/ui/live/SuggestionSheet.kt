package com.kiku.app.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionFeedback

/**
 * The full suggestion, its evidence, and two one-tap feedback actions. The Ask field is the only place a
 * question can be put to the models during a meeting (recording-ux.md).
 *
 * Ask is reachable even when Kiku has not surfaced a suggestion: the sheet then says so and shows the same
 * question field, instead of pretending there is a card or hiding the only route to a question.
 */
@Composable
fun SuggestionSheet(
    suggestions: List<Suggestion>,
    queryMessage: String?,
    onFeedback: (String, SuggestionFeedback) -> Unit,
    onAsk: (String) -> Unit,
    onDismiss: () -> Unit,
    onRead: (String) -> Unit = {},
    promptOptions: @Composable () -> Unit = {}
) {
    val suggestion = suggestions.firstOrNull()
    LaunchedEffect(suggestion?.id) { suggestion?.let { onRead(it.id) } }
    var expanded by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf("") }
    var showWhy by remember(suggestion?.id) { mutableStateOf(false) }

    QuietSheet(
        title = if (suggestion == null) "Ask about this meeting" else "Live suggestions",
        onDismiss = onDismiss,
        expanded = expanded,
        fraction = if (suggestion == null) 0.55f else 0.78f,
        onExpandedChange = { expanded = it },
        modifier = Modifier.testTag("suggestion-sheet")
    ) {
        if (suggestion == null) {
            Text("No suggestion yet", style = MaterialTheme.typography.titleSmall, color = KikuTheme.colors.ink)
            Text("Try “What did we decide?”", style = MaterialTheme.typography.bodyMedium,
                color = KikuTheme.colors.inkMuted)
            Spacer(Modifier.height(12.dp))
        } else {
            SuggestionHeader(suggestion)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                QuietTextAction(
                    label = if (showWhy) "Hide why" else "Why this appeared",
                    onClick = { showWhy = !showWhy }
                )
                QuietTextAction("Dismiss", {
                    onFeedback(suggestion.id, SuggestionFeedback.DISMISSED)
                    onDismiss()
                })
            }
            if (showWhy) WhyCard(suggestion)
            Spacer(Modifier.height(12.dp))
            EvidenceList(suggestion)
            Spacer(Modifier.height(12.dp))
            FeedbackRow { feedback -> onFeedback(suggestion.id, feedback) }
            Spacer(Modifier.height(16.dp))
        }
        promptOptions()
        AskSection(
            showHeading = suggestion != null,
            question = question,
            onQuestionChange = { question = it },
            onFocus = { expanded = true },
            onAsk = {
                if (question.isNotBlank()) {
                    onAsk(question.trim())
                    expanded = true
                }
            },
            queryMessage = queryMessage
        )
        EarlierSuggestions(suggestions)
    }
}
