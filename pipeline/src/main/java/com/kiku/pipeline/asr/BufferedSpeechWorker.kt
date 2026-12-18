package com.kiku.pipeline.asr

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** In-memory hypothesis for one sealed VAD span. No samples, identities, or partial separator output. */
data class SpeechProgress(val id: String, val startMs: Long, val text: String, val stage: SpeechStage)

enum class SpeechStage { FINALIZING, CHECKING, SEPARATING, RETRYING }

/**
 * One reader submits sample-owned turns in order for both streams. Native overlap/VAD state is
 * never entered twice; the queue bounds PCM held off the capture tape. When full only the reader
 * waits, never the recorder. Parent scope must finish (also on cancellation) before model teardown.
 */
class BufferedSpeechWorker(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val capacity: Int = 3,
    internal val onProgress: (SpeechProgress) -> Unit = {}
) {
    init { require(capacity > 0) }

    private val queue = ArrayDeque<Deferred<List<LiveSegment>>>()
    private val warmups = mutableMapOf<SpeechRoute, Job>()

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

    internal suspend fun submit(task: suspend () -> List<LiveSegment>): List<LiveSegment> {
        val ready = if (queue.size == capacity) queue.removeFirst().await() else emptyList()
        val previous = queue.lastOrNull()
        queue.addLast(scope.async(dispatcher) {
            previous?.await()
            task()
        })
        return ready
    }

    /** Nonblocking: flush completed work even while the reader is waiting for the next tape block. */
    suspend fun poll(): List<LiveSegment> = drain(wait = false)

    suspend fun finish(): List<LiveSegment> {
        val completed = drain(wait = true)
        warmups.values.forEach { it.join() }
        warmups.clear()
        return completed
    }

    private suspend fun drain(wait: Boolean): List<LiveSegment> = buildList {
        while (queue.isNotEmpty() && (wait || queue.first().isCompleted)) addAll(queue.removeFirst().await())
    }
}
