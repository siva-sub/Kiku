package com.kiku.ml.acoustic

import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.exp

/** Clip-relative window coverage, not word boundaries or attribution to a speaker. */
data class AcousticEvent(val kind: String, val startMs: Long, val endMs: Long, val score: Float)

/** A model’s acoustic resemblance score, not a calibrated probability of anyone’s feelings. */
data class VocalExpression(val label: String, val score: Float)

data class AcousticResult(
    val events: List<AcousticEvent> = emptyList(),
    val expression: VocalExpression? = null
)

internal fun interface AcousticModel : AutoCloseable {
    fun predict(pcm: FloatArray): FloatArray
    override fun close() = Unit
}

/**
 * One serial offline worker, after releasing ASR. Pass verified, local model files; no model loads
 * until an enabled, eligible clip arrives. Does not log or persist PCM, features or results.
 * Close after the batch. Cancellation is cooperative at model and window boundaries.
 */
class AcousticAnalyzer internal constructor(
    openEvents: () -> AcousticModel,
    openExpression: () -> AcousticModel,
    warn: (String) -> Unit = {}
) : AutoCloseable {
    constructor(
        yamnet: File? = null,
        emotion2vec: File? = null,
        head: File? = null,
        warn: (String) -> Unit = {}
    ) : this(
        { YamNet(requireNotNull(yamnet)) },
        { openExpressionModel(requireNotNull(emotion2vec), requireNotNull(head)) },
        warn
    )

    private val detector = OptionalGraph("Sound events", openEvents, warn)
    private val expression = OptionalGraph("Vocal expression", openExpression, warn)
    private var closed = false

    /** Mono 16 kHz, normalized floats. Opt out of SER on unresolved mixtures and ambiguous turns. */
    @Synchronized
    fun analyze(
        pcm: FloatArray, aed: Boolean, ser: Boolean, checkCancelled: () -> Unit = {}
    ): AcousticResult {
        check(!closed) { "Acoustic analyzer closed" }
        checkCancelled()
        val detect = aed && pcm.size >= YamNet.WINDOW
        val classify = ser && pcm.size >= 16_000
        if ((!detect && !classify) || pcm.any { !it.isFinite() }) return AcousticResult()
        val events = if (detect) detector.run { YamNet.events(it, pcm, checkCancelled) } else null
        checkCancelled()
        val cue = if (classify) expression.run {
            checkCancelled()
            // Bound attention memory. One centered excerpt, no invented expression timestamps.
            val count = minOf(pcm.size, 6 * 16_000)
            val start = (pcm.size - count) / 2
            vocalPattern(it.predict(FloatArray(count) { i -> pcm[start + i].coerceIn(-1f, 1f) }))
        } else null
        checkCancelled()
        return AcousticResult(events.orEmpty(), cue)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try { expression.close() } finally { detector.close() }
    }
}

internal val expressionLabels = listOf(
    "angry", "disgusted", "fearful", "happy", "neutral", "other", "sad", "surprised", "unknown"
)

private fun vocalPattern(logits: FloatArray): VocalExpression? {
    require(logits.size == expressionLabels.size && logits.all { it.isFinite() })
    val best = logits.indices.maxBy { logits[it] }
    val label = expressionLabels[best]
    // Do not renormalize after discarding the two abstention classes.
    if (label == "unknown" || label == "other") return null
    val score = 1.0 / logits.sumOf { exp(it.toDouble() - logits[best]) }
    if (score < .5 || logits.count { it == logits[best] } != 1) return null
    return VocalExpression(label, score.toFloat())
}

/** One bad native library or weight file must not take out the other opt-in model or the transcript. */
private class OptionalGraph(
    private val name: String,
    private val open: () -> AcousticModel,
    private val warn: (String) -> Unit
) : AutoCloseable {
    private var model: AcousticModel? = null
    private var disabled = false

    fun <T> run(infer: (AcousticModel) -> T): T? {
        if (disabled) return null
        return guarded({ infer(model ?: open().also { model = it }) }) {
            close()
            warn("$name unavailable; skipping this analysis")
            null
        }
    }

    override fun close() {
        disabled = true
        val active = model ?: return
        model = null
        guarded({ active.close() }) { warn("$name could not release its model") }
    }

    @Suppress("TooGenericExceptionCaught") // Includes checked native failures across both runtimes.
    private inline fun <T> guarded(action: () -> T, failure: () -> T): T = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        failure()
    } catch (_: LinkageError) {
        failure()
    }
}
