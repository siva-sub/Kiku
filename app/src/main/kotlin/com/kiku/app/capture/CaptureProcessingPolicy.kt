package com.kiku.app.capture

/** What the service should do when the post-capture hold changes; Android FGS work belongs to the service. */
internal sealed interface ProcessingAction {
    /** The hold is recorded while capture still owns the foreground; no notification change yet. */
    data object Stored : ProcessingAction

    /** The session's post-processing notification should be shown or its message updated. */
    data class Show(val message: String) : ProcessingAction

    /** No session owns post-processing; the service must leave the foreground. */
    data object Release : ProcessingAction
}

/**
 * The one pure policy for the post-capture foreground hold: which session owns it, whether a terminal capture
 * event keeps it, and whether a stale session id may release it. The service still owns the Android FGS type
 * transition and notification; this class only decides the hold's lifetime.
 */
internal class CaptureProcessingPolicy {

    private val lock = Any()
    private var activeSessionId: String? = null
    private var held: Held? = null

    /** Called when a session has been prepared and is allowed to own a hold. */
    fun startSession(sessionId: String) = synchronized(lock) { activeSessionId = sessionId }

    /**
     * Applies an explicit hold command. Returns null when the id is stale and the command must be ignored, so a
     * previous session's cleanup cannot end the hold of a newer recording.
     */
    fun keepProcessing(sessionId: String, enabled: Boolean, message: String): ProcessingAction? = synchronized(lock) {
        if (enabled) {
            val active = activeSessionId
            if (active != null) {
                if (active != sessionId) return null
                held = Held(sessionId, message)
                return ProcessingAction.Stored
            }
            if (held?.sessionId != sessionId) return null
            held = Held(sessionId, message)
            return ProcessingAction.Show(message)
        }
        if (held?.sessionId != sessionId) return null
        held = null
        return if (activeSessionId == null) ProcessingAction.Release else ProcessingAction.Stored
    }

    /**
     * Called after the terminal capture state is published and the session slot is reset. Only a capture stop
     * that produced a result may retain the service; cancel and a failed setup release it immediately.
     */
    fun finishSession(sessionId: String?, processed: Boolean): ProcessingAction = synchronized(lock) {
        activeSessionId = null
        if (sessionId == null) {
            held = null
            return ProcessingAction.Release
        }
        val message = held?.takeIf { it.sessionId == sessionId }?.message
        return if (processed && message != null) {
            ProcessingAction.Show(message)
        } else {
            if (held?.sessionId == sessionId) held = null
            ProcessingAction.Release
        }
    }

    fun clear() = synchronized(lock) {
        activeSessionId = null
        held = null
    }

    private data class Held(val sessionId: String, val message: String)
}
