package com.kiku.app.ui.session

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.formatClock
import com.kiku.core.Utterance

@Composable
internal fun EditingHeader(title: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("Edit transcript", color = KikuTheme.colors.live, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun InlineTurnEditor(line: Utterance, edit: TranscriptEditState) {
    val focus = remember(line.id) { FocusRequester() }
    val blank = edit.input.text.isBlank()
    OutlinedTextField(
        value = edit.input, onValueChange = { edit.input = it },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .focusRequester(focus).testTag("edit-turn-input"),
        label = { Text("${line.speaker.display}  ·  ${formatClock(line.startMs)}",
            maxLines = 1, overflow = TextOverflow.Ellipsis) },
        isError = blank, minLines = 2, maxLines = 4,
        supportingText = if (blank) ({ Text("Enter text, or use Remove in the line menu.") }) else null,
        textStyle = MaterialTheme.typography.bodyLarge, shape = MaterialTheme.shapes.medium
    )
    LaunchedEffect(focus) { if (!edit.timingOpen) focus.requestFocus() }
}

/** Keep save and cancel visible when the keyboard or expanded waveform obscures the next row. */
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
    val next = lines.getOrNull(index + 1)
    var confirmDiscard by remember(id) { mutableStateOf(false) }
    fun requestExit() {
        if (!edit.changed) edit.cancel() else confirmDiscard = !confirmDiscard
    }
    BackHandler { requestExit() }
    LaunchedEffect(id, index, edit.timingOpen) {
        if (line == null) {
            edit.cancel()
        } else {
            if (player.cursor.isPlaying) player.pause()
            player.readerScrolled()
            val visible = list.layoutInfo.visibleItemsInfo.any { it.key == id }
            if (!visible || edit.timingOpen) list.scrollToItem(index)
        }
    }
    if (line == null) return
    val stale = line.displayText != edit.original || edit.originalTime?.let {
        line.startMs != it.start || line.endMs != it.end
    } == true
    if (confirmDiscard && edit.changed) {
        DiscardTurnBar(onKeep = { confirmDiscard = false }, onDiscard = edit::cancel)
        return
    }
    val valid = !stale && edit.input.text.isNotBlank()
    fun finish(advance: Boolean) {
        if (!valid || edit.editingId != id) return
        if (edit.changed) onSave(line, edit.input.text.trim())
        if (advance && next != null) edit.begin(next, 0) else edit.cancel()
    }
    Column(Modifier.fillMaxWidth().background(KikuTheme.colors.surfaceRaised).testTag("edit-turn-bar")) {
        if (stale) {
            Text("This line changed. Cancel and reopen it to review the new text.",
                modifier = Modifier.padding(12.dp), color = KikuTheme.colors.error)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            QuietTextAction("Cancel", ::requestExit, Modifier.testTag("edit-turn-cancel"))
            Spacer(Modifier.weight(1f))
            if (next != null) {
                QuietTextAction(if (edit.changed) "Save & next" else "Next", { finish(true) },
                    modifier = Modifier.testTag("edit-turn-next"), enabled = valid)
            }
            QuietPrimaryButton("Save", { finish(false) },
                modifier = Modifier.testTag("edit-turn-save"), enabled = valid && edit.changed)
        }
    }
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
