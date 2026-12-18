package com.kiku.pipeline.bakeoff

import com.google.gson.JsonParser
import com.kiku.pipeline.transcript.WerScore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recomputes the on-phone ASR rows with Kiku's scorer and sanity-checks the measured real-time factors. */
class PhoneAsrFixtureTest {

    private val fixture = requireNotNull(javaClass.getResource("/bakeoff/asr-phone-bakeoff-2026-11-01.json"))

    private val reference =
        "And so my fellow Americans, ask not what your country can do for you, ask what you can do for your country."

    @Test
    fun `every phone row matches WerScore and has a credible rtf`() {
        val rows = JsonParser.parseString(fixture.readText()).asJsonArray
        assertEquals(5, rows.size())
        for (row in rows) {
            val entry = row.asJsonObject
            val scored = WerScore.score(reference, entry.get("hypothesis").asString).wer
            assertEquals(entry.get("model").asString + " " + entry.get("condition").asString,
                entry.get("wer").asDouble, scored, 1e-9)
            val rtf = entry.get("rtf").asDouble
            val expected = (entry.get("inferMs").asLong / 1000.0) / 11.0
            assertEquals(expected, rtf, 1e-3)
            assertTrue("RTF should stay under 0.5 on the phone, got $rtf", rtf < 0.5)
        }
    }
}
