package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.R
import com.kiku.app.ui.KikuTheme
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
    val colors = KikuTheme.colors
    val playing = preview.range == range
    TextButton(onClick = { preview.toggle(range) },
        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag),
        contentPadding = PaddingValues(horizontal = 4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(if (playing) R.drawable.ic_stop else R.drawable.ic_play),
                contentDescription = null, modifier = Modifier.size(20.dp), tint = colors.live)
            Text(if (playing) "Stop" else label, color = colors.ink, fontWeight = FontWeight.Medium)
        }
    }
}

/** The time readout keeps the full column width, even on a narrow phone or an hours-long recording. */
@Composable
private fun RowScope.TimeEdge(label: String, time: Long, min: Long, max: Long, change: (Long) -> Unit) {
    val key = label.lowercase()
    val colors = KikuTheme.colors
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("manual-turn-$key")
            .semantics(mergeDescendants = true) {
                contentDescription = "$label time"
                stateDescription = preciseClock(time)
                progressBarRangeInfo = ProgressBarRangeInfo(time.toFloat(), min.toFloat()..max.toFloat())
                setProgress { target ->
                    val next = target.roundToLong().coerceIn(min, max)
                    if (next != time) change(next)
                    next != time
                }
            }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(label, color = colors.inkMuted, style = MaterialTheme.typography.labelMedium)
            Text(preciseClock(time), color = colors.ink, fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        }
        Row(Modifier.fillMaxWidth()) {
            Nudge("−0.1 s", "$key-earlier", "Move $key earlier by 0.1 seconds", time > min) {
                change(time - TurnRange.STEP)
            }
            Nudge("+0.1 s", "$key-later", "Move $key later by 0.1 seconds", time < max) {
                change(time + TurnRange.STEP)
            }
        }
    }
}

@Composable
private fun RowScope.Nudge(text: String, tag: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 2.dp),
        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag).semantics { contentDescription = label }) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
