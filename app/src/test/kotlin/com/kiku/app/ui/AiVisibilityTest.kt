package com.kiku.app.ui

import com.kiku.app.ui.settings.SettingsPage
import com.kiku.app.ui.settings.visibleWhileAiOff
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiVisibilityTest {
    @Test
    fun `turning off AI removes Chat and redirects a saved chat destination without hiding personal notes`() {
        assertEquals(KikuTab.entries, visibleTabs(aiEnabled = true))
        assertEquals(listOf(KikuTab.NOW, KikuTab.SESSIONS, KikuTab.NOTES, KikuTab.SETTINGS),
            visibleTabs(aiEnabled = false))
        assertEquals(KikuTab.NOW, resolveTab("CHAT", aiEnabled = false))
        assertEquals(KikuTab.NOTES, resolveTab("NOTES", aiEnabled = false))
        assertEquals(KikuTab.NOW, resolveTab("obsolete", aiEnabled = true))
        assertEquals(KikuTab.CHAT, resolveTab("CHAT", aiEnabled = true))
    }

    @Test
    fun `speech setup and consent are independent from AI actions`() {
        assertEquals(listOf(Role.ASR), Role.entries.filter { it.visibleWithAi(aiEnabled = false) })
        assertTrue(Role.entries.all { it.visibleWithAi(aiEnabled = true) })
        assertEquals(setOf(SlotName.NOTES, SlotName.EMBEDDING, SlotName.DICTATION),
            SlotName.entries.filterNot { it.visibleWhileAiOff }.toSet())
    }

    @Test
    fun `AI off removes suggestions but keeps transcription and file controls`() {
        assertFalse(SettingsPage.SUGGESTIONS.available(aiEnabled = false))
        assertTrue(SettingsPage.PROVIDERS.available(aiEnabled = false))
        assertTrue(SettingsPage.FILES.available(aiEnabled = false))
        assertTrue(SettingsPage.RECORDING.available(aiEnabled = false))
        assertTrue(SettingsPage.entries.all { it.available(aiEnabled = true) })
    }
}
