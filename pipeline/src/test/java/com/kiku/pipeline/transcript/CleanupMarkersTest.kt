package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CleanupMarkersTest {

    @Test
    fun `round trip keeps order and internal paragraphs`() {
        val encoded = CleanupMarkers.encode(listOf("first line", "second line", "third"))
        val decoded = CleanupMarkers.decode(
            encoded.replace("second line", "second line\n\nnew paragraph"),
            expected = 3
        )
        assertEquals(listOf("first line", "second line\n\nnew paragraph", "third"), decoded)
    }

    @Test
    fun `missing, reordered or extra markers are rejected`() {
        assertNull(CleanupMarkers.decode("[[1]] a\n[[3]] c", expected = 3))
        assertNull(CleanupMarkers.decode("[[2]] b\n[[1]] a", expected = 2))
        assertNull(CleanupMarkers.decode("[[1]] a\n[[2]] b\n[[2]] c", expected = 2))
        assertNull(CleanupMarkers.decode("no markers here", expected = 2))
    }
}
