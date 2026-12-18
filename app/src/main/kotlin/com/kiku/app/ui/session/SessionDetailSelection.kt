package com.kiku.app.ui.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kiku.app.player.SessionPlayer
import com.kiku.core.Citation
import com.kiku.core.Utterance

/**
 * Which line the reader is looking at and which pane is showing. Opening a citation keeps its stable id
 * and timestamp even when the source is no longer visible, and explains the missing line instead of
 * silently doing nothing.
 */
internal class SessionDetailSelection(initialPane: SessionPane) {
    var pane by mutableStateOf(initialPane)
    var selectedId by mutableStateOf<String?>(null)
    var focusLineId by mutableStateOf<String?>(null)
    var citationNotice by mutableStateOf<String?>(null)

    fun openCitation(
        cited: Citation,
        transcript: List<Utterance>,
        hiddenUtteranceIds: Set<String>,
        hasAudio: Boolean,
        canUndo: Boolean,
        player: SessionPlayer
    ) {
        pane = SessionPane.TRANSCRIPT
        selectedId = cited.utteranceId
        focusLineId = cited.utteranceId
        citationNotice = if (citationSourceState(cited.utteranceId, transcript) ==
            CitationSourceState.VISIBLE
        ) {
            null
        } else {
            citationNotice(
                hidden = cited.utteranceId in hiddenUtteranceIds,
                hasAudio = hasAudio,
                canUndo = canUndo
            )
        }
        player.resumeFollowing()
        if (hasAudio) player.seekTo(cited.atMs)
    }
}
