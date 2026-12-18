package com.kiku.ml.xasr

/** Synchronous fixed-state graphs. Inputs are read-only borrows; the caller owns returned arrays. */
internal interface XasrGraphs {
    val stateShapes: List<List<Int>>

    /** [fbanks] is a row-major 45×80 window. [processed] and [valid] count encoder input frames. */
    fun encode(fbanks: FloatArray, processed: Int, valid: Int, states: List<FloatArray>): XasrEncoded
    fun predict(history: LongArray): FloatArray
    fun join(encoder: FloatArray, predictor: FloatArray): FloatArray
}

/** [frames] includes padding; only its first [valid] entries may reach the joiner. */
internal data class XasrEncoded(val frames: Array<FloatArray>, val valid: Int, val states: List<FloatArray>)

/** A nonblank token at a zero-based encoder output [frame]. */
internal data class XasrEvent(val id: Int, val frame: Int)

/**
 * Fixed-B1 causal decode of precomputed FBANK rows. Call serially from the owning inference thread;
 * one window, one encoder cache and one predictor projection are live per stream, plus emitted events.
 */
internal class XasrDecodeStream(private val graphs: XasrGraphs) {
    private val fbanks = FloatArray(WINDOW_ROWS * FEATURE_BINS)
    private val history = longArrayOf(-1L, BLANK.toLong())
    private var emitted = mutableListOf<XasrEvent>()
    private val stateSizes by lazy(LazyThreadSafetyMode.NONE) {
        graphs.stateShapes.map { shape ->
            shape.fold(1) { size, dim ->
                check(dim > 0 && size <= Int.MAX_VALUE / dim) { "Invalid X-ASR state shape: $shape" }
                size * dim
            }
        }
    }
    private var states: List<FloatArray>? = null
    private var predictor: FloatArray? = null
    private var rowsInWindow = 0
    private var processed = 0
    private var finished = false
    private var failed = false

    /** Detached snapshot of all tokens emitted since construction or reset. */
    val events: List<XasrEvent> get() = emitted.toList()

    /** Copies [rows] into the rolling window and returns only newly emitted tokens. */
    fun acceptFeatures(rows: Array<FloatArray>): List<XasrEvent> {
        check(!finished && !failed) { "Reset the X-ASR stream before accepting more features" }
        for (row in rows) {
            require(row.size == FEATURE_BINS && row.all { it.isFinite() }) { "Expected 80 finite FBANK bins" }
        }
        val first = emitted.size
        for (row in rows) {
            row.copyInto(fbanks, rowsInWindow * FEATURE_BINS)
            if (++rowsInWindow == WINDOW_ROWS) encodeWindow(CHUNK)
        }
        return emitted.subList(first, emitted.size).toList()
    }

    /** Pads only at EOF. A source shorter than nine FBANK rows cannot produce a frame. */
    fun finish(): List<XasrEvent> {
        check(!failed) { "Reset the X-ASR stream after a graph failure" }
        if (finished) return emptyList()
        finished = true
        check(processed > 0 || rowsInWindow >= MIN_ROWS) { "X-ASR needs at least nine FBANK rows" }
        val first = emitted.size
        while (rowsInWindow >= MIN_ROWS) {
            val valid = minOf(CHUNK, (rowsInWindow - SUBSAMPLE_WARMUP) / 2)
            fbanks.fill(FEATURE_PAD, fromIndex = rowsInWindow * FEATURE_BINS)
            encodeWindow(valid)
        }
        return emitted.subList(first, emitted.size).toList()
    }

    /** Discards the utterance so the same instance can start a fresh stream. */
    fun reset() {
        rowsInWindow = 0
        processed = 0
        finished = false
        failed = false
        states = null
        predictor = null
        history[0] = -1L
        history[1] = BLANK.toLong()
        fbanks.fill(0f)
        emitted = mutableListOf()
    }

    private fun encodeWindow(valid: Int) {
        // A graph failure can follow partial advancement. Do not allow a retry on the same stream.
        failed = true
        val currentStates = states ?: stateSizes.map { FloatArray(it) }
        val output = graphs.encode(fbanks, processed, valid, currentStates)
        val validFrames = (valid + 1) / 2
        validateEncoder(output, validFrames)
        decode(output.frames, validFrames)
        states = output.states
        processed += CHUNK
        rowsInWindow = (rowsInWindow - ADVANCE_ROWS).coerceAtLeast(0)
        val advance = ADVANCE_ROWS * FEATURE_BINS
        fbanks.copyInto(fbanks, startIndex = advance, endIndex = advance + rowsInWindow * FEATURE_BINS)
        failed = false
    }

    private fun validateEncoder(output: XasrEncoded, validFrames: Int) {
        check(output.valid == validFrames && output.frames.size == OUTPUT_FRAMES) {
            "Unexpected X-ASR encoder frame count: ${output.valid}/${output.frames.size}"
        }
        check(output.frames.all { it.size == PROJECTION_SIZE }) { "Unexpected X-ASR encoder projection shape" }
        for (frame in 0 until validFrames) {
            check(output.frames[frame].all { it.isFinite() }) { "Nonfinite X-ASR encoder projection" }
        }
        val nextStates = output.states
        check(nextStates.size == stateSizes.size && stateSizes.indices.all { nextStates[it].size == stateSizes[it] }) {
            "Unexpected X-ASR encoder state shape"
        }
    }

    private fun decode(frames: Array<FloatArray>, valid: Int) {
        var prediction = predictor ?: predict()
        for (index in 0 until valid) {
            val id = greedyToken(graphs.join(frames[index], prediction))
            if (id != BLANK) {
                history[0] = history[1]
                history[1] = id.toLong()
                prediction = predict()
                emitted.add(XasrEvent(id, processed / 2 + index))
            }
        }
        predictor = prediction
    }

    private fun predict(): FloatArray = graphs.predict(history).also { output ->
        check(output.size == PROJECTION_SIZE && output.all { it.isFinite() }) { "Invalid X-ASR predictor projection" }
    }

    private fun greedyToken(logits: FloatArray): Int {
        check(logits.size == VOCAB_SIZE) { "Unexpected X-ASR joiner logits shape" }
        var best = 0
        for (id in logits.indices) {
            check(logits[id].isFinite()) { "Nonfinite X-ASR joiner logit" }
            if (logits[id] > logits[best]) best = id
        }
        return best
    }

    private companion object {
        // Round-56 fixed-state export: scripts/xasr_native_stream56.py and scripts/score_xasr_stream56_onnx.py.
        const val FEATURE_BINS = 80
        const val CHUNK = 16
        const val ADVANCE_ROWS = CHUNK * 2
        const val WINDOW_ROWS = ADVANCE_ROWS + 13
        const val SUBSAMPLE_WARMUP = 7
        const val MIN_ROWS = SUBSAMPLE_WARMUP + 2
        const val OUTPUT_FRAMES = CHUNK / 2
        const val FEATURE_PAD = -23.02585f
        const val PROJECTION_SIZE = 512
        const val VOCAB_SIZE = 12000
        const val BLANK = 0
    }
}
