package com.kiku.app.ui.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** One source buffer shared by compact and fullscreen editing. The controller owns the durable draft. */
internal class NoteEditor(
    source: String,
    selection: TextRange = TextRange(source.length),
    private val onChange: (String) -> Unit
) {
    var value by mutableStateOf(TextFieldValue(source, selection))
        private set
    private val previous = mutableStateListOf<TextFieldValue>()
    private val future = mutableStateListOf<TextFieldValue>()
    private var pending by mutableStateOf(emptySet<NoteFormat>())
    val canUndo get() = previous.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun active(format: NoteFormat): Boolean = value.hasFormat(format) xor (format in pending)

    fun format(format: NoteFormat) {
        when {
            !format.inline -> change(value.toggleNoteMarker(format.marker))
            !value.selection.collapsed -> change(value.toggleNoteStyle(format))
            else -> toggleTyping(format)
        }
    }

    private fun toggleTyping(format: NoteFormat) {
        val cursor = value.selection.start
        val line = value.text.noteLines(value.selection).first()
        val span = line.spans(value.text).firstOrNull {
            it.format == format && cursor in listOf(it.start, it.close)
        }
        if (span != null) {
            val outside = if (span.close == cursor) span.end else span.open
            value = value.copy(selection = TextRange(outside), composition = null)
        } else {
            pending = if (format in pending) pending - format else pending + format
        }
    }

    fun input(next: TextFieldValue) {
        val cursor = value.selection.start
        val inserted = next.text.length - value.text.length
        val updated = when {
            next.text == value.text -> next
            pending.isNotEmpty() && inserted > 0 && next.selection == TextRange(cursor + inserted) -> {
                val selected = next.copy(selection = TextRange(cursor, cursor + inserted))
                val styled = pending.fold(selected) { field, format -> field.toggleNoteStyle(format) }
                styled.copy(selection = TextRange(styled.selection.end))
            }
            else -> value.editNote(next)
        }
        change(updated)
    }

    private fun change(next: TextFieldValue) {
        if (next.selection != value.selection || next.text != value.text) pending = emptySet()
        if (next.text != value.text) {
            future.clear()
            previous.add(value.copy(composition = null))
            // Bound history for both short notes and large pasted documents.
            while (previous.size > 1 && (previous.size > 64 || previous.sumOf { it.text.length } > 1_000_000)) {
                previous.removeAt(0)
            }
        }
        publish(next)
    }

    fun undo() = restore(previous, future)
    fun redo() = restore(future, previous)

    private fun restore(from: MutableList<TextFieldValue>, to: MutableList<TextFieldValue>) {
        if (from.isEmpty()) return
        pending = emptySet()
        to.add(value.copy(composition = null))
        publish(from.removeAt(from.lastIndex))
    }

    private fun publish(next: TextFieldValue) {
        val changed = next.text != value.text
        value = next
        if (changed) onChange(next.text)
    }
}
