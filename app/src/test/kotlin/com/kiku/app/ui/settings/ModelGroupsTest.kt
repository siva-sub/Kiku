package com.kiku.app.ui.settings

import com.kiku.core.SlotName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelGroupsTest {

    private fun choice(id: String, slot: SlotName, experimental: Boolean = false, selected: Boolean = false) =
        ModelChoice(id, slot, experimental, selected)

    @Test
    fun `groups follow the reader-facing order and omit empty groups`() {
        val sections = ModelGroups.sections(
            listOf(
                choice("cleanup-x", SlotName.DICTATION, experimental = true),
                choice("notes-qwen", SlotName.NOTES),
                choice("notes-lfm3", SlotName.NOTES, experimental = true)
            )
        )
        assertEquals(listOf("notes", "cleanup"), sections.map { it.group.id })
    }

    @Test
    fun `the selected entry is primary and plain options come before experimental ones`() {
        val sections = ModelGroups.sections(
            listOf(
                choice("notes-qwen", SlotName.NOTES),
                choice("notes-lfm3", SlotName.NOTES, experimental = true, selected = true),
                choice("notes-other", SlotName.NOTES)
            )
        )
        val notes = sections.single { it.group.id == "notes" }
        assertEquals("notes-lfm3", notes.primaryId)
        assertEquals(listOf("notes-other", "notes-qwen"), notes.otherIds)
        assertTrue(ModelGroups.note("notes-lfm3", experimental = true, selected = true) == "In use")
        assertEquals("Best quality, slower", ModelGroups.note("notes-lfm3", experimental = false, selected = false))
    }

    @Test
    fun `speaker labels and voiceprints share one section`() {
        val sections = ModelGroups.sections(
            listOf(
                choice("diarization-wespeaker", SlotName.DIARIZATION),
                choice("speaker-embedding-futo", SlotName.SPEAKER_EMBEDDING, experimental = true)
            )
        )
        val speakers = sections.single { it.group.id == "speakers" }
        assertEquals("diarization-wespeaker", speakers.primaryId)
        assertEquals(listOf("speaker-embedding-futo"), speakers.otherIds)
    }
}
