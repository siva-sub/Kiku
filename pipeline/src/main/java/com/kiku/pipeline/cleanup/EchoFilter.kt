package com.kiku.pipeline.cleanup

import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.speaker.OwnerMatch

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
    private val minimumWordCount: Int = 2,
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
            .filter { it.stream == Stream.THEM && it.droppedReason == null }
            .sortedBy { kotlin.math.abs(it.startMs - mic.startMs) }
        val match = candidates.mapNotNull { other -> match(mic, other, micOwner) }.firstOrNull()
        return if (match == null) Decision.NotEcho else Decision.Drop(match)
    }

    /**
     * Whether [mic] is an acoustic echo of [remote]. This is deliberately order-independent: a playback line
     * often arrives after the microphone line it caused, and an order-dependent filter leaves a duplicate.
     */
    fun match(mic: Utterance, remote: Utterance, micOwner: OwnerMatch?): Echo? {
        if (mic.stream != Stream.ME || remote.stream != Stream.THEM) return null
        if (remote.droppedReason != null) return null
        if (micOwner is OwnerMatch.NotOwner || micOwner is OwnerMatch.Uncertain) return null
        val delta = mic.startMs - remote.startMs
        if (kotlin.math.abs(delta) > windowMs) return null
        val similarity = textSimilarity(mic.text, remote.text) ?: return null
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

    private fun textSimilarity(first: String, second: String): Double? {
        val a = normalise(first)
        val b = normalise(second)
        if (!eligible(a) || !eligible(b)) return null
        val similarity = jaccard(a, b)
        val shortExact = a == b && a.split(' ').size <= 4
        val containment = containsPhrase(a, b) || containsPhrase(b, a)
        return if (shortExact || similarity >= similarityThreshold || containment) similarity else null
    }

    private fun eligible(text: String): Boolean {
        val words = text.split(' ').filter { it.isNotBlank() }
        return words.size >= minimumWordCount || text.length >= minimumCharacterCount
    }

    private fun normalise(text: String): String =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.joinToString(" ")

    private fun containsPhrase(haystack: String, needle: String): Boolean =
        needle.isNotBlank() && " $haystack ".contains(" $needle ")

    private fun jaccard(a: String, b: String): Double {
        val first = a.split(' ').filter { it.isNotBlank() }.toSet()
        val second = b.split(' ').filter { it.isNotBlank() }.toSet()
        if (first.isEmpty() && second.isEmpty()) return 1.0
        val union = first + second
        if (union.isEmpty()) return 0.0
        return (first intersect second).size.toDouble() / union.size
    }
}
