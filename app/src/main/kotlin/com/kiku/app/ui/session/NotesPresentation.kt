package com.kiku.app.ui.session

import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.SessionDocument
import com.kiku.app.controller.usesDeepSeek
import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role

internal enum class NotesDestination(val label: String) {
    DEVICE("On device"), SERVER("Local server"), CLOUD("Cloud"), DEEPSEEK("DeepSeek");

    val disclosure: String
        get() = if (this == DEVICE) "On-device summaries can use My notes without changing them."
        else "Transcript, sound cues and speaker names. My notes aren’t sent."
}

internal fun AppSnapshot.isArchived(id: String): Boolean = archivedMeetings.any { it.sessionId == id }

internal fun AppSnapshot.isDraft(id: String): Boolean = sessions.any { it.sessionId == id && it.unfinished }

/** An open document can outlive its library entry while a move is being applied. */
internal fun AppSnapshot.availableToAi(id: String): Boolean =
    liveSessionId != id && !isArchived(id) && !isDraft(id) && trashedMeetings.none { it.sessionId == id }

/** Null hides creation, regeneration, templates and progress, not previously saved versions. */
internal fun AppSnapshot.notesDestination(document: SessionDocument): NotesDestination? {
    if (!aiEnabled || !availableToAi(document.id)) return null
    if (document.transcript.none { !it.hiddenByUser && it.droppedReason == null && it.displayText.isNotBlank() }) {
        return null
    }
    return when (providers.firstOrNull { it.role == Role.NOTES }?.providerClass) {
        ProviderClass.LOCAL_SERVER -> NotesDestination.SERVER
        ProviderClass.NETWORK -> if (usesDeepSeek(Role.NOTES)) NotesDestination.DEEPSEEK else NotesDestination.CLOUD
        ProviderClass.ON_DEVICE -> NotesDestination.DEVICE
        else -> null
    }
}

internal data class NoteLine(val index: Int, val bullet: NoteBullet, val actions: List<ActionItem>)

/** Group for reading without changing the positions used for edits or guessing an owner from a speaker. */
internal fun NoteVersion.readingSections(): Map<BulletKind, List<NoteLine>> {
    val byTask = actionItems.groupBy { it.task }
    return bullets.mapIndexed { index, bullet ->
        val actions = if (bullet.kind == BulletKind.ACTION) byTask[bullet.text].orEmpty() else emptyList()
        NoteLine(index, bullet, actions)
    }.groupBy { it.bullet.kind }
}
