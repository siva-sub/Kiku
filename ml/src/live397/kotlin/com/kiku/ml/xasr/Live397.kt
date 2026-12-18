package com.kiku.ml.xasr

import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.StreamingAsrSlot
import java.io.File

/** Private live experiment. Supply contiguous captured PCM and a distinct fork per input, at most two. */
internal class Live397 private constructor(
    private val owner: Owner,
    private val mode: Mode397,
    private val weights: DoubleArray?,
) : StreamingAsrSlot {
    constructor(graph: File, table: File, prior: File, mode: Mode397 = Mode397.OFF, rule: DoubleArray? = null) :
        this(Owner(graph, table, prior), mode, rule?.copyOf())

    init {
        require((weights != null) == (mode == Mode397.SELECT))
        require(weights == null || weights.size == 32 && weights.all(Double::isFinite))
    }

    private class Owner(val graph: File, val table: File, val prior: File) {
        private val users = mutableSetOf<Live397>()
        private var model: Early397? = null

        fun prepare(user: Live397): Early397 {
            check(users.size < 2 || user in users) { "No free input line" }
            val engine = model ?: Early397.open(graph, table.readBytes(), prior.readBytes()).also { model = it }
            users.add(user)
            return engine
        }

        fun release(user: Live397) {
            if (users.remove(user) && users.isEmpty()) {
                val engine = model
                model = null
                engine?.close()
            }
        }
    }

    private var engine: Early397? = null
    private var line: Early397.Voice? = null
    private var started = false
    private var display = ""

    override val displayName = "Scratch live revision (diagnostic)"
    override val capabilities = AsrCapabilities(streaming = true)
    override fun status(): SlotStatus = if (owner.graph.isFile && owner.table.isFile && owner.prior.isFile)
        SlotStatus.Ready else SlotStatus.Error("Missing local speech assets", "missing")

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        synchronized(owner) { engine = owner.prepare(this) }
        onProgress(1.0)
    }

    override fun fork(): Live397 = synchronized(owner) {
        Live397(owner, mode, weights).also { if (engine != null) it.engine = owner.prepare(it) }
    }

    override fun startStream() = synchronized(owner) {
        checkNotNull(engine)
        check(!started)
        started = true
    }

    override suspend fun accept(samples: FloatArray): String = synchronized(owner) {
        check(started)
        if (samples.isEmpty()) return@synchronized display
        val current = line ?: checkNotNull(engine).start(mode, weights).also { line = it }
        try {
            // No new frame means retain the old line. An explicit empty snapshot withdraws it.
            current.push(samples).lastOrNull()?.let { display = it.value.text }
            display
        } catch (failure: Throwable) {
            resetStream()
            throw failure
        }
    }

    override fun isEndpoint() = false

    override suspend fun finishSegment(): String = synchronized(owner) {
        check(started)
        try {
            line?.finish()?.value?.text.orEmpty()
        } finally {
            resetStream()
        }
    }

    override fun resetStream() = synchronized(owner) {
        line?.close()
        line = null
        display = ""
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String =
        synchronized(owner) {
            check(line == null) { "Finish the active stream first" }
            checkNotNull(engine).start().use {
                it.push(samples)
                it.finish().value.text
            }
        }

    override fun close() = synchronized(owner) {
        resetStream()
        started = false
        engine = null
        owner.release(this)
    }
}
