package com.kiku.pipeline.session

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * The ledger that stops a session from leaking anything (ADR-0024).
 *
 * Every long-lived thing a meeting touches is adopted here: the capture record, the foreground service token,
 * the notification, model leases, the gateway's consent grants, workers. [releaseAll] runs on stop, on error,
 * on process death recovery, and on the reader tapping "stop" — one path, in one order.
 *
 * The order is deliberate and the reverse of acquisition, because releasing a model before the recorder that
 * feeds it is how you get "native crash in transcribe after close" reports:
 *
 * 1. stop audio producers (capture, playback tap) — nothing new arrives;
 * 2. drain and cancel inference workers — nothing new is computed;
 * 3. release model leases — the store may now collect them;
 * 4. revoke provider consent — no egress can happen after this point;
 * 5. stop the foreground service and remove the notification;
 * 6. release the wake lock;
 * 7. flush and close the session file (last, because steps 1-6 may need to write).
 *
 * A resource that fails to close must not stop the rest: every close is attempted, every failure is collected
 * and reported, and the session still ends.
 */
class SessionResources(private val nowMs: () -> Long = System::currentTimeMillis) {

    private class Entry(val name: String, val close: () -> Unit, val adoptedAtMs: Long)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Register a resource. Duplicate names are rejected — a double-adopt is a bug, not a feature. */
    fun adopt(name: String, close: () -> Unit) {
        check(!closed.get()) { "SessionResources already released; cannot adopt '$name'" }
        val prior = entries.putIfAbsent(name, Entry(name, close, nowMs()))
        check(prior == null) { "Resource '$name' adopted twice in one session" }
    }

    fun adopt(name: String, resource: Closeable) = adopt(name) { resource.close() }

    fun <T : Closeable> track(name: String, resource: T): T {
        adopt(name, resource)
        return resource
    }

    /** True while [name] is held; used by tests and by the "why is the mic still on?" diagnostics. */
    fun holds(name: String): Boolean = entries.containsKey(name)

    fun heldNames(): List<String> = entries.keys.sorted()

    /**
     * Release everything, in the documented order, and return any failures rather than throwing.
     * Safe to call more than once; the second call is a no-op.
     */
    fun releaseAll(reason: String): List<String> {
        if (!closed.compareAndSet(false, true)) return emptyList()
        val failures = mutableListOf<String>()
        // Order by the documented release sequence; anything unrecognised keeps its natural position at the end.
        val ordered = entries.values.sortedBy { candidate ->
            ORDER.indexOfFirst { prefix -> candidate.name.startsWith(prefix) }.let { if (it < 0) ORDER.size else it }
        }
        for (entry in ordered) {
            runCatching { entry.close() }.onFailure { error ->
                failures += "${entry.name}: ${error.message ?: error::class.simpleName}"
            }
        }
        entries.clear()
        if (failures.isNotEmpty()) {
            // Reported, never swallowed: a leak that nobody sees is a leak that stays.
            failures += "releaseAll(reason=$reason) had ${failures.size} failure(s)"
        }
        return failures
    }

    private companion object {
        /** Reversed acquisition order, by resource-name prefix. Anything unmatched goes last. */
        val ORDER = listOf("capture", "worker", "lease", "consent", "service", "wakelock", "session-file")
    }
}
