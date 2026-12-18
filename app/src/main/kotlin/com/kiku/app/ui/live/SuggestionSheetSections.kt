package com.kiku.app.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.perspectiveLabel
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionFeedback
import com.kiku.core.SuggestionKind
import java.util.Locale

@Composable
fun SuggestionHeader(suggestion: Suggestion) {
    val colors = KikuTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        QuietChip(
            suggestionTitle(suggestion.kind, suggestion.isAskResult),
            tone = if (suggestion.kind == SuggestionKind.PUSHBACK) ChipTone.WARN else ChipTone.INFO
        )
        Text(
            suggestionReason(suggestion.decision.trigger, suggestion.kind, suggestion.isAskResult),
            color = colors.inkMuted, fontSize = 13.sp
        )
    }
    Spacer(Modifier.height(8.dp))
    Text(suggestion.text, color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
}

@Composable
fun WhyCard(suggestion: Suggestion) {
    val colors = KikuTheme.colors
    QuietSurface {
        if (suggestion.isAskResult) {
            Text("Ask skips the automatic checks but still requires evidence.", color = colors.ink, fontSize = 14.sp)
            return@QuietSurface
        }
        Text(
            "Kiku found supporting material for a finished turn and checked whether this point was useful, " +
                "timely and new. Compare it with the evidence below.",
            color = colors.ink, fontSize = 14.sp
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Perspective: ${perspectiveLabel(suggestion.perspective)}. " +
                "Relevance %.2f · helpfulness %.2f · timing %.2f · novelty %.2f".format(
                    Locale.getDefault(),
                    suggestion.decision.relevance,
                    suggestion.decision.helpfulness,
                    suggestion.decision.timing,
                    suggestion.decision.novelty
                ),
            color = colors.inkMuted,
            fontSize = 12.sp
        )
        Text("Recorded reason: ${suggestion.decision.reason}", color = colors.ink, fontSize = 13.sp)
    }
}

@Composable
fun EvidenceList(suggestion: Suggestion) {
    val colors = KikuTheme.colors
    Text("Evidence", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    suggestion.evidence.forEach { evidence ->
        QuietSurface(Modifier.padding(vertical = 4.dp)) {
            Text(
                "${evidence.sourceFile} › ${evidence.headerBreadcrumb}",
                color = colors.inkMuted,
                fontSize = 11.sp
            )
            Text(evidence.text, color = colors.ink, fontSize = 13.sp)
        }
    }
}

@Composable
fun FeedbackRow(onFeedback: (SuggestionFeedback) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuietSecondaryButton("Helpful", { onFeedback(SuggestionFeedback.HELPFUL) })
        QuietSecondaryButton("Not helpful", { onFeedback(SuggestionFeedback.NOT_HELPFUL) })
    }
}

@Composable
fun AskSection(
    question: String,
    onQuestionChange: (String) -> Unit,
    onFocus: () -> Unit,
    onAsk: () -> Unit,
    queryMessage: String?,
    showHeading: Boolean
) {
    val colors = KikuTheme.colors
    if (showHeading) {
        Text("Ask about this meeting", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuietTextField(
            value = question, onValueChange = onQuestionChange, label = "Question",
            placeholder = "Ask about this meeting…",
            modifier = Modifier.weight(1f).testTag("ask-input").onFocusChanged { if (it.isFocused) onFocus() }
        )
        QuietPrimaryButton(
            "Ask", onClick = onAsk, enabled = question.isNotBlank(), modifier = Modifier.testTag("ask-send")
        )
    }
    if (!queryMessage.isNullOrBlank()) {
        Spacer(Modifier.height(8.dp))
        QuietSurface {
            QuietChip("You asked", tone = ChipTone.INFO)
            Spacer(Modifier.height(4.dp))
            Text(queryMessage, color = colors.ink, fontSize = 14.sp)
        }
    }
}

@Composable
fun EarlierSuggestions(suggestions: List<Suggestion>) {
    val colors = KikuTheme.colors
    if (suggestions.size <= 1) return
    Spacer(Modifier.height(16.dp))
    Text("Earlier", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    suggestions.drop(1).take(2).forEach { older ->
        var showSources by remember(older.id) { mutableStateOf(false) }
        QuietSurface(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            SuggestionHeader(older)
            QuietTextAction(if (showSources) "Hide sources" else "Show sources", { showSources = !showSources })
            if (showSources) EvidenceList(older)
        }
    }
}
