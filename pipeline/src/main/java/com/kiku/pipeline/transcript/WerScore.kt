package com.kiku.pipeline.transcript

/**
 * Word error rate for the ASR bake-off (P6): substitutions + deletions + insertions over reference words.
 *
 * It is deliberately plain: lowercased, punctuation stripped, whitespace collapsed, then word-level
 * Levenshtein. That matches the normalisation most published tables use, but this score is only ever compared
 * against another run of *this* scorer on *our* audio — a vendor's WER uses its own normaliser and is not
 * comparable (docs/research/model-bakeoff/hf-models.md says the same).
 */
object WerScore {

    data class Report(
        val wer: Double,
        val substitutions: Int,
        val deletions: Int,
        val insertions: Int,
        val referenceWords: Int,
        val errors: Int
    )

    fun score(reference: String, hypothesis: String, normalize: Boolean = true): Report {
        val ref = tokens(reference, normalize)
        val hyp = tokens(hypothesis, normalize)
        if (ref.isEmpty()) {
            return Report(if (hyp.isEmpty()) 0.0 else 1.0, 0, 0, hyp.size, 0, hyp.size)
        }
        val distance = distance(ref, hyp)
        return Report(
            wer = distance.total.toDouble() / ref.size,
            substitutions = distance.substitutions,
            deletions = distance.deletions,
            insertions = distance.insertions,
            referenceWords = ref.size,
            errors = distance.total
        )
    }

    fun tokens(text: String, normalize: Boolean = true): List<String> {
        val base = if (normalize) text.lowercase() else text
        val stripped = if (normalize) base.replace(Regex("[^\\p{L}\\p{N}' ]"), " ") else base
        return stripped.split(Regex("\\s+")).filter { it.isNotBlank() }
    }

    private data class Distance(val substitutions: Int, val deletions: Int, val insertions: Int) {
        val total: Int get() = substitutions + deletions + insertions
    }

    private class Cell(val cost: Int, val substitutions: Int, val deletions: Int, val insertions: Int)

    private fun distance(reference: List<String>, hypothesis: List<String>): Distance {
        val rows = Array(reference.size + 1) { Array(hypothesis.size + 1) { Cell(0, 0, 0, 0) } }
        for (i in 1..reference.size) rows[i][0] = Cell(i, 0, i, 0)
        for (j in 1..hypothesis.size) rows[0][j] = Cell(j, 0, 0, j)
        for (i in 1..reference.size) {
            for (j in 1..hypothesis.size) {
                rows[i][j] = bestCell(rows, i, j, reference[i - 1] == hypothesis[j - 1])
            }
        }
        val result = rows[reference.size][hypothesis.size]
        return Distance(result.substitutions, result.deletions, result.insertions)
    }

    private fun bestCell(rows: Array<Array<Cell>>, i: Int, j: Int, same: Boolean): Cell {
        val previous = rows[i - 1][j - 1]
        val delta = if (same) 0 else 1
        val substitute = Cell(
            previous.cost + delta,
            previous.substitutions + delta,
            previous.deletions,
            previous.insertions
        )
        val delete = rows[i - 1][j].let {
            Cell(it.cost + 1, it.substitutions, it.deletions + 1, it.insertions)
        }
        val insert = rows[i][j - 1].let {
            Cell(it.cost + 1, it.substitutions, it.deletions, it.insertions + 1)
        }
        return listOf(substitute, delete, insert).minBy { it.cost }
    }
}
