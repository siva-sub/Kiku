package com.kiku.pipeline.bakeoff

import com.google.gson.JsonParser
import com.kiku.pipeline.transcript.WerScore
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Recomputes the committed host ASR rows with Kiku's own scorer, so the recorded WER cannot drift from the
 * hypotheses it claims to describe. Audio is not committed; the table is a smoke result (see the doc).
 */
class HostAsrFixtureTest {

    private val fixture = requireNotNull(javaClass.getResource("/bakeoff/asr-host-bakeoff-2026-11-01.json"))

    @Test
    fun `every recorded row matches WerScore`() {
        val rows = JsonParser.parseString(fixture.readText()).asJsonArray
        assertEquals(6, rows.size())
        for (row in rows) {
            val entry = row.asJsonObject
            val reference = entry.get("reference").asString
            val hypothesis = entry.get("hypothesis").asString
            val recorded = entry.get("wer").asDouble
            val scored = WerScore.score(reference, hypothesis).wer
            assertEquals("${entry.get("model").asString} / ${entry.get("condition").asString}", recorded, scored, 1e-9)
        }
    }
}
