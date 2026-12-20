package com.kiku.app.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.LiveSurfaceAction
import com.kiku.app.controller.QuickAsk
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.controller.SurfaceTranscriptLine
import com.kiku.app.ui.KikuTheme

/** Expanded view: at most three transcript lines plus citations and Ask. Still no text field. */
@Composable
fun ExpandedSurface(
    state: LiveSurfaceState,
    onAction: (LiveSurfaceAction) -> Unit,
    onCollapse: () -> Unit,
    onShowControls: () -> Unit,
    drag: LiveSurfaceDragCallbacks,
    modifier: Modifier = Modifier
) {
    SurfacePanel(modifier = modifier.widthIn(min = 300.dp, max = 360.dp).testTag("live-surface-expanded")) {
        RecordingHeader(state, drag, onCollapse, onShowControls)
        SurfaceControlsRow(state, onAction)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (state.previewEnabled) {
                Spacer(Modifier.height(12.dp))
                Text("Live transcript", color = KikuTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
                TranscriptLines(state.transcriptLines)
            }
            if (state.aiEnabled) {
                Spacer(Modifier.height(8.dp))
                SuggestionSection(state = state, onAction = onAction)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                SurfaceTextAction("Audio source", "Open source details", {
                    onAction(LiveSurfaceAction.OpenSourceInfo)
                })
                SurfaceTextAction("Diagnostics", "Check recording input", {
                    onAction(LiveSurfaceAction.OpenDiagnostics)
                })
            }
        }
    }
}

@Composable
private fun TranscriptLines(lines: List<SurfaceTranscriptLine>) {
    if (lines.isEmpty()) {
        Text(
            "Waiting for the first line.",
            color = KikuTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.heightIn(min = 48.dp).padding(vertical = 12.dp)
        )
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        lines.forEachIndexed { index, line -> TranscriptLine(line = line, index = index) }
    }
}

@Composable
private fun TranscriptLine(line: SurfaceTranscriptLine, index: Int) {
    val colors = KikuTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(if (line.provisional) "live-surface-provisional" else "live-surface-transcript-$index")
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                line.speaker,
                color = colors.ink,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            SurfaceChip(
                SurfaceText.transcriptState(line.provisional),
                if (line.provisional) colors.inkMuted else colors.success
            )
        }
        Text(
            line.text,
            color = if (line.provisional) colors.inkMuted else colors.ink,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (line.provisional) 6 else 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SuggestionSection(state: LiveSurfaceState, onAction: (LiveSurfaceAction) -> Unit) {
    val colors = KikuTheme.colors
    val suggestion = state.suggestion
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surface.copy(alpha = 0.55f))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Quick questions", color = colors.ink, style = MaterialTheme.typography.titleSmall)
        QuickAskChips(state.sessionId, onAction)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (suggestion != null) SurfaceActionButton(
                label = "Read in Kiku",
                description = "Open full prompt and sources in Kiku",
                onClick = {
                    val sessionId = state.sessionId ?: return@SurfaceActionButton
                    onAction(LiveSurfaceAction.OpenCitations(sessionId, suggestion.id))
                },
                enabled = state.isCaptureActive,
                modifier = Modifier.weight(1f).testTag("live-surface-citations")
            )
            SurfaceActionButton(
                label = "Ask",
                description = "Ask Kiku about this meeting",
                onClick = {
                    val sessionId = state.sessionId ?: return@SurfaceActionButton
                    onAction(LiveSurfaceAction.OpenAsk(sessionId, suggestion?.id))
                },
                enabled = state.isCaptureActive,
                primary = true,
                modifier = Modifier.weight(1f).testTag("live-surface-ask")
            )
        }
    }
}

@Composable
private fun QuickAskChips(sessionId: String?, onAction: (LiveSurfaceAction) -> Unit) {
    if (sessionId == null) return
    val rows = listOf(
        listOf(QuickAsk.DECISIONS to "Decisions", QuickAsk.SUMMARY to "Summary"),
        listOf(QuickAsk.RISKS to "Risks", QuickAsk.PUSHBACK to "Pushback")
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (quick, label) ->
                    SurfaceActionButton(
                        label = label,
                        description = "Ask: $label",
                        onClick = { onAction(LiveSurfaceAction.AskQuick(sessionId, quick)) },
                        enabled = true,
                        modifier = Modifier.weight(1f)
                            .testTag("live-surface-quick-${quick.name.lowercase()}")
                    )
                }
            }
        }
    }
}
