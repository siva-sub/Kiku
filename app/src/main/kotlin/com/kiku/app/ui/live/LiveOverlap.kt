package com.kiku.app.ui.live

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.caption
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.SpeechCueCaption
import com.kiku.app.ui.formatClock
import com.kiku.app.ui.session.preciseClock
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.SpeechProgress
import com.kiku.pipeline.asr.SpeechStage

/** The next streaming draft stays separate even when a retry takes several seconds. */
@Composable
internal fun PendingTurn(step: SpeechProgress, showInputs: Boolean) {
    val colors = KikuTheme.colors
    val accent = if (step.stage == SpeechStage.FINALIZING) colors.live else colors.warn
    Column(Modifier.fillMaxWidth().testTag("pending-${step.id}")
        .background(accent.copy(alpha = .08f), RoundedCornerShape(20.dp)).padding(16.dp, 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(step.stage.caption, Modifier.weight(1f), color = accent, style = MaterialTheme.typography.labelLarge)
            SpeechTime(formatClock(step.startMs), step.stream.takeIf { showInputs })
        }
        if (step.text.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(step.text, color = colors.ink, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Same time axis, separate utterances. These strips represent durations, not extracted waveforms. */
@Composable
internal fun ConcurrentTurns(lines: List<Utterance>, showInputs: Boolean, onSpeakerClick: (Utterance) -> Unit) {
    val colors = KikuTheme.colors
    val from = lines.first().startMs
    val total = (lines.maxOf { it.endMs } - from).coerceAtLeast(1L)
    Column(Modifier.fillMaxWidth().testTag("concurrent-${lines.first().id}")
        .background(colors.surfaceRaised, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text("Overlapping speech", color = colors.warn, style = MaterialTheme.typography.labelLarge)
        lines.forEachIndexed { index, line ->
            key(line.id) {
                if (index != 0) Spacer(Modifier.height(10.dp))
                val time = "${preciseClock(line.startMs)} – ${preciseClock(line.endMs)}"
                LiveSpeaker(line, time, showInputs, onSpeakerClick)
                Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                    val a = size.width * (line.startMs - from) / total
                    val width = size.width * (line.endMs - line.startMs).coerceAtLeast(1L) / total
                    val corners = CornerRadius(size.height / 2)
                    drawRoundRect(colors.edge, cornerRadius = corners)
                    drawRoundRect(if (index % 2 == 0) colors.live else colors.info, Offset(a, 0f),
                        Size(width, size.height), corners)
                }
                Spacer(Modifier.height(7.dp))
                Text(line.displayText, Modifier.testTag("transcript-row-${line.id}"),
                    color = colors.ink, style = MaterialTheme.typography.bodyLarge)
                SpeechCueCaption(line)
            }
        }
    }
}
