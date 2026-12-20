package com.kiku.app.ui.session

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.R
import com.kiku.app.controller.AppController
import com.kiku.app.controller.SessionDocument
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.formatClock
import com.kiku.core.Utterance

@Composable
internal fun EditingHeader(title: String) {
    val colors = KikuTheme.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            color = colors.ink, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(16.dp), tint = colors.live)
        Text("Edit transcript", color = colors.live, style = MaterialTheme.typography.labelLarge)
    }
}

/** Editing never leaves the keyed transcript row. Text and timing share one clipped player. */
@Composable
internal fun InlineTurnEditor(
    document: SessionDocument, transcript: List<Utterance>, line: Utterance, edit: TranscriptEditState,
    player: SessionPlayer, controller: AppController
) {
    val colors = KikuTheme.colors
    val audio = remember(document.audioFile) { document.audioFile?.takeIf { it.isFile } }
    val duration = player.cursor.durationMs.takeIf { audio != null && it > 0 }
    val limit = duration ?: remember(transcript) { unrecordedLimit(transcript) }
    val range = (edit.pendingTime ?: edit.originalTime)?.let {
        val start = it.start.coerceAtMost(limit - 1)
        TurnRange(start, it.end.coerceIn(start + 1, limit))
    }
    val preview = rememberTimingPreview(audio?.takeIf { range != null })
    val timing = edit.timingOpen && range != null
    LaunchedEffect(timing, line.id) { preview?.stop() }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).drawBehind {
        val x = 5.dp.toPx()
        drawLine(colors.live, Offset(x, x), Offset(x, size.height - x), 3.dp.toPx(), StrokeCap.Round)
    }.padding(start = 20.dp, end = 16.dp, top = 4.dp, bottom = 6.dp)) {
        TurnHeading(line, range, edit.timeChanged, if (timing) null else preview)
        TurnInput(line, edit, timing)
        if (timing) {
            TimingPanel(document, transcript, line, range, limit, controller, preview) {
                if (edit.editingId == line.id) edit.pendingTime = it
            }
        } else if (preview?.failed == true) {
            Text("Can’t play this recording.", color = colors.error, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TurnHeading(line: Utterance, range: TurnRange?, changed: Boolean, preview: TimingPreview?) {
    val colors = KikuTheme.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(line.speaker.display, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = colors.ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            val stamp = if (range != null) "${preciseClock(range.start)} – ${preciseClock(range.end)}"
                else formatClock(line.startMs)
            Text(stamp, color = if (changed) colors.live else colors.inkMuted,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum", lineHeight = 20.sp))
        }
        if (preview != null && range != null) {
            val playing = preview.range != null
            TurnIcon(if (playing) R.drawable.ic_stop else R.drawable.ic_play,
                if (playing) "Stop" else "Play this line",
                { if (playing) preview.stop() else preview.toggle(range) },
                Modifier.testTag("edit-turn-play"), tint = colors.live)
        }
    }
}

@Composable
private fun TurnInput(line: Utterance, edit: TranscriptEditState, timing: Boolean) {
    val colors = KikuTheme.colors
    val focus = remember(line.id) { FocusRequester() }
    val blank = edit.input.text.isBlank()
    val message = "Enter text, or use Remove in the line menu."
    BasicTextField(
        value = edit.input,
        onValueChange = { if (edit.editingId == line.id) edit.input = it },
        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("edit-turn-input").semantics {
            contentDescription = "Edit transcript for ${line.speaker.display}"
            if (blank) this.error(message)
        },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.ink, fontSize = 17.sp, lineHeight = 25.sp),
        cursorBrush = SolidColor(colors.live), maxLines = 4,
        decorationBox = { input ->
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp)) { input() }
        }
    )
    if (blank) Text(message, color = colors.error, style = MaterialTheme.typography.bodyMedium)
    LaunchedEffect(focus, timing) {
        if (!timing && edit.editingId == line.id) focus.requestFocus()
    }
}

/** Keep navigation and explicit save visible even when the keyboard or waveform fills the list. */
@Composable
internal fun TurnEditBar(
    lines: List<Utterance>,
    edit: TranscriptEditState,
    player: SessionPlayer,
    list: LazyListState,
    onSave: (Utterance, String) -> Unit
) {
    val id = edit.editingId ?: return
    val index = remember(lines, id) { lines.indexOfFirst { it.id == id } }
    val line = lines.getOrNull(index)
    var confirmDiscard by remember(id) { mutableStateOf(false) }
    fun requestExit() {
        if (!edit.changed) edit.cancel() else confirmDiscard = !confirmDiscard
    }
    BackHandler { requestExit() }
    LaunchedEffect(player, list, id, index, edit.timingOpen) {
        if (edit.editingId != id) return@LaunchedEffect
        if (line == null) {
            edit.cancel()
            return@LaunchedEffect
        }
        if (player.cursor.hasAudio) player.pause()
        player.readerScrolled()
        val layout = list.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.key == id }
        val clipped = row == null || row.offset < layout.viewportStartOffset ||
            row.offset + row.size > layout.viewportEndOffset
        if (edit.timingOpen || clipped) {
            list.scrollToItem(index)
        }
    }
    if (line == null) return
    if (confirmDiscard && edit.changed) {
        DiscardTurnBar(onKeep = { confirmDiscard = false }, onDiscard = edit::cancel)
        return
    }
    val colors = KikuTheme.colors
    val stale = edit.isStale(line)
    Column(Modifier.fillMaxWidth().background(colors.surfaceRaised).testTag("edit-turn-bar")) {
        HorizontalDivider(color = colors.edge)
        if (stale) {
            Text("This line changed. Cancel and reopen it to review the new version.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = colors.error)
        }
        EditActions(edit, index, lines, !stale && edit.input.text.isNotBlank(), ::requestExit) { destination ->
            edit.finish(line, destination, onSave)
        }
    }
}

@Composable
private fun EditActions(
    edit: TranscriptEditState, index: Int, lines: List<Utterance>, valid: Boolean,
    onCancel: () -> Unit, finish: (Utterance?) -> Unit
) {
    val colors = KikuTheme.colors
    val changed = edit.changed
    val previous = lines.getOrNull(index - 1)
    val next = lines.getOrNull(index + 1)
    val canSave = valid && changed
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        TurnIcon(R.drawable.ic_close, "Cancel", onCancel, Modifier.testTag("edit-turn-cancel"))
        ToggleTiming(edit)
        TurnIcon(R.drawable.ic_chevron_left, if (changed) "Save & previous" else "Previous",
            { previous?.let(finish) }, Modifier.testTag("edit-turn-previous"), enabled = valid && previous != null)
        val hint = if (canSave && lines.size > 1) "Save & move" else "${index + 1} / ${lines.size}"
        Text(hint, Modifier.weight(1f), color = if (canSave) colors.live else colors.inkMuted,
            textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
        TurnIcon(R.drawable.ic_chevron_right, if (changed) "Save & next" else "Next",
            { next?.let(finish) }, Modifier.testTag("edit-turn-next"), enabled = valid && next != null)
        TurnIcon(R.drawable.ic_check, "Save", { finish(null) },
            Modifier.testTag("edit-turn-save").drawBehind {
                drawCircle(if (canSave) colors.live else colors.edge.copy(alpha = .5f), 19.dp.toPx())
            }, enabled = canSave, tint = colors.onLive)
    }
}

@Composable
private fun ToggleTiming(edit: TranscriptEditState) {
    val colors = KikuTheme.colors
    val focus = LocalFocusManager.current
    TurnIcon(if (edit.timingOpen) R.drawable.ic_edit else R.drawable.ic_clock,
        if (edit.timingOpen) "Edit text" else "Adjust timing", {
            if (!edit.timingOpen) focus.clearFocus()
            edit.timingOpen = !edit.timingOpen
        }, Modifier.testTag("edit-turn-timing"), enabled = edit.originalTime != null,
        tint = if (edit.timeChanged) colors.live else colors.ink)
}

@Composable
private fun DiscardTurnBar(onKeep: () -> Unit, onDiscard: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(KikuTheme.colors.surfaceRaised)
        .padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Discard this edit?", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) {
            QuietTextAction("Discard", onDiscard, Modifier.testTag("edit-turn-discard"))
            QuietPrimaryButton("Keep editing", onKeep, Modifier.testTag("edit-turn-keep"))
        }
    }
}
