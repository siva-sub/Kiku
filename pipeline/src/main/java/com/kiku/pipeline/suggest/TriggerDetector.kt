package com.kiku.pipeline.suggest

import com.kiku.core.TriggerKind

/**
 * Classify finished speech locally before retrieval (ADR-0008). ASR often omits both punctuation and
 * apostrophes, so rely on phrasing rather than a question mark or an exact sentence prefix.
 */
object TriggerDetector {
    private val whitespace = Regex("\\s+")
    private val secondPerson = phrases("you", "your")
    private val questionStart = Regex(
        """(?:^|[.,:;!] *|\b(?:okay|ok|right|so|then|but|well|um|uh|hey|quick question) )""" +
            """(?:whats?|how|why|should|could|would|which|when|where|whos?""" +
            """|can|do|does|did|are|is|have|has|will|was|were)\b""" +
            """(?:'s|'re)? .+"""
    )
    private val recallRequests = phrases(
        "remind me", "remind us", "do you remember", "does anyone remember", "can we confirm", "can we check"
    )
    private val openQuestion = Regex(
        """\b(?:should|could|would|can|shall) (?:we|i)\b|\bhow (?:do|will|might) (?:we|i)\b""" +
            """|\b(?:what|which|how|who|when|where|why) (?:should|could|would|can|might)\b""" +
            """|\bwhat (?:do you think|do we do|about|if)\b|\bhow about\b""" +
            """|\bdo we (?:proceed|go ahead|move forward|need to|delay|go with)\b""" +
            """|\bwhat(?:'s|s| is| are)? (?:our |the )?(?:next|options|plan|risks)\b""" +
            """|\bany (?:ideas|suggestions|thoughts)\b|\bwhich one[?.!]*$""" +
            """|怎么办|怎么做|怎么处理|怎么解决|应该怎么|要不要|是否需要|可以吗|能.{1,12}吗""" +
            """|\b(?:bagaimana|macam mana|boleh(?:kah)? kita|apa langkah seterusnya|patutkah)\b""" +
            "|என்ன செய்ய|எப்படி|முடியுமா|வேண்டுமா"
    )
    private val decisionPhrases = phrases(
        "i think we should", "we need to decide", "we need to choose", "we have to decide", "we need to agree"
    )
    private val challenges = phrases(
        "i disagree", "i don't agree", "i dont agree", "i do not agree", "that's not", "that won't work",
        "saya tidak setuju", "saya tak setuju", "நான் ஏற்கவில்லை"
    )
    private val claimPhrases = phrases(
        "i think", "i assume", "i believe", "probably", "but", "however", "the problem is", "it seems", "it looks like"
    )
    private val topicWords = phrases(
        "customer", "user", "pain point", "market", "distribution", "pricing", "price", "mvp",
        "feature", "retention", "churn", "renewal", "budget", "roadmap", "hiring", "security"
    )
    private val decisionMarkers = phrases(
        "let's go with", "lets go with", "we decided", "we've decided", "we have decided",
        "we'll go with", "we are going with", "we're going with", "agreed", "decision is", "we chose"
    )
    private val goalMarkers = phrases(
        "we need", "we want", "our goal", "we're trying to", "we are trying to", "we'd like"
    )
    private val tensionMarkers = phrases("concern", "risk")
    // ASR often drops hedges. Require a measurable business assertion or an explicit rule, not a
    // bare number or time of day. A stated decision or a blocker still takes precedence.
    private val fact = Regex(
        """\b(?:costs?|covers?|includes?|supports?|allows?|limits?|pays?|charges?|is|are|has|have) """ +
            """(?:(?:only|up to|at least|about|a|an|exactly) )?(?:[$€£]\s*\d|\d[\d,.]*[- ]?""" +
            """(?:%|(?:seats?|licen[cs]es?|users?|days?|weeks?|months?|gb|tb|ms|percent|dollars?|usd)\b))""" +
            """|\b(?:contract|policy|agreement|plan|license|licence|regulation) """ +
            """(?:requires?|forbids?|prohibits?|guarantees?|excludes?|does not require) \S+"""
    )
    private val blockers = Regex(
        """(?<!not )(?<!no )(?<!no longer )(?<!not a )\b(?:blocked|blocking|blockers?|stuck)\b""" +
            """|\b(?:on hold|at risk|behind schedule|held up|waiting on)\b""" +
            """|\b(?:still waiting for|missing approval|waiting for (?:approval|sign[- ]?off|legal))\b""" +
            """|\b(?:cannot|can't|cant|unable to) """ +
            """(?:ship|launch|release|proceed|move forward|finish|start|deliver)\b""" +
            """|卡住|还在等|被阻止|无法继续|\b(?:tersekat|terhalang|masih menunggu|tak boleh teruskan)\b""" +
            "|காத்திருக்கிறோம்|தடைபட்ட|முடியவில்லை"
    )

    fun detect(text: String): TriggerKind? {
        val lower = normalize(text)
        return when {
            lower.isEmpty() -> null
            question(lower) -> TriggerKind.QUESTION
            challenge(lower) -> TriggerKind.CLAIM
            significantDecision(lower) || blockers.containsMatchIn(lower) -> TriggerKind.TOPIC
            claimPhrases.containsMatchIn(lower) || fact.containsMatchIn(lower) -> TriggerKind.CLAIM
            topicWords.containsMatchIn(lower) -> TriggerKind.TOPIC
            else -> null
        }
    }

    /** A question aimed at the reader, which ADR-0026 makes the most helpful perspective to answer. */
    fun addressedToOwner(text: String): Boolean {
        val lower = normalize(text)
        return question(lower) && secondPerson.containsMatchIn(lower)
    }

    fun isDecision(text: String): Boolean {
        val lower = normalize(text)
        return !question(lower) && (RegionalCues.decision(lower) || decisionMarkers.containsMatchIn(lower))
    }

    private fun significantDecision(lower: String): Boolean =
        RegionalCues.decision(lower) || decisionPhrases.containsMatchIn(lower) ||
            decisionMarkers.containsMatchIn(lower) && lower.count { it.isWhitespace() } >= 3

    fun isGoal(text: String): Boolean = goalMarkers.containsMatchIn(normalize(text))

    fun isTension(text: String): Boolean {
        val lower = normalize(text)
        return challenge(lower) || claimPhrases.containsMatchIn(lower) ||
            tensionMarkers.containsMatchIn(lower) || blockers.containsMatchIn(lower)
    }

    /** A real question, without treating a decision statement as one. Used by conversation state. */
    fun asksQuestion(text: String): Boolean = question(normalize(text))

    /** Only used after detecting a question. Open choices need a next move, not a claimed answer. */
    internal fun requestsRecall(text: String): Boolean {
        val lower = normalize(text)
        return recallRequests.containsMatchIn(lower) || !openQuestion.containsMatchIn(lower)
    }

    private fun challenge(lower: String): Boolean =
        challenges.containsMatchIn(lower) || "我不同意" in lower

    private val lookup = Regex("""^(?:(?:please )?(?:search (?:the )?web for |look up )|web:|搜索一下|上网查一下|网上搜索)""")

    private fun question(lower: String): Boolean =
        lookup.containsMatchIn(lower) ||
        '?' in lower || RegionalCues.question(lower) || questionStart.containsMatchIn(lower) ||
            recallRequests.containsMatchIn(lower) || openQuestion.containsMatchIn(lower)

    private fun normalize(text: String): String = text.lowercase().replace('’', '\'').trim().replace(whitespace, " ")

    private fun phrases(vararg values: String) =
        Regex(values.joinToString("|", "\\b(?:", ")\\b") { Regex.escape(it) })
}
