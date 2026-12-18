package com.kiku.pipeline.bakeoff

import com.kiku.pipeline.diarize.DiarizationScore
import com.kiku.pipeline.speaker.SpeakerEval
import com.kiku.pipeline.transcript.WerScore

/**
 * One comparable table for the model bake-off (P6): ASR word error, diarization DER, speaker precision/recall
 * and the cleanup gate.
 *
 * Every number was produced by Kiku's own scorers on Kiku's own meeting audio, which is the only way the rows
 * are comparable; a vendor's published WER/DER uses a different normaliser and is not a row here. The report is
 * a markdown table so it can be pasted into the verification docs verbatim.
 */
object BakeoffReport {

    data class AsrRow(val name: String, val result: WerScore.Report)
    data class DiarizationRow(val name: String, val result: DiarizationScore.Report)
    data class SpeakerRow(val name: String, val raw: SpeakerEval.Report, val normalised: SpeakerEval.Report?)

    /** The 14-case cleanup contract: overall gate and the digit/currency subset that int4 corrupted historically. */
    data class CleanupGate(val passed: Int, val total: Int, val numberPassed: Int, val numberTotal: Int) {
        val accepted: Boolean get() = passed >= total - 1 && numberPassed == numberTotal
    }

    fun markdown(
        asr: List<AsrRow>,
        diarization: List<DiarizationRow>,
        speakers: List<SpeakerRow>,
        cleanup: CleanupGate?,
        note: String = ""
    ): String = buildString {
        appendLine("# Kiku model bake-off")
        appendLine()
        if (note.isNotBlank()) {
            appendLine("> $note")
            appendLine()
        }
        appendLine("Every number below was produced by Kiku's own scorers on the same meeting audio.")
        appendLine()
        appendLine("## ASR")
        appendLine()
        appendLine("| run | WER | sub | del | ins | words |")
        appendLine("|---|---:|---:|---:|---:|---:|")
        for (row in asr) {
            appendLine(
                "| ${row.name} | ${percent(row.result.wer)} | ${row.result.substitutions} | " +
                    "${row.result.deletions} | ${row.result.insertions} | ${row.result.referenceWords} |"
            )
        }
        appendLine()
        appendLine("## Diarization")
        appendLine()
        appendLine("| run | DER | miss | false alarm | confusion |")
        appendLine("|---|---:|---:|---:|---:|")
        for (row in diarization) {
            appendLine(
                "| ${row.name} | ${percent(row.result.der)} | ${percent(row.result.missRate)} | " +
                    "${percent(row.result.falseAlarmRate)} | ${percent(row.result.confusionRate)} |"
            )
        }
        appendLine()
        appendLine("## Speaker naming")
        appendLine()
        appendLine("| run | precision | recall | F1 | false positives | false negatives |")
        appendLine("|---|---:|---:|---:|---:|---:|")
        for (row in speakers) {
            appendLine(scoreLine(row.name, row.raw))
            row.normalised?.let { appendLine(scoreLine("${row.name} (AS-norm)", it)) }
        }
        appendLine()
        appendLine("## Cleanup gate")
        appendLine()
        if (cleanup == null) {
            appendLine("Not run.")
        } else {
            appendLine(
                "| cases | digits/currency | accepted |\n|---|---|---|\n" +
                    "| ${cleanup.passed}/${cleanup.total} | ${cleanup.numberPassed}/${cleanup.numberTotal} | " +
                    "${if (cleanup.accepted) "yes" else "no"} |"
            )
        }
    }

    private fun scoreLine(name: String, score: SpeakerEval.Report): String =
        "| $name | ${percent(score.precision)} | ${percent(score.recall)} | ${percent(score.f1)} | " +
            "${score.falsePositives} | ${score.falseNegatives} |"

    private fun percent(value: Double): String = "%.1f%%".format(value * 100)
}
