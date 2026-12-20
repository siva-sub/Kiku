package com.kiku.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.R
import com.kiku.app.ui.KikuColors
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.app.ui.formatClock
import com.kiku.app.ui.session.TurnIcon
import com.kiku.app.ui.session.TurnProvenance
import com.kiku.app.ui.session.inputLabel
import com.kiku.app.ui.session.turnProvenance
import com.kiku.core.CleanupStatus
import com.kiku.core.LineHighlight
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeechCue
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource

/**
 * Words and timestamp share one seek target. [onEdit] is an explicit long press; [onActions]
 * also offers editing without requiring a gesture. Citation previews have no row actions.
 */
@Composable
fun TranscriptRow(
    line: Utterance,
    highlight: LineHighlight,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onSpeakerClick: (() -> Unit)? = null,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onEdit: (() -> Unit)? = null,
    onActions: (() -> Unit)? = null,
    overlapAction: (() -> Unit)? = null,
    search: String = "",
    showSource: Boolean = false
) {
    val colors = KikuTheme.colors
    val mark = if (selectionMode) LineHighlight.UPCOMING else highlight
    val bar = barColor(selected, mark, colors)
    val backdrop = rowBackground(selected, mark, colors)
    val active = selected || mark == LineHighlight.SELECTED || mark == LineHighlight.ACTIVE
    val motion = if (LocalReduceMotion.current) 0 else 130
    val tint by animateColorAsState(backdrop, tween(motion), label = "turn emphasis")
    val gestures = turnGestures(onClick, onClickLabel, onEdit,
        if (selectionMode) selected else mark == LineHighlight.SELECTED)
    Row(modifier.fillMaxWidth().background(tint).testTag("transcript-row-${line.id}").then(gestures)
        .drawBehind { if (active) drawRect(bar, size = size.copy(width = 3.dp.toPx())) }
        .padding(start = 18.dp, end = 6.dp, top = 5.dp, bottom = 13.dp)) {
        if (selectionMode) SelectionMark(selected)
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SpeakerChip(line, onSpeakerClick) }
                if (showSource) TurnInputIcon(line)
                Text(formatClock(line.startMs), Modifier.padding(start = 10.dp), color = colors.inkMuted,
                    fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                if (active && onEdit != null) {
                    TurnIcon(R.drawable.ic_edit, "Edit text", onEdit, Modifier.testTag("turn-edit-${line.id}"))
                }
                if (onActions != null) {
                    val label = "Actions for ${line.speaker.display} at ${formatClock(line.startMs)}"
                    TurnIcon(R.drawable.ic_more_vert, label,
                        onActions, Modifier.testTag("turn-actions-${line.id}"), tint = colors.inkMuted)
                }
            }
            Text(matchingText(line.displayText, search, colors), Modifier.padding(end = 14.dp),
                color = colors.ink, fontSize = 17.sp, lineHeight = 26.sp,
                fontWeight = if (mark == LineHighlight.ACTIVE) FontWeight.Medium else FontWeight.Normal)
            TurnStatus(line, overlapAction)
        }
    }
}

@Composable
private fun TurnInputIcon(line: Utterance) {
    if (line.source != UtteranceSource.ASR) return
    val icon = if (line.stream == Stream.ME) R.drawable.ic_mic else R.drawable.ic_device_audio
    Icon(painterResource(icon), inputLabel(line), Modifier.padding(start = 6.dp).size(15.dp),
        tint = KikuTheme.colors.inkMuted)
}

private fun turnGestures(
    onClick: (() -> Unit)?, label: String?, onEdit: (() -> Unit)?, marked: Boolean
): Modifier = if (onClick == null) Modifier else Modifier
    .semantics { selected = marked }
    .combinedClickable(onClick = onClick, onClickLabel = label, onLongClick = onEdit,
        onLongClickLabel = if (onEdit != null) "Edit text" else null)

@Composable
private fun SelectionMark(selected: Boolean) {
    val colors = KikuTheme.colors
    Box(Modifier.padding(top = 8.dp, end = 12.dp).size(22.dp).clip(CircleShape)
        .background(if (selected) colors.info else Color.Transparent)
        .border(1.6.dp, if (selected) colors.info else colors.inkMuted, CircleShape), Alignment.Center) {
        if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp), tint = colors.surface)
    }
}

private fun matchingText(text: String, query: String, colors: KikuColors): AnnotatedString = buildAnnotatedString {
    append(text)
    if (query.isEmpty()) return@buildAnnotatedString
    var from = text.indexOf(query, ignoreCase = true)
    while (from >= 0) {
        addStyle(SpanStyle(background = colors.warn.copy(alpha = 0.25f), fontWeight = FontWeight.SemiBold),
            from, from + query.length)
        from = text.indexOf(query, startIndex = from + query.length, ignoreCase = true)
    }
}

@Composable
private fun TurnStatus(line: Utterance, overlapAction: (() -> Unit)?) {
    val colors = KikuTheme.colors
    SpeechCueCaption(line)
    val origin = turnProvenance(line)
    val edited = line.correctedText != null
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (edited) Disclosure("edited")
        if (origin == TurnProvenance.ADDED) {
            Disclosure("manual")
            Disclosure("added")
        } else if (line.source == UtteranceSource.IMPORTED) Disclosure("imported")
        if (line.cleanupStatus == CleanupStatus.FAILED) Disclosure("cleanup failed")
        if (line.cleanupStatus == CleanupStatus.PENDING) Disclosure("cleaning")
    }
    if (overlapAction != null) {
        val label = if (line.speaker == SpeakerLabel.Overlap) "Mixed voices" else "Overlap"
        Row(Modifier.heightIn(min = 48.dp).testTag("turn-overlap-${line.id}")
            .clickable(onClickLabel = "Compare timing", onClick = overlapAction),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_input_mix), null, Modifier.size(16.dp), tint = colors.info)
            Text("$label · Compare timing", Modifier.padding(start = 7.dp), color = colors.info, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Disclosure(label: String) {
    Text(label, Modifier.padding(top = 3.dp, end = 9.dp), color = KikuTheme.colors.inkMuted, fontSize = 12.sp)
}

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
            color = colors.ink,
            fontSize = 14.sp,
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
    highlight == LineHighlight.ACTIVE -> colors.live.copy(alpha = 0.065f)
    highlight == LineHighlight.SELECTED -> colors.info.copy(alpha = 0.075f)
    else -> Color.Transparent
}

/** Stable per-label colour: `You` is the owner, `Them` is the remote stream, names hash to a fixed tint. */
private fun speakerColor(label: SpeakerLabel, colors: KikuColors): Color = when (label) {
    SpeakerLabel.You -> colors.live
    SpeakerLabel.Them -> colors.info
    else -> {
        val palette = listOf(colors.info, colors.success, colors.warn, colors.inkMuted)
        palette[(label.storageKey.hashCode() and Int.MAX_VALUE) % palette.size]
    }
}
