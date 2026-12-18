package com.kiku.pipeline.speaker

/**
 * Precision/recall for speaker identification on a set of labelled turns, so a threshold change has a number
 * to move (ADR-0021, P4 acceptance).
 *
 * [reference] and [predicted] map a turn id to a person id; a turn the system left unnamed must simply be
 * absent from [predicted], which counts as a false negative rather than an error. A wrong name is a false
 * positive and a false negative at once, which is what makes precision and recall move in opposite directions
 * when the floor is lowered — exactly the trade the bake-off needs to see.
 */
object SpeakerEval {

    data class Report(
        val precision: Double,
        val recall: Double,
        val f1: Double,
        val truePositives: Int,
        val falsePositives: Int,
        val falseNegatives: Int
    )

    fun evaluate(reference: Map<String, String>, predicted: Map<String, String>): Report {
        var truePositives = 0
        var falsePositives = 0
        var falseNegatives = 0
        for ((id, truth) in reference) {
            val guess = predicted[id]
            if (guess == null) {
                falseNegatives++
            } else if (guess == truth) {
                truePositives++
            } else {
                falsePositives++
                falseNegatives++
            }
        }
        for (id in predicted.keys) if (id !in reference) falsePositives++
        val precision = ratio(truePositives, truePositives + falsePositives)
        val recall = ratio(truePositives, truePositives + falseNegatives)
        val f1 = if (precision + recall == 0.0) 0.0 else 2 * precision * recall / (precision + recall)
        return Report(precision, recall, f1, truePositives, falsePositives, falseNegatives)
    }

    private fun ratio(numerator: Int, denominator: Int): Double =
        if (denominator == 0) 0.0 else numerator.toDouble() / denominator
}
