package com.kiku.app.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownCopyTest {

    private val meeting = """
        ---
        schema: openoats/v1
        title: Acme renewal
        x_kiku_session_id: s1
        x_kiku_capture_tier: MIC_ONLY
        x_kiku_phase: DONE
        ---

        # Acme renewal

        ## Transcript

        [00:00:03] **You:** Hello.
    """.trimIndent()

    @Test
    fun privateMetadataIsRemovedButTheStandardFrontmatterSurvives() {
        val copied = markdownWithoutKikuMetadata(meeting)
        assertFalse(copied.contains("x_kiku_"))
        assertTrue(copied.contains("schema: openoats/v1"))
        assertTrue(copied.contains("title: Acme renewal"))
        assertTrue(copied.contains("[00:00:03] **You:** Hello."))
    }

    @Test
    fun markdownWithoutFrontmatterIsCopiedUnchanged() {
        val body = "# Standup\n\nNo frontmatter here."
        assertEquals(body, markdownWithoutKikuMetadata(body))
    }

    @Test
    fun unterminatedFrontmatterIsNotRewritten() {
        val broken = "---\ntitle: Half a file\n# Body"
        assertEquals(broken, markdownWithoutKikuMetadata(broken))
    }
}
