package com.kiku.core

/** The moment that makes a suggestion worth looking for (ADR-0008). Eight kinds collapse to three. */
enum class TriggerKind { QUESTION, CLAIM, TOPIC }

/** What a suggestion is for. [PUSHBACK] must disagree with the claim and must carry evidence (ADR-0008). */
enum class SuggestionKind { SURFACE, PUSHBACK, RECALL }

/** One retrieved unit of the reader's own notes, with the provenance the UI must display. */
data class Evidence(
    val sourceFile: String,
    val headerBreadcrumb: String,
    val text: String,
    val score: Double,
    /**
     * Stable knowledge-base chunk id (ADR-0023's citation contract). Empty only for evidence that did not come
     * from the indexed knowledge base, such as a transcript-only passage.
     */
    val chunkId: String = ""
)

/**
 * The gate's verdict. [reason] is recorded for shown *and* suppressed suggestions: a near-miss is the
 * most useful debugging signal this feature has (ADR-0008).
 */
data class SuggestionDecision(
    val shouldSurface: Boolean,
    val relevance: Double,
    val helpfulness: Double,
    val timing: Double,
    val novelty: Double,
    val reason: String,
    val trigger: TriggerKind
)

data class Suggestion(
    val id: String,
    val kind: SuggestionKind,
    /** The short description kept so later suggestions avoid repeating it. */
    val angle: String,
    val text: String,
    val evidence: List<Evidence>,
    val decision: SuggestionDecision,
    val shownAtMs: Long,
    /** Whose claim this is about (ADR-0026). Recorded so a card's framing can be explained afterwards. */
    val perspective: Perspective = Perspective.AMBIENT,
    /** The sentence being responded to, by id. Null for ambient cards. */
    val subjectUtteranceId: String? = null,
    /** An explicit question bypasses automatic surfacing checks; it is not a detected conversation cue. */
    val isAskResult: Boolean = false
)

enum class SuggestionFeedback { HELPFUL, NOT_HELPFUL, DISMISSED }

/** How talkative the reader wants the assistant (ADR-0008). */
enum class Verbosity(val cooldownMs: Long, val thresholdMultiplier: Double) {
    QUIET(90_000, 1.0),
    BALANCED(45_000, 0.85),
    EAGER(15_000, 0.70)
}
