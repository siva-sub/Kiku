package com.kiku.pipeline.query

/** Guard automatic interventions, not the reader's explicit question or manual notes. */
internal object PromptUsefulness {
    private val shortcut = Regex(
        """(?i)\b(waiv\w*|bypass\w*|exempt\w*|skip(?:ping)?|work around|override|without approval)\b""" +
            "|跳过审核|绕过|免除|tanpa kelulusan|தவிர்க்கலாம்"
    )
    private val earlyRelease = Regex(
        """(?i)\b(launch|release|ship|proceed|start|go live|deliver)\b.{0,60}\b(before|without|despite)\b"""
    )
    private val hardConstraint = Regex(
        """(?i)\b(block(?:ed|s)?|until|require[sd]?|mandatory|must|cannot|only after|prerequisite)\b"""
    )

    fun supported(answer: String, evidence: String): Boolean {
        if (shortcut.containsMatchIn(answer) && !shortcut.containsMatchIn(evidence)) return false
        if (!hardConstraint.containsMatchIn(evidence)) return true
        return !earlyRelease.containsMatchIn(answer) || earlyRelease.containsMatchIn(evidence)
    }
}
