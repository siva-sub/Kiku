package com.kiku.app.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.SpeakerChip
import com.kiku.app.ui.components.SpeechCueCaption
import com.kiku.app.ui.formatClock
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance

@Composable
internal fun LiveGroup(
    lines: List<Utterance>, latest: Boolean, showInputs: Boolean, onSpeakerClick: (Utterance) -> Unit
) {
    val colors = KikuTheme.colors
    val first = lines.first()
    val fill = if (latest) colors.live.copy(alpha = 0.08f).compositeOver(colors.surfaceRaised) else colors.surfaceRaised
    Column(
        Modifier.fillMaxWidth().testTag("live-group-${first.id}").background(fill, RoundedCornerShape(20.dp))
            .padding(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 14.dp)
    ) {
        LiveSpeaker(first, formatClock(first.startMs), showInputs, onSpeakerClick)
        lines.forEachIndexed { index, line ->
            key(line.id) {
                if (index > 0) Spacer(Modifier.height(4.dp))
                Text(line.displayText, Modifier.testTag("transcript-row-${line.id}"),
                    color = colors.ink, style = MaterialTheme.typography.bodyLarge)
                SpeechCueCaption(line)
            }
        }
    }
}


@Composable
internal fun LiveSpeaker(line: Utterance, time: String, showInputs: Boolean, onSpeakerClick: (Utterance) -> Unit) {
    val colors = KikuTheme.colors
    val canRename = line.speaker is SpeakerLabel.Remote || line.speaker is SpeakerLabel.Local ||
        line.speaker is SpeakerLabel.Named
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f)) {
            if (line.speaker == SpeakerLabel.Overlap) {
                Text("Mixed audio", color = colors.warn, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.testTag("mixed-${line.id}"))
            } else SpeakerChip(line, if (canRename) ({ onSpeakerClick(line) }) else null)
        }
        SpeechTime(time, line.stream.takeIf { showInputs })
    }
}

/** Indicate the input separately from the speaker: a microphone can pick up several people. */
@Composable
internal fun SpeechTime(time: String, stream: Stream?) {
    val colors = KikuTheme.colors
    Column(horizontalAlignment = Alignment.End) {
        if (stream != null) {
            Text(stream.inputLabel, color = colors.inkMuted, style = MaterialTheme.typography.labelMedium)
        }
        Text(time, color = colors.inkMuted, style = MaterialTheme.typography.labelMedium)
    }
}

/** One changing hypothesis. Do not announce or assign each unfinished syllable to a speaker. */
@Composable
internal fun DraftLine(text: String, stream: Stream?, file: Boolean) {
    val colors = KikuTheme.colors
    val accent = if (stream == Stream.THEM) colors.info else colors.live
    val label = "Draft · ${stream?.inputLabel ?: if (file) "Audio file" else "Listening"}"
    val tag = if (stream == null) "provisional-line" else "provisional-line-${stream.name.lowercase()}"
    var previous by remember { mutableStateOf("") }
    val boundary = remember(text) { stableBoundary(previous, text) }
    LaunchedEffect(text) { previous = text }
    Column(
        Modifier.fillMaxWidth().testTag(tag)
            .background(accent.copy(alpha = 0.09f), RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(7.dp).background(accent, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(label, color = accent, style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(6.dp))
        Text(buildAnnotatedString {
            append(text)
            addStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium), boundary, text.length)
        }, color = colors.inkMuted, style = MaterialTheme.typography.bodyLarge)
    }
}
