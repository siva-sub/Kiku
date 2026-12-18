// A writer failure is arbitrary platform/IO: keep the text pending instead of crashing the debounce job.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-meeting reader-notes debouncing with one latest pending text per session.
 *
 * The reader sees their own text immediately; this saver only owns the write behind it. A save replaces one
 * session's pending revision and cancels that session's debounce job, so typing in meeting B never cancels
 * meeting A's save. A write clears only the revision it actually wrote: text that arrived while the writer was
 * running stays pending. A failed write keeps that latest text and reports the failure; [flush] retries and
 * propagates the writer's failure so navigation cannot silently discard the reader's words.
 */
internal class ReaderNotesSaver(
    private val scope: CoroutineScope,
    private val write: suspend (String, String) -> Unit,
    private val onFailure: (Throwable) -> Unit,
    private val delayMs: Long = 350,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private class SessionState {
        val writes = Mutex()
        var revision = 0L
        var pending: Pending? = null
        var job: Job? = null
    }

    private data class Pending(val revision: Long, val text: String)

    private val lock = Any()
    private val states = ConcurrentHashMap<String, SessionState>()

    /** Store the latest text immediately and schedule one debounced write for this session only. */
    fun save(sessionId: String, text: String) {
        val state = states.computeIfAbsent(sessionId) { SessionState() }
        var started: Job? = null
        synchronized(lock) {
            val pending = Pending(++state.revision, text)
            state.pending = pending
            val previous = state.job
            val job = scope.launch(
                dispatcher + CoroutineName(SAVE_NAME),
                start = CoroutineStart.LAZY
            ) {
                debounce(sessionId, state)
            }
            state.job = job
            previous?.cancel()
            started = job
        }
        started?.start()
    }

    /** The latest text the meeting file does not contain yet, or null when nothing is pending. */
    fun pendingText(sessionId: String): String? = synchronized(lock) {
        states[sessionId]?.pending?.text
    }

    /**
     * Cancel the debounce and write until the latest revision is on disk. Writer failure is reported to
     * [onFailure] and rethrown, with the text still pending for a retry.
     */
    suspend fun flush(sessionId: String) {
        val state = synchronized(lock) { states[sessionId] } ?: return
        while (true) {
            synchronized(lock) { state.job }?.cancel()
            if (synchronized(lock) { state.pending } == null) return
            try {
                writePending(sessionId, state)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                report(failure)
                throw failure
            }
            if (synchronized(lock) { state.pending } == null) return
        }
    }

    /** Called only after confirmed permanent deletion, never for recoverable Trash. */
    fun discard(sessionId: String) {
        synchronized(lock) {
            states[sessionId]?.let { state ->
                state.revision++
                state.pending = null
                state.job?.cancel()
                state.job = null
            }
        }
    }

    /** Flush every session with pending text, attempting all of them and rethrowing the first failure. */
    suspend fun flushAll() {
        val sessionIds = synchronized(lock) {
            states.filterValues { it.pending != null }.keys.toList()
        }
        var firstFailure: Throwable? = null
        for (sessionId in sessionIds) {
            try {
                flush(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (firstFailure == null) firstFailure = failure
            }
        }
        firstFailure?.let { throw it }
    }

    private suspend fun debounce(sessionId: String, state: SessionState) {
        try {
            delay(delayMs)
            writePending(sessionId, state)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            report(failure)
        } finally {
            val current = kotlinx.coroutines.currentCoroutineContext()[Job]
            synchronized(lock) {
                if (state.job === current) state.job = null
            }
        }
    }

    private suspend fun writePending(sessionId: String, state: SessionState) {
        state.writes.withLock {
            val latest = synchronized(lock) { state.pending } ?: return
            withContext(dispatcher + CoroutineName(WRITE_NAME)) {
                write(sessionId, latest.text)
            }
            synchronized(lock) {
                if (state.pending?.revision == latest.revision) state.pending = null
            }
        }
    }

    private fun report(failure: Throwable) {
        runCatching { onFailure(failure) }
    }

    private companion object {
        const val SAVE_NAME = "kiku-reader-notes-save"
        const val WRITE_NAME = "kiku-reader-notes-write"
    }
}
