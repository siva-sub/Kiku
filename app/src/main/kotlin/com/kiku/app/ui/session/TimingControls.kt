package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.R
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.formatClock
import kotlin.math.roundToLong

@Composable
internal fun TimingControls(
    selection: TurnRange, limit: Long, preview: TimingPreview?, onEdit: (TurnRange) -> Unit
) {
    val colors = KikuTheme.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TimeEdge("Start", selection.start, 0, selection.end - minOf(selection.length, TurnRange.STEP)) {
            onEdit(selection.edge(true, it, limit))
        }
        TimeEdge("End", selection.end, selection.start + minOf(selection.length, TurnRange.STEP), limit) {
            onEdit(selection.edge(false, it, limit))
        }
    }
    if (limit > 30_000L && selection.length < limit) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Move", color = colors.inkMuted, fontSize = 12.sp)
            Slider(value = selection.start.toFloat(), onValueChange = {
                onEdit(selection.move(it.roundToLong() - selection.start, limit))
            }, modifier = Modifier.weight(1f).testTag("timing-position").semantics {
                contentDescription = "Move selection through recording"
                stateDescription = preciseClock(selection.start)
            }, valueRange = 0f..(limit - selection.length).toFloat())
            Text(formatClock(limit), color = colors.inkMuted, fontSize = 12.sp)
        }
    }
    if (preview != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PlayClip("Selection", "timing-play", selection, preview)
            PlayClip("Context", "timing-context", selection.preview(limit), preview)
        }
        if (preview.failed) {
            Text("Can’t play this recording.", color = colors.error, fontSize = 13.sp)
        }
    }
}

@Composable
private fun RowScope.PlayClip(label: String, tag: String, range: TurnRange, preview: TimingPreview) {
    val playing = preview.range == range
    QuietSecondaryButton(if (playing) "Stop" else label, { preview.toggle(range) },
        Modifier.weight(1f).testTag(tag),
        icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play)
}

@Composable
private fun RowScope.TimeEdge(label: String, time: Long, min: Long, max: Long, change: (Long) -> Unit) {
    val key = label.lowercase()
    val colors = KikuTheme.colors
    Column(Modifier.weight(1f).background(colors.surface, RoundedCornerShape(12.dp)).padding(top = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = colors.inkMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Nudge("−", "$key-earlier", "Move $key earlier by 0.1 seconds", time > min) {
                change(time - TurnRange.STEP)
            }
            Text(preciseClock(time), color = colors.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center, modifier = Modifier.weight(1f).testTag("manual-turn-$key").semantics {
                    contentDescription = "$label time"
                    progressBarRangeInfo = ProgressBarRangeInfo(time.toFloat(), min.toFloat()..max.toFloat())
                    setProgress { target ->
                        val next = target.roundToLong().coerceIn(min, max)
                        if (next != time) change(next)
                        next != time
                    }
                })
            Nudge("+", "$key-later", "Move $key later by 0.1 seconds", time < max) {
                change(time + TurnRange.STEP)
            }
        }
    }
}

@Composable
private fun Nudge(symbol: String, tag: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = KikuTheme.colors
    Text(symbol, color = if (enabled) colors.live else colors.inkMuted.copy(alpha = .45f), fontSize = 18.sp,
        textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 42.dp).heightIn(min = 48.dp)
            .testTag(tag).semantics { contentDescription = label }.clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp))
}
