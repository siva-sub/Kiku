package com.kiku.app.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.ui.KikuTheme
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionKind

/** Keep the question and source count together; the action opens evidence, never sends a request. */
@Composable
fun SuggestionPeek(
    suggestion: Suggestion,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = KikuTheme.colors
    val question = !suggestion.isAskResult && suggestion.text.trimEnd().lastOrNull() in listOf('?', '？')
    val title = if (question) "Suggested question" else suggestionTitle(suggestion.kind, suggestion.isAskResult)
    val sources = if (suggestion.evidence.size == 1) "1 source" else "${suggestion.evidence.size} sources"
    val tone = if (suggestion.kind == SuggestionKind.PUSHBACK) colors.warn else colors.info
    var dragged by remember { mutableFloatStateOf(0f) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 64.dp)
            .clip(RoundedCornerShape(18.dp))
            .testTag("suggestion-peek")
            .background(tone.copy(alpha = 0.13f))
            .semantics {
                role = Role.Button
                contentDescription = "Suggestion: ${suggestion.text}. Tap to open evidence"
            }
            .clickable(onClick = onOpen)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dragged < -20f) onOpen()
                        dragged = 0f
                    },
                    onDragCancel = { dragged = 0f },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        dragged += amount
                    }
                )
            }
            .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "$title  ·  $sources", color = tone, style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                suggestion.text, color = colors.ink, style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        Icon(painterResource(R.drawable.ic_chevron_left), null, Modifier.size(20.dp).rotate(90f), tint = tone)
    }
}
