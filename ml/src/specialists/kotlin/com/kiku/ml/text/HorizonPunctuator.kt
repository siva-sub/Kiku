package com.kiku.ml.text

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.LongBuffer
import java.util.concurrent.CancellationException

/**
 * One verified Horizon graph and tokenizer, for English, Chinese, Malay and Tamil turns.
 * Construct, call and close on the bounded cleanup worker, never on the main thread. At most
 * one short CPU run is in flight; interruption discards its result before returning a preview.
 * Graph and label order checked 2026-12-20:
 * https://huggingface.co/Horizon-Labs/multilingual-punctuation-truecase-small
 * Revision 7659418dcd2c0e44ecc6da3ea92e8443e3cf0f85.
 */
class HorizonPunctuator(model: File, tokenizer: File) : Closeable {
    init {
        require(model.isFile && tokenizer.isFile) { "Missing Horizon files" }
        checkHorizonCancellation()
    }

    private var encoder: HorizonTokenizer? = HorizonTokenizer(tokenizer)
    private val environment = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = OrtSession.SessionOptions().use { options ->
        checkHorizonCancellation()
        options.setIntraOpNumThreads(4)
        options.setInterOpNumThreads(1)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
        environment.createSession(model.absolutePath, options)
    }

    /** Returns a preview or the original turn if it cannot be processed as one complete window. */
    @Synchronized
    fun punctuate(text: String): String {
        val active = checkNotNull(session) { "Horizon session is closed" }
        checkHorizonCancellation()
        if (text.length > HorizonTokenizer.MAX_CHARS || text.isBlank()) return text
        val turn = HorizonText(text)
        val encoded = checkNotNull(encoder).encode(turn.input) ?: return text
        checkHorizonCancellation()
        val labels = predict(active, encoded.ids)
        checkHorizonCancellation()
        return turn.render(encoded.ends, labels)
    }

    private fun predict(active: OrtSession, ids: LongArray): IntArray {
        val shape = longArrayOf(1, ids.size.toLong())
        val ones = LongBuffer.wrap(LongArray(ids.size) { 1L })
        OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), shape).use { input ->
            OnnxTensor.createTensor(environment, ones, shape).use { mask ->
                active.run(mapOf("input_ids" to input, "attention_mask" to mask)).use { results ->
                    val logits = results.get("logits").orElse(null) as? OnnxTensor ?: error("Missing Horizon logits")
                    return labels(logits, ids.size)
                }
            }
        }
    }

    private fun labels(logits: OnnxTensor, count: Int): IntArray {
        val expected = longArrayOf(1, count.toLong(), LABEL_COUNT.toLong())
        check(logits.info.type == OnnxJavaType.FLOAT && logits.info.shape.contentEquals(expected)) {
            "Invalid Horizon output shape"
        }
        val scores = logits.floatBuffer
        return IntArray(count) {
            var best = Float.NEGATIVE_INFINITY
            var label = 0
            repeat(LABEL_COUNT) { candidate ->
                val score = scores.get()
                check(score.isFinite()) { "Invalid Horizon score" }
                if (score > best) {
                    best = score
                    label = candidate
                }
            }
            label
        }
    }

    /** Waits for an in-flight run before releasing its graph and vocabulary. */
    @Synchronized
    override fun close() {
        val active = session ?: return
        session = null
        encoder = null
        active.close()
    }

    private companion object {
        const val LABEL_COUNT = 18
    }
}

internal fun checkHorizonCancellation() {
    if (Thread.currentThread().isInterrupted) throw CancellationException("Horizon cleanup cancelled")
}
