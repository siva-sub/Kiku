package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kiku.app.ui.KikuTheme

/** ReaderNotesSaver owns the text and debounce, including during rotation. Keep only UI state in the Bundle. */
@Composable
private fun rememberNoteEditor(id: String, source: String, onChange: (String) -> Unit): NoteEditor {
    val save by rememberUpdatedState(onChange)
    val saver = Saver<NoteEditor, IntArray>(
        save = { intArrayOf(it.value.selection.start, it.value.selection.end) },
        restore = { range -> NoteEditor(source, TextRange(range[0], range[1])) { save(it) } }
    )
    return rememberSaveable(id, saver = saver) { NoteEditor(source) { save(it) } }
}

/** The editor outlives the lazy item and both windows. While writing, its tools replace generation controls. */
@Composable
internal fun PersonalNotes(
    id: String,
    source: String,
    onChange: (String) -> Unit,
    listState: LazyListState,
    modifier: Modifier,
    footer: @Composable () -> Unit,
    content: LazyListScope.() -> Unit
) {
    val editor = rememberNoteEditor(id, source, onChange)
    var focused by rememberSaveable(id) { mutableStateOf(false) }
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    if (expanded) {
        FullScreenNote(editor) { resume ->
            expanded = false
            focused = resume
        }
        return
    }
    Column(modifier.fillMaxSize().imePadding()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val editorHeight = (maxHeight - 16.dp).coerceIn(64.dp, 300.dp)
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("session-notes"),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)
            ) {
                item(key = "mine-$id") {
                    val colors = KikuTheme.colors
                    val shape = MaterialTheme.shapes.large
                    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                        NoteTitle(expanded = false) { expanded = true }
                        NoteField(
                            editor, expanded = false, focusOnMount = focused,
                            modifier = Modifier.fillMaxWidth().heightIn(max = editorHeight)
                                .background(colors.surfaceRaised, shape)
                                .border(1.dp, if (focused) colors.live else colors.edge, shape)
                                .onFocusChanged { focused = it.isFocused }.padding(16.dp)
                        )
                    }
                }
                content()
            }
        }
        if (focused) NoteToolbar(editor) { focusManager.clearFocus() } else footer()
    }
}

@Composable
private fun FullScreenNote(editor: NoteEditor, onCollapse: (Boolean) -> Unit) {
    val colors = KikuTheme.colors
    Dialog(
        onDismissRequest = { onCollapse(false) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Column(
            Modifier.fillMaxSize().background(colors.surfaceRaised).testTag("my-notes-fullscreen")
                // This edge-to-edge dialog owns a new window. safeDrawing includes its IME.
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            NoteTitle(expanded = true) { onCollapse(true) }
            HorizontalDivider(color = colors.edge)
            NoteField(
                editor, expanded = true, focusOnMount = true,
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 20.dp, vertical = 16.dp)
            )
            NoteToolbar(editor) { onCollapse(false) }
        }
    }
}

@Composable
private fun NoteTitle(expanded: Boolean, onToggle: () -> Unit) {
    val colors = KikuTheme.colors
    val padding = if (expanded) Modifier.padding(start = 20.dp, end = 8.dp) else Modifier
    Row(padding.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "My notes", modifier = Modifier.weight(1f), color = colors.ink,
            fontSize = 19.sp, fontWeight = FontWeight.SemiBold
        )
        NoteScreenSizeButton(expanded, onToggle)
    }
    if (!expanded) Text(
        "Autosaves with this meeting. Included in meeting Markdown, not transcript exports.",
        color = colors.inkMuted,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(bottom = 12.dp)
    )
}

@Composable
private fun NoteField(editor: NoteEditor, expanded: Boolean, focusOnMount: Boolean, modifier: Modifier) {
    val colors = KikuTheme.colors
    val focus = remember { FocusRequester() }
    val renderer = remember(colors) { NoteMarkdown(colors.live, colors.inkMuted) }
    val style = MaterialTheme.typography.bodyLarge.copy(color = colors.ink, lineHeight = 26.sp)
    LaunchedEffect(Unit) { if (focusOnMount) focus.requestFocus() }
    BasicTextField(
        value = editor.value,
        onValueChange = editor::input,
        modifier = modifier.focusRequester(focus).noteShortcuts(editor).testTag("my-notes-input"),
        textStyle = style,
        cursorBrush = SolidColor(colors.live),
        visualTransformation = renderer,
        minLines = if (expanded) 1 else 5,
        decorationBox = { input ->
            Box {
                if (editor.value.text.isEmpty()) {
                    Text("Jot down ideas, questions or next steps…", color = colors.inkMuted, style = style)
                }
                input()
            }
        }
    )
}

private fun Modifier.noteShortcuts(editor: NoteEditor) = onPreviewKeyEvent { event ->
    if (!event.isCtrlPressed || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    when (event.key) {
        Key.B -> editor.format(NoteFormat.BOLD)
        Key.I -> editor.format(NoteFormat.ITALIC)
        Key.Z -> if (event.isShiftPressed) editor.redo() else editor.undo()
        Key.Y -> editor.redo()
        else -> return@onPreviewKeyEvent false
    }
    true
}
