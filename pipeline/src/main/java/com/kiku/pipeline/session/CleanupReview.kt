package com.kiku.pipeline.session

import com.kiku.pipeline.transcript.CleanupGuard
import com.kiku.pipeline.transcript.CleanupProtection

private const val STOPS = ".,!?;:。，！？；：、"
private val word = Regex("""[\p{L}\p{M}\p{N}]+""")
private val structure = Regex("""[<>`#\[\]{}]|\*\*|\uFFFD|[.!?。！？]{4}""")
private val dates = Regex(
    """(?i)\b(mon(day)?|tue(sday)?|wed(nesday)?|thu(rsday)?|fri(day)?|sat(urday)?|sun(day)?|""" +
        """jan(uary)?|feb(ruary)?|mar(ch)?|apr(il)?|may|jun(e)?|jul(y)?|aug(ust)?|sep(tember)?|""" +
        """oct(ober)?|nov(ember)?|dec(ember)?|today|tomorrow|yesterday)\b|[年月日号號周週]|星期|明天|今天|昨天"""
)
private val numbers = Regex(
    """(?i)\p{N}|[一二三四五六七八九十百千万萬亿億零]|\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|""" +
        """eleven|twelve|\w+teen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|""" +
        """hundred|thousand|million|billion)\b"""
)
private val negatives = Regex(
    """(?i)\b(no|not|never|neither|none|nor|cannot|without|tidak|bukan|jangan|tak)\b|n['’]t\b|[没沒不无無非别別未]|இல்லை"""
)

/** Null means refusal, never an option to approve. All remaining changes still require an explicit tap. */
internal fun reviewCleanup(request: CleanupRequest, before: String, after: String): Set<CleanupRisk>? {
    if (after.isBlank() || after.length > before.length * 2 + 4 || !after.isPlainText()) return null
    if (structure.containsMatchIn(after) || protectedParts(before) != protectedParts(after)) return null
    val formattingOnly = withoutStops(before) == withoutStops(after)
    if (!formattingOnly && !plausibleCorrection(request, before, after)) return null
    // A name may be uncapitalized, and a change of case can itself turn a word into a name.
    val both = "$before $after"
    return buildSet {
        if (before.filterNot { it in STOPS } != after.filterNot { it in STOPS }) add(CleanupRisk.WORDS)
        if (dates.containsMatchIn(both)) add(CleanupRisk.DATE)
        if (numbers.containsMatchIn(both)) add(CleanupRisk.NUMBER)
        if (negatives.containsMatchIn(both)) add(CleanupRisk.NEGATION)
    }
}

private fun protectedParts(text: String) = CleanupProtection.spans(text).map { it.value(text) }.toList()

private fun withoutStops(text: String) =
    text.filterNot { it in STOPS }.replace(" - ", " ").replace("——", "").lowercase()

private fun plausibleCorrection(request: CleanupRequest, before: String, after: String): Boolean {
    if (request.pass == CleanupPass.HORIZON) return false
    if (!CleanupGuard.check(before, after).accepted) return false
    val original = words(before)
    val proposed = words(after)
    if (original == proposed) return true
    if (request.pass == CleanupPass.LECTIO && request.terms.none { after.contains(it, ignoreCase = true) }) {
        return false
    }
    val source = original.joinToString("")
    val result = proposed.joinToString("")
    // Even a one-word missing tail or an appended sentence may pass a length-ratio guard.
    if (source != result && wrapsOrTruncates(source, result)) return false
    return closeWording(source, result)
}

private fun wrapsOrTruncates(source: String, result: String) =
    source.startsWith(result) || result.startsWith(source) || result.endsWith(source)

private fun words(text: String): List<String> = word.findAll(text.lowercase()).map { it.value }.toList()

/** Bound insertions, removals and substitutions even for Mandarin text without word separators. */
private fun closeWording(source: String, candidate: String): Boolean {
    val budget = source.length / 4
    if (kotlin.math.abs(source.length - candidate.length) > budget) return false
    val cost = IntArray(candidate.length + 1) { it }
    for ((i, original) in source.withIndex()) {
        var previous = i
        cost[0] = i + 1
        var best = cost[0]
        for ((j, next) in candidate.withIndex()) {
            val substitution = if (original == next) previous else previous + 1
            previous = cost[j + 1]
            cost[j + 1] = minOf(substitution, previous + 1, cost[j] + 1)
            best = minOf(best, cost[j + 1])
        }
        if (best > budget) return false
    }
    return cost.last() <= budget
}
