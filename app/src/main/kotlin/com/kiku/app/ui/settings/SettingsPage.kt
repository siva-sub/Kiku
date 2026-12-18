package com.kiku.app.ui.settings

import com.kiku.core.SlotName

internal enum class SettingsPage(val title: String) {
    RECORDING("Recording"),
    SPEAKERS("Speaker profiles"),
    FILES("Files & folders"),
    APPEARANCE("Appearance"),
    PROVIDERS("Setup & providers"),
    SUGGESTIONS("Live suggestions"),
    MODELS("Models & storage"),
    LAB("Lab");

    fun available(aiEnabled: Boolean): Boolean = aiEnabled || this != SUGGESTIONS
}

/** Speech, voice identification and activity detection remain useful without generative features. */
internal val SlotName.visibleWhileAiOff: Boolean
    get() = this != SlotName.NOTES && this != SlotName.EMBEDDING && this != SlotName.DICTATION
