package com.kiku.pipeline.meeting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MetadataEditTest {
    @Test fun `title and tags are single line and retain the first spelling of each distinct tag`() {
        val edit = MetadataEdit("  Project\n  notes  ", listOf(" #Team   A ", "team a", "##预算", "", "#", "C#"))
        assertNull(edit.error)
        assertEquals("Project notes", edit.title)
        assertEquals(listOf("Team A", "预算", "C#"), edit.tags)
    }

    @Test fun `blank unsafe or oversized edits are rejected rather than silently truncated`() {
        val tags = (1..10).map { "tag $it" }
        assertNull(MetadataEdit("x".repeat(120), tags).error)
        assertNull(MetadataEdit("Title", listOf("x".repeat(48))).error)
        assertNotNull(MetadataEdit("  ", emptyList()).error)
        assertNotNull(MetadataEdit("x".repeat(121), emptyList()).error)
        assertNotNull(MetadataEdit("Title", tags + "Extra").error)
        assertNotNull(MetadataEdit("Title", listOf("x".repeat(49))).error)
        assertNotNull(MetadataEdit("Title", listOf("bad\u0000tag")).error)
        assertNotNull(MetadataEdit("bad\u0000title", emptyList()).error)
    }
}
