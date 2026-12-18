package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.TranscriptRow
import com.kiku.core.Citation
import com.kiku.core.LineHighlight
import com.kiku.core.TranscriptIndex

/**
 * The citation peek: exactly the three utterances around the cited point, the target highlighted, with the
 * two actions that make provenance useful. Dismissing it leaves the note scroll exactly where it was.
 */
@Composable
fun CitationPeekSheet(
    citation: Citation,
    index: TranscriptIndex,
    audioAvailable: Boolean,
    canUndo: Boolean,
    sourceHidden: Boolean,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onOpenTranscript: () -> Unit
) {
    val colors = KikuTheme.colors
    val window = index.window(citation.utteranceId, before = 1, after = 1)
    QuietSheet(
        title = "Citation",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("citation-peek")
    ) {
        if (window.isEmpty()) {
            Text(
                citationNotice(hidden = sourceHidden, hasAudio = audioAvailable, canUndo = canUndo),
                color = colors.warn,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
        } else {
            Text(
                "The cited line is highlighted. ${window.size} lines of context.",
                color = colors.inkMuted,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))
            window.forEach { line ->
                TranscriptRow(
                    line = line,
                    highlight = if (line.id == citation.utteranceId) LineHighlight.ACTIVE else LineHighlight.READ
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        if (audioAvailable) {
            QuietPrimaryButton("Play from here", onPlay, modifier = Modifier.testTag("citation-play"))
            Spacer(Modifier.height(8.dp))
        }
        QuietSecondaryButton(
            if (window.isEmpty()) "Open transcript at this timestamp" else "Open transcript here",
            onOpenTranscript,
            modifier = Modifier.testTag("citation-open-transcript")
        )
    }
}
