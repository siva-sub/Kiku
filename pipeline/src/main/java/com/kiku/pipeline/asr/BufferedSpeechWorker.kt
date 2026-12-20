package com.kiku.pipeline.asr

import com.kiku.core.Stream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** In-memory hypothesis for one sealed VAD span. No samples, identities, or partial separator output. */
data class SpeechProgress(
    val id: String, val startMs: Long, val text: String, val stage: SpeechStage, val stream: Stream? = null
)

enum class SpeechStage { FINALIZING, CHECKING, SEPARATING, RETRYING }

/**
 * One reader submits sample-owned turns in order for both streams. Native overlap/VAD state is
 * never entered twice; the queue bounds PCM held off the capture tape. Only a running recording
 * can fall back to first-pass words on saturation. Other readers wait for every verification.
 * Parent scope must finish (also on cancellation) before model teardown.
 */
class BufferedSpeechWorker(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val capacity: Int = 3,
    private val liveCapture: Boolean = false,
    internal val onProgress: (SpeechProgress) -> Unit = {}
) {
    init { require(capacity > 0) }

    private class Pending(val result: Deferred<List<LiveSegment>>, val fallback: LiveSegment?)

    /** Retire and report share a monitor so no callback can slip past publishing the first pass. */
    private class ReplayBatch(private val progress: (SpeechProgress) -> Unit) {
        @Volatile var active = true
            private set

        @Synchronized fun retire() { active = false }
        @Synchronized fun report(step: SpeechProgress) { if (active) progress(step) }
    }

    private var batch = ReplayBatch(onProgress)
    private var retiring: Deferred<List<LiveSegment>>? = null
    private var terminal = false
    private val queue = ArrayDeque<Pending>()
    private val warmups = mutableMapOf<SpeechRoute, Job>()
    private val openStreams = mutableSetOf<Stream>()
    internal var preview = true
        private set

    /** Reader only, before each accept. Skip speculative work when a whole draft onset is already on tape. */
    fun setReadAhead(remainingSamples: Long, terminal: Boolean) {
        require(remainingSamples >= 0)
        this.terminal = terminal
        preview = !terminal && remainingSamples < 2L * VadSegmenter.CHUNK_SAMPLES
    }

    internal fun beginStream(stream: Stream) {
        openStreams += stream
    }

    /** Seal both tails before waiting on slow separation or warmups. Only the last reader drains the queue. */
    internal suspend fun finishStream(stream: Stream): List<LiveSegment> {
        openStreams -= stream
        return if (openStreams.isEmpty()) finish() else poll()
    }

    /** Hints can warm in parallel with the first drafts, but must join before the model is closed. */
    fun warmHints(router: SpecialistAsr, routes: Set<SpeechRoute>) {
        for (route in routes) warmups.getOrPut(route) {
            scope.launch(dispatcher) { router.preload(setOf(route)) {} }
        }
    }

    /** Reader only. At most one job per voted specialist, sharing the serialized loader, never PCM. */
    internal fun preparing(models: SpecialistModels, route: SpeechRoute): Boolean =
        !warmups.getOrPut(route) {
            scope.launch(dispatcher) { models.preload(route) {} }
        }.isCompleted

    internal suspend fun submit(
        sealing: Boolean = false, firstPass: LiveSegment? = null,
        task: suspend ((SpeechProgress) -> Unit) -> List<LiveSegment>
    ): List<LiveSegment> {
        if (retiring?.isCompleted == true) retiring = null
        val fallback = if (liveCapture && !terminal && !sealing) {
            // A turn that skipped overlap detection is not evidence for voice matching.
            firstPass?.copy(voicedAudio = null, voiceMatchingBlocked = true)
        } else null
        if (fallback != null) {
            if (retiring != null && queue.isEmpty()) return listOf(fallback)
            if (saturated()) return retire(fallback)
        }
        // Allow one extra pending turn only while sealing both inputs. The second input can now
        // deliver its final progress notification before awaiting a full separation queue.
        val limit = if (sealing && openStreams.size > 1) capacity + 1 else capacity
        val ready = if (queue.size >= limit) queue.removeFirst().result.await() else emptyList()
        val previous = queue.lastOrNull()?.result ?: retiring
        val submitted = batch
        val result = scope.async(dispatcher) {
            previous?.await()
            if (submitted.active) task(submitted::report) else emptyList()
        }
        queue.addLast(Pending(result, fallback))
        return ready
    }

    private fun saturated() = queue.size >= capacity && !queue.first().result.isCompleted &&
        queue.all { it.fallback != null }

    /** Skip queued retries, not audio. The last deferred still waits through any in-flight native call. */
    private fun retire(latest: LiveSegment): List<LiveSegment> {
        batch.retire()
        retiring = queue.last().result
        batch = ReplayBatch(onProgress)
        val ready = queue.map { checkNotNull(it.fallback) }
        queue.clear()
        return ready + latest
    }

    /** Nonblocking: flush completed work even while the reader is waiting for the next tape block. */
    suspend fun poll(): List<LiveSegment> = drain(wait = false)

    suspend fun finish(): List<LiveSegment> {
        retiring?.join()
        retiring = null
        val completed = drain(wait = true)
        warmups.values.forEach { it.join() }
        warmups.clear()
        return completed
    }

    private suspend fun drain(wait: Boolean): List<LiveSegment> = buildList {
        while (queue.isNotEmpty() && (wait || queue.first().result.isCompleted)) {
            addAll(queue.removeFirst().result.await())
        }
    }
}
