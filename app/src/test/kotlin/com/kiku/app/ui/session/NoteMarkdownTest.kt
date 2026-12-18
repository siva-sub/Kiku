package com.kiku.app.ui.session

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteMarkdownTest {
    private val renderer = NoteMarkdown(Color.Blue, Color.Gray)

    @Test
    fun existingMarkdownIsStyledInTheFieldWithoutShowingItsDelimiters() {
        val source = "# Plan\n- **ship**\n- [ ] _draft_\n- [x] done\n> *quote*\n1. `a_b` ~~cut~~"
        val result = renderer.filter(AnnotatedString(source)).text
        assertEquals("Plan\n• ship\n☐ draft\n☑ done\n▎ quote\n1. a_b cut", result.text)
        fun styles(word: String) = result.spanStyles.filter {
            it.start <= result.text.indexOf(word) && it.end >= result.text.indexOf(word) + word.length
        }.map { it.item }
        assertTrue(styles("Plan").any { it.fontSize.value > 1f })
        assertTrue(styles("ship").any { it.fontWeight == FontWeight.Bold })
        assertTrue(styles("draft").any { it.fontStyle == FontStyle.Italic })
        assertTrue(styles("done").any { it.textDecoration == TextDecoration.LineThrough })
        assertTrue(styles("a_b").any { it.fontFamily == FontFamily.Monospace })
        assertTrue(styles("cut").any { it.textDecoration == TextDecoration.LineThrough })
    }

    @Test
    fun nestedStylesAreComposedButLiteralsAreKept() {
        val source = "**ship *today*** and ***soon*** · foo_bar_baz · 2 * 3 * 4 · `**raw**` · **open"
        val result = renderer.filter(AnnotatedString(source)).text
        assertEquals("ship today and soon · foo_bar_baz · 2 * 3 * 4 · **raw** · **open", result.text)
        for (word in listOf("today", "soon")) {
            val pos = result.text.indexOf(word)
            val spans = result.spanStyles.filter { it.start <= pos && it.end > pos }
            assertTrue(spans.any { it.item.fontStyle == FontStyle.Italic })
            assertTrue(spans.any { it.item.fontWeight == FontWeight.Bold })
        }
    }

    @Test
    fun visualOffsetsAreMonotonicAndEveryDisplayedPositionRoundTripsToSource() {
        val samples = listOf("", "# ", "- [x] ", "## **今日**\n> Hi _there_!\n- [ ] ship 🎉",
            "**a** _b_\n\n### `code`\n", "**outer *inner***\n***both***")
        for (source in samples) {
            val result = renderer.filter(AnnotatedString(source))
            val mapping = result.offsetMapping
            val original = (0..source.length).map(mapping::originalToTransformed)
            assertEquals(original.sorted(), original)
            assertEquals(0, original.first())
            assertEquals(result.text.length, original.last())
            val visual = (0..result.text.length).map(mapping::transformedToOriginal)
            assertEquals(visual.sorted(), visual)
            visual.forEachIndexed { index, offset -> assertEquals(index, original[offset]) }
        }
        val mapping = renderer.filter(AnnotatedString("# **ship**")).offsetMapping
        assertEquals(4, mapping.transformedToOriginal(0))
        assertEquals(8, mapping.transformedToOriginal(4))
    }
}
