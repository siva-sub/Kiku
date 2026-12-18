package com.kiku.app.ui.session

import androidx.compose.runtime.Composable
import com.kiku.app.controller.SessionDocument
import com.kiku.core.SpeakerProfile

/**
 * Participant management is hosted separately from transcript dialogs so the roster sheet cannot be opened by
 * a transcript tap. Link/merge callbacks are optional so a host without the atomic backend operation withholds
 * the control rather than showing a dead one; the production host supplies both.
 */
@Composable
internal fun SessionParticipantHost(
    open: Boolean,
    document: SessionDocument,
    profiles: List<SpeakerProfile>,
    onAdd: (String, String?) -> Unit,
    onRename: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onLinkProfile: ((String, String?) -> Unit)?,
    onMerge: ((String, String) -> Unit)?,
    onDismiss: () -> Unit,
    onNameSpeaker: (storageKey: String, name: String) -> Unit,
    onConfirmSpeaker: (personId: String, name: String) -> Unit,
    onMoveSpeaker: (sourceKey: String, targetKey: String?) -> Unit
) {
    if (!open) return
    ParticipantSheet(
        document = document,
        profiles = profiles,
        onAdd = onAdd,
        onRename = onRename,
        onRemove = onRemove,
        onLinkProfile = onLinkProfile,
        onMerge = onMerge,
        onDismiss = onDismiss,
        onNameSpeaker = onNameSpeaker,
        onConfirmSpeaker = onConfirmSpeaker,
        onMoveSpeaker = onMoveSpeaker
    )
}
