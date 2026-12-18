package com.kiku.app.ui

import androidx.annotation.DrawableRes

/**
 * Five destinations backed by production controller actions (ADR-0029).
 */
internal enum class KikuTab(
    val label: String,
    @param:DrawableRes val icon: Int
) {
    NOW("Now", com.kiku.app.R.drawable.ic_now),
    SESSIONS("Sessions", com.kiku.app.R.drawable.ic_sessions),
    CHAT("Chat", com.kiku.app.R.drawable.ic_chat),
    NOTES("Notes", com.kiku.app.R.drawable.ic_notes),
    SETTINGS("Settings", com.kiku.app.R.drawable.ic_settings)
}
