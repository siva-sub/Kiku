package com.kiku.app.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.StatusStrip
import com.kiku.app.ui.formatClock
import com.kiku.core.PlaybackCursor
import com.kiku.core.PlaybackState
import com.kiku.core.TranscriptIndex
import com.kiku.core.Utterance

/**
 * Tap words to correct them, or the timestamp to seek. While reading,
 * the playing line is highlighted, and scrolling by hand stops auto-follow until "Jump to the line" is used.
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
    onToggleSelectionMode: () -> Unit,
    onToggleSelection: (String) -> Unit,
    onTurnActions: (Utterance) -> Unit,
    onAddTurn: () -> Unit,
    onAssignSelection: () -> Unit,
    onOpenNotes: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cursor = player.cursor
    val editing = edit.editingId != null
    Column(modifier.fillMaxSize().then(if (editing) Modifier.imePadding() else Modifier)) {
        if (!editing) {
            player.playbackError?.let { message ->
                StatusStrip(message, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), isError = true)
            }
            if (cursor.state == PlaybackState.UNAVAILABLE) {
                Text(
                    "No audio saved for playback.", color = KikuTheme.colors.inkMuted, fontSize = 12.sp,
                    lineHeight = 16.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            } else {
                Scrubber(cursor, index.durationMs, document.transcript.map { it.startMs }) { player.seekTo(it) }
                PlaybackControls(player)
            }
            TranscriptToolbar(
                selectionMode = edit.selectionMode,
                selectedCount = edit.selectedIds.size,
                onToggleSelectionMode = onToggleSelectionMode,
                onAddTurn = onAddTurn,
                onAssign = onAssignSelection
            )
            if (notice != null) {
                CitationNotice(notice, onDismissNotice)
            }
        }
        TranscriptBody(
            document = document,
            index = index,
            player = player,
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
        if (!editing) TranscriptFooter(document.myNotes.isNotBlank(), onOpenNotes)
    }
}

@Composable
private fun PlaybackControls(player: SessionPlayer) {
    val colors = KikuTheme.colors
    val cursor = player.cursor
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        QuietTextAction("−10", onClick = { player.seekTo(cursor.positionMs - 10_000) })
        Spacer(Modifier.width(4.dp))
        QuietPrimaryButton(
            if (cursor.isPlaying) "Pause" else "Play",
            onClick = player::toggle,
            modifier = Modifier.testTag("session-play-pause"),
            minHeight = 56.dp
        )
        Spacer(Modifier.width(4.dp))
        QuietTextAction("+10", onClick = { player.seekTo(cursor.positionMs + 10_000) })
        Spacer(Modifier.width(8.dp))
        QuietSecondaryButton(
            if (cursor.speed == 1f) "1.0×" else "%.1f×".format(cursor.speed),
            { player.setSpeed(if (cursor.speed >= 1.9f) 1f else cursor.speed + 0.5f) }
        )
        Spacer(Modifier.weight(1f))
        Text(
            "${formatClock(cursor.positionMs)} / ${formatClock(cursor.durationMs)}",
            color = colors.inkMuted,
            fontSize = 11.sp
        )
    }
}

@Composable
private fun Scrubber(cursor: PlaybackCursor, durationHint: Long, startsMs: List<Long>, onSeek: (Long) -> Unit) {
    val colors = KikuTheme.colors
    val duration = cursor.durationMs.takeIf { it > 0 } ?: durationHint.coerceAtLeast(1)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    (cursor.positionMs.toFloat() / duration).coerceIn(0f, 1f),
                    0f..1f
                )
                setProgress { target ->
                    onSeek((target * duration).toLong())
                    true
                }
            }
            .pointerInput(duration) {
                detectTapGestures { offset -> onSeek((offset.x / size.width * duration).toLong()) }
            }
            .pointerInput(duration) {
                detectHorizontalDragGestures { change, _ ->
                    onSeek((change.position.x / size.width * duration).toLong())
                }
            }
    ) {
        val trackY = size.height * 0.55f
        drawRoundRect(
            color = colors.edge,
            topLeft = Offset(0f, trackY - 1.5f),
            size = Size(size.width, 3f),
            cornerRadius = CornerRadius(1.5f)
        )
        val progress = (cursor.positionMs.toFloat() / duration).coerceIn(0f, 1f)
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
        drawCircle(color = colors.live, radius = 7f, center = Offset(size.width * progress, trackY))
    }
}
