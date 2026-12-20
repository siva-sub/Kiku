package com.kiku.app.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.text
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import com.kiku.app.R
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.SessionDocument
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.StatusStrip
import com.kiku.app.ui.formatClock
import com.kiku.core.TranscriptIndex
import com.kiku.core.Utterance

/**
 * Tap a turn to seek, or hold it to edit. Scrolling pauses auto-follow, not playback.
 */
@Composable
internal fun TranscriptPane(
    document: SessionDocument,
    index: TranscriptIndex,
    player: SessionPlayer,
    listState: LazyListState,
    selectedId: String?,
    focusLineId: String?,
    onFocusConsumed: () -> Unit,
    onSelectLine: (Utterance) -> Unit,
    controller: com.kiku.app.controller.AppController,
    onSpeakerClick: (Utterance) -> Unit,
    edit: TranscriptEditState,
    notice: String?,
    onDismissNotice: () -> Unit,
    onToggleSelection: (String) -> Unit,
    onTurnActions: (Utterance) -> Unit,
    modifier: Modifier = Modifier
) {
    val hasAudio by remember(player) { derivedStateOf { player.cursor.hasAudio } }
    val editing = edit.editingId != null
    val counts = remember(document.transcript) { sourceCounts(readableTurns(document.transcript)) }
    Column(modifier.fillMaxSize().then(if (editing || edit.finding) Modifier.imePadding() else Modifier)) {
        if (edit.reading) {
            player.playbackError?.let { message ->
                StatusStrip(message, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), isError = true)
            }
            if (!hasAudio && player.playbackError == null) {
                Text(
                    "No audio saved for playback.", color = KikuTheme.colors.inkMuted, fontSize = 12.sp,
                    lineHeight = 16.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }
            if (notice == null && document.dualRecording) {
                AudioSummary(counts, player)
            }
            if (notice != null) {
                CitationNotice(notice, onDismissNotice)
            }
        }
        AudioProgress(player)
        TranscriptBody(
            document = document,
            index = index,
            player = player,
            hasAudio = hasAudio,
            listState = listState,
            selectedId = selectedId,
            focusLineId = focusLineId,
            onFocusConsumed = onFocusConsumed,
            onSelectLine = onSelectLine,
            controller = controller,
            onSpeakerClick = onSpeakerClick,
            edit = edit,
            onToggleSelection = onToggleSelection,
            onTurnActions = onTurnActions,
            modifier = Modifier.weight(1f)
        )
        if (edit.reading && hasAudio) {
            Scrubber(player, index)
            PlaybackControls(player, document)
        }
    }
}

@Composable
private fun PlaybackControls(player: SessionPlayer, document: SessionDocument) {
    val colors = KikuTheme.colors
    val cursor = player.cursor
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        AudioCleanupControls(player, document)
        QuietTextAction("−10", onClick = { player.seekTo(cursor.positionMs - 10_000) })
        androidx.compose.material3.FilledIconButton(
            onClick = player::toggle, modifier = Modifier.size(50.dp).testTag("session-play-pause")
                .semantics { text = AnnotatedString(if (cursor.isPlaying) "Pause" else "Play") },
            colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                containerColor = colors.ink, contentColor = colors.surface)
        ) {
            Icon(painterResource(if (cursor.isPlaying) R.drawable.ic_pause else R.drawable.ic_play), null)
        }
        QuietTextAction("+10", onClick = { player.seekTo(cursor.positionMs + 10_000) })
        QuietTextAction(if (cursor.speed == 1f) "1.0×" else "%.1f×".format(cursor.speed),
            { player.setSpeed(if (cursor.speed >= 1.9f) 1f else cursor.speed + 0.5f) })
    }
}

@Composable
private fun Scrubber(player: SessionPlayer, index: TranscriptIndex) {
    val colors = KikuTheme.colors
    val startsMs = remember(index) { index.utterances.map { it.startMs } }
    val duration by remember(player, index) {
        derivedStateOf { player.cursor.durationMs.takeIf { it > 0 } ?: index.durationMs.coerceAtLeast(1) }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(formatClock(player.cursor.positionMs), fontSize = 11.sp, color = colors.inkMuted)
        Canvas(
            Modifier
                .weight(1f)
                .height(48.dp)
                .padding(horizontal = 10.dp)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        (player.cursor.positionMs.toFloat() / duration).coerceIn(0f, 1f),
                        0f..1f
                    )
                    setProgress { target ->
                        player.seekTo((target * duration).toLong())
                        true
                    }
                }
                .pointerInput(player, duration) {
                    detectTapGestures { offset -> player.seekTo((offset.x / size.width * duration).toLong()) }
                }
                .pointerInput(player, duration) {
                    detectHorizontalDragGestures { change, _ ->
                        player.seekTo((change.position.x / size.width * duration).toLong())
                    }
                }
        ) {
            val trackY = size.height / 2
            drawRoundRect(
                color = colors.edge,
                topLeft = Offset(0f, trackY - 1.5f),
                size = Size(size.width, 3f),
                cornerRadius = CornerRadius(1.5f)
            )
            val progress = (player.cursor.positionMs.toFloat() / duration).coerceIn(0f, 1f)
            drawRoundRect(
                color = colors.live,
                topLeft = Offset(0f, trackY - 1.5f),
                size = Size(size.width * progress, 3f),
                cornerRadius = CornerRadius(1.5f)
            )
            startsMs.forEach { start ->
                val x = (start.toFloat() / duration).coerceIn(0f, 1f) * size.width
                drawLine(
                    color = colors.inkMuted.copy(alpha = 0.45f),
                    start = Offset(x, trackY - 6f),
                    end = Offset(x, trackY + 6f),
                    strokeWidth = 1f
                )
            }
            drawCircle(color = colors.live, radius = 5.dp.toPx(), center = Offset(size.width * progress, trackY))
        }
        Text(formatClock(duration), fontSize = 11.sp, color = colors.inkMuted)
    }
}
