// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import com.kiku.core.Stream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Hands copies of capture chunks to the optional sink. The meeting recognizer reads the tape independently.
 *
 * One named worker per stream, each with a bounded queue. When a queue is full the newest chunk is dropped and
 * counted. A dispatcher belongs to a single session. Closing stops admission on both streams without
 * borrowing an audio slot for a sentinel. Neither callbacks nor joins hold the queue lock.
 */
class SampleDispatcher(
    private val onSamples: (Stream, FloatArray, Long) -> Unit,
    private val onDropped: (Stream, Long) -> Unit,
    private val onFailure: (Stream, Throwable) -> Unit,
    private val capacity: Int = DEFAULT_CAPACITY
) {

    init { require(capacity > 0) }

    private val lock = ReentrantLock()
    private val lanes = mapOf(Stream.ME to Lane(), Stream.THEM to Lane())
    private val workers = mutableMapOf<Stream, Thread>()
    private var closed = false

    private inner class Lane {
        val ready = lock.newCondition()
        val pending = ArrayDeque<Block>(capacity)
        var dropped = 0L

        fun take(): Block? = lock.withLock {
            while (!closed && pending.isEmpty()) ready.await()
            pending.removeFirstOrNull()
        }
    }

    fun start() = lock.withLock {
        check(!closed) { "capture dispatcher already closed" }
        if (workers.isNotEmpty()) return
        for ((stream, lane) in lanes) {
            val thread = Thread({ drain(stream, lane) }, "KikuAudio-${stream.name.lowercase()}")
            thread.isDaemon = true
            workers[stream] = thread
            thread.start()
        }
    }

    fun offer(stream: Stream, samples: ShortArray, startSample: Long) {
        val lane = lanes.getValue(stream)
        val total = lock.withLock {
            if (!closed && stream in workers && lane.pending.size < capacity) {
                lane.pending.addLast(Block(samples.copyOf(), startSample))
                lane.ready.signal()
                return
            }
            ++lane.dropped
        }
        onDropped(stream, total)
    }

    fun dropped(stream: Stream): Long = lock.withLock { lanes.getValue(stream).dropped }

    /** Drains what is queued, then stops the workers. Bounded: a consumer that never returns cannot hang stop. */
    fun stop() {
        val threads = lock.withLock {
            if (closed) return
            closed = true
            lanes.values.forEach { it.ready.signal() }
            workers.toMap()
        }
        for ((stream, thread) in threads) {
            if (thread === Thread.currentThread()) continue
            thread.join(STOP_TIMEOUT_MS)
            if (thread.isAlive) {
                // A callback which already started has an unknown outcome. Count only unclaimed blocks.
                val abandoned = lock.withLock {
                    val lane = lanes.getValue(stream)
                    if (lane.pending.isEmpty()) return@withLock null
                    lane.dropped += lane.pending.size
                    lane.pending.clear()
                    lane.dropped
                }
                thread.interrupt()
                if (abandoned != null) onDropped(stream, abandoned)
                onFailure(stream, IllegalStateException("audio dispatcher worker did not stop"))
            }
        }
    }

    private fun drain(stream: Stream, lane: Lane) {
        while (true) {
            val block = try {
                lane.take() ?: return
            } catch (_: InterruptedException) {
                return
            }
            try {
                onSamples(stream, AudioLevels.toFloat(block.samples), block.startSample)
            } catch (failure: Exception) {
                onFailure(stream, failure)
            }
        }
    }

    private data class Block(val samples: ShortArray, val startSample: Long)

    private companion object {
        /** 64 chunks = 1.28 s of slack at 20 ms; enough for a stalled inference call, not an unbounded tape. */
        const val DEFAULT_CAPACITY = 64
        const val STOP_TIMEOUT_MS = 2_000L
    }
}
