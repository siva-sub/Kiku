package com.kiku.pipeline.meeting

import com.kiku.core.TitleSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The derivation chain from ADR-0016 as amended by ADR-0027: manual → calendar → topic (with participants) →
 * participants → "Meeting". Pure, so it runs everywhere.
 */
class TitleDeriverTest {

    @Test
    fun `a typed title always wins`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(
                manualTitle = "Q3 pricing — my own words",
                calendarTitle = "Weekly sync",
                currentTopic = "Pricing",
                participants = listOf("Ana")
            )
        )
        assertEquals(TitleSource.USER, title.source)
        assertEquals("Q3 pricing — my own words", title.text)
    }

    @Test
    fun `the calendar title beats everything derived`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(calendarTitle = "Acme renewal", currentTopic = "Seat count", participants = listOf("Ana"))
        )
        assertEquals(TitleSource.CALENDAR, title.source)
        assertEquals("Acme renewal", title.text)
    }

    @Test
    fun `a useful topic gains the identified participants`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(currentTopic = "Seat expansion", participants = listOf("Ana", "Ben"))
        )
        assertEquals(TitleSource.TOPIC, title.source)
        assertEquals("Seat expansion — Ana, Ben", title.text)
    }

    @Test
    fun `a generic topic falls through to the participants`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(currentTopic = "Sync", participants = listOf("Ana", "Ben"))
        )
        assertEquals(TitleSource.PARTICIPANTS, title.source)
        assertEquals("Meeting with Ana, Ben", title.text)
        assertTrue("the rejected topic must be offered back", title.rejected.any { it.text == "Sync" })
    }

    @Test
    fun `a repeated transcript topic fills the gap left by a generic live topic`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(
                currentTopic = "Sync",
                transcriptTopic = "Acme renewal",
                participants = listOf("Ana", "Ben")
            )
        )
        assertEquals(TitleSource.TOPIC, title.source)
        assertEquals("Acme renewal — Ana, Ben", title.text)
        assertTrue("the generic live topic must be offered back", title.rejected.any { it.text == "Sync" })
    }

    @Test
    fun `a repeated transcript topic beats the participants-only fallback`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(transcriptTopic = "SSO timeline", participants = listOf("Ana"))
        )
        assertEquals(TitleSource.TOPIC, title.source)
        assertEquals("SSO timeline — Ana", title.text)
    }

    @Test
    fun `a generic transcript topic is ignored like a generic live topic`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(transcriptTopic = "Sync", participants = listOf("Ana"))
        )
        assertEquals(TitleSource.PARTICIPANTS, title.source)
        assertEquals("Meeting with Ana", title.text)
    }

    @Test
    fun `a user title still wins over a transcript topic`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(
                manualTitle = "My name for it",
                transcriptTopic = "Acme renewal",
                participants = listOf("Ana")
            )
        )
        assertEquals(TitleSource.USER, title.source)
        assertEquals("My name for it", title.text)
    }

    @Test
    fun `nothing known still produces a title, and says it is a fallback`() {
        val title = TitleDeriver.derive(TitleDeriver.Inputs())
        assertEquals(TitleSource.FALLBACK, title.source)
        assertEquals("Meeting", title.text)
    }

    @Test
    fun `blank and whitespace inputs are ignored rather than becoming titles`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(
                manualTitle = "   ",
                calendarTitle = "  ",
                currentTopic = "\t",
                transcriptTopic = "\n",
                participants = listOf(" ")
            )
        )
        assertEquals(TitleSource.FALLBACK, title.source)
        assertEquals("Meeting", title.text)
    }

    @Test
    fun `a long participant list is capped so the title still fits a header`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(currentTopic = "Roadmap review", participants = listOf("Ana", "Ben", "Cleo", "Dev", "Eli"))
        )
        assertEquals("Roadmap review — Ana, Ben, Cleo, +2", title.text)
    }

    @Test
    fun `duplicate participants collapse`() {
        val title = TitleDeriver.derive(
            TitleDeriver.Inputs(currentTopic = "Hiring", participants = listOf("Ana", "ana", "Ana"))
        )
        assertEquals("Hiring — Ana, ana", title.text)
    }
}
