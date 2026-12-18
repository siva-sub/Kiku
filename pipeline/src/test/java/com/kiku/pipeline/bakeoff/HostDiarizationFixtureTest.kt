package com.kiku.pipeline.bakeoff

import com.google.gson.JsonParser
import com.kiku.pipeline.diarize.DiarizationScore
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Recomputes the committed host diarization row with Kiku's own `DiarizationScore`. The audio is a synthetic
 * two-speaker mixture (alternating LibriSpeech utterances) and is not committed; the turns are.
 */
class HostDiarizationFixtureTest {

    private val fixture = requireNotNull(javaClass.getResource("/bakeoff/diarization-host-bakeoff-2026-11-01.json"))

    @Test
    fun `the recorded DER matches DiarizationScore`() {
        val root = JsonParser.parseString(fixture.readText()).asJsonObject
        val reference = turns(root.getAsJsonArray("reference"))
        assertEquals(18, reference.size)
        for (row in root.getAsJsonArray("runs")) {
            val run = row.asJsonObject
            val predicted = turns(run.getAsJsonArray("predicted"))
            val report = DiarizationScore.score(reference, predicted)
            assertEquals(
                "${run.get("name").asString} DER",
                run.get("der").asDouble,
                report.der,
                0.01
            )
            assertEquals("speakers", run.get("speakers").asInt, report.mapping.size)
        }
    }

    private fun turns(array: com.google.gson.JsonArray): List<DiarizationScore.Turn> =
        array.map { element ->
            val turn = element.asJsonObject
            DiarizationScore.Turn(
                speaker = turn.get("speaker").asString,
                startMs = (turn.get("start").asDouble * 1000).toLong(),
                endMs = (turn.get("end").asDouble * 1000).toLong()
            )
        }
}
