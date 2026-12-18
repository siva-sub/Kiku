package com.kiku.app.ui.settings

import com.kiku.core.Verbosity
import org.junit.Assert.assertEquals
import org.junit.Test

class SuggestionsSectionTest {
    @Test
    fun `frequency describes repeated ideas rather than promising a global delay`() {
        assertEquals("Stricter checks · 90 seconds before repeats", Verbosity.QUIET.repeatDetail())
        assertEquals("Standard checks · 45 seconds before repeats", Verbosity.BALANCED.repeatDetail())
        assertEquals("More suggestions · 15 seconds before repeats", Verbosity.EAGER.repeatDetail())
    }
}
