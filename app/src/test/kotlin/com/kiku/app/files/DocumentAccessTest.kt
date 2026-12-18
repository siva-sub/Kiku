package com.kiku.app.files

import org.junit.Assert.assertEquals
import org.junit.Test

class DocumentAccessTest {
    @Test
    fun meetingExportsStripPrivateFieldsEvenWithAnImportedBomAndIndentation() {
        val meeting = "\uFEFF---\r\nschema: openoats/v1\r\n  x_kiku_note_versions: old\r\n" +
            "x_kiku_session_id: secret\r\n---\r\n## My notes\r\nx_kiku_body stays"
        assertEquals(
            "---\nschema: openoats/v1\n---\n## My notes\nx_kiku_body stays",
            DocumentAccess.publicMarkdown(meeting)
        )
    }
}
