package com.kiku.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuColors
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.formatClock
import com.kiku.app.ui.session.TurnProvenance
import com.kiku.app.ui.session.provenanceLabel
import com.kiku.app.ui.session.turnProvenance
import com.kiku.core.CleanupStatus
import com.kiku.core.LineHighlight
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeechCue
import com.kiku.core.Utterance

/**
 * One transcript line. [onClick] is present only for final utterances — provisional text is never a seek
 * target or a selection (recording-ux.md). [onLongClick] and [onActions] open the correction actions; the
 * speaker chip is a 48 dp target only when it has an action.
 */
@Composable
fun TranscriptRow(
    line: Utterance,
    highlight: LineHighlight,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onSpeakerClick: (() -> Unit)? = null,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onActions: (() -> Unit)? = null,
    onTimestampClick: (() -> Unit)? = null,
    onTextTap: ((Int) -> Unit)? = null,
    overlapAction: (() -> Unit)? = null
) {
    val colors = KikuTheme.colors
    val bar = barColor(selected, highlight, colors)
    val background = rowBackground(selected, highlight, colors)
    val ink = rowInk(highlight, colors)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(background)
            .testTag("transcript-row-${line.id}")
            .then(rowGestures(onClick = onClick, onLongClick = onLongClick))
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(3.dp).heightIn(min = 44.dp).background(bar))
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SpeakerChip(line, onSpeakerClick)
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .heightIn(min = if (onTimestampClick != null) 48.dp else 12.dp)
                        .then(
                            if (onTimestampClick != null) {
                                Modifier.clickable(onClickLabel = "Seek to this turn", onClick = onTimestampClick)
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        formatClock(line.startMs),
                        color = colors.inkMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                ProvenanceChip(line)
                if (selectionMode) {
                    Spacer(Modifier.width(6.dp))
                    QuietChip(
                        if (selected) "selected" else "select",
                        tone = if (selected) ChipTone.INFO else ChipTone.NEUTRAL
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            val hit = remember(line.id) { TextHit() }
            val tap = rememberUpdatedState(onTextTap)
            val hold = rememberUpdatedState(onLongClick)
            Text(
                line.displayText,
                onTextLayout = { hit.layout = it },
                modifier = if (onTextTap == null) Modifier else Modifier.pointerInput(line.id) {
                    detectTapGestures(
                        onLongPress = { hold.value?.invoke() },
                        onTap = { point -> tap.value?.invoke(hit.layout?.getOffsetForPosition(point) ?: 0) }
                    )
                },
                color = ink,
                fontSize = 15.sp,
                fontWeight = if (highlight == LineHighlight.ACTIVE) FontWeight.Medium else FontWeight.Normal
            )
            SpeechCueCaption(line)
            if (overlapAction != null) {
                val mixed = line.speaker == SpeakerLabel.Overlap
                val label = if (mixed) "Mixed audio · Review timing" else "Overlapping turns · Compare timing"
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("turn-overlap-${line.id}")
                    .clickable(onClickLabel = label, onClick = overlapAction), contentAlignment = Alignment.CenterStart) {
                    Text(label, color = if (mixed) colors.warn else colors.live, fontSize = 12.sp,
                        fontWeight = FontWeight.Medium)
                }
            }
            if (line.cleanupStatus == CleanupStatus.PENDING || line.cleanupStatus == CleanupStatus.FAILED) {
                Spacer(Modifier.height(2.dp))
                QuietChip(
                    if (line.cleanupStatus == CleanupStatus.PENDING) "cleaning" else "cleanup failed",
                    tone = ChipTone.WARN
                )
            }
        }
        if (onActions != null) {
            QuietIconAction(
                "Transcript turn actions",
                onActions,
                modifier = Modifier.testTag("turn-actions-${line.id}")
            )
        } else {
            Spacer(Modifier.width(16.dp))
        }
    }
}

/** Avoid triggering layout again just to remember the cursor position for a tap. */
private class TextHit { var layout: TextLayoutResult? = null }

/** Never fold a sound classification into the words, the speaker badge, or the correction field. */
@Composable
internal fun SpeechCueCaption(line: Utterance) {
    if (line.hiddenByUser || line.droppedReason != null || line.speechCues.isEmpty()) return
    val cues = line.speechCues.filter { it.label in SpeechCue.labels }.distinctBy { it.label }
    if (cues.isEmpty()) return
    val first = cues.first()
    val label = cues.take(3).joinToString(" · ") { "${formatClock(it.startMs)} · ${it.label}" }
    val provider = if (first.source == "ElevenLabs") "Scribe" else "Audio"
    Text("$provider cue · $label",
        modifier = Modifier.padding(top = 4.dp).testTag("turn-sounds-${line.id}"),
        style = MaterialTheme.typography.bodySmall, color = KikuTheme.colors.inkMuted)
}

private fun rowGestures(onClick: (() -> Unit)?, onLongClick: (() -> Unit)?): Modifier = when {
    onClick != null && onLongClick != null -> Modifier.combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick
    )
    onClick != null -> Modifier.combinedClickable(onClick = onClick)
    onLongClick != null -> Modifier.combinedClickable(onClick = {}, onLongClick = onLongClick)
    else -> Modifier
}

@Composable
private fun ProvenanceChip(line: Utterance) {
    val provenance = turnProvenance(line)
    val edited = line.correctedText != null
    val label = provenanceLabel(provenance)
    if (!edited && label == null) return
    Spacer(Modifier.width(6.dp))
    if (edited) {
        QuietChip("edited", tone = ChipTone.INFO)
        if (label != null && provenance != TurnProvenance.EDITED) Spacer(Modifier.width(4.dp))
    }
    if (label != null && provenance != TurnProvenance.EDITED) {
        QuietChip(
            label,
            tone = if (provenance == TurnProvenance.ADDED) ChipTone.SUCCESS else ChipTone.NEUTRAL
        )
        if (provenance == TurnProvenance.ADDED) {
            Spacer(Modifier.width(4.dp))
            QuietChip("manual", tone = ChipTone.NEUTRAL)
        }
    }
}

@Composable
fun SpeakerChip(line: Utterance, onClick: (() -> Unit)? = null) {
    val colors = KikuTheme.colors
    val tint = speakerColor(line.speaker, colors)
    val base = Modifier.heightIn(min = if (onClick != null) 48.dp else 32.dp)
    val action = if (onClick != null) {
        Modifier
            .semantics {
                role = Role.Button
                contentDescription = "Speaker ${line.speaker.display}. Rename speaker"
            }
            .combinedClickable(onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = base
            .then(action)
            .clip(RoundedCornerShape(8.dp))
            .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(tint))
        Spacer(Modifier.width(6.dp))
        Text(
            line.speaker.display,
            color = tint,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun barColor(selected: Boolean, highlight: LineHighlight, colors: KikuColors): Color = when {
    selected -> colors.info
    highlight == LineHighlight.ACTIVE -> colors.live
    highlight == LineHighlight.SELECTED -> colors.info
    else -> Color.Transparent
}

private fun rowBackground(selected: Boolean, highlight: LineHighlight, colors: KikuColors): Color = when {
    selected -> colors.info.copy(alpha = 0.10f)
    highlight == LineHighlight.ACTIVE || highlight == LineHighlight.SELECTED -> colors.surfaceRaised
    else -> Color.Transparent
}

private fun rowInk(highlight: LineHighlight, colors: KikuColors): Color =
    if (highlight == LineHighlight.READ) colors.inkMuted else colors.ink


/** Stable per-label colour: `You` is the owner, `Them` is the remote stream, names hash to a fixed tint. */
private fun speakerColor(label: SpeakerLabel, colors: KikuColors): Color = when (label) {
    SpeakerLabel.You -> colors.live
    SpeakerLabel.Them -> colors.info
    else -> {
        val palette = listOf(colors.info, colors.success, colors.warn, colors.inkMuted)
        palette[(label.storageKey.hashCode() and Int.MAX_VALUE) % palette.size]
    }
}
