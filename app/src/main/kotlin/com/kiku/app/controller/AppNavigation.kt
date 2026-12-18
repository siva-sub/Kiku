package com.kiku.app.controller

/** One-shot navigation, including a source's stable transcript identity and optional real audio seek. */
enum class AppDestination { NOW, SESSIONS, CHAT, NOTES, SETTINGS }

data class AppNavigation(
    val ticket: Long,
    val destination: AppDestination,
    val sessionId: String? = null,
    val utteranceId: String? = null,
    val seekMs: Long? = null,
    val focusComposer: Boolean = false,
    val showSuggestions: Boolean = false,
    val showNotes: Boolean = false
)

data class PendingAudioSeek(val ticket: Long, val sessionId: String, val atMs: Long?, val utteranceId: String?)
