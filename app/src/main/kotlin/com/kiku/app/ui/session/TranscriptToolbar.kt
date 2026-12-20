package com.kiku.app.ui.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.ui.KikuTheme
import com.kiku.core.Utterance

/** Use the platform sensitive flag so the keyboard and clipboard preview do not display private text. */
internal fun copyTurns(context: Context, lines: List<Utterance>) {
    if (lines.isEmpty()) return
    val text = copiedWords(lines)
    if (text.toByteArray().size > 200_000) {
        Toast.makeText(context, "Select fewer words or use Export or share.", Toast.LENGTH_SHORT).show()
        return
    }
    val clip = ClipData.newPlainText("Transcript selection", text)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

@Composable
internal fun SelectionToolbar(
    edit: TranscriptEditState, lines: List<Utterance>, onAssign: () -> Unit, onRemove: (Set<String>) -> Unit
) {
    val context = LocalContext.current
    val ids = edit.selectedIds
    val chosen = remember(lines, ids) { selectedTurns(lines, ids) }
    val all = chosen.isNotEmpty() && chosen.size == lines.size
    var confirming by remember(ids, lines) { mutableStateOf(false) }
    BackHandler(edit.assignLines == null && !confirming) { edit.stopSelecting() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TurnIcon(R.drawable.ic_close, "Cancel selection", edit::stopSelecting,
                Modifier.testTag("transcript-cancel-selection"))
            Text("${chosen.size} selected", Modifier.weight(1f).testTag("transcript-selected-count"),
                style = MaterialTheme.typography.titleMedium, color = KikuTheme.colors.ink)
            TurnIcon(R.drawable.ic_turn_range, "Include turns in between",
                { edit.selectedIds = extendSelection(lines, ids) },
                Modifier.testTag("transcript-select-range"), enabled = chosen.size >= 2 && !all)
            TurnIcon(if (all) R.drawable.ic_check else R.drawable.ic_select_all,
                if (all) "Deselect all" else "Select all", { edit.selectedIds = selectAllOrNone(lines, ids) },
                Modifier.testTag("transcript-select-all"), enabled = lines.isNotEmpty())
        }
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val enabled = chosen.isNotEmpty()
            val hint = if (enabled) "${com.kiku.app.ui.formatClock(chosen.first().startMs)}  –  " +
                com.kiku.app.ui.formatClock(chosen.maxOf { it.endMs }) else "Tap turns to select"
            Text(hint, Modifier.weight(1f), color = KikuTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall)
            TurnIcon(R.drawable.ic_copy, "Copy text", { copyTurns(context, chosen) },
                Modifier.testTag("transcript-batch-copy"), enabled)
            TurnIcon(R.drawable.ic_voice_profile, "Assign speaker", onAssign,
                Modifier.testTag("transcript-batch-assign"), enabled)
            TurnIcon(R.drawable.ic_trash, "Remove from view", { confirming = true },
                Modifier.testTag("transcript-batch-remove"), enabled, KikuTheme.colors.error)
        }
    }
    if (confirming && chosen.isNotEmpty()) {
        RemoveTranscriptTurnDialog(chosen.first(), onConfirm = {
            confirming = false
            onRemove(chosen.mapTo(linkedSetOf()) { it.id })
            edit.stopSelecting()
        }, onDismiss = { confirming = false }, count = chosen.size)
    }
}

@Composable
internal fun FindTurnsBar(edit: TranscriptEditState, lines: List<Utterance>, listState: LazyListState) {
    val matches = remember(lines, edit.query) { findTurns(lines, edit.query) }
    val focus = remember { FocusRequester() }
    val position = matches.indexOfFirst { it.id == edit.foundId }.coerceAtLeast(0)
    val colors = KikuTheme.colors
    fun close() {
        edit.finding = false
        edit.query = ""
        edit.foundId = null
    }
    fun move(delta: Int) {
        if (matches.isNotEmpty()) edit.foundId = matches[(position + delta).mod(matches.size)].id
    }
    BackHandler { close() }
    LaunchedEffect(focus) { focus.requestFocus() }
    LaunchedEffect(matches, position) {
        val match = matches.getOrNull(position)
        edit.foundId = match?.id
        if (match != null) listState.scrollToItem(lines.indexOf(match))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TurnIcon(R.drawable.ic_close, "Close find", ::close)
        BasicTextField(edit.query, { edit.query = it; edit.foundId = null },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(focus)
                .testTag("transcript-find-query").padding(vertical = 12.dp),
            singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.ink),
            cursorBrush = SolidColor(colors.ink), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { move(1) }),
            decorationBox = { input ->
                androidx.compose.foundation.layout.Box {
                    if (edit.query.isEmpty()) Text("Find in transcript", color = colors.inkMuted, maxLines = 1)
                    input()
                }
            })
        val count = if (matches.isEmpty()) "0" else "${position + 1}/${matches.size}"
        if (edit.query.isNotBlank()) Text(count, style = MaterialTheme.typography.labelMedium, color = colors.inkMuted)
        TurnIcon(R.drawable.ic_chevron_left, "Previous match", { move(-1) }, enabled = matches.size > 1)
        TurnIcon(R.drawable.ic_chevron_right, "Next match", { move(1) }, enabled = matches.size > 1)
    }
}
