package com.kiku.app.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.setValue
import com.kiku.core.Utterance

/**
 * Dialog and selection state for the transcript-correction surface. It is a plain state holder so the screen
 * body stays declarative and no dialog can be opened by a recomposition.
 */
internal class TranscriptEditState {
    var selectionMode by mutableStateOf(false)
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
    var turnActions by mutableStateOf<Utterance?>(null)
    var viewOriginal by mutableStateOf<Utterance?>(null)
    var removeTurn by mutableStateOf<Utterance?>(null)
    var assignLines by mutableStateOf<List<Utterance>?>(null)
    var manualTurnOpen by mutableStateOf(false)
    var insertAt by mutableStateOf<Long?>(null)
    var finding by mutableStateOf(false)
    val reading: Boolean get() = editingId == null && !selectionMode && !finding
    var query by mutableStateOf("")
    var foundId by mutableStateOf<String?>(null)
    var timingOpen by mutableStateOf(false)
    var pendingTime by mutableStateOf<TurnRange?>(null)
    var originalTime by mutableStateOf<TurnRange?>(null)
        private set

    var editingId by mutableStateOf<String?>(null)
        private set
    var original by mutableStateOf("")
        private set
    var input by mutableStateOf(TextFieldValue())
    val changed get() = original.trim() != input.text.trim() || timeChanged
    val timeChanged get() = pendingTime != null && pendingTime != originalTime

    private fun Utterance.validRange() = if (startMs >= 0 && endMs > startMs) TurnRange(startMs, endMs) else null

    fun isStale(line: Utterance): Boolean =
        editingId != line.id || line.displayText != original || line.validRange() != originalTime

    fun begin(line: Utterance, at: Int = line.displayText.length) {
        stopSelecting()
        timingOpen = false
        pendingTime = null
        originalTime = line.validRange()
        original = line.displayText
        input = TextFieldValue(original, TextRange(at.coerceIn(0, original.length)))
        editingId = line.id
    }

    /** Save the current draft before replacing its range. A null destination exits editing. */
    fun finish(line: Utterance, destination: Utterance?, onSave: (Utterance, String) -> Unit) {
        if (isStale(line) || input.text.isBlank()) return
        if (changed) onSave(line, input.text.trim())
        if (destination == null) {
            cancel()
        } else {
            val keepTiming = timingOpen
            begin(destination, 0)
            timingOpen = keepTiming && originalTime != null
        }
    }

    fun cancel() {
        editingId = null
        timingOpen = false
        pendingTime = null
        originalTime = null
        original = ""
        input = TextFieldValue()
    }

    fun toggleSelection(id: String) {
        selectedIds = toggleSelection(selectedIds, id)
    }

    fun clearSelection() {
        selectedIds = emptySet()
    }

    fun stopSelecting() {
        selectionMode = false
        selectedIds = emptySet()
    }

    companion object {
        // Only an explicit edit survives recreation. Never store an entire meeting in a Bundle.
        val Saver = listSaver<TranscriptEditState, Any>(
            save = { state ->
                val value = state.input
                // A very long paste must not overflow Android’s shared lifecycle transaction.
                if (state.original.length + value.text.length > 32_000) emptyList()
                else listOf(state.editingId.orEmpty(), state.original, value.text,
                    value.selection.start, value.selection.end, state.timingOpen,
                    state.originalTime?.start ?: -1L, state.originalTime?.end ?: -1L,
                    state.pendingTime?.start ?: -1L, state.pendingTime?.end ?: -1L)
            },
            restore = { saved ->
                TranscriptEditState().apply {
                    editingId = (saved[0] as String).ifEmpty { null }
                    original = saved[1] as String
                    input = TextFieldValue(saved[2] as String, TextRange(saved[3] as Int, saved[4] as Int))
                    timingOpen = saved.getOrNull(5) == true
                    fun range(i: Int): TurnRange? {
                        val start = saved.getOrNull(i) as? Long ?: return null
                        val end = saved.getOrNull(i + 1) as? Long ?: return null
                        return if (start >= 0 && end > start) TurnRange(start, end) else null
                    }
                    originalTime = range(6)
                    pendingTime = range(8)
                }
            }
        )
    }
}

@Composable
internal fun rememberTranscriptEditState(sessionId: String): TranscriptEditState =
    rememberSaveable(sessionId, saver = TranscriptEditState.Saver) { TranscriptEditState() }
