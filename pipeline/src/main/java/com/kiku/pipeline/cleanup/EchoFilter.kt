package com.kiku.pipeline.cleanup

import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.speaker.OwnerMatch
import com.kiku.pipeline.transcript.CleanupProtection
import java.lang.Character.UnicodeScript

/**
 * Acoustic echo suppression (ADR-0018, made evidence-based by ADR-0026).
 *
 * A microphone line is echo when the remote stream said the same thing immediately before it. When an owner
 * voiceprint is available it is the deciding evidence: a matching owner voice plus matching text is echo, while
 * a confidently different voice saying the same words is a real second speaker and must not be dropped. With no
 * enrolled print the text and timing are still evidence, and the recorded reason says the print was missing.
 */
class EchoFilter(
    private val windowMs: Long = 8_000,
    private val similarityThreshold: Double = 0.70,
    private val minimumWordCount: Int = 3,
    private val minimumCharacterCount: Int = 8
) {

    sealed interface Decision {
        data object NotEcho : Decision
        data class Drop(val echo: Echo) : Decision
    }

    data class Echo(
        val remoteUtteranceId: String,
        val timeDeltaMs: Long,
        val similarity: Double,
        val reason: String
    )

    fun decide(mic: Utterance, remote: List<Utterance>, micOwner: OwnerMatch?): Decision {
        if (mic.stream != Stream.ME) return Decision.NotEcho
        if (micOwner is OwnerMatch.NotOwner) return Decision.NotEcho
        if (micOwner is OwnerMatch.Uncertain) return Decision.NotEcho

        val candidates = remote
            .asSequence()
            .filter { it.stream == Stream.THEM && it.droppedReason == null && plausibleTime(mic, it) }
            .sortedBy { kotlin.math.abs(it.startMs - mic.startMs) }
        val match = candidates.mapNotNull { other -> match(mic, other, micOwner) }.firstOrNull()
        return if (match == null) Decision.NotEcho else Decision.Drop(match)
    }

    /**
     * Whether [mic] is an acoustic echo of [remote]. This is deliberately order-independent: a playback line
     * often arrives after the microphone line it caused, and an order-dependent filter leaves a duplicate.
     */
    fun match(mic: Utterance, remote: Utterance, micOwner: OwnerMatch?): Echo? {
        if (mic.stream != Stream.ME || !plausibleTime(mic, remote) || !remote.isReadablePlayback()) return null
        if (micOwner is OwnerMatch.NotOwner || micOwner is OwnerMatch.Uncertain) return null
        val delta = mic.startMs - remote.startMs
        val similarity = textSimilarity(mic, remote) ?: return null
        val evidence = if (micOwner is OwnerMatch.Owner) "owner voiceprint matched" else "no owner print"
        return Echo(
            remoteUtteranceId = remote.id,
            timeDeltaMs = delta,
            similarity = similarity,
            reason = "echo: text matched remote ${remote.id} (${delta}ms offset; $evidence, " +
                "similarity ${"%.2f".format(similarity)})"
        )
    }

    /** The caller writes [Utterance.droppedReason], so a dropped line keeps its text and an auditable reason. */
    fun markDropped(mic: Utterance, remote: List<Utterance>, micOwner: OwnerMatch?): Utterance =
        when (val decision = decide(mic, remote, micOwner)) {
            is Decision.Drop -> mic.copy(droppedReason = decision.echo.reason)
            Decision.NotEcho -> mic
        }

    // A delayed mic copy can trail playback. A mic turn that starts first needs actual overlap,
    // regardless of which decoder finished first.
    private fun plausibleTime(mic: Utterance, remote: Utterance) =
        kotlin.math.abs(mic.startMs - remote.startMs) <= windowMs &&
            (mic.startMs >= remote.startMs || remote.covers(mic.startMs, mic.endMs))

    private fun textSimilarity(mic: Utterance, remote: Utterance): Double? {
        if (!compatibleWords(mic.text, remote.text)) return null
        val a = normalise(mic.text)
        val b = normalise(remote.text)
        if (!eligible(a) || !eligible(b)) return null
        // Preserve the delayed exact-match fallback for full sentences, not a short repeated reply.
        val substantial = fullPhrase(a, mic.startMs, mic.endMs)
        val overlap = remote.covers(mic.startMs, mic.endMs)
        if (a == b) return if (substantial || overlap) 1.0 else null
        if (!substantial || !overlap) return null
        val similarity = jaccard(a, b)
        // A partial mic copy can be a fragment of playback, not the other way round. In particular,
        // "we can NOT renew" must not vanish because most of those words occur on the other channel.
        val covered = containsPhrase(b, a)
        val subset = similarity >= similarityThreshold && inPlaybackOrder(a, b)
        return if (covered || subset) similarity else null
    }

    private fun eligible(text: String): Boolean {
        if (text.isBlank()) return false
        // Spaces cannot measure a full sentence in these scripts. Long single-word replies in
        // spaced languages, however, are not reliable lexical evidence by themselves.
        return text.count { it == ' ' } + 1 >= minimumWordCount ||
            text.count { UnicodeScript.of(it.code) in unspaced } >= minimumCharacterCount
    }

    private fun jaccard(a: String, b: String): Double {
        val first = a.split(' ').filter { it.isNotBlank() }.toSet()
        val second = b.split(' ').filter { it.isNotBlank() }.toSet()
        if (first.isEmpty() && second.isEmpty()) return 1.0
        val union = first + second
        if (union.isEmpty()) return 0.0
        return (first intersect second).size.toDouble() / union.size
    }

    companion object {
        private val separator = Regex("[^\\p{L}\\p{N}\\p{M}]+")
        private val unspaced = setOf(
            UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.THAI,
            UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR
        )

        /** A waveform match still needs readable, corresponding playback to justify suppression. */
        fun confirmsCopy(text: String, startMs: Long, endMs: Long, playback: Utterance): Boolean {
            if (!playback.covers(startMs, endMs) || !playback.isReadablePlayback()) return false
            if (!compatibleWords(text, playback.text)) return false
            val mic = normalise(text)
            val reference = normalise(playback.text)
            if (mic.isBlank() || reference.isBlank()) return false
            if (containsPhrase(reference, mic)) return mic == reference || fullPhrase(mic, startMs, endMs)
            // Added words (including a single negation) cannot be excused as recognition drift.
            if (inPlaybackOrder(reference, mic) || inPlaybackOrder(mic, reference)) return false
            val anchors = anchors(mic)
            return anchors.count { it.length >= 4 || it.any(Char::isDigit) } >= 2 && anchors == anchors(reference)
        }

        private val negative = Regex("""\b(?:no|not|never|cannot|without|\p{L}+n['’]t)\b""", RegexOption.IGNORE_CASE)

        /** A missing negation can reverse the reply. Check signed quantities before stripping punctuation. */
        private fun compatibleWords(mic: String, reference: String): Boolean {
            if (mic == reference) return true
            if (negative.findAll(mic).count() != negative.findAll(reference).count()) return false
            if (mic.none(Char::isDigit) && reference.none(Char::isDigit)) return true
            return protectedValues(mic) == protectedValues(reference)
        }

        private fun protectedValues(text: String) = CleanupProtection.spans(text).map { it.value(text) }.toList()

        private val articlesAndVerbs = setOf("a", "an", "the", "am", "is", "are", "was", "be")
        private val inflection = Regex("""(\p{L}{4,}?)(?:ing|es|ed|s)""")

        /** Allow “the train is leaving” vs “train leaves”, not arbitrary short words or shared prefixes. */
        private fun anchors(text: String) = text.split(' ').filterNot { it in articlesAndVerbs }.map { word ->
            inflection.matchEntire(word)?.groupValues?.get(1) ?: word
        }

        private fun fullPhrase(text: String, startMs: Long, endMs: Long) =
            endMs - startMs >= 1_000 && text.count { it == ' ' } + 1 >= 5

        private fun Utterance.covers(start: Long, end: Long): Boolean {
            val overlap = minOf(end, endMs) - maxOf(start, startMs)
            return end > start && overlap >= (end - start + 1) / 2
        }

        private fun Utterance.isReadablePlayback() = stream == Stream.THEM && endMs > startMs &&
            droppedReason == null && !hiddenByUser && displayText.any { it.isLetterOrDigit() }

        private fun normalise(text: String): String = text.lowercase().replace(separator, " ").trim()

        private fun containsPhrase(haystack: String, needle: String): Boolean =
            " $haystack ".contains(" $needle ")

        /** A decoder can miss a word, but reversing the participants can reverse the meaning. */
        private fun inPlaybackOrder(mic: String, playback: String): Boolean {
            val words = mic.split(' ')
            var next = 0
            for (word in playback.split(' ')) {
                if (word == words[next]) next++
                if (next == words.size) return true
            }
            return false
        }
    }
}
