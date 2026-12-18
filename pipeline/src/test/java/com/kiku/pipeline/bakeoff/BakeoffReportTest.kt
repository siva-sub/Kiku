package com.kiku.pipeline.bakeoff

import com.kiku.pipeline.diarize.DiarizationScore
import com.kiku.pipeline.speaker.SpeakerEval
import com.kiku.pipeline.transcript.WerScore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BakeoffReportTest {

    private val asr = BakeoffReport.AsrRow(
        "Parakeet int8",
        WerScore.Report(wer = 0.125, substitutions = 2, deletions = 1, insertions = 0, referenceWords = 24, errors = 3)
    )

    private val diarization = BakeoffReport.DiarizationRow(
        "sherpa diarizer",
        DiarizationScore.Report(
            der = 0.25, missRate = 0.1, falseAlarmRate = 0.05, confusionRate = 0.1,
            frames = 100, mapping = emptyMap()
        )
    )

    private val speaker = BakeoffReport.SpeakerRow(
        "weSpeaker",
        SpeakerEval.Report(precision = 0.8, recall = 0.7, f1 = 0.746, truePositives = 8, falsePositives = 2, falseNegatives = 3),
        SpeakerEval.Report(precision = 0.9, recall = 0.75, f1 = 0.818, truePositives = 9, falsePositives = 1, falseNegatives = 3)
    )

    @Test
    fun `the report contains every section and row`() {
        val text = BakeoffReport.markdown(
            listOf(asr),
            listOf(diarization),
            listOf(speaker),
            BakeoffReport.CleanupGate(passed = 13, total = 14, numberPassed = 14, numberTotal = 14)
        )
        assertTrue(text.contains("## ASR"))
        assertTrue(text.contains("Parakeet int8"))
        assertTrue(text.contains("12.5%"))
        assertTrue(text.contains("## Diarization"))
        assertTrue(text.contains("sherpa diarizer"))
        assertTrue(text.contains("25.0%"))
        assertTrue(text.contains("weSpeaker (AS-norm)"))
        assertTrue(text.contains("13/14"))
        assertTrue(text.contains("yes"))
    }

    @Test
    fun `an incomplete cleanup gate is not accepted`() {
        assertFalse(BakeoffReport.CleanupGate(passed = 11, total = 14, numberPassed = 14, numberTotal = 14).accepted)
        assertFalse(BakeoffReport.CleanupGate(passed = 13, total = 14, numberPassed = 13, numberTotal = 14).accepted)
        assertTrue(BakeoffReport.CleanupGate(passed = 13, total = 14, numberPassed = 14, numberTotal = 14).accepted)
    }

    @Test
    fun `missing cleanup is reported as not run`() {
        val text = BakeoffReport.markdown(listOf(asr), emptyList(), emptyList(), null)
        assertTrue(text.contains("Not run."))
    }
}
